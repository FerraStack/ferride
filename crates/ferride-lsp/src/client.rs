use std::collections::HashMap;
use std::io::{BufReader, Read, Write};
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::mpsc::{self, Sender};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

use lsp_types::notification::{self as notif, Notification};
use lsp_types::request::{self as req, Request};
use lsp_types::{
    ClientCapabilities, CompletionClientCapabilities, CompletionItem, CompletionParams, CompletionResponse,
    Diagnostic, DidChangeTextDocumentParams, DidCloseTextDocumentParams, DidOpenTextDocumentParams,
    DidSaveTextDocumentParams, DocumentFormattingClientCapabilities, DocumentFormattingParams,
    FormattingOptions, GeneralClientCapabilities, Hover, HoverClientCapabilities, HoverContents, HoverParams,
    InitializeParams, InitializeResult, InitializedParams, MarkedString, MarkupKind, MessageType, OneOf,
    PartialResultParams, Position, PositionEncodingKind, PublishDiagnosticsClientCapabilities,
    ServerCapabilities, TextDocumentClientCapabilities, TextDocumentContentChangeEvent,
    TextDocumentIdentifier, TextDocumentItem, TextDocumentPositionParams, TextDocumentSyncCapability,
    TextDocumentSyncClientCapabilities, TextDocumentSyncKind, TextEdit, Uri, VersionedTextDocumentIdentifier,
    WindowClientCapabilities, WorkDoneProgressParams, WorkspaceFolder,
};
use serde::Serialize;
use serde::de::DeserializeOwned;
use serde_json::{Value, json};

use crate::codec;

#[derive(Debug, thiserror::Error)]
pub enum LspError {
    #[error("server returned error {code}: {message}")]
    Response { code: i64, message: String },
    #[error("request timed out")]
    Timeout,
    #[error("request cancelled")]
    Cancelled,
    #[error("connection to the language server is closed")]
    Closed,
    #[error("i/o error: {0}")]
    Io(#[from] std::io::Error),
    #[error("protocol error: {0}")]
    Protocol(String),
}

/// Things the server tells us without being asked.
#[derive(Debug, Clone, PartialEq)]
pub enum LspEvent {
    Diagnostics {
        uri: Uri,
        version: Option<i32>,
        diagnostics: Vec<Diagnostic>,
    },
    LogMessage {
        typ: MessageType,
        message: String,
    },
    ShowMessage {
        typ: MessageType,
        message: String,
    },
    /// Any other notification, unparsed.
    Notification {
        method: String,
        params: Value,
    },
    /// The server's output stream ended (it exited or the fd was closed).
    Closed,
}

/// Cancels an in-flight request from another thread (a newer completion
/// request, the user moved on). The waiting call returns
/// [`LspError::Cancelled`] and the server gets `$/cancelRequest`.
#[derive(Debug, Clone, Default)]
pub struct CancelToken(Arc<AtomicBool>);

impl CancelToken {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn cancel(&self) {
        self.0.store(true, Ordering::SeqCst);
    }

    pub fn is_cancelled(&self) -> bool {
        self.0.load(Ordering::SeqCst)
    }
}

/// How often a waiting request checks its [`CancelToken`].
const CANCEL_POLL: Duration = Duration::from_millis(20);

type EventHandler = Box<dyn Fn(LspEvent) + Send + Sync>;
type Closer = Box<dyn FnOnce() + Send>;
type Pending = Arc<Mutex<HashMap<i64, Sender<Result<Value, LspError>>>>>;
type SharedWriter = Arc<Mutex<Box<dyn Write + Send>>>;

/// A language-server client over any pair of byte streams.
///
/// The transport is deliberately just `Read` + `Write`: on a desktop it's a
/// child process' stdio, on Android it will be a socket fd handed over by
/// Ferrux's Host API. A background thread reads server messages; requests
/// block the calling thread (call them off the UI thread) until the response
/// arrives or [`LspClient::set_timeout`] elapses.
pub struct LspClient {
    writer: SharedWriter,
    pending: Pending,
    next_id: AtomicI64,
    closed: Arc<AtomicBool>,
    timeout: Mutex<Duration>,
    capabilities: Mutex<Option<ServerCapabilities>>,
    folders: Arc<Mutex<Option<Vec<WorkspaceFolder>>>>,
    closer: Mutex<Option<Closer>>,
}

impl std::fmt::Debug for LspClient {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("LspClient")
            .field("closed", &self.closed.load(Ordering::Relaxed))
            .finish_non_exhaustive()
    }
}

