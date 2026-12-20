//! Drives `LspClient` against an in-process mock language server connected
//! through a Unix socketpair (the same kind of fd Ferrux will hand over).
#![cfg(unix)]

use std::io::BufReader;
use std::os::unix::net::UnixStream;
use std::sync::mpsc;
use std::thread;
use std::time::Duration;

use ferride_lsp::lsp_types::{DiagnosticSeverity, Position};
use ferride_lsp::{LspClient, LspError, LspEvent, codec, file_uri};
use serde_json::{Value, json};

/// A scripted server. Records every message it receives.
fn spawn_mock(stream: UnixStream) -> thread::JoinHandle<Vec<Value>> {
    thread::spawn(move || {
        let mut reader = BufReader::new(stream.try_clone().unwrap());
        let mut writer = stream;
        let mut seen = Vec::new();
        let mut first_hover = true;
        let send =
            |w: &mut UnixStream, v: Value| codec::write_message(w, &serde_json::to_vec(&v).unwrap()).unwrap();
        while let Some(body) = codec::read_message(&mut reader).unwrap() {
            let msg: Value = serde_json::from_slice(&body).unwrap();
            seen.push(msg.clone());
            let id = msg.get("id").cloned();
            match msg.get("method").and_then(Value::as_str) {
                Some("initialize") => send(
                    &mut writer,
                    json!({"jsonrpc": "2.0", "id": id, "result": {
                        "capabilities": {
                            "textDocumentSync": {"openClose": true, "change": 2, "save":{"includeText":true}},
                            "completionProvider": {"triggerCharacters": ["."]},
                            "hoverProvider": true,
                            "definitionProvider": {},
                            "referencesProvider": true,
                            "codeActionProvider": {"codeActionKinds": ["quickfix"]},
                            "documentFormattingProvider": true
                        },
                        "serverInfo": {"name": "mock", "version": "1"}
                    }}),
                ),
                Some("textDocument/didOpen") => {
                    let uri = msg["params"]["textDocument"]["uri"].clone();
                    send(
                        &mut writer,
                        json!({"jsonrpc":"2.0", "id":"ws", "method":"workspace/workspaceFolders"}),
                    );
                    // A server→client request the client must answer.
                    send(
                        &mut writer,
                        json!({"jsonrpc": "2.0", "id": "cfg-1", "method": "workspace/configuration",
                               "params": {"items": [{"section": "mock"}, {"section": "other"}]}}),
                    );
                    send(
                        &mut writer,
                        json!({"jsonrpc": "2.0", "method": "window/logMessage",
                               "params": {"type": 3, "message": "opened"}}),
                    );
                    send(
                        &mut writer,
                        json!({"jsonrpc": "2.0", "method": "textDocument/publishDiagnostics",
                        "params": {"uri": uri, "version": 1, "diagnostics": [{
                            "range": {"start": {"line": 0, "character": 3},
                                      "end": {"line": 0, "character": 7}},
                            "severity": 1,
                            "message": "unknown name", "code": 2304, "data": {"key": 7}
                        }]}}),
                    );
                }
                Some("textDocument/codeAction") => {
                    let params = &msg["params"];
                    let uri = params["textDocument"]["uri"].as_str().unwrap();
                    let edit = json!({"range": params["range"], "newText": "main"});
                    send(
                        &mut writer,
                        json!({"jsonrpc":"2.0","id":id,"result":[
                            {"title":"Command only", "command":"ignored"},
                            {"title":"Alternative","kind":"quickfix", "edit":{"changes":{(uri):[edit]}}},
                            {"title":"Preferred","kind":"quickfix","isPreferred":true, "edit":{"changes":{(uri):[edit]}}},
                        ]}),
                    );
                }
                Some("textDocument/completion") => {
                    let line = msg["params"]["position"]["line"].as_u64().unwrap();
                    send(
                        &mut writer,
                        json!({"jsonrpc": "2.0", "id": id, "result": {
                            "isIncomplete": false,
                            "items": [{"label": format!("item{line}")}, {"label": "println!"}]
                        }}),
                    );
                }
                Some("textDocument/definition") => {
                    let start = json!({"line": 4, "character": 3});
                    let end = json!({"line": 4, "character": 6});
                    send(
                        &mut writer,
                        json!({"jsonrpc": "2.0", "id": id, "result": [{
                            "targetUri": "file:///root%20моя папка/lib.rs",
                            "targetRange": {"start": {"line": 4, "character": 0}, "end": end},
                            "targetSelectionRange": {"start": start, "end": end}
                        }]}),
                    );
                }
                Some("textDocument/references") => {
                    assert_eq!(msg["params"]["context"]["includeDeclaration"], true);
                    let p = &msg["params"]["position"];
                    send(
                        &mut writer,
                        json!({"jsonrpc": "2.0", "id": id, "result": [{
                            "uri": msg["params"]["textDocument"]["uri"], "range": {"start": p, "end": p}
                        }]}),
                    );
                }
                Some("textDocument/hover")
                    if msg["params"]["position"]["line"] == 5
                        || (msg["params"]["position"]["line"] == 4 && first_hover) =>
                {
                    first_hover = false;
                    send(
                        &mut writer,
                        json!({"jsonrpc":"2.0", "id":id, "error":{"code":-32603, "message":"indexing"}}),
                    );
                }
                Some("textDocument/hover") => send(
                    &mut writer,
                    json!({"jsonrpc": "2.0", "id": id, "result": {
                        "contents": {"kind": "markdown", "value": "**fn** main()"}
                    }}),
                ),
                Some("textDocument/formatting") => send(
                    &mut writer,
                    json!({"jsonrpc": "2.0", "id": id, "result": [{
                        "range": {"start": {"line": 0, "character": 0}, "end": {"line": 0, "character": 15}},
                        "newText": "fn main() { x; }"
                    }]}),
                ),
                Some("broken") => send(
                    &mut writer,
                    json!({"jsonrpc": "2.0", "id": id, "error": {"code": -32603, "message": "boom"}}),
                ),
                Some("never") => {} // no reply → client times out
                Some("shutdown") => send(&mut writer, json!({"jsonrpc": "2.0", "id": id, "result": null})),
                Some("exit") => break,
                _ => {}
            }
        }
        seen
    })
}

