//! Live stdio compatibility suite. The CI runner provisions the tools in an
//! isolated directory. Ordinary builds and unit tests never download servers.
#![cfg(unix)]

use std::fs;
use std::path::Path;
use std::process::{Command, Stdio};
use std::time::Duration;

use ferride_lsp::lsp_types::{OneOf, Position, TextDocumentSyncKind};
use ferride_lsp::{LspClient, LspEvent, server_file_uri};
use serde_json::json;

type Case = (String, String, String, String, String, u32, u32);

#[test]
#[ignore = "requires the real language servers from the optional CI job"]
fn stdio_compatibility() {
    let group = std::env::var("FERRIDE_LSP_GROUP").unwrap();
    let cases: Vec<Case> = serde_json::from_str(include_str!("servers.json")).unwrap();
    let mut failures = Vec::new();
    let mut total = 0;
    for case in cases.iter().filter(|c| c.0 == group) {
        total += 1;
        let path = std::env::temp_dir().join(format!("Ferride λ-{}-{total}", std::process::id()));
        fs::create_dir(&path).unwrap();
        let title = format!("{} / {}", case.1, case.2);
        println!("Starting {title}");
        match probe(&path, case) {
            Ok(()) => println!("PASS {title}"),
            Err(e) => {
                eprintln!("FAIL {title}: {e}");
                failures.push(title);
            }
        }
        let _ = fs::remove_dir_all(path);
    }
    assert!(total > 0);
    assert!(failures.is_empty(), "failed: {failures:?}");
}

fn probe(root: &Path, case: &Case) -> Result<(), Box<dyn std::error::Error>> {
    let (_, language, command, file, text, line, column) = case;
    let path = root.join(file);
    fs::create_dir_all(path.parent().unwrap())?;
    fs::write(&path, text)?;
    match language.as_str() {
        "go" => fs::write(root.join("go.mod"), "module example.org/sample\n\ngo 1.22\n")?,
        "rust" => fs::write(
            root.join("Cargo.toml"),
            "[package]\nname='sample'\nversion='0.1.0'\nedition='2021'\n",
        )?,
        "markdown" => fs::create_dir(root.join(".git"))?,
        "typescript" | "typescriptreact" | "javascript" => {
            fs::write(
                root.join("tsconfig.json"),
                r#"{"compilerOptions":{"allowJs":true,"jsx":"preserve"}}"#,
            )?;
        }
        _ => {}
    }

    let mut words = command.split_ascii_whitespace();
    let mut process = Command::new(words.next().unwrap())
        .args(words)
        .current_dir(root)
        .stdout(Stdio::piped())
        .stdin(Stdio::piped())
        .spawn()?;
    let client = LspClient::start_with_closer(
        process.stdout.take().unwrap(),
        process.stdin.take().unwrap(),
        |evt| {
            if let LspEvent::ShowMessage { message, .. } = evt {
                println!("Server: {message}");
            }
        },
        move || {
            let _ = process.kill();
            let _ = process.wait();
        },
    );
    client.set_timeout(Duration::from_secs(90));
    let workspace = server_file_uri(root.to_str().unwrap(), command)?;
    let uri = server_file_uri(path.to_str().unwrap(), command)?;
    let caps = client.initialize(Some(workspace), "Ferride")?.capabilities;
    client.did_open(uri.clone(), language, 1, text.clone())?;
    let edited = format!("{text}\n");
    if client.sync_kind() != TextDocumentSyncKind::NONE {
        client.did_change_full(uri.clone(), 2, edited.clone())?;
    }
    fs::write(&path, &edited)?;
    client.did_save(uri.clone(), Some(edited))?;

    let mut replies = 0;
    let pos = Position::new(*line, *column);
    if !matches!(
        caps.hover_provider,
        None | Some(ferride_lsp::lsp_types::HoverProviderCapability::Simple(false))
    ) {
        let hover = client.hover(uri.clone(), pos)?;
        println!("Hover text: {}", hover.is_some());
        replies += 1;
    }
    if caps.completion_provider.is_some() {
        let results = client.completion(uri.clone(), pos)?;
        println!("Completion items: {}", results.len());
        replies += 1;
    }
    if client.supports_formatting() {
        let edits = client.formatting(uri.clone(), 4, true)?;
        println!("Formatting edits: {}", edits.len());
        replies += 1;
    }
    if !matches!(caps.document_symbol_provider, None | Some(OneOf::Left(false))) {
        let args = json!({"textDocument":{"uri":uri}});
        let result = client.request_raw("textDocument/documentSymbol", args)?;
        println!("Document symbols: {}", result.as_array().map_or(0, Vec::len));
        replies += 1;
    }
    if replies == 0 {
        return Err("no supported capability".into());
    }
    client.did_close(uri)?;
    client.shutdown()?;
    Ok(())
}
