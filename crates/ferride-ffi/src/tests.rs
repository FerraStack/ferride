use std::sync::{Arc, Mutex};

use super::*;

#[test]
fn formatting_replaces_original_ranges_as_one_undoable_transaction() {
    let doc = Document::new("ab😀\r\ncd".into(), None);
    let version = doc.version();
    let edit = |start, end, text: &str| RangeReplacement {
        start,
        end,
        text: text.into(),
    };
    for (a, z) in [(-1, 0), (0, 2), (4, 2), (3, 4), (4, 5), (5, 5), (8, 9)] {
        assert!(!doc.replace_batch(vec![edit(0, 1, "A"), edit(a, z, "oops")]));
        assert_eq!(doc.version(), version);
        assert_eq!(doc.text(), "ab😀\r\ncd");
        assert!(!doc.undo().changed);
    }
    doc.set_selection(6, 7);
    assert!(doc.replace_batch(vec![edit(6, 8, "X\nY"), edit(0, 1, "AA")]));
    assert_eq!(doc.text(), "AAb😀\r\nX\r\nY");
    assert!(doc.undo().changed);
    assert_eq!(doc.text(), "ab😀\r\ncd");
    assert_eq!(doc.selection(), SelectionRange { anchor: 6, head: 7 });
    assert!(!doc.undo().changed);
    assert!(doc.redo().changed);
    assert_eq!(doc.text(), "AAb😀\r\nX\r\nY");
}

#[test]
fn formatting_a_whole_document_keeps_the_token_selection_and_carets() {
    let doc = with_selections(
        "SELECT     1    AS     answer;\r\n",
        &[(0, 0), (12, 11), (26, 26)],
    );
    doc.set_selections(doc.selections(), 1);
    let before = selections_of(&doc);
    assert!(doc.replace_batch(vec![RangeReplacement {
        start: 0,
        end: doc.len_utf16() - 2,
        text: "SELECT\n    1 AS answer;".into(),
    }]));
    assert_eq!(doc.text(), "SELECT\r\n    1 AS answer;\r\n");
    let after = vec![(0, 0), (13, 12), (20, 20)];
    assert_eq!(selections_of(&doc), after);
    assert_eq!(doc.primary_selection_index(), 1);
    assert!(doc.undo().changed);
    assert_eq!(selections_of(&doc), before);
    assert!(doc.redo().changed);
    assert_eq!(selections_of(&doc), after);
}

#[test]
fn formatter_that_changes_code_uses_logical_coordinates_after_the_change() {
    let doc = with_selections("x=0\n😀 abc", &[(7, 10)]);
    assert!(doc.replace_batch(vec![RangeReplacement {
        start: 0,
        end: doc.len_utf16(),
        text: "value = 10\n😀 abc\n".into(),
    }]));
    assert_eq!(selections_of(&doc), vec![(14, 17)]);
}

#[test]
fn ime_style_editing_with_utf16_offsets() {
    // "a😀" : the emoji is 2 UTF-16 units, so the end is offset 3.
    let doc = Document::new("a😀".into(), Some("notes.txt".into()));
    assert_eq!(doc.language(), None);
    assert_eq!(doc.len_utf16(), 3);
    doc.set_selection(3, 3);

    // Composition: setComposingText("h") → ("hé") → commit("hé ")
    let o = doc.replace(3, 3, "h".into(), true).unwrap();
    assert!(o.changed);
    assert_eq!(o.selection, SelectionRange { anchor: 4, head: 4 });
    doc.replace(3, 4, "hé".into(), true).unwrap();
    let o = doc.replace(3, 5, "hé ".into(), true).unwrap();
    assert_eq!(doc.text(), "a😀hé ");
    assert_eq!(o.selection.head, 6);

    // An offset in the middle of the surrogate pair rounds down to the emoji.
    assert_eq!(doc.text_range(2, 3), "😀");
    assert_eq!(doc.text_range(0, 1), "a");

    // The composition is one undo step.
    let o = doc.undo();
    assert!(o.changed);
    assert_eq!(doc.text(), "a😀");
    assert!(!doc.undo().changed);
    doc.redo();
    assert_eq!(doc.text(), "a😀hé ");
}

#[test]
fn viewport_has_highlight_spans() {
    let doc = Document::new("fn main() {\n    let x = 1;\n}\n".into(), Some("main.rs".into()));
    assert_eq!(doc.language().as_deref(), Some("rust"));
    let lines = doc.viewport(0, 100);
    assert_eq!(lines.len(), 4);
    assert_eq!(lines[1].text, "    let x = 1;");
    assert_eq!(lines[1].start_offset, 12);
    let fn_kw = lines[0].spans.iter().find(|s| s.start == 0).unwrap();
    assert_eq!((fn_kw.end, fn_kw.kind), (2, StyleKind::Keyword));
    assert_eq!(scope_stack(fn_kw.scope), ["source.rust", "keyword.other.rust"]);
    assert!(
        lines[1]
            .spans
            .iter()
            .any(|s| s.kind == StyleKind::Keyword && s.start == 4)
    );

    // Editing reparses: turning `main` into a comment changes its style.
    doc.replace(0, 0, "// ".into(), false).unwrap();
    let lines = doc.viewport(0, 1);
    let spans: Vec<_> = lines[0].spans.iter().map(|s| (s.start, s.end, s.kind)).collect();
    assert_eq!(spans, vec![(0, 14, StyleKind::Comment)]);
    assert!(doc.viewport(50, 10).is_empty());
}

#[test]
fn newline_keeps_indent_and_multi_cursor() {
    let doc = Document::new("    foo\nbar".into(), None);
    doc.set_selection(7, 7);
    doc.newline();
    assert_eq!(doc.text(), "    foo\n    \nbar");
    assert_eq!(doc.selection().head, 12);

    let doc = Document::new("a\nb".into(), None);
    doc.set_selection(1, 1);
    doc.add_selection(3, 3);
    assert_eq!(doc.selections().len(), 2);
    doc.insert("!".into(), true);
    assert_eq!(doc.text(), "a!\nb!");
    doc.backspace();
    assert_eq!(doc.text(), "a\nb");
}

#[test]
fn offsets_and_words() {
    let doc = Document::new("let héllo_1 = 2;\nnext".into(), None);
    assert_eq!(doc.line_count(), 2);
    assert_eq!(doc.line_start_offset(1), 17);
    assert_eq!(doc.line_end_offset(0), 16);
    assert_eq!(doc.line_of_offset(17), 1);
    assert_eq!(doc.offset_at(1, 99), 21);
    assert_eq!(doc.word_at(6), SelectionRange { anchor: 4, head: 11 });
    let w = doc.word_at(12);
    assert_eq!(w.anchor, w.head, "no word at '='");
    assert!(doc.replace(5, 100, "x".into(), false).is_ok(), "clamped");
}

#[test]
fn workspace_round_trip() {
    let dir = tempfile::tempdir().unwrap();
    std::fs::write(dir.path().join("a.rs"), "fn alpha() {}\n").unwrap();
    let ws = WorkspaceHandle::open(dir.path().to_string_lossy().into_owned()).unwrap();
    let root = ws.root();
    let nodes = ws.list_dir(root.clone()).unwrap();
    assert_eq!(nodes.len(), 1);
    assert_eq!(nodes[0].rel_path, "a.rs");
    ws.write_file(format!("{root}/b.py"), "alpha = 1\n".into())
        .unwrap();
    assert_eq!(ws.read_file(format!("{root}/b.py")).unwrap(), "alpha = 1\n");
    let r = ws
        .search_text("alpha".into(), false, false, false, 100, None)
        .unwrap();
    assert!(!r.cancelled);
    let cancel = crate::SearchCancellation::new();
    cancel.cancel();
    assert!(cancel.is_cancelled());
    let stopped = ws
        .search_text("alpha".into(), false, false, false, 100, Some(cancel))
        .unwrap();
    assert!(stopped.cancelled && stopped.hits.is_empty());
    assert_eq!(r.hits.len(), 2);
    assert_eq!(ws.find_files("bpy".into(), 5)[0].rel_path, "b.py");
    assert!(matches!(
        ws.read_file("/etc/hostname".into()),
        Err(FerrideError::Workspace { .. })
    ));
    assert!(WorkspaceHandle::open("/definitely/not/here".into()).is_err());
}

static HOST_TEST_LOCK: Mutex<()> = Mutex::new(());