#[test]
fn only_fwcd_retries_an_internal_hover_error_and_only_once() {
    for (server, line, requests, success) in [
        ("/bin/kotlin-language-server", 4, 2, true),
        ("kotlin-language-server", 5, 2, false),
        ("clangd", 4, 1, false),
        ("kotlin-language-server", 1, 1, true),
    ] {
        let (a, b) = UnixStream::pair().unwrap();
        let mock = spawn_mock(b);
        let client = LspClient::start(a.try_clone().unwrap(), a, |_| {});
        let uri = file_uri("/work/Main.kt").unwrap();
        let reply = client.server_hover_with(server, uri, Position::new(line, 0), None);
        if success {
            assert_eq!(reply.unwrap().as_deref(), Some("**fn** main()"));
        } else {
            assert!(matches!(reply, Err(LspError::Response { code: -32603, .. })));
        }
        client.shutdown().unwrap();
        let seen = mock.join().unwrap();
        let mut hover = seen.iter().filter(|msg| msg["method"] == "textDocument/hover");
        let first = hover.next().unwrap();
        assert_eq!(hover.clone().count() + 1, requests);
        for retry in hover {
            assert_eq!(retry["params"], first["params"]);
            assert_ne!(retry["id"], first["id"]);
        }
    }
}

#[test]
fn full_session_against_mock_server() {
    let (client_end, server_end) = UnixStream::pair().unwrap();
    let server = spawn_mock(server_end);
    let (ev_tx, ev_rx) = mpsc::channel();
    let client = LspClient::start(client_end.try_clone().unwrap(), client_end, move |e| {
        let _ = ev_tx.send(e);
    });
    client.set_timeout(Duration::from_secs(5));

    let root = file_uri("/work/proj").unwrap();
    let init = client.initialize(Some(root), "ferride-test").unwrap();
    assert_eq!(init.server_info.unwrap().name, "mock");
    assert!(client.server_capabilities().unwrap().hover_provider.is_some());
    assert!(client.supports_formatting());
    assert_eq!(client.completion_trigger_characters(), vec!["."]);

    let uri = file_uri("/work/proj/main.rs").unwrap();
    client
        .did_open(uri.clone(), "rust", 1, "fn main() {}".into())
        .unwrap();

    // Events arrive in order: log, then diagnostics.
    let log = ev_rx.recv_timeout(Duration::from_secs(5)).unwrap();
    assert!(matches!(log, LspEvent::LogMessage { ref message, .. } if message == "opened"));
    match ev_rx.recv_timeout(Duration::from_secs(5)).unwrap() {
        LspEvent::Diagnostics {
            uri: u,
            version,
            diagnostics,
        } => {
            assert_eq!(u, uri);
            assert_eq!(version, Some(1));
            assert_eq!(diagnostics.len(), 1);
            assert_eq!(diagnostics[0].severity, Some(DiagnosticSeverity::ERROR));
            assert_eq!(diagnostics[0].range.start, Position::new(0, 3));
            let context = ferride_lsp::diagnostic_context(&diagnostics[0]).unwrap();
            let fixes = client.quick_fixes_with(uri.clone(), 1, &context, None).unwrap();
            assert_eq!(fixes.len(), 2);
            assert_eq!(fixes[0].0, "Preferred");
            assert_eq!(fixes[0].1.range, diagnostics[0].range);
            assert_eq!(fixes[0].1.new_text, "main");
        }
        other => panic!("expected diagnostics, got {other:?}"),
    }

    client
        .did_change_full(uri.clone(), 2, "fn main() { x }".into())
        .unwrap();

    client
        .did_save(uri.clone(), Some("saved version".into()))
        .unwrap();
    let items = client.completion(uri.clone(), Position::new(4, 2)).unwrap();
    let labels: Vec<_> = items.iter().map(|i| i.label.as_str()).collect();
    assert_eq!(labels, ["item4", "println!"]);

    let hover = client.hover(uri.clone(), Position::new(0, 4)).unwrap();
    assert_eq!(hover.as_deref(), Some("**fn** main()"));
    let position = Position::new(0, 4);
    let definitions = client
        .locations_with(uri.clone(), position, false, None)
        .unwrap()
        .unwrap();
    assert_eq!(definitions[0].uri, file_uri("/root моя папка/lib.rs").unwrap());
    assert_eq!(definitions[0].range.start, Position::new(4, 3));
    let uses = client
        .locations_with(uri.clone(), position, true, None)
        .unwrap()
        .unwrap();
    assert_eq!(uses[0].uri, uri);
    assert_eq!(uses[0].range.start, position);

    let edits = client.formatting(uri.clone(), 4, true).unwrap();
    assert_eq!(edits.len(), 1);
    assert_eq!(edits[0].new_text, "fn main() { x; }");

    match client.request_raw("broken", Value::Null) {
        Err(LspError::Response { code, message }) => {
            assert_eq!(code, -32603);
            assert_eq!(message, "boom");
        }
        other => panic!("expected error response, got {other:?}"),
    }

    client.set_timeout(Duration::from_millis(100));
    assert!(matches!(
        client.request_raw("never", Value::Null),
        Err(LspError::Timeout)
    ));
    client.set_timeout(Duration::from_secs(5));

    client.shutdown().unwrap();
    let seen = server.join().unwrap();

    // The client answered the server's configuration request with one entry per item.
    let cfg_reply = seen
        .iter()
        .find(|m| m.get("id") == Some(&json!("cfg-1")))
        .expect("client answered workspace/configuration");
    assert_eq!(cfg_reply["result"], json!([null, null]));

    // Text sync and capability negotiation went over the wire as expected.
    let methods: Vec<&str> = seen.iter().filter_map(|m| m["method"].as_str()).collect();
    assert_eq!(
        methods,
        [
            "initialize",
            "initialized",
            "textDocument/didOpen",
            "textDocument/codeAction",
            "textDocument/didChange",
            "textDocument/didSave",
            "textDocument/completion",
            "textDocument/hover",
            "textDocument/definition",
            "textDocument/references",
            "textDocument/formatting",
            "broken",
            "never",
            "$/cancelRequest",
            "shutdown",
            "exit"
        ]
    );
    let init_params = &seen[0]["params"];
    assert_eq!(
        init_params["capabilities"]["general"]["positionEncodings"],
        json!(["utf-16"])
    );
    assert_eq!(init_params["workspaceFolders"][0]["name"], json!("proj"));
    assert_eq!(init_params.get("processId"), Some(&Value::Null));
    let ws = seen.iter().find(|m| m["id"] == "ws").unwrap();
    assert_eq!(ws["result"], init_params["workspaceFolders"]);
    let saved = seen
        .iter()
        .find(|m| m["method"] == "textDocument/didSave")
        .unwrap();
    assert_eq!(saved["params"]["text"], "saved version");
    let action = seen
        .iter()
        .find(|m| m["method"] == "textDocument/codeAction")
        .unwrap();
    let context = &action["params"]["context"];
    assert_eq!(context["only"], json!(["quickfix"]));
    assert_eq!(context["diagnostics"][0]["code"], 2304);
    assert_eq!(context["diagnostics"][0]["data"]["key"], 7);
    let did_change = seen
        .iter()
        .find(|m| m["method"] == "textDocument/didChange")
        .unwrap();
    assert_eq!(
        did_change["params"]["contentChanges"][0]["text"],
        json!("fn main() { x }")
    );
    assert_eq!(did_change["params"]["textDocument"]["version"], json!(2));

    // Server hung up → Closed event, and requests fail fast.
    let closed = ev_rx.iter().find(|e| matches!(e, LspEvent::Closed)).is_some();
    assert!(closed);
    assert!(client.is_closed());
    assert!(matches!(
        client.request_raw("x", Value::Null),
        Err(LspError::Closed)
    ));
}

