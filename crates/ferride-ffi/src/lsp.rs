use std::io::{BufRead, BufReader};
use std::sync::Arc;

use ferride_host::{FerruxHost, HostError, ProcessHost, SpawnSpec};
use ferride_lsp::lsp_types::{
    DiagnosticSeverity, MessageType, NumberOrString, Position, Range, TextDocumentContentChangeEvent,
    TextDocumentSyncKind, TextEdit,
};
use ferride_lsp::{CancelToken, LspClient, LspEvent, server_file_uri};

use crate::{Document, EnvEntry, FerrideError, host};

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LspDiagnostic {
    pub start_line: i32,
    /// UTF-16 column.
    pub start_column: i32,
    pub end_line: i32,
    pub end_column: i32,
    /// 1 = error, 2 = warning, 3 = information, 4 = hint.
    pub severity: i32,
    pub message: String,
    pub source: Option<String>,
    pub code: Option<String>,
    /// Opaque diagnostic to round-trip to the issuing language server.
    pub context: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LspLocation {
    pub path: String,
    pub start_line: i32,
    pub start_column: i32,
    pub end_line: i32,
    pub end_column: i32,
}

impl LspLocation {
    /// A server may point at a virtual document, URL or a file outside the project.
    /// Convert only absolute local file paths. Kotlin also checks the current root.
    fn from_location(location: ferride_lsp::lsp_types::Location) -> Option<Self> {
        let uri = location.uri.as_str();
        let raw = uri
            .strip_prefix("file://localhost")
            .or_else(|| uri.strip_prefix("file://"))
            .or_else(|| uri.strip_prefix("file:"))?;
        if !raw.starts_with('/') || raw.contains(['?', '#']) || raw.len() > 12_288 {
            return None;
        }
        let path = percent_decode(raw);
        let range = location.range;
        if path.contains(['\\', '\u{fffd}'])
            || path.chars().any(char::is_control)
            || path[1..].split('/').any(|s| matches!(s, "" | "." | ".."))
            || range.start > range.end
        {
            return None;
        }
        Some(Self {
            path,
            start_line: range.start.line.try_into().ok()?,
            start_column: range.start.character.try_into().ok()?,
            end_line: range.end.line.try_into().ok()?,
            end_column: range.end.character.try_into().ok()?,
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LspCompletion {
    pub label: String,
    pub detail: Option<String>,
    /// Text to insert (falls back to the label).
    pub insert_text: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LspTextEdit {
    pub start_line: i32,
    /// UTF-16 column.
    pub start_column: i32,
    pub end_line: i32,
    pub end_column: i32,
    pub new_text: String,
}

impl From<TextEdit> for LspTextEdit {
    fn from(e: TextEdit) -> Self {
        Self {
            start_line: e.range.start.line as i32,
            start_column: e.range.start.character as i32,
            end_line: e.range.end.line as i32,
            end_column: e.range.end.character as i32,
            new_text: e.new_text,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LspQuickFix {
    pub title: String,
    pub edit: LspTextEdit,
}

/// Receives server-initiated events. Called on a background thread: post to
/// the main thread before touching UI.
#[uniffi::export(callback_interface)]
pub trait LspListener: Send + Sync {
    fn on_diagnostics(&self, path: String, version: Option<i32>, diagnostics: Vec<LspDiagnostic>);
    /// `level`: 1 = error, 2 = warning, 3 = info, 4 = log.
    fn on_message(&self, level: i32, message: String, show: bool);
    fn on_closed(&self);
}

/// A language-server session over a byte stream obtained from the process
/// host (Ferrux). The server itself never runs inside Ferride.
#[derive(uniffi::Object)]
pub struct LspSession {
    client: LspClient,
    executable: String,
}

impl LspSession {
    fn uri(&self, path: &str) -> Result<ferride_lsp::lsp_types::Uri, FerrideError> {
        server_file_uri(path, &self.executable).map_err(|msg| FerrideError::InvalidArgument { msg })
    }
}

fn path_of(uri: &ferride_lsp::lsp_types::Uri) -> String {
    let s = uri.as_str();
    let raw = s
        .strip_prefix("file://")
        .or_else(|| s.strip_prefix("file:"))
        .unwrap_or(s);
    percent_decode(raw)
}

fn percent_decode(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%'
            && i + 2 < bytes.len()
            && let Some(v) = std::str::from_utf8(&bytes[i + 1..i + 3])
                .ok()
                .and_then(|h| u8::from_str_radix(h, 16).ok())
        {
            out.push(v);
            i += 3;
            continue;
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn message_level(t: MessageType) -> i32 {
    match t {
        MessageType::ERROR => 1,
        MessageType::WARNING => 2,
        MessageType::INFO => 3,
        _ => 4,
    }
}

impl LspSession {
    /// Starts a session over arbitrary streams (used by tests and, later, by
    /// the Ferrux host implementation).
    pub fn from_streams(
        reader: impl std::io::Read + Send + 'static,
        writer: impl std::io::Write + Send + 'static,
        listener: Box<dyn LspListener>,
    ) -> Arc<Self> {
        Self::from_streams_with_closer(reader, writer, Arc::from(listener), String::new(), || {})
    }

    fn from_streams_with_closer(
        reader: impl std::io::Read + Send + 'static,
        writer: impl std::io::Write + Send + 'static,
        listener: Arc<dyn LspListener>,
        executable: String,
        closer: impl FnOnce() + Send + 'static,
    ) -> Arc<Self> {
        let client = LspClient::start_with_closer(
            reader,
            writer,
            move |event| match event {
                LspEvent::Diagnostics {
                    uri,
                    version,
                    diagnostics,
                } => listener.on_diagnostics(
                    path_of(&uri),
                    version,
                    diagnostics
                        .into_iter()
                        .map(|d| LspDiagnostic {
                            start_line: d.range.start.line as i32,
                            start_column: d.range.start.character as i32,
                            end_line: d.range.end.line as i32,
                            end_column: d.range.end.character as i32,
                            severity: match d.severity {
                                Some(DiagnosticSeverity::ERROR) => 1,
                                Some(DiagnosticSeverity::WARNING) => 2,
                                Some(DiagnosticSeverity::INFORMATION) => 3,
                                _ => 4,
                            },
                            context: ferride_lsp::diagnostic_context(&d),
                            code: d.code.map(|code| match code {
                                NumberOrString::Number(n) => n.to_string(),
                                NumberOrString::String(s) => s,
                            }),
                            message: d.message,
                            source: d.source,
                        })
                        .collect(),
                ),
                LspEvent::LogMessage { typ, message } => {
                    listener.on_message(message_level(typ), message, false)
                }
                LspEvent::ShowMessage { typ, message } => {
                    listener.on_message(message_level(typ), message, true)
                }
                LspEvent::Notification { .. } => {}
                LspEvent::Closed => listener.on_closed(),
            },
            closer,
        );
        Arc::new(Self { client, executable })
    }

    pub(crate) fn spawn_with_host(
        host: &FerruxHost,
        argv: Vec<String>,
        env: Vec<EnvEntry>,
        cwd: Option<String>,
        listener: Box<dyn LspListener>,
    ) -> Result<Arc<Self>, FerrideError> {
        let spec = SpawnSpec {
            argv,
            env: env.into_iter().map(|e| (e.key, e.value)).collect(),
            cwd,
            pty: None,
            merge_stderr: false,
        };
        let mut proc = host.spawn(&spec)?;
        let (stdout, stdin) = proc.take_io().ok_or_else(|| FerrideError::HostUnavailable {
            msg: "Ferrux process did not provide stdio pipes".into(),
        })?;
        let listener: Arc<dyn LspListener> = Arc::from(listener);
        if let Some(stderr) = proc.take_stderr() {
            let err_listener = Arc::clone(&listener);
            let _ = std::thread::Builder::new()
                .name("ferride-lsp-stderr".into())
                .spawn(move || {
                    let reader = BufReader::new(stderr);
                    for line in reader.lines().map_while(Result::ok) {
                        if !line.is_empty() {
                            err_listener.on_message(4, line, false);
                        }
                    }
                });
        }
        Ok(Self::from_streams_with_closer(
            stdout,
            stdin,
            listener,
            spec.argv.first().cloned().unwrap_or_default(),
            move || {
                let _ = proc.kill();
                drop(proc);
            },
        ))
    }
}

#[uniffi::export]
impl LspSession {
    /// Spawns a language server in Ferrux (pipes mode, `merge_stderr = false`),
    /// routing stderr lines to [`LspListener::on_message`] at log level.
    #[uniffi::constructor]
    pub fn spawn(
        argv: Vec<String>,
        env: Vec<EnvEntry>,
        cwd: Option<String>,
        listener: Box<dyn LspListener>,
    ) -> Result<Arc<Self>, FerrideError> {
        let host = host::current_ferrux_host().ok_or_else(|| FerrideError::HostUnavailable {
            msg: HostError::NotInstalled.to_string(),
        })?;
        Self::spawn_with_host(&host, argv, env, cwd, listener)
    }

    /// Takes ownership of two file descriptors (e.g. from
    /// `ParcelFileDescriptor.detachFd()`): one to read server output from and
    /// one to write requests to. They may be the same socket fd.
    #[uniffi::constructor]
    pub fn connect_fds(
        read_fd: i32,
        write_fd: i32,
        listener: Box<dyn LspListener>,
    ) -> Result<Arc<Self>, FerrideError> {
        use std::fs::File;
        use std::os::fd::{FromRawFd, OwnedFd};
        if read_fd < 0 || write_fd < 0 {
            return Err(FerrideError::InvalidArgument {
                msg: "invalid file descriptor".into(),
            });
        }
        // SAFETY: the caller transfers ownership of open fds to us.
        let read = unsafe { OwnedFd::from_raw_fd(read_fd) };
        let write = if write_fd == read_fd {
            read.try_clone()
                .map_err(|e| FerrideError::Io { msg: e.to_string() })?
        } else {
            // SAFETY: as above.
            unsafe { OwnedFd::from_raw_fd(write_fd) }
        };
        Ok(Self::from_streams(File::from(read), File::from(write), listener))
    }

    /// Initializes the server for a workspace folder. Returns the server name.
    pub fn initialize(&self, root_path: Option<String>) -> Result<String, FerrideError> {
        let root = root_path.as_deref().map(|p| self.uri(p)).transpose()?;
        let res = self.client.initialize(root, "Ferride")?;
        Ok(res.server_info.map(|i| i.name).unwrap_or_default())
    }

    pub fn did_open(
        &self,
        path: String,
        language_id: String,
        version: i32,
        text: String,
    ) -> Result<(), FerrideError> {
        Ok(self
            .client
            .did_open(self.uri(&path)?, &language_id, version, text)?)
    }

    pub fn did_change_full(&self, path: String, version: i32, text: String) -> Result<(), FerrideError> {
        Ok(self.client.did_change_full(self.uri(&path)?, version, text)?)
    }

    /// Sends what changed in `document` since the last sync: incremental
    /// ranges when the server supports them (the document must have
    /// [`Document::enable_lsp_sync`] on since `didOpen`), the full text
    /// otherwise. Returns whether it sent incremental changes.
    pub fn did_change_document(
        &self,
        path: String,
        version: i32,
        document: Arc<Document>,
    ) -> Result<bool, FerrideError> {
        let uri = self.uri(&path)?;
        let changes = document.take_lsp_changes();
        match self.client.sync_kind() {
            TextDocumentSyncKind::INCREMENTAL => {
                if changes.is_empty() {
                    return Ok(true);
                }
                let events = changes
                    .into_iter()
                    .map(|c| TextDocumentContentChangeEvent {
                        range: Some(Range::new(
                            Position::new(c.start_line.max(0) as u32, c.start_column.max(0) as u32),
                            Position::new(c.end_line.max(0) as u32, c.end_column.max(0) as u32),
                        )),
                        range_length: None,
                        text: c.text,
                    })
                    .collect();
                self.client.did_change(uri, version, events)?;
                Ok(true)
            }
            TextDocumentSyncKind::NONE => Ok(false),
            _ => {
                self.client.did_change_full(uri, version, document.text())?;
                Ok(false)
            }
        }
    }

    pub fn did_save(&self, path: String, text: String) -> Result<(), FerrideError> {
        Ok(self.client.did_save(self.uri(&path)?, Some(text))?)
    }

    pub fn did_close(&self, path: String) -> Result<(), FerrideError> {
        Ok(self.client.did_close(self.uri(&path)?)?)
    }

    /// Blocking; call off the UI thread. `cancel` abandons it (with
    /// `$/cancelRequest`) when a newer request supersedes it.
    pub fn completion(
        &self,
        path: String,
        line: i32,
        column: i32,
        cancel: Option<Arc<LspCancellation>>,
    ) -> Result<Vec<LspCompletion>, FerrideError> {
        let items = self.client.completion_with(
            self.uri(&path)?,
            Position::new(line.max(0) as u32, column.max(0) as u32),
            cancel.as_ref().map(|c| &c.token),
        )?;
        Ok(items
            .into_iter()
            .map(|i| LspCompletion {
                insert_text: i.insert_text.clone().unwrap_or_else(|| i.label.clone()),
                label: i.label,
                detail: i.detail,
            })
            .collect())
    }

    /// Blocking; call off the UI thread.
    pub fn hover(
        &self,
        path: String,
        line: i32,
        column: i32,
        cancel: Option<Arc<LspCancellation>>,
    ) -> Result<Option<String>, FerrideError> {
        Ok(self.client.server_hover_with(
            &self.executable,
            self.uri(&path)?,
            Position::new(line.max(0) as u32, column.max(0) as u32),
            cancel.as_ref().map(|c| &c.token),
        )?)
    }

    /// Cancellable navigation. The extra result lets the picker indicate truncation.
    pub fn locations(
        &self,
        path: String,
        line: i32,
        column: i32,
        references: bool,
        cancel: Arc<LspCancellation>,
    ) -> Result<Option<Vec<LspLocation>>, FerrideError> {
        let rows = self.client.file_locations_with(
            &path,
            &self.executable,
            Position::new(line.max(0) as u32, column.max(0) as u32),
            references,
            Some(&cancel.token),
        )?;
        Ok(rows.map(|locations| {
            locations
                .into_iter()
                .filter_map(LspLocation::from_location)
                .take(501)
                .collect()
        }))
    }

    /// Blocking; call off the UI thread.
    pub fn formatting(
        &self,
        path: String,
        tab_size: i32,
        insert_spaces: bool,
        cancel: Option<Arc<LspCancellation>>,
    ) -> Result<Vec<LspTextEdit>, FerrideError> {
        let edits = self.client.formatting_with(
            self.uri(&path)?,
            tab_size.max(1) as u32,
            insert_spaces,
            cancel.as_ref().map(|c| &c.token),
        )?;
        Ok(edits.into_iter().map(LspTextEdit::from).collect())
    }

    /// Only proposals that can be shown in full as one reversible change to this document.
    pub fn quick_fixes(
        &self,
        path: String,
        version: i32,
        context: String,
        cancel: Option<Arc<LspCancellation>>,
    ) -> Result<Vec<LspQuickFix>, FerrideError> {
        let fixes = self.client.quick_fixes_with(
            self.uri(&path)?,
            version,
            &context,
            cancel.as_ref().map(|c| &c.token),
        )?;
        Ok(fixes
            .into_iter()
            .map(|(title, edit)| LspQuickFix {
                title,
                edit: edit.into(),
            })
            .collect())
    }

    pub fn supports_formatting(&self) -> bool {
        self.client.supports_formatting()
    }

    pub fn completion_trigger_characters(&self) -> Vec<String> {
        self.client.completion_trigger_characters()
    }

    pub fn shutdown(&self) -> Result<(), FerrideError> {
        Ok(self.client.shutdown()?)
    }

    pub fn is_closed(&self) -> bool {
        self.client.is_closed()
    }
}

/// Cancels a pending LSP request from another thread (see [`LspSession::completion`]).
#[derive(Debug, Default, uniffi::Object)]
pub struct LspCancellation {
    token: CancelToken,
}

#[uniffi::export]
impl LspCancellation {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self::default())
    }

    pub fn cancel(&self) {
        self.token.cancel();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn navigation_only_accepts_local_absolute_files() {
        let convert = |s: &str| {
            LspLocation::from_location(ferride_lsp::lsp_types::Location::new(
                s.parse().unwrap(),
                Range::default(),
            ))
            .map(|loc| loc.path)
        };
        assert_eq!(convert("file:///a%20b/%23.rs").unwrap(), "/a b/#.rs");
        assert_eq!(convert("file:/a.kt").unwrap(), "/a.kt");
        assert_eq!(convert("file://localhost/x.py").unwrap(), "/x.py");
        for bad in [
            "https://host/a",
            "file://host/a",
            "file:///a%00.txt",
            "file:///a/%2E%2E/x",
            "file:///a/./b",
            "file:///x?k",
            "file:/a#f",
            "file:///a/%ff",
            "jar:file:///j.jar!/Foo.java",
        ] {
            assert!(convert(bad).is_none(), "{bad}");
        }
    }

    #[test]
    fn decode_paths() {
        let kotlin = server_file_uri("/a b/ü.kt", "kotlin-language-server").unwrap();
        let echoed = percent_decode(kotlin.as_str()).parse().unwrap();
        assert_eq!(path_of(&echoed), "/a b/ü.kt");
        let u = ferride_lsp::file_uri("/a b/ü.rs").unwrap();
        assert_eq!(path_of(&u), "/a b/ü.rs");
        assert_eq!(percent_decode("%zz%"), "%zz%");
    }
}