#[test]
fn host_stub_and_languages() {
    let _guard = HOST_TEST_LOCK.lock().unwrap();
    host::clear_host_bridge_for_test();
    assert_eq!(ferrux_status(), FerruxStatus::NotInstalled);
    assert!(supported_languages().contains(&"typescript".to_owned()));
    assert_eq!(language_for_file("x.py".into(), None).as_deref(), Some("python"));
    assert_eq!(language_for_file("a.h".into(), None).as_deref(), Some("cpp"));
    assert_eq!(
        language_for_file("deploy".into(), Some("#!/bin/sh".into())).as_deref(),
        Some("shellscript")
    );
    assert_eq!(language_for_file("deploy".into(), None), None);
    assert_eq!(supported_languages().len(), 18);
    assert!(!core_version().is_empty());
}

#[test]
fn change_language_mode_and_auto_detect() {
    // No extension: the shebang picks the grammar.
    let doc = Document::new(
        "#!/usr/bin/env bash
echo \"hi\"\n"
            .into(),
        Some("deploy".into()),
    );
    assert_eq!(doc.language().as_deref(), Some("shellscript"));
    let kinds =
        |doc: &Document| -> Vec<StyleKind> { doc.viewport(1, 1)[0].spans.iter().map(|s| s.kind).collect() };
    assert!(kinds(&doc).contains(&StyleKind::String));

    // Change Language Mode → Plain Text drops the highlighting…
    doc.set_language(None);
    assert_eq!(doc.language(), None);
    assert!(kinds(&doc).is_empty());
    // …an explicit pick sticks (unknown ids mean plain text)…
    doc.set_language(Some("python".into()));
    assert_eq!(doc.language().as_deref(), Some("python"));
    doc.set_language(Some("cobol".into()));
    assert_eq!(doc.language(), None);
    // …and Auto Detect goes back to the file name / first line.
    assert_eq!(doc.detect_language().as_deref(), Some("shellscript"));
    assert_eq!(doc.language().as_deref(), Some("shellscript"));
    assert!(kinds(&doc).contains(&StyleKind::String));

    // Edits after detection keep the grammar (it's not re-detected while typing).
    doc.replace(0, 0, "x".into(), false).unwrap();
    assert_eq!(doc.language().as_deref(), Some("shellscript"));
}

#[derive(Default)]
struct Recorder {
    events: Mutex<Vec<String>>,
}

impl LspListener for std::sync::Arc<Recorder> {
    fn on_diagnostics(&self, path: String, _version: Option<i32>, diagnostics: Vec<LspDiagnostic>) {
        self.events
            .lock()
            .unwrap()
            .push(format!("diag {path} {}", diagnostics.len()));
    }

    fn on_message(&self, level: i32, message: String, show: bool) {
        self.events
            .lock()
            .unwrap()
            .push(format!("msg {level} {message} {show}"));
    }

    fn on_closed(&self) {
        self.events.lock().unwrap().push("closed".into());
    }
}

#[cfg(unix)]
#[test]
fn lsp_session_over_socket_fd() {
    use std::io::BufReader;
    use std::os::fd::IntoRawFd;
    use std::os::unix::net::UnixStream;

    use ferride_lsp::codec;
    use serde_json::{Value, json};

    let (client_end, server_end) = UnixStream::pair().unwrap();
    let server = std::thread::spawn(move || {
        let mut r = BufReader::new(server_end.try_clone().unwrap());
        let mut w = server_end;
        let mut send = |v: Value| codec::write_message(&mut w, &serde_json::to_vec(&v).unwrap()).unwrap();
        while let Some(body) = codec::read_message(&mut r).unwrap() {
            let m: Value = serde_json::from_slice(&body).unwrap();
            match m["method"].as_str() {
                Some("initialize") => send(json!({"jsonrpc":"2.0","id":m["id"],"result":{
                    "capabilities":{
                        "completionProvider":{"triggerCharacters":[".", ":"]},
                        "documentFormattingProvider":true
                    }, "serverInfo":{"name":"mock-ls"}}})),
                Some("textDocument/didOpen") => {
                    send(
                        json!({"jsonrpc":"2.0","method":"window/showMessage","params":{"type":2,"message":"hi"}}),
                    );
                    send(
                        json!({"jsonrpc":"2.0","method":"textDocument/publishDiagnostics","params":{
                        "uri": m["params"]["textDocument"]["uri"], "diagnostics":[{
                            "range":{"start":{"line":0,"character":0},"end":{"line":0,"character":1}},
                            "message":"bad"}]}}),
                    );
                }
                Some("textDocument/completion") => send(json!({"jsonrpc":"2.0","id":m["id"],
                    "result":[{"label":"foo","detail":"fn foo()","insertText":"foo()"}]})),
                Some("textDocument/hover") => send(json!({"jsonrpc":"2.0","id":m["id"],"result":null})),
                Some("textDocument/formatting") => send(json!({"jsonrpc":"2.0","id":m["id"],
                    "result":[{"range":{"start":{"line":0,"character":0},"end":{"line":0,"character":1}},"newText":"y"}]})),
                Some("shutdown") => send(json!({"jsonrpc":"2.0","id":m["id"],"result":null})),
                Some("exit") => break,
                _ => {}
            }
        }
    });

    let rec = std::sync::Arc::new(Recorder::default());
    let fd = client_end.into_raw_fd();
    let session = LspSession::connect_fds(fd, fd, Box::new(rec.clone())).unwrap();
    assert_eq!(session.initialize(Some("/w s".into())).unwrap(), "mock-ls");
    assert!(session.supports_formatting());
    assert_eq!(session.completion_trigger_characters(), vec![".", ":"]);
    session
        .did_open("/w s/a.rs".into(), "rust".into(), 1, "x".into())
        .unwrap();
    let items = session.completion("/w s/a.rs".into(), 0, 1, None).unwrap();
    assert_eq!(
        items,
        vec![LspCompletion {
            label: "foo".into(),
            detail: Some("fn foo()".into()),
            insert_text: "foo()".into()
        }]
    );
    assert_eq!(session.hover("/w s/a.rs".into(), 0, 0, None).unwrap(), None);
    assert_eq!(
        session.formatting("/w s/a.rs".into(), 4, true, None).unwrap(),
        vec![LspTextEdit {
            start_line: 0,
            start_column: 0,
            end_line: 0,
            end_column: 1,
            new_text: "y".into(),
        }]
    );
    session.shutdown().unwrap();
    server.join().unwrap();
    // The reader thread marks the session closed and then calls on_closed;
    // wait for the callback itself, not just the flag (flaked on CI).
    for _ in 0..500 {
        if session.is_closed() && rec.events.lock().unwrap().iter().any(|e| e == "closed") {
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(10));
    }
    let events = rec.events.lock().unwrap().clone();
    assert_eq!(events, ["msg 2 hi true", "diag /w s/a.rs 1", "closed"]);
    assert!(LspSession::connect_fds(-1, -1, Box::new(rec.clone())).is_err());
}

#[test]
fn crlf_is_never_split_and_eol_is_normalized() {
    let doc = Document::new("ab\r\ncd".into(), None);
    // IME deleteSurroundingText(1, 0) at the start of line 2 targets just the \n.
    doc.replace(3, 4, "".into(), true).unwrap();
    assert_eq!(doc.text(), "abcd");
    // A caret between \r and \n snaps before the \r.
    let doc = Document::new("ab\r\ncd".into(), None);
    doc.set_selection(3, 3);
    assert_eq!(doc.selection().head, 2);
    // Inserted line breaks follow the file's EOL; `end` reflects that.
    let o = doc.replace(0, 0, "x\ny".into(), false).unwrap();
    assert_eq!(doc.text(), "x\r\nyab\r\ncd");
    assert_eq!(o.end, 4);
    doc.set_selection(0, 0);
    doc.insert("1\r2\n".into(), false);
    assert!(doc.text().starts_with("1\r\n2\r\nx"));
}

#[test]
fn viewport_reports_syntactic_brackets() {
    let doc = Document::new("fn f() { let s = \"(\"; }\n".into(), Some("a.rs".into()));
    let lines = doc.viewport(0, 1);
    let cols: Vec<(i32, i32)> = lines[0].brackets.iter().map(|b| (b.column, b.depth)).collect();
    assert_eq!(cols, vec![(4, 0), (5, 0), (7, 0), (22, 0)]);
}

#[test]
fn mark_saved_version_keeps_later_edits_dirty() {
    let doc = Document::new("".into(), None);
    doc.insert("a".into(), false);
    let v = doc.version();
    doc.insert("b".into(), false);
    doc.mark_saved_version(v);
    assert!(doc.is_dirty());
}