#[test]
fn pending_request_fails_when_server_dies() {
    let (client_end, server_end) = UnixStream::pair().unwrap();
    let client = LspClient::start(client_end.try_clone().unwrap(), client_end, |_| {});
    let killer = thread::spawn(move || {
        // Read the request, then die without answering.
        let mut r = BufReader::new(server_end.try_clone().unwrap());
        codec::read_message(&mut r).unwrap();
        server_end.shutdown(std::net::Shutdown::Both).unwrap();
    });
    let res = client.request_raw("initialize", json!({}));
    killer.join().unwrap();
    assert!(matches!(res, Err(LspError::Closed)), "{res:?}");
}

#[test]
fn dropping_the_client_closes_the_connection() {
    let (client_end, server_end) = UnixStream::pair().unwrap();
    let shut = client_end.try_clone().unwrap();
    let client = LspClient::start_with_closer(
        client_end.try_clone().unwrap(),
        client_end,
        |_| {},
        move || {
            let _ = shut.shutdown(std::net::Shutdown::Both);
        },
    );
    let server = thread::spawn(move || {
        let mut r = BufReader::new(server_end);
        // Returns None (EOF) once the client is gone.
        codec::read_message(&mut r).unwrap()
    });
    drop(client);
    assert_eq!(server.join().unwrap(), None);
}