impl LspClient {
    /// Starts the reader thread. `on_event` is called on that thread; a panic
    /// in it is caught and logged.
    pub fn start(
        reader: impl Read + Send + 'static,
        writer: impl Write + Send + 'static,
        on_event: impl Fn(LspEvent) + Send + Sync + 'static,
    ) -> Self {
        Self::start_with_closer(reader, writer, on_event, || {})
    }

    /// Like [`start`](Self::start), plus `closer`, run when the client is
    /// dropped, e.g. `socket.shutdown(Both)` so the server sees EOF and the
    /// reader thread unblocks even if the read side is a dup of the same fd.
    pub fn start_with_closer(
        reader: impl Read + Send + 'static,
        writer: impl Write + Send + 'static,
        on_event: impl Fn(LspEvent) + Send + Sync + 'static,
        closer: impl FnOnce() + Send + 'static,
    ) -> Self {
        let writer: SharedWriter = Arc::new(Mutex::new(Box::new(writer)));
        let pending: Pending = Arc::default();
        let closed = Arc::new(AtomicBool::new(false));
        let folders = Arc::default();
        let ctx = ReaderCtx {
            folders: Arc::clone(&folders),
            writer: writer.clone(),
            pending: pending.clone(),
            closed: closed.clone(),
            on_event: Box::new(on_event),
        };
        thread::Builder::new()
            .name("ferride-lsp-reader".into())
            .spawn(move || ctx.run(reader))
            .expect("spawn LSP reader thread");
        Self {
            writer,
            pending,
            next_id: AtomicI64::new(1),
            closed,
            timeout: Mutex::new(Duration::from_secs(30)),
            capabilities: Mutex::new(None),
            folders,
            closer: Mutex::new(Some(Box::new(closer))),
        }
    }

    pub fn set_timeout(&self, timeout: Duration) {
        *lock(&self.timeout) = timeout;
    }

    pub fn is_closed(&self) -> bool {
        self.closed.load(Ordering::SeqCst)
    }

    /// Capabilities from the `initialize` response.
    pub fn server_capabilities(&self) -> Option<ServerCapabilities> {
        lock(&self.capabilities).clone()
    }

    // ----- generic plumbing ------------------------------------------------

    /// Sends a typed request and waits for its result.
    pub fn request<R: Request>(&self, params: R::Params) -> Result<R::Result, LspError>
    where
        R::Params: Serialize,
        R::Result: DeserializeOwned,
    {
        self.request_with::<R>(params, None)
    }

    /// A typed request that `cancel` can abandon.
    pub fn request_with<R: Request>(
        &self,
        params: R::Params,
        cancel: Option<&CancelToken>,
    ) -> Result<R::Result, LspError>
    where
        R::Params: Serialize,
        R::Result: DeserializeOwned,
    {
        let params = serde_json::to_value(params).map_err(proto)?;
        let mut value = self.request_raw_with(R::METHOD, params, cancel)?;
        if matches!(R::METHOD, req::GotoDefinition::METHOD | req::References::METHOD) {
            match &mut value {
                Value::Array(rows) => rows.iter_mut().for_each(crate::navigation::normalize_location),
                row => crate::navigation::normalize_location(row),
            }
        }
        serde_json::from_value(value).map_err(proto)
    }

    pub fn request_raw(&self, method: &str, params: Value) -> Result<Value, LspError> {
        self.request_raw_with(method, params, None)
    }