#[test]
fn asynchronous_save_after_undo_uses_the_same_history_point() {
    let doc = Document::new("".into(), None);
    doc.insert("draft".into(), false);
    doc.insert(" second edit".into(), false);
    assert!(doc.undo().changed);
    let point = doc.save_point();
    let before = doc.version();
    doc.insert(" while saving".into(), true);
    doc.mark_saved_version(point);
    assert!(doc.is_dirty());
    assert!(doc.undo().changed);
    assert_eq!(doc.text(), "draft");
    assert!(doc.version() > before);
    assert!(!doc.is_dirty());
    doc.redo();
    assert!(doc.is_dirty());
}

#[test]
fn grapheme_navigation_in_utf16() {
    // "a" + family (8 UTF-16 units: three surrogate pairs + two ZWJs) + "b".
    let doc = Document::new("a👨\u{200D}👩\u{200D}👧b".into(), None);
    assert_eq!(doc.grapheme_after(1), 9);
    assert_eq!(doc.grapheme_before(9), 1);
    // From the middle of the sequence (even mid surrogate pair) both ways leave it.
    assert_eq!(doc.grapheme_after(4), 9);
    assert_eq!(doc.grapheme_before(4), 1);
    assert_eq!(doc.grapheme_before(0), 0);
    assert_eq!(doc.grapheme_after(10), 10);
    doc.set_selection(9, 9);
    doc.backspace();
    assert_eq!(doc.text(), "ab");
}

#[test]
fn token_theme_styles_span_scopes() {
    let theme = TokenTheme::new(
        r##"{ "type": "dark", "colors": { "editor.foreground": "#cccccc" },
             "tokenColors": [
               { "scope": "keyword", "settings": { "foreground": "#ff79c6" } },
               { "scope": "comment", "settings": { "foreground": "#6272a4", "fontStyle": "italic" } },
             ] }"##
            .into(),
    )
    .unwrap();
    let doc = Document::new("fn main() {} // hi\n".into(), Some("main.rs".into()));
    let line = &doc.viewport(0, 1)[0];
    let style = |kind| theme.style(line.spans.iter().find(|s| s.kind == kind).unwrap().scope);
    assert_eq!(
        style(StyleKind::Keyword),
        TokenStyle {
            foreground: 0xFFFF79C6,
            font_style: 0
        }
    );
    assert_eq!(
        style(StyleKind::Comment),
        TokenStyle {
            foreground: 0xFF6272A4,
            font_style: 1
        }
    );
    // Unknown ids fall back to the default foreground.
    assert_eq!(theme.style(0).foreground, 0xFFCCCCCC);
    assert!(TokenTheme::new("not json".into()).is_err());
}

#[test]
fn scm_init_stage_commit_log_and_diff() {
    let tmp = tempfile::tempdir().unwrap();
    let root = tmp.path().join("p");
    let repo = scm_init(root.to_string_lossy().into_owned()).unwrap();
    std::fs::write(root.join("a.txt"), "one\ntwo\n").unwrap();
    let status = repo.status().unwrap();
    assert_eq!(status.len(), 1);
    assert_eq!(
        (
            status[0].group,
            status[0].letter.as_str(),
            status[0].tooltip.as_str()
        ),
        (ScmGroup::WorkingTree, "U", "Untracked")
    );

    repo.stage(vec!["a.txt".into()]).unwrap();
    assert!(matches!(
        repo.commit("first".into(), None, None, false, false),
        Err(GitError::MissingIdentity { .. })
    ));
    let id = repo
        .commit(
            "first".into(),
            Some("Ada".into()),
            Some("ada@example.com".into()),
            false,
            false,
        )
        .unwrap();
    let head = repo.head().unwrap();
    assert_eq!(head.label, "main");
    assert_eq!(head.commit.as_deref(), Some(id.as_str()));
    let log = repo.log(None, false, 0, 10).unwrap();
    assert_eq!(log[0].summary, "first");
    assert_eq!(log[0].refs[0].kind, ScmRefKind::LocalBranch);

    std::fs::write(root.join("a.txt"), "one\nTWO\n").unwrap();
    let diff = repo.diff("a.txt".into(), false).unwrap();
    assert_eq!(diff.hunks.len(), 1);
    assert_eq!(
        diff.hunks[0].added[0].words,
        vec![ScmWordRange { start: 0, end: 3 }]
    );
    repo.stage_hunks("a.txt".into(), diff.hunks.clone()).unwrap();
    assert_eq!(repo.status().unwrap()[0].group, ScmGroup::Index);

    let found = scm_discover(root.to_string_lossy().into_owned())
        .unwrap()
        .unwrap();
    assert_eq!(found.branches().unwrap()[0].name, "main");
    assert!(
        scm_discover(tmp.path().to_string_lossy().into_owned())
            .unwrap()
            .is_none()
    );

    let changes = scm_line_changes("a\nb\n".into(), "a\nB\nc\n".into());
    assert_eq!(
        changes,
        vec![ScmLineChange {
            kind: ScmLineChangeKind::Modified,
            start: 1,
            end: 3
        }]
    );
}

#[test]
fn scm_clone_rejects_non_https_urls() {
    struct Silent;
    impl ScmNetworkListener for Silent {
        fn credentials(&self, _url: String) -> Option<ScmCredential> {
            None
        }
        fn credentials_approved(&self, _url: String) {}
        fn credentials_rejected(&self, _url: String) {}
        fn progress(&self, _phase: String, _current: i64, _total: Option<i64>) {}
    }
    let tmp = tempfile::tempdir().unwrap();
    let dest = tmp.path().join("c").to_string_lossy().into_owned();
    let err = scm_clone("file:///etc".into(), dest, Box::new(Silent), ScmCancel::new());
    assert!(matches!(err, Err(GitError::Unsupported { .. })));
}

#[test]
fn poisoned_document_lock_is_recovered_by_reparsing() {
    let doc = Document::new("fn main() {}\n".into(), Some("main.rs".into()));
    let d = doc.clone();
    let panicked = std::thread::spawn(move || d.poison_for_test()).join();
    assert!(panicked.is_err());
    // The next call recovers (reparse + clear the poison) and highlighting still works.
    assert_eq!(doc.recoveries(), 1);
    let line = &doc.viewport(0, 1)[0];
    assert!(
        line.spans.iter().any(|s| s.kind == StyleKind::Keyword),
        "{:?}",
        line.spans
    );
    doc.insert("// ok\n".into(), false);
    assert_eq!(doc.recoveries(), 1, "the poison was cleared: no second recovery");
    assert!(doc.text().starts_with("// ok"));
}

#[test]
fn document_symbols_are_flattened_with_parents() {
    let doc = Document::new(
        "struct S {\n    a: u8,\n}\n\nimpl S {\n    fn é() {}\n}\n".into(),
        Some("lib.rs".into()),
    );
    let syms = doc.symbols();
    let summary: Vec<_> = syms
        .iter()
        .map(|s| (s.name.as_str(), s.kind, s.parent, s.depth))
        .collect();
    assert_eq!(
        summary,
        vec![
            ("S", 23, -1, 0),
            ("a", 8, 0, 1),
            ("impl S", 19, -1, 0),
            ("é", 6, 2, 1)
        ]
    );
    let method = &syms[3];
    assert_eq!((method.start_line, method.end_line), (5, 5));
    assert_eq!(doc.text_range(method.name_start, method.name_end), "é");
    assert!(
        Document::new("plain".into(), Some("notes.txt".into()))
            .symbols()
            .is_empty()
    );
}