#[test]
fn panicking_listener_does_not_hang_requests() {
    let (client_end, server_end) = UnixStream::pair().unwrap();
    let client = LspClient::start(client_end.try_clone().unwrap(), client_end, |e| {
        if !matches!(e, LspEvent::Closed) {
            panic!("listener bug");
        }
    });
    client.set_timeout(Duration::from_secs(20));
    let server = thread::spawn(move || {
        let mut r = BufReader::new(server_end.try_clone().unwrap());
        let mut w = server_end;
        codec::read_message(&mut r).unwrap();
        // A notification makes the listener panic; then the server dies.
        codec::write_message(
            &mut w,
            br#"{"jsonrpc":"2.0","method":"window/logMessage","params":{"type":3,"message":"x"}}"#,
        )
        .unwrap();
        thread::sleep(Duration::from_millis(50));
        w.shutdown(std::net::Shutdown::Both).unwrap();
    });
    let started = std::time::Instant::now();
    let res = client.request_raw("initialize", json!({}));
    server.join().unwrap();
    assert!(matches!(res, Err(LspError::Closed)), "{res:?}");
    assert!(started.elapsed() < Duration::from_secs(5));
    assert!(client.is_closed());
}

#[test]
fn requests_can_be_cancelled_and_sync_is_incremental() {
    use ferride_lsp::CancelToken;
    use ferride_lsp::lsp_types::{Range, TextDocumentContentChangeEvent, TextDocumentSyncKind};

    let (client_end, server_end) = UnixStream::pair().unwrap();
    let server = spawn_mock(server_end);
    let client = LspClient::start(client_end.try_clone().unwrap(), client_end, |_| {});
    client.set_timeout(Duration::from_secs(10));
    client.initialize(None, "ferride-test").unwrap();
    assert_eq!(client.sync_kind(), TextDocumentSyncKind::INCREMENTAL);

    // A request the server never answers: cancelling returns at once.
    let token = CancelToken::new();
    let t = token.clone();
    let canceller = thread::spawn(move || {
        thread::sleep(Duration::from_millis(100));
        t.cancel();
    });
    let started = std::time::Instant::now();
    let r = client.request_raw_with("never", json!({}), Some(&token));
    canceller.join().unwrap();
    assert!(matches!(r, Err(LspError::Cancelled)), "{r:?}");
    assert!(
        started.elapsed() < Duration::from_secs(2),
        "returned well before the timeout"
    );
    // Already cancelled: not even sent.
    assert!(matches!(
        client.request_raw_with("never", json!({}), Some(&token)),
        Err(LspError::Cancelled)
    ));

    // Incremental didChange carries UTF-16 ranges.
    let uri = file_uri("/work/a.rs").unwrap();
    client
        .did_open(uri.clone(), "rust", 1, "fn main() {}".into())
        .unwrap();
    client
        .did_change(
            uri,
            2,
            vec![TextDocumentContentChangeEvent {
                range: Some(Range::new(Position::new(0, 3), Position::new(0, 7))),
                range_length: None,
                text: "start".into(),
            }],
        )
        .unwrap();
    client.shutdown().unwrap();
    let seen = server.join().unwrap();
    let cancels: Vec<_> = seen.iter().filter(|m| m["method"] == "$/cancelRequest").collect();
    assert_eq!(cancels.len(), 1, "one $/cancelRequest for the abandoned request");
    let change = seen
        .iter()
        .find(|m| m["method"] == "textDocument/didChange")
        .unwrap();
    assert_eq!(
        change["params"]["contentChanges"][0]["range"]["start"]["character"],
        3
    );
    assert_eq!(change["params"]["contentChanges"][0]["text"], "start");
}