    /// Like [`request_raw`](Self::request_raw), abandoned early (with
    /// `$/cancelRequest`) when `cancel` fires.
    pub fn request_raw_with(
        &self,
        method: &str,
        params: Value,
        cancel: Option<&CancelToken>,
    ) -> Result<Value, LspError> {
        if self.is_closed() {
            return Err(LspError::Closed);
        }
        if cancel.is_some_and(CancelToken::is_cancelled) {
            return Err(LspError::Cancelled);
        }
        let id = self.next_id.fetch_add(1, Ordering::SeqCst);
        let (tx, rx) = mpsc::channel();
        lock(&self.pending).insert(id, tx);
        let msg = json!({"jsonrpc": "2.0", "id": id, "method": method, "params": params});
        if let Err(e) = send(&self.writer, &msg) {
            lock(&self.pending).remove(&id);
            return Err(e);
        }
        let deadline = std::time::Instant::now() + *lock(&self.timeout);
        loop {
            let now = std::time::Instant::now();
            if now >= deadline {
                return Err(self.abandon(id, LspError::Timeout));
            }
            let slice = if cancel.is_some() {
                CANCEL_POLL.min(deadline - now)
            } else {
                deadline - now
            };
            match rx.recv_timeout(slice) {
                Ok(result) => return result,
                Err(mpsc::RecvTimeoutError::Timeout) => {
                    if cancel.is_some_and(CancelToken::is_cancelled) {
                        return Err(self.abandon(id, LspError::Cancelled));
                    }
                }
                Err(mpsc::RecvTimeoutError::Disconnected) => return Err(LspError::Closed),
            }
        }
    }

    /// Stops waiting for `id` and tells the server we gave up (best effort).
    fn abandon(&self, id: i64, why: LspError) -> LspError {
        lock(&self.pending).remove(&id);
        let _ = self.notify_raw("$/cancelRequest", json!({"id": id}));
        why
    }

    /// How the server wants document changes: full text or incremental ranges.
    pub fn sync_kind(&self) -> TextDocumentSyncKind {
        match lock(&self.capabilities)
            .as_ref()
            .and_then(|c| c.text_document_sync.clone())
        {
            Some(TextDocumentSyncCapability::Kind(k)) => k,
            Some(TextDocumentSyncCapability::Options(o)) => o.change.unwrap_or(TextDocumentSyncKind::NONE),
            None => TextDocumentSyncKind::FULL,
        }
    }

    pub fn notify<N: Notification>(&self, params: N::Params) -> Result<(), LspError>
    where
        N::Params: Serialize,
    {
        self.notify_raw(N::METHOD, serde_json::to_value(params).map_err(proto)?)
    }

    pub fn notify_raw(&self, method: &str, params: Value) -> Result<(), LspError> {
        if self.is_closed() {
            return Err(LspError::Closed);
        }
        send(
            &self.writer,
            &json!({"jsonrpc": "2.0", "method": method, "params": params}),
        )
    }

    // ----- lifecycle -------------------------------------------------------

    /// `initialize` + `initialized`. `root` becomes the single workspace folder.
    pub fn initialize(&self, root: Option<Uri>, client_name: &str) -> Result<InitializeResult, LspError> {
        #[allow(deprecated)] // root_uri is still what many servers read.
        let params = InitializeParams {
            // Ferrux owns and reaps the child. Ferride's PID belongs to another
            // Android UID and is not a parent the server can monitor.
            process_id: None,
            root_uri: root.clone(),
            workspace_folders: root.map(|uri| {
                let name = uri
                    .path()
                    .as_str()
                    .rsplit('/')
                    .next()
                    .unwrap_or("workspace")
                    .to_owned();
                vec![WorkspaceFolder { uri, name }]
            }),
            capabilities: client_capabilities(),
            client_info: Some(lsp_types::ClientInfo {
                name: client_name.to_owned(),
                version: Some(env!("CARGO_PKG_VERSION").to_owned()),
            }),
            ..Default::default()
        };
        *lock(&self.folders) = params.workspace_folders.clone();
        let result = self.request::<req::Initialize>(params)?;
        if let Some(encoding) = &result.capabilities.position_encoding
            && *encoding != PositionEncodingKind::UTF16
        {
            return Err(LspError::Protocol(format!(
                "server chose unsupported position encoding {encoding:?}"
            )));
        }
        *lock(&self.capabilities) = Some(result.capabilities.clone());
        self.notify::<notif::Initialized>(InitializedParams {})?;
        Ok(result)
    }