#[cfg(unix)]
#[test]
fn did_change_document_sends_incremental_or_full_changes() {
    use std::io::BufReader;
    use std::os::fd::IntoRawFd;
    use std::os::unix::net::UnixStream;

    use ferride_lsp::codec;
    use serde_json::{Value, json};

    fn session(sync: u8) -> (Arc<LspSession>, std::thread::JoinHandle<Vec<Value>>) {
        let (client_end, server_end) = UnixStream::pair().unwrap();
        let server = std::thread::spawn(move || {
            let mut r = BufReader::new(server_end.try_clone().unwrap());
            let mut w = server_end;
            let mut seen = Vec::new();
            let mut send = |v: Value| codec::write_message(&mut w, &serde_json::to_vec(&v).unwrap()).unwrap();
            while let Some(body) = codec::read_message(&mut r).unwrap() {
                let m: Value = serde_json::from_slice(&body).unwrap();
                match m["method"].as_str() {
                    Some("initialize") => send(json!({"jsonrpc":"2.0","id":m["id"],"result":{
                        "capabilities":{"textDocumentSync": sync}}})),
                    Some("shutdown") => send(json!({"jsonrpc":"2.0","id":m["id"],"result":null})),
                    Some("exit") => break,
                    _ => {}
                }
                seen.push(m);
            }
            seen
        });
        let rec = Arc::new(Recorder::default());
        let fd = client_end.into_raw_fd();
        let s = LspSession::connect_fds(fd, fd, Box::new(rec)).unwrap();
        s.initialize(None).unwrap();
        (s, server)
    }

    for sync in [2u8, 1u8] {
        let (s, server) = session(sync);
        let doc = Document::new("let x = 1;\n".into(), None);
        s.did_open("/w/a.rs".into(), "rust".into(), 1, doc.text())
            .unwrap();
        doc.enable_lsp_sync(true);
        doc.replace(4, 5, "total".into(), false).unwrap();
        doc.set_selection(14, 14);
        doc.insert(" // ok".into(), true);
        let incremental = s.did_change_document("/w/a.rs".into(), 2, doc.clone()).unwrap();
        assert_eq!(incremental, sync == 2);
        s.shutdown().unwrap();
        let seen = server.join().unwrap();
        let change = seen
            .iter()
            .find(|m| m["method"] == "textDocument/didChange")
            .unwrap();
        let events = change["params"]["contentChanges"].as_array().unwrap();
        if sync == 2 {
            assert_eq!(events.len(), 2);
            assert_eq!(events[0]["range"]["start"]["character"], 4);
            assert_eq!(events[0]["text"], "total");
            assert_eq!(events[1]["text"], " // ok");
        } else {
            assert_eq!(events.len(), 1);
            assert!(events[0].get("range").is_none());
            assert_eq!(events[0]["text"], "let total = 1; // ok\n");
        }
    }
}

#[test]
fn background_syntax_parse_updates_highlights_after_budget_timeout() {
    use std::sync::{Arc, Condvar, Mutex};
    use std::time::Duration;

    #[derive(Default)]
    struct Waiter {
        updates: Mutex<usize>,
        cv: Condvar,
    }
    impl DocumentListener for Waiter {
        fn on_syntax_updated(&self) {
            *self.updates.lock().unwrap() += 1;
            self.cv.notify_all();
        }
    }

    let mut text = "fn a() { let x = [1, 2, 3]; }\n".repeat(20_000);
    let close_at = "fn a() { let x = [1, 2, 3]; }\n".len() * 200;
    text.insert(close_at, '"');

    let doc = Document::new(text, Some("main.rs".into()));
    let waiter = Arc::new(Waiter::default());
    struct Forward(Arc<Waiter>);
    impl DocumentListener for Forward {
        fn on_syntax_updated(&self) {
            self.0.on_syntax_updated();
        }
    }
    doc.set_listener(Box::new(Forward(waiter.clone())));
    doc.set_edit_budget_for_test(Duration::ZERO);

    let sv_before = doc.syntax_version();
    doc.replace(0, 0, "\"".into(), true).unwrap();
    // Synchronous fast path timed out: stale tree keeps pre-edit highlights for now.
    assert!(doc.is_syntax_stale());
    let stale_line = &doc.viewport(100, 1)[0];
    assert!(
        stale_line.spans.iter().any(|s| s.kind == StyleKind::Keyword),
        "{:?}",
        stale_line.spans
    );

    // Wait for the background worker to finish parsing the rope snapshot.
    let guard = waiter.updates.lock().unwrap();
    let (guard, timeout) = waiter
        .cv
        .wait_timeout_while(guard, Duration::from_secs(10), |n| *n == 0)
        .unwrap();
    assert!(!timeout.timed_out(), "background parse did not notify in time");
    assert_eq!(*guard, 1);
    drop(guard);

    assert!(!doc.is_syntax_stale());
    assert!(doc.syntax_version() > sv_before);
    let fresh_line = &doc.viewport(100, 1)[0];
    assert!(
        fresh_line.spans.iter().any(|s| s.kind == StyleKind::String),
        "expected String highlight after background parse: {:?}",
        fresh_line.spans
    );
    assert!(
        !fresh_line.spans.iter().any(|s| s.kind == StyleKind::Keyword),
        "expected no Keyword highlight inside multi-line string: {:?}",
        fresh_line.spans
    );

    // Edits made while a background parse is in flight are replayed and caught up.
    doc.replace(1, 1, " ".into(), true).unwrap();
    doc.replace(2, 2, "x".into(), true).unwrap();
    let guard = waiter.updates.lock().unwrap();
    let (_guard, timeout) = waiter
        .cv
        .wait_timeout_while(guard, Duration::from_secs(10), |n| *n < 2)
        .unwrap();
    assert!(!timeout.timed_out(), "follow-up background parse timed out");
    assert!(!doc.is_syntax_stale());
    let line100 = &doc.viewport(100, 1)[0];
    assert!(line100.spans.iter().any(|s| s.kind == StyleKind::String));

    // Dropping a document with an active background parse cancels without panicking.
    doc.clear_listener();
    doc.replace(0, 1, "".into(), true).unwrap();
    drop(doc);
}

#[cfg(unix)]
#[test]
fn register_host_bridge_and_terminal_session_round_trip() {
    use std::io::Write;
    use std::os::fd::IntoRawFd;
    use std::os::unix::net::UnixStream;
    use std::sync::Arc;

    struct MockPtyBridge {
        log: Mutex<Vec<String>>,
        peer: Mutex<Option<UnixStream>>,
    }

    impl HostBridge for MockPtyBridge {
        fn status(&self) -> FerruxStatus {
            FerruxStatus::Ready {
                description: "Ferrux test".into(),
            }
        }

        fn spawn(&self, spec: BridgeSpawnSpec) -> Result<SpawnedFds, HostBridgeError> {
            self.log.lock().unwrap().push(format!(
                "spawn argv={:?} pty={:?}x{:?}",
                spec.argv, spec.pty_rows, spec.pty_cols
            ));
            let (client, peer) = UnixStream::pair().unwrap();
            *self.peer.lock().unwrap() = Some(peer);
            Ok(SpawnedFds {
                handle: 42,
                stdin_fd: -1,
                stdout_fd: -1,
                stderr_fd: -1,
                pty_fd: client.into_raw_fd(),
                pty_is_socket: true,
            })
        }

        fn resize(&self, handle: i64, rows: i32, cols: i32) -> Result<(), HostBridgeError> {
            self.log
                .lock()
                .unwrap()
                .push(format!("resize {handle} {rows}x{cols}"));
            Ok(())
        }

        fn signal(&self, handle: i64, signo: i32) -> Result<(), HostBridgeError> {
            self.log.lock().unwrap().push(format!("signal {handle} {signo}"));
            Ok(())
        }

        fn kill(&self, handle: i64) -> Result<(), HostBridgeError> {
            self.log.lock().unwrap().push(format!("kill {handle}"));
            Ok(())
        }

        fn close(&self, handle: i64) {
            self.log.lock().unwrap().push(format!("close {handle}"));
        }

        fn wait(&self, handle: i64) -> Result<i32, HostBridgeError> {
            self.log.lock().unwrap().push(format!("wait {handle}"));
            Ok(0)
        }
    }

    struct BridgeRef(Arc<MockPtyBridge>);
    impl HostBridge for BridgeRef {
        fn status(&self) -> FerruxStatus {
            self.0.status()
        }
        fn spawn(&self, spec: BridgeSpawnSpec) -> Result<SpawnedFds, HostBridgeError> {
            self.0.spawn(spec)
        }
        fn resize(&self, handle: i64, rows: i32, cols: i32) -> Result<(), HostBridgeError> {
            self.0.resize(handle, rows, cols)
        }
        fn signal(&self, handle: i64, signo: i32) -> Result<(), HostBridgeError> {
            self.0.signal(handle, signo)
        }
        fn kill(&self, handle: i64) -> Result<(), HostBridgeError> {
            self.0.kill(handle)
        }
        fn close(&self, handle: i64) {
            self.0.close(handle)
        }
        fn wait(&self, handle: i64) -> Result<i32, HostBridgeError> {
            self.0.wait(handle)
        }
    }

    let _guard = HOST_TEST_LOCK.lock().unwrap();
    let bridge = Arc::new(MockPtyBridge {
        log: Mutex::new(Vec::new()),
        peer: Mutex::new(None),
    });
    register_host_bridge(Box::new(BridgeRef(bridge.clone())));
    assert_eq!(
        ferrux_status(),
        FerruxStatus::Ready {
            description: "Ferrux test".into()
        }
    );

    let session = TerminalSession::spawn(
        vec!["/system/bin/sh".into()],
        vec![EnvEntry {
            key: "TERM".into(),
            value: "xterm-256color".into(),
        }],
        Some("/data/user/0/dev.ferrux/files/home".into()),
        24,
        80,
    )
    .unwrap();
    assert!(session.session_id() > 0);
    assert_eq!(session.process_id(), 42);

    if let Some(peer) = bridge.peer.lock().unwrap().as_mut() {
        peer.write_all(b"hello-pty").unwrap();
    }
    session.resize(30, 100).unwrap();
    session.signal(15).unwrap();
    session.kill().unwrap();
    assert_eq!(session.wait().unwrap(), 0);
    session.shutdown();
    bridge.peer.lock().unwrap().take();

    let log = bridge.log.lock().unwrap().clone();
    assert_eq!(
        log,
        vec![
            "spawn argv=[\"/system/bin/sh\"] pty=Some(24)xSome(80)",
            "resize 42 30x100",
            "signal 42 15",
            "kill 42",
            "wait 42",
            "close 42",
        ]
    );
    host::clear_host_bridge_for_test();
}

#[cfg(unix)]
#[test]
fn lsp_session_spawn_pipes_echo_and_stderr() {
    use std::io::{BufReader, Write};
    use std::os::fd::IntoRawFd;
    use std::os::unix::net::UnixStream;
    use std::sync::Arc;

    use ferride_lsp::codec;
    use serde_json::{Value, json};

    struct MockLspBridge {
        closed: Mutex<Vec<i64>>,
        server_thread: Mutex<Option<std::thread::JoinHandle<()>>>,
    }

    impl HostBridge for MockLspBridge {
        fn status(&self) -> FerruxStatus {
            FerruxStatus::Ready {
                description: "Ferrux test".into(),
            }
        }

        fn spawn(&self, spec: BridgeSpawnSpec) -> Result<SpawnedFds, HostBridgeError> {
            assert!(!spec.merge_stderr);
            assert!(spec.pty_rows.is_none());
            let (stdin_c, stdin_s) = UnixStream::pair().unwrap();
            let (stdout_c, mut stdout_s) = UnixStream::pair().unwrap();
            let (stderr_c, mut stderr_s) = UnixStream::pair().unwrap();

            let th = std::thread::spawn(move || {
                writeln!(stderr_s, "server booting").unwrap();
                drop(stderr_s);
                let mut r = BufReader::new(stdin_s);
                while let Some(body) = codec::read_message(&mut r).unwrap() {
                    let m: Value = serde_json::from_slice(&body).unwrap();
                    match m["method"].as_str() {
                        Some("initialize") => {
                            let resp = json!({"jsonrpc":"2.0","id":m["id"],"result":{
                                "capabilities":{},"serverInfo":{"name":"spawned-ls"}}});
                            codec::write_message(&mut stdout_s, &serde_json::to_vec(&resp).unwrap()).unwrap();
                        }
                        Some("shutdown") => {
                            let resp = json!({"jsonrpc":"2.0","id":m["id"],"result":null});
                            codec::write_message(&mut stdout_s, &serde_json::to_vec(&resp).unwrap()).unwrap();
                        }
                        Some("exit") => break,
                        _ => {}
                    }
                }
            });
            *self.server_thread.lock().unwrap() = Some(th);

            Ok(SpawnedFds {
                handle: 7,
                stdin_fd: stdin_c.into_raw_fd(),
                stdout_fd: stdout_c.into_raw_fd(),
                stderr_fd: stderr_c.into_raw_fd(),
                pty_fd: -1,
                pty_is_socket: false,
            })
        }

        fn resize(&self, _handle: i64, _rows: i32, _cols: i32) -> Result<(), HostBridgeError> {
            Ok(())
        }
        fn signal(&self, _handle: i64, _signo: i32) -> Result<(), HostBridgeError> {
            Ok(())
        }
        fn kill(&self, _handle: i64) -> Result<(), HostBridgeError> {
            Ok(())
        }
        fn close(&self, handle: i64) {
            self.closed.lock().unwrap().push(handle);
        }
        fn wait(&self, _handle: i64) -> Result<i32, HostBridgeError> {
            Ok(0)
        }
    }

    struct BridgeRef(Arc<MockLspBridge>);
    impl HostBridge for BridgeRef {
        fn status(&self) -> FerruxStatus {
            self.0.status()
        }
        fn spawn(&self, spec: BridgeSpawnSpec) -> Result<SpawnedFds, HostBridgeError> {
            self.0.spawn(spec)
        }
        fn resize(&self, handle: i64, rows: i32, cols: i32) -> Result<(), HostBridgeError> {
            self.0.resize(handle, rows, cols)
        }
        fn signal(&self, handle: i64, signo: i32) -> Result<(), HostBridgeError> {
            self.0.signal(handle, signo)
        }
        fn kill(&self, handle: i64) -> Result<(), HostBridgeError> {
            self.0.kill(handle)
        }
        fn close(&self, handle: i64) {
            self.0.close(handle)
        }
        fn wait(&self, handle: i64) -> Result<i32, HostBridgeError> {
            self.0.wait(handle)
        }
    }

    let _guard = HOST_TEST_LOCK.lock().unwrap();
    let bridge = Arc::new(MockLspBridge {
        closed: Mutex::new(Vec::new()),
        server_thread: Mutex::new(None),
    });
    register_host_bridge(Box::new(BridgeRef(bridge.clone())));

    let rec = Arc::new(Recorder::default());
    let session =
        LspSession::spawn(vec!["rust-analyzer".into()], vec![], None, Box::new(rec.clone())).unwrap();
    assert_eq!(session.initialize(None).unwrap(), "spawned-ls");
    session.shutdown().unwrap();
    bridge
        .server_thread
        .lock()
        .unwrap()
        .take()
        .unwrap()
        .join()
        .unwrap();

    for _ in 0..200 {
        let events = rec.events.lock().unwrap();
        if events.iter().any(|e| e == "closed") && events.iter().any(|e| e == "msg 4 server booting false") {
            break;
        }
        drop(events);
        std::thread::sleep(std::time::Duration::from_millis(10));
    }
    let events = rec.events.lock().unwrap().clone();
    assert!(
        events.contains(&"msg 4 server booting false".to_owned()),
        "{events:?}"
    );
    assert!(events.contains(&"closed".to_owned()), "{events:?}");
    drop(session);
    assert_eq!(*bridge.closed.lock().unwrap(), vec![7]);
    host::clear_host_bridge_for_test();
}

#[test]
fn open_ferrux_tree_round_trip() {
    use std::collections::BTreeMap;

    struct MemFerrux(Mutex<BTreeMap<String, Vec<u8>>>);
    impl FerruxTree for MemFerrux {
        fn list(&self, rel: String) -> Result<Vec<FerruxEntry>, FerruxError> {
            if !rel.is_empty() {
                return Ok(Vec::new());
            }
            Ok(self
                .0
                .lock()
                .unwrap()
                .iter()
                .map(|(k, v)| FerruxEntry {
                    name: k.clone(),
                    is_dir: false,
                    size: v.len() as i64,
                    modified_ms: 100,
                })
                .collect())
        }

        fn stat(&self, rel: String) -> Result<FerruxEntry, FerruxError> {
            if rel.is_empty() {
                return Ok(FerruxEntry {
                    name: String::new(),
                    is_dir: true,
                    size: 0,
                    modified_ms: 0,
                });
            }
            let map = self.0.lock().unwrap();
            let bytes = map.get(&rel).ok_or_else(|| FerruxError::Failed {
                msg: "missing".into(),
            })?;
            Ok(FerruxEntry {
                name: rel,
                is_dir: false,
                size: bytes.len() as i64,
                modified_ms: 100,
            })
        }

        fn read(&self, rel: String) -> Result<Vec<u8>, FerruxError> {
            self.0
                .lock()
                .unwrap()
                .get(&rel)
                .cloned()
                .ok_or_else(|| FerruxError::Failed {
                    msg: "missing".into(),
                })
        }

        fn write(&self, rel: String, bytes: Vec<u8>) -> Result<(), FerruxError> {
            self.0.lock().unwrap().insert(rel, bytes);
            Ok(())
        }

        fn create_file(&self, rel: String) -> Result<(), FerruxError> {
            self.0.lock().unwrap().entry(rel).or_default();
            Ok(())
        }

        fn create_dir(&self, _rel: String) -> Result<(), FerruxError> {
            Ok(())
        }

        fn rename(&self, from_rel: String, to_rel: String) -> Result<(), FerruxError> {
            let mut map = self.0.lock().unwrap();
            let v = map.remove(&from_rel).ok_or_else(|| FerruxError::Failed {
                msg: "missing".into(),
            })?;
            map.insert(to_rel, v);
            Ok(())
        }

        fn delete(&self, rel: String) -> Result<(), FerruxError> {
            self.0.lock().unwrap().remove(&rel);
            Ok(())
        }
    }

    assert!(WorkspaceHandle::open_ferrux().list_dir("".into()).is_err());

    let mut initial = BTreeMap::new();
    initial.insert("hello.txt".into(), b"hi\n".to_vec());
    let ws = WorkspaceHandle::open_ferrux_tree(
        "/data/user/0/dev.ferrux/files/home".into(),
        Box::new(MemFerrux(Mutex::new(initial))),
    );
    assert_eq!(ws.kind(), WorkspaceKind::Ferrux);
    let nodes = ws.list_dir("".into()).unwrap();
    assert_eq!(nodes.len(), 1);
    assert_eq!(nodes[0].path, "/data/user/0/dev.ferrux/files/home/hello.txt");
    assert_eq!(ws.read_file(nodes[0].path.clone()).unwrap(), "hi\n");
    ws.write_file(
        "/data/user/0/dev.ferrux/files/home/hello.txt".into(),
        "updated\n".into(),
    )
    .unwrap();
    assert_eq!(ws.read_file("hello.txt".into()).unwrap(), "updated\n");
}