    /// `shutdown` + `exit`.
    pub fn shutdown(&self) -> Result<(), LspError> {
        // Eclipse JDT LS acknowledges shutdown with {} instead of null.
        // No payload is needed, but wait for the reply before sending exit.
        self.request_raw("shutdown", Value::Null)?;
        self.notify::<notif::Exit>(())
    }

    // ----- text synchronization ------------------------------------------

    pub fn did_open(&self, uri: Uri, language_id: &str, version: i32, text: String) -> Result<(), LspError> {
        self.notify::<notif::DidOpenTextDocument>(DidOpenTextDocumentParams {
            text_document: TextDocumentItem {
                uri,
                language_id: language_id.to_owned(),
                version,
                text,
            },
        })
    }

    /// Sends changes. Each event is either a full replacement (`range: None`)
    /// or an incremental edit with UTF-16 positions.
    pub fn did_change(
        &self,
        uri: Uri,
        version: i32,
        changes: Vec<TextDocumentContentChangeEvent>,
    ) -> Result<(), LspError> {
        self.notify::<notif::DidChangeTextDocument>(DidChangeTextDocumentParams {
            text_document: VersionedTextDocumentIdentifier { uri, version },
            content_changes: changes,
        })
    }

    pub fn did_change_full(&self, uri: Uri, version: i32, text: String) -> Result<(), LspError> {
        self.did_change(
            uri,
            version,
            vec![TextDocumentContentChangeEvent {
                range: None,
                range_length: None,
                text,
            }],
        )
    }

    pub fn did_save(&self, uri: Uri, text: Option<String>) -> Result<(), LspError> {
        use lsp_types::TextDocumentSyncSaveOptions::{SaveOptions, Supported};

        // Only send the saved snapshot if the negotiated option requires it.
        let text = match lock(&self.capabilities)
            .as_ref()
            .and_then(|c| c.text_document_sync.clone())
        {
            Some(TextDocumentSyncCapability::Options(options)) => match options.save {
                Some(SaveOptions(opt)) if opt.include_text == Some(true) => text,
                Some(SaveOptions(_) | Supported(true)) => None,
                Some(Supported(false)) | None => return Ok(()),
            },
            Some(TextDocumentSyncCapability::Kind(TextDocumentSyncKind::NONE)) => return Ok(()),
            _ => None,
        };
        self.notify::<notif::DidSaveTextDocument>(DidSaveTextDocumentParams {
            text_document: TextDocumentIdentifier { uri },
            text,
        })
    }

    pub fn did_close(&self, uri: Uri) -> Result<(), LspError> {
        self.notify::<notif::DidCloseTextDocument>(DidCloseTextDocumentParams {
            text_document: TextDocumentIdentifier { uri },
        })
    }

    // ----- language features ---------------------------------------------

    pub fn completion(&self, uri: Uri, position: Position) -> Result<Vec<CompletionItem>, LspError> {
        self.completion_with(uri, position, None)
    }

    /// Completion that a newer request can cancel (typing on while it's pending).
    pub fn completion_with(
        &self,
        uri: Uri,
        position: Position,
        cancel: Option<&CancelToken>,
    ) -> Result<Vec<CompletionItem>, LspError> {
        let resp = self.request_with::<req::Completion>(
            CompletionParams {
                text_document_position: TextDocumentPositionParams {
                    text_document: TextDocumentIdentifier { uri },
                    position,
                },
                work_done_progress_params: WorkDoneProgressParams::default(),
                partial_result_params: PartialResultParams::default(),
                context: None,
            },
            cancel,
        )?;
        Ok(match resp {
            None => Vec::new(),
            Some(CompletionResponse::Array(items)) => items,
            Some(CompletionResponse::List(list)) => list.items,
        })
    }