#[test]
fn snippets_parse_and_expand_with_utf16_offsets() {
    let list = parse_snippets(
        r#"{ // user snippets
            "emoji": { "prefix": ["em", "emo"], "body": ["😀 ${1:name} $TM_FILENAME", "\t$0"], "description": "d" },
        }"#
        .into(),
    )
    .unwrap();
    assert_eq!(
        list,
        [SnippetDef {
            name: "emoji".into(),
            prefixes: vec!["em".into(), "emo".into()],
            body: "😀 ${1:name} $TM_FILENAME\n\t$0".into(),
            description: Some("d".into()),
        }]
    );
    let vars = vec![SnippetVariable {
        name: "TM_FILENAME".into(),
        value: "a.rs".into(),
    }];
    let e = expand_snippet(list[0].body.clone(), "  ".into(), "    ".into(), vars).unwrap();
    assert_eq!(e.text, "😀 name a.rs\n      ");
    let indexes: Vec<_> = e.stops.iter().map(|s| s.index).collect();
    assert_eq!(indexes, [1, 0]);
    // "😀 " is three UTF-16 units: the placeholder "name" is 3..7.
    assert_eq!(e.stops[0].ranges, [SnippetRange { start: 3, end: 7 }]);
    let end = i32::try_from(e.text.encode_utf16().count()).unwrap();
    assert_eq!(e.stops[1].ranges, [SnippetRange { start: end, end }]);
    assert_eq!(e.stops[0].places, [SnippetPlace { id: 0, parent: -1 }]);
    assert_eq!(e.stops[1].places, [SnippetPlace { id: 1, parent: -1 }]);

    assert!(matches!(
        parse_snippets("[]".into()),
        Err(FerrideError::InvalidArgument { .. })
    ));
}

#[test]
fn a_snippet_that_would_expand_without_bound_is_an_error_not_an_expansion() {
    // 27 defaults that each show the next one twice: ~300 bytes that ask for 2^27 copies.
    let mut body = String::new();
    for i in 1..27 {
        body.push_str(&format!("${{{i}:${}${}}}", i + 1, i + 1));
    }
    body.push_str("${27:x}");
    assert!(body.len() < 400);
    let Err(FerrideError::InvalidArgument { msg }) = expand_snippet(body, String::new(), "\t".into(), vec![])
    else {
        panic!("expected a refusal");
    };
    assert!(msg.starts_with("it "), "a readable reason: {msg}");
}