    /// Hover contents flattened to Markdown/plain text.
    pub fn hover(&self, uri: Uri, position: Position) -> Result<Option<String>, LspError> {
        self.hover_with(uri, position, None)
    }

    /// fwcd can return an internal error when a hover races JVM classpath
    /// indexing. Retry just this read once. Any second error reaches the caller.
    pub fn server_hover_with(
        &self,
        executable: &str,
        uri: Uri,
        position: Position,
        cancel: Option<&CancelToken>,
    ) -> Result<Option<String>, LspError> {
        if !crate::is_fwcd(executable) {
            return self.hover_with(uri, position, cancel);
        }
        let first = self.hover_with(uri.clone(), position, cancel);
        if !matches!(first, Err(LspError::Response { code: -32603, .. })) {
            return first;
        }
        for _ in 0..10 {
            if cancel.is_some_and(CancelToken::is_cancelled) {
                return Err(LspError::Cancelled);
            }
            thread::sleep(CANCEL_POLL);
        }
        self.hover_with(uri, position, cancel)
    }

    pub fn hover_with(
        &self,
        uri: Uri,
        position: Position,
        cancel: Option<&CancelToken>,
    ) -> Result<Option<String>, LspError> {
        let resp: Option<Hover> = self.request_with::<req::HoverRequest>(
            HoverParams {
                text_document_position_params: TextDocumentPositionParams {
                    text_document: TextDocumentIdentifier { uri },
                    position,
                },
                work_done_progress_params: WorkDoneProgressParams::default(),
            },
            cancel,
        )?;
        Ok(resp.map(|h| hover_to_text(h.contents)))
    }

    pub fn formatting(
        &self,
        uri: Uri,
        tab_size: u32,
        insert_spaces: bool,
    ) -> Result<Vec<TextEdit>, LspError> {
        self.formatting_with(uri, tab_size, insert_spaces, None)
    }

    pub fn formatting_with(
        &self,
        uri: Uri,
        tab_size: u32,
        insert_spaces: bool,
        cancel: Option<&CancelToken>,
    ) -> Result<Vec<TextEdit>, LspError> {
        let resp: Option<Vec<TextEdit>> = self.request_with::<req::Formatting>(
            DocumentFormattingParams {
                text_document: TextDocumentIdentifier { uri },
                options: FormattingOptions {
                    tab_size,
                    insert_spaces,
                    ..Default::default()
                },
                work_done_progress_params: WorkDoneProgressParams::default(),
            },
            cancel,
        )?;
        Ok(resp.unwrap_or_default())
    }

    pub fn supports_formatting(&self) -> bool {
        match lock(&self.capabilities)
            .as_ref()
            .and_then(|c| c.document_formatting_provider.as_ref())
        {
            Some(OneOf::Left(b)) => *b,
            Some(OneOf::Right(_)) => true,
            None => false,
        }
    }

    pub fn completion_trigger_characters(&self) -> Vec<String> {
        lock(&self.capabilities)
            .as_ref()
            .and_then(|c| c.completion_provider.as_ref())
            .and_then(|p| p.trigger_characters.clone())
            .unwrap_or_default()
    }
}

impl Drop for LspClient {
    fn drop(&mut self) {
        self.closed.store(true, Ordering::SeqCst);
        // Close our write side so the server sees EOF, then run the closer.
        *lock(&self.writer) = Box::new(std::io::sink());
        if let Some(closer) = lock(&self.closer).take() {
            closer();
        }
    }
}

/// Locks a mutex, recovering from poisoning (a panicked holder can't leave the
/// client unusable).
fn lock<T: ?Sized>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

fn hover_to_text(contents: HoverContents) -> String {
    let marked = |m: MarkedString| match m {
        MarkedString::String(s) => s,
        MarkedString::LanguageString(ls) => format!("```{}\n{}\n```", ls.language, ls.value),
    };
    match contents {
        HoverContents::Scalar(m) => marked(m),
        HoverContents::Array(v) => v.into_iter().map(marked).collect::<Vec<_>>().join("\n\n"),
        HoverContents::Markup(m) => m.value,
    }
}

fn client_capabilities() -> ClientCapabilities {
    ClientCapabilities {
        workspace: Some(lsp_types::WorkspaceClientCapabilities {
            workspace_folders: Some(true),
            configuration: Some(true),
            ..Default::default()
        }),
        general: Some(GeneralClientCapabilities {
            position_encodings: Some(vec![PositionEncodingKind::UTF16]),
            ..Default::default()
        }),
        text_document: Some(TextDocumentClientCapabilities {
            synchronization: Some(TextDocumentSyncClientCapabilities {
                did_save: Some(true),
                ..Default::default()
            }),
            code_action: Some(crate::actions::capabilities()),
            definition: Some(lsp_types::GotoCapability {
                dynamic_registration: Some(false),
                link_support: Some(true),
            }),
            references: Some(lsp_types::ReferenceClientCapabilities::default()),
            completion: Some(CompletionClientCapabilities::default()),
            hover: Some(HoverClientCapabilities {
                content_format: Some(vec![MarkupKind::Markdown, MarkupKind::PlainText]),
                ..Default::default()
            }),
            formatting: Some(DocumentFormattingClientCapabilities::default()),
            publish_diagnostics: Some(PublishDiagnosticsClientCapabilities {
                version_support: Some(true),
                data_support: Some(true),
                ..Default::default()
            }),
            ..Default::default()
        }),
        window: Some(WindowClientCapabilities {
            work_done_progress: Some(false),
            ..Default::default()
        }),
        ..Default::default()
    }
}

fn proto(e: serde_json::Error) -> LspError {
    LspError::Protocol(e.to_string())
}

fn send(writer: &SharedWriter, msg: &Value) -> Result<(), LspError> {
    let body = serde_json::to_vec(msg).map_err(proto)?;
    let mut w = lock(writer);
    codec::write_message(&mut **w, &body).map_err(|e| match e.kind() {
        std::io::ErrorKind::BrokenPipe => LspError::Closed,
        _ => LspError::Io(e),
    })
}

struct CloseGuard {
    closed: Arc<AtomicBool>,
    pending: Pending,
}

impl Drop for CloseGuard {
    fn drop(&mut self) {
        self.closed.store(true, Ordering::SeqCst);
        for (_, tx) in lock(&self.pending).drain() {
            let _ = tx.send(Err(LspError::Closed));
        }
    }
}

struct ReaderCtx {
    folders: Arc<Mutex<Option<Vec<WorkspaceFolder>>>>,
    writer: SharedWriter,
    pending: Pending,
    closed: Arc<AtomicBool>,
    on_event: EventHandler,
}