#[test]
fn an_import_is_all_or_nothing() {
    let ok = parse_snippets_strict(r#"{ "a": { "prefix": "x", "body": "y" } }"#.into()).unwrap();
    assert_eq!(ok.len(), 1);
    for bad in [
        r#"{ "editor.tabSize": 4 }"#,
        r#"{ "a": { "body": ["one", 2] } }"#,
        "{}",
        "[1]",
    ] {
        assert!(
            matches!(
                parse_snippets_strict(bad.into()),
                Err(FerrideError::InvalidArgument { .. })
            ),
            "{bad}"
        );
    }
}

#[test]
fn redo_after_a_joined_replace_restores_the_caret_the_editor_chose() {
    let doc = Document::new(String::new(), None);
    doc.replace(0, 0, "a".into(), true).unwrap();
    doc.replace_joined(1, 1, "a".into()).unwrap();
    assert_eq!(
        doc.selection(),
        SelectionRange { anchor: 2, head: 2 },
        "mapped through the mirror"
    );
    doc.set_selection_after_edit(1, 1);
    doc.undo();
    assert_eq!(doc.text(), "");
    doc.redo();
    assert_eq!(doc.text(), "aa");
    assert_eq!(doc.selection(), SelectionRange { anchor: 1, head: 1 });
}

#[test]
fn several_cursors_set_after_an_edit_are_what_redo_restores_and_undo_brings_back_all() {
    // A cut of the first two lines: the cursor on the third line is the only one that stays.
    let doc = with_selections("aa\nbb\ncc", &[(1, 1), (4, 4), (7, 7)]);
    doc.delete_ranges(vec![SelectionRange { anchor: 0, head: 6 }])
        .unwrap();
    assert_eq!(doc.text(), "cc");
    doc.set_selections_after_edit(vec![SelectionRange { anchor: 0, head: 0 }], 0);
    assert_eq!(selections_of(&doc), vec![(0, 0)]);
    doc.undo();
    assert_eq!(doc.text(), "aa\nbb\ncc");
    assert_eq!(selections_of(&doc), vec![(1, 1), (4, 4), (7, 7)]);
    assert!(!doc.can_undo(), "one step");
    doc.redo();
    assert_eq!(doc.text(), "cc");
    assert_eq!(
        selections_of(&doc),
        vec![(0, 0)],
        "redo restores what the edit left, not the cursors it started with"
    );
}

#[test]
fn a_joined_replace_is_one_undo_step_with_the_edit_before_it() {
    let doc = Document::new("name = name".into(), None);
    doc.replace(0, 4, "value".into(), false).unwrap();
    let o = doc.replace_joined(8, 12, "value".into()).unwrap();
    assert_eq!(o.end, 13);
    assert_eq!(doc.text(), "value = value");
    doc.undo();
    assert_eq!(doc.text(), "name = name");
    doc.redo();
    assert_eq!(doc.text(), "value = value");
}

#[test]
fn replace_each_joined_is_one_undo_step_with_the_edit_before_it() {
    let doc = Document::new("name = name".into(), None);
    doc.replace(0, 4, "value".into(), false).unwrap();
    let n = doc
        .replace_each_joined(vec![SelectionRange { anchor: 8, head: 12 }], "value".into())
        .unwrap();
    assert_eq!(n, 5);
    assert_eq!(doc.text(), "value = value");
    doc.undo();
    assert_eq!(
        doc.text(),
        "name = name",
        "one undo takes back the edit and its copies"
    );
    doc.redo();
    assert_eq!(doc.text(), "value = value");
}

#[test]
fn replace_each_joined_gives_ranges_empty_at_one_offset_their_copies_in_turn() {
    let doc = Document::new("ab".into(), None);
    let n = doc
        .replace_each_joined(
            vec![
                SelectionRange { anchor: 1, head: 1 },
                SelectionRange { anchor: 1, head: 1 },
            ],
            "Z".into(),
        )
        .unwrap();
    assert_eq!(n, 1);
    assert_eq!(doc.text(), "aZZb", "two empty copies at 1, one after the other");
}

#[test]
fn replace_each_joined_normalizes_line_breaks_to_the_documents_and_reports_their_length() {
    let doc = Document::new("a\r\nb".into(), None);
    let n = doc
        .replace_each_joined(
            vec![
                SelectionRange { anchor: 0, head: 1 },
                SelectionRange { anchor: 3, head: 4 },
            ],
            "x\ny".into(),
        )
        .unwrap();
    assert_eq!(n, 4, "x, CRLF, y: the length the document stores");
    assert_eq!(doc.text(), "x\r\ny\r\nx\r\ny");
}

#[test]
fn replace_each_joined_refuses_an_overlap_and_changes_nothing() {
    let doc = Document::new("abcd".into(), None);
    let before = doc.version();
    let refused = doc.replace_each_joined(
        vec![
            SelectionRange { anchor: 0, head: 2 },
            SelectionRange { anchor: 1, head: 3 },
        ],
        "x".into(),
    );
    assert!(matches!(refused, Err(FerrideError::InvalidArgument { .. })));
    assert_eq!(doc.text(), "abcd");
    assert_eq!(doc.version(), before);
    assert!(!doc.can_undo(), "a refused batch leaves no undo step");
}

#[test]
fn replace_each_joined_refuses_an_out_of_bounds_range_and_changes_nothing() {
    let doc = Document::new("abc".into(), None);
    let before = doc.version();
    let refused = doc.replace_each_joined(vec![SelectionRange { anchor: 0, head: 9 }], "x".into());
    assert!(matches!(refused, Err(FerrideError::InvalidArgument { .. })));
    assert_eq!(doc.text(), "abc");
    assert_eq!(doc.version(), before);
}

/// Model write cost of the 4,095 copies of a snippet's one-character stop, written the way the
/// editor wrote them (one `replace_joined` each, last to first) and as one batch. Prints the
/// medians; run by hand: `cargo test -p ferride-ffi --release -- --ignored --nocapture model_write_cost`.
#[test]
#[ignore = "timing probe, run by hand"]
fn model_write_cost_sequential_vs_batch() {
    use std::time::Instant;
    const N: i32 = 4095;
    let body = "x".repeat(N as usize);
    let ranges: Vec<SelectionRange> = (0..N)
        .map(|i| SelectionRange {
            anchor: i,
            head: i + 1,
        })
        .collect();
    let (mut seq_ms, mut batch_ms) = (Vec::new(), Vec::new());
    for _ in 0..5 {
        let seq = Document::new(body.clone(), Some("probe.rs".into()));
        let t = Instant::now();
        for r in ranges.iter().rev() {
            seq.replace_joined(r.anchor, r.head, "yy".into()).unwrap();
        }
        seq_ms.push(t.elapsed().as_secs_f64() * 1e3);
        let batch = Document::new(body.clone(), Some("probe.rs".into()));
        let t = Instant::now();
        batch.replace_each_joined(ranges.clone(), "yy".into()).unwrap();
        batch_ms.push(t.elapsed().as_secs_f64() * 1e3);
        assert_eq!(seq.text(), batch.text());
    }
    let median = |v: &mut Vec<f64>| {
        v.sort_by(f64::total_cmp);
        v[v.len() / 2]
    };
    println!(
        "model write, {N} copies: sequential median {:.2} ms, batch median {:.2} ms (5 rounds, release)",
        median(&mut seq_ms),
        median(&mut batch_ms)
    );
}

#[test]
fn markdown_blocks_cross_the_ffi() {
    let b = crate::markdown_blocks("# Hi\n\n- [x] done\n".into());
    assert_eq!(b[0].kind, crate::MdKind::Heading { level: 1 });
    assert_eq!(
        b[1].kind,
        crate::MdKind::ListItem {
            ordered: false,
            number: 1,
            checked: Some(true)
        }
    );
    assert_eq!(b[1].line, 2);

    let badge = crate::markdown_blocks("[![Build](badge.svg)](https://example.com)\n".into());
    assert_eq!(
        badge[0].kind,
        crate::MdKind::Image {
            source: "badge.svg".into(),
            link: Some("https://example.com".into())
        }
    );
}

#[test]
fn multi_cursor_selections_and_ime_typing() {
    let doc = Document::new("ab\nab\nab".into(), None);
    // A stalled test runner must not look like a typing pause and split the undo step.
    doc.set_clock_for_test(Some(std::time::Instant::now()));
    doc.set_selections(
        vec![
            SelectionRange { anchor: 2, head: 2 },
            SelectionRange { anchor: 5, head: 5 },
            SelectionRange { anchor: 8, head: 8 },
        ],
        1,
    );
    assert_eq!(doc.selections().len(), 3);
    assert_eq!(doc.primary_selection_index(), 1);
    // Composition "c" then "cd" at every cursor, then a commit of "cd!".
    doc.replace_code_points_around_selections(0, 0, "c".into(), true)
        .unwrap();
    doc.replace_code_points_around_selections(1, 0, "cd".into(), true)
        .unwrap();
    doc.replace_code_points_around_selections(2, 0, "cd!".into(), true)
        .unwrap();
    assert_eq!(doc.text(), "abcd!\nabcd!\nabcd!");
    // Backspace through the IME at every cursor.
    doc.replace_code_points_around_selections(1, 0, String::new(), true)
        .unwrap();
    assert_eq!(doc.text(), "abcd\nabcd\nabcd");
    assert_eq!(doc.selection(), SelectionRange { anchor: 9, head: 9 });
    // One undo step for the whole run.
    let mut steps = vec![];
    while doc.can_undo() {
        doc.undo();
        steps.push(doc.text());
    }
    assert_eq!(steps, vec!["ab\nab\nab".to_string()]);
    doc.redo();
    assert_eq!(doc.text(), "abcd\nabcd\nabcd");
    assert_eq!(doc.selections().len(), 3);
    assert_eq!(doc.primary_selection_index(), 1);
}

#[test]
fn deleting_around_several_selections_keeps_what_is_selected() {
    // "ab" selected on both lines, one character on each side goes.
    let doc = Document::new("xaby\nxaby".into(), None);
    doc.set_selections(
        vec![
            SelectionRange { anchor: 1, head: 3 },
            SelectionRange { anchor: 6, head: 8 },
        ],
        1,
    );
    doc.delete_around_selections(1, 1).unwrap();
    assert_eq!(doc.text(), "ab\nab");
    assert_eq!(
        doc.selections(),
        vec![
            SelectionRange { anchor: 0, head: 2 },
            SelectionRange { anchor: 3, head: 5 }
        ]
    );
    doc.undo();
    assert_eq!(doc.text(), "xaby\nxaby");
}

#[test]
fn cursors_closer_than_the_deleted_run_never_overlap() {
    let doc = Document::new("abcdef".into(), None);
    let carets = || {
        vec![
            SelectionRange { anchor: 3, head: 3 },
            SelectionRange { anchor: 4, head: 4 },
        ]
    };
    doc.set_selections(carets(), 0);
    doc.delete_around_selections(3, 0).unwrap();
    assert_eq!(doc.text(), "ef");
    doc.undo();
    doc.set_selections(carets(), 0);
    doc.replace_code_points_around_selections(3, 0, "-".into(), true)
        .unwrap();
    assert_eq!(doc.text(), "--ef");
    doc.undo();
    assert_eq!(doc.text(), "abcdef");
}

/// A document with these (anchor, head) selections, the first one primary.
fn with_selections(text: &str, selections: &[(i32, i32)]) -> std::sync::Arc<Document> {
    let doc = Document::new(text.into(), None);
    doc.set_selections(
        selections
            .iter()
            .map(|&(anchor, head)| SelectionRange { anchor, head })
            .collect(),
        0,
    );
    doc
}

fn selections_of(doc: &Document) -> Vec<(i32, i32)> {
    doc.selections().iter().map(|s| (s.anchor, s.head)).collect()
}

#[test]
fn replacing_past_the_next_cursor_stops_at_it_and_drops_nothing() {
    let doc = with_selections("a\nb\nc", &[(0, 0), (2, 2), (4, 4)]);
    doc.set_selections(doc.selections(), 1);
    let out = doc
        .replace_code_points_around_selections(0, 5, "X".into(), true)
        .unwrap();
    assert!(out.changed);
    assert_eq!(doc.text(), "XXX");
    assert_eq!(selections_of(&doc), vec![(1, 1), (2, 2), (3, 3)]);
    assert_eq!(doc.primary_selection_index(), 1);
    doc.undo();
    assert_eq!(doc.text(), "a\nb\nc");
    assert_eq!(selections_of(&doc), vec![(0, 0), (2, 2), (4, 4)]);
    doc.redo();
    assert_eq!(doc.text(), "XXX");
    assert_eq!(selections_of(&doc), vec![(1, 1), (2, 2), (3, 3)]);

    // Two cursors: the first one's reach ends where the second one starts.
    let doc = with_selections("a\nb\nc", &[(0, 0), (2, 2)]);
    doc.replace_code_points_around_selections(0, 5, "X".into(), true)
        .unwrap();
    assert_eq!(doc.text(), "XX");
    assert_eq!(selections_of(&doc), vec![(1, 1), (2, 2)]);
}

#[test]
fn replacing_around_adjacent_selections_keeps_one_cursor_each() {
    // "bc" and "de" selected, touching; the second one backwards.
    for (before, after, text, cursors) in [
        (0, 0, "aXYXYf", [(3, 3), (5, 5)]),
        (0, 1, "aXYXY", [(3, 3), (5, 5)]),
        (1, 1, "XYXY", [(2, 2), (4, 4)]),
    ] {
        let doc = with_selections("abcdef", &[(1, 3), (5, 3)]);
        doc.replace_code_points_around_selections(before, after, "XY".into(), true)
            .unwrap();
        assert_eq!(doc.text(), text, "before={before} after={after}");
        assert_eq!(
            selections_of(&doc),
            cursors.to_vec(),
            "before={before} after={after}"
        );
        doc.undo();
        assert_eq!(doc.text(), "abcdef");
        assert_eq!(selections_of(&doc), vec![(1, 3), (5, 3)]);
    }
}

#[test]
fn replacing_overlapping_reaches_never_overwrites_a_neighbour() {
    // Carets one apart, each reaching two to both sides.
    let doc = with_selections("abcdef", &[(2, 2), (3, 3)]);
    doc.replace_code_points_around_selections(2, 2, "X".into(), true)
        .unwrap();
    assert_eq!(doc.text(), "XXf");
    assert_eq!(selections_of(&doc), vec![(1, 1), (2, 2)]);

    // Selections whose reaches cross: the first stops where the second starts.
    let doc = with_selections("0123456789", &[(2, 4), (5, 7)]);
    doc.replace_code_points_around_selections(3, 3, "X".into(), true)
        .unwrap();
    assert_eq!(doc.text(), "XX");
    assert_eq!(selections_of(&doc), vec![(1, 1), (2, 2)]);

    // A deletion that brings two cursors to one place leaves one cursor.
    let doc = with_selections("abcdef", &[(2, 2), (3, 3)]);
    doc.replace_code_points_around_selections(1, 1, String::new(), true)
        .unwrap();
    assert_eq!(doc.text(), "aef");
    assert_eq!(selections_of(&doc), vec![(1, 1)]);

    // The same with CRLF line endings: a reach ending inside "\r\n" stops at the next cursor.
    let doc = with_selections("a\r\nb\r\nc", &[(0, 0), (3, 3), (6, 6)]);
    doc.replace_code_points_around_selections(0, 5, "X".into(), true)
        .unwrap();
    assert_eq!(doc.text(), "XXX");
    assert_eq!(selections_of(&doc), vec![(1, 1), (2, 2), (3, 3)]);
}

#[test]
fn typing_and_enter_over_touching_selections_leave_a_caret_after_each() {
    let doc = with_selections("aaaa", &[(0, 2), (2, 4)]);
    doc.insert("X".into(), true);
    assert_eq!(doc.text(), "XX");
    assert_eq!(selections_of(&doc), vec![(1, 1), (2, 2)]);
    doc.insert("Y".into(), true);
    assert_eq!(doc.text(), "XYXY");

    // A caret right before a selection.
    let doc = with_selections("abcdef", &[(2, 2), (2, 4)]);
    doc.insert("X".into(), true);
    assert_eq!(doc.text(), "abXXef");
    assert_eq!(selections_of(&doc), vec![(3, 3), (4, 4)]);

    let doc = with_selections("abcd", &[(0, 2), (2, 4)]);
    doc.newline();
    assert_eq!(doc.text(), "\n\n");
    assert_eq!(selections_of(&doc), vec![(1, 1), (2, 2)]);
}

#[test]
fn deleting_code_points_counts_them_at_each_cursor() {
    // One caret between two emoji, one between two letters.
    for primary in [0, 1] {
        let doc = with_selections("x😀😀y\nabcd", &[(3, 3), (9, 9)]);
        doc.set_selections(doc.selections(), primary);
        doc.delete_code_points_around_selections(1, 1).unwrap();
        assert_eq!(doc.text(), "xy\nad");
        assert_eq!(selections_of(&doc), vec![(1, 1), (4, 4)]);
        assert_eq!(doc.primary_selection_index(), primary);
    }
}

#[test]
fn replacing_code_points_counts_them_at_each_cursor() {
    // Two emoji before and after one caret, letters around the other.
    for primary in [0, 1] {
        let doc = with_selections("x😀😀😀y\nabcde", &[(5, 5), (12, 12)]);
        doc.set_selections(doc.selections(), primary);
        doc.replace_code_points_around_selections(2, 1, "-".into(), true)
            .unwrap();
        assert_eq!(doc.text(), "x-y\na-e");
        assert_eq!(selections_of(&doc), vec![(2, 2), (6, 6)]);
        assert_eq!(doc.primary_selection_index(), primary);
        doc.undo();
        assert_eq!(doc.text(), "x😀😀😀y\nabcde");
    }
    // A count past the document stops at its ends.
    let doc = with_selections("😀a", &[(2, 2)]);
    doc.replace_code_points_around_selections(i32::MAX, i32::MAX, "-".into(), true)
        .unwrap();
    assert_eq!(doc.text(), "-");
}

#[test]
fn the_pinned_clock_decides_when_a_pause_splits_multi_cursor_typing() {
    let doc = with_selections("a\na", &[(1, 1), (3, 3)]);
    let start = std::time::Instant::now();
    doc.set_clock_for_test(Some(start));
    doc.replace_code_points_around_selections(0, 0, "b".into(), true)
        .unwrap();
    doc.set_clock_for_test(Some(
        start + ferride_buffer::TYPING_PAUSE + std::time::Duration::from_millis(1),
    ));
    doc.replace_code_points_around_selections(1, 0, String::new(), true)
        .unwrap();
    doc.undo();
    assert_eq!(doc.text(), "ab\nab");
    doc.undo();
    assert_eq!(doc.text(), "a\na");
}

#[test]
fn line_breaks_are_reported_in_the_documents_ending() {
    let crlf = Document::new("a\r\nb".into(), None);
    assert_eq!(crlf.normalize_eol("x\ny\r\n".into()), "x\r\ny\r\n");
    let lf = Document::new("a\nb".into(), None);
    assert_eq!(lf.normalize_eol("x\r\ny".into()), "x\ny");
}

#[test]
fn insert_each_gives_every_selection_its_own_text_as_one_step() {
    let doc = with_selections("aa bb\r\ncc", &[(0, 2), (3, 5), (9, 9)]);
    doc.insert_each(vec!["1".into(), "".into(), "x\ny".into()])
        .unwrap();
    assert_eq!(doc.text(), "1 \r\nccx\r\ny");
    assert_eq!(selections_of(&doc), vec![(1, 1), (2, 2), (10, 10)]);
    doc.undo();
    assert_eq!(doc.text(), "aa bb\r\ncc");
    assert_eq!(selections_of(&doc), vec![(0, 2), (3, 5), (9, 9)]);
    assert!(!doc.can_undo(), "one step");
}

#[test]
fn insert_each_with_another_number_of_texts_is_refused_and_changes_nothing() {
    for texts in [vec![], vec!["1"], vec!["1", "2", "3"]] {
        let doc = with_selections("ab", &[(0, 0), (2, 2)]);
        let texts = texts.into_iter().map(String::from).collect();
        assert!(matches!(
            doc.insert_each(texts),
            Err(FerrideError::InvalidArgument { .. })
        ));
        assert_eq!(doc.text(), "ab");
        assert_eq!(selections_of(&doc), vec![(0, 0), (2, 2)]);
        assert!(!doc.can_undo());
    }
}

#[test]
fn delete_ranges_merges_overlaps_and_keeps_the_cursors_for_undo() {
    let doc = with_selections("ab\r\ncd\r\nef", &[(1, 1), (5, 5), (10, 10)]);
    let range = |anchor, head| SelectionRange { anchor, head };
    // Out of order, overlapping, one backwards, one ending inside a CRLF pair, one past the end.
    doc.delete_ranges(vec![range(9, 99), range(3, 0), range(1, 4)])
        .unwrap();
    assert_eq!(doc.text(), "cd\r\ne");
    assert_eq!(selections_of(&doc), vec![(0, 0), (1, 1), (5, 5)]);
    doc.undo();
    assert_eq!(doc.text(), "ab\r\ncd\r\nef");
    assert_eq!(selections_of(&doc), vec![(1, 1), (5, 5), (10, 10)]);
    assert!(!doc.can_undo(), "one step");
}

#[test]
fn delete_ranges_with_nothing_to_delete_records_no_step() {
    let doc = with_selections("ab", &[(1, 1)]);
    doc.delete_ranges(vec![]).unwrap();
    doc.delete_ranges(vec![SelectionRange { anchor: 1, head: 1 }])
        .unwrap();
    assert_eq!(doc.text(), "ab");
    assert!(!doc.can_undo());
}