impl ReaderCtx {
    fn emit(&self, event: LspEvent) {
        let r = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| (self.on_event)(event)));
        if r.is_err() {
            log::error!("LSP: event handler panicked");
        }
    }

    fn run(self, reader: impl Read) {
        // Whatever happens below (including a panic), mark the client closed
        // and fail pending requests.
        let _guard = CloseGuard {
            closed: self.closed.clone(),
            pending: self.pending.clone(),
        };
        let mut reader = BufReader::new(reader);
        loop {
            match codec::read_message(&mut reader) {
                Ok(Some(body)) => match serde_json::from_slice::<Value>(&body) {
                    Ok(msg) => self.dispatch(msg),
                    Err(e) => log::warn!("LSP: dropping unparsable message: {e}"),
                },
                Ok(None) => break,
                Err(e) => {
                    log::warn!("LSP: read error: {e}");
                    break;
                }
            }
        }
        self.closed.store(true, Ordering::SeqCst);
        for (_, tx) in lock(&self.pending).drain() {
            let _ = tx.send(Err(LspError::Closed));
        }
        self.emit(LspEvent::Closed);
    }

    fn dispatch(&self, mut msg: Value) {
        let method = msg.get("method").and_then(Value::as_str).map(str::to_owned);
        let id = msg.get("id").cloned();
        match (method, id) {
            // Response to one of our requests.
            (None, Some(id)) => {
                let Some(id) = id.as_i64() else { return };
                let Some(tx) = lock(&self.pending).remove(&id) else {
                    return;
                };
                let result = if let Some(err) = msg.get("error") {
                    Err(LspError::Response {
                        code: err.get("code").and_then(Value::as_i64).unwrap_or(0),
                        message: err
                            .get("message")
                            .and_then(Value::as_str)
                            .unwrap_or_default()
                            .to_owned(),
                    })
                } else {
                    Ok(msg.get_mut("result").map(Value::take).unwrap_or(Value::Null))
                };
                let _ = tx.send(result);
            }
            // Request from the server.
            (Some(method), Some(id)) => {
                let params = msg.get_mut("params").map(Value::take).unwrap_or(Value::Null);
                let reply = match server_request_result(&method, &params, &self.folders) {
                    Some(result) => json!({"jsonrpc": "2.0", "id": id, "result": result}),
                    None => json!({
                        "jsonrpc": "2.0",
                        "id": id,
                        "error": {"code": -32601, "message": format!("unsupported: {method}")}
                    }),
                };
                if let Err(e) = send(&self.writer, &reply) {
                    log::warn!("LSP: failed to answer {method}: {e}");
                }
            }
            // Notification.
            (Some(method), None) => {
                let params = msg.get_mut("params").map(Value::take).unwrap_or(Value::Null);
                self.emit(notification_event(method, params));
            }
            (None, None) => log::warn!("LSP: message without method or id"),
        }
    }
}

/// Default answers for requests servers commonly send to clients.
fn server_request_result(
    method: &str,
    params: &Value,
    folders: &Mutex<Option<Vec<WorkspaceFolder>>>,
) -> Option<Value> {
    match method {
        "workspace/configuration" => {
            let n = params.get("items").and_then(Value::as_array).map_or(0, Vec::len);
            Some(Value::Array(vec![Value::Null; n]))
        }
        "window/workDoneProgress/create" | "client/registerCapability" | "client/unregisterCapability" => {
            Some(Value::Null)
        }
        "workspace/workspaceFolders" => Some(json!(*lock(folders))),
        "window/showMessageRequest" => Some(Value::Null),
        "workspace/applyEdit" => Some(json!({"applied": false, "failureReason": "not supported yet"})),
        _ => None,
    }
}

fn notification_event(method: String, mut params: Value) -> LspEvent {
    fn parse<T: DeserializeOwned>(params: &Value) -> Option<T> {
        serde_json::from_value(params.clone()).ok()
    }
    match method.as_str() {
        notif::PublishDiagnostics::METHOD => {
            crate::navigation::normalize_location(&mut params);
            if let Some(Value::Array(diagnostics)) = params.get_mut("diagnostics") {
                for diagnostic in diagnostics {
                    if let Some(Value::Array(related)) = diagnostic.get_mut("relatedInformation") {
                        for item in related {
                            if let Some(location) = item.get_mut("location") {
                                crate::navigation::normalize_location(location);
                            }
                        }
                    }
                }
            }
            if let Some(p) = parse::<lsp_types::PublishDiagnosticsParams>(&params) {
                return LspEvent::Diagnostics {
                    uri: p.uri,
                    version: p.version,
                    diagnostics: p.diagnostics,
                };
            }
        }
        notif::LogMessage::METHOD => {
            if let Some(p) = parse::<lsp_types::LogMessageParams>(&params) {
                return LspEvent::LogMessage {
                    typ: p.typ,
                    message: p.message,
                };
            }
        }
        notif::ShowMessage::METHOD => {
            if let Some(p) = parse::<lsp_types::ShowMessageParams>(&params) {
                return LspEvent::ShowMessage {
                    typ: p.typ,
                    message: p.message,
                };
            }
        }
        _ => {}
    }
    LspEvent::Notification { method, params }
}
