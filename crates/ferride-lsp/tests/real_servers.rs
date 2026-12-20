//! Live stdio compatibility suite. The CI runner provisions the tools in an
//! isolated directory. Ordinary builds and unit tests never download servers.
#![cfg(unix)]

use std::fs;
use std::path::Path;
use std::process::{Command, Stdio};
use std::time::Duration;

use ferride_lsp::lsp_types::{OneOf, Position, Range, TextDocumentContentChangeEvent, TextDocumentSyncKind};
use ferride_lsp::{LspClient, LspError, LspEvent, server_file_uri};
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
        let root = std::env::temp_dir();
        if case.1 == "kotlin" {
            for prefix in ["plain", "with space", "Київ"] {
                let test = root.join(format!("{prefix}-{}-{total}", std::process::id()));
                fs::create_dir(&test).unwrap();
                println!("Kotlin fixture {prefix}: {:?}", probe(&test, case));
                let _ = fs::remove_dir_all(test);
            }
        }
        let path = root.join(format!("Ferride λ Київ-{}-{total}", std::process::id()));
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
    let log_kotlin = language == "kotlin";
    let client = LspClient::start_with_closer(
        process.stdout.take().unwrap(),
        process.stdin.take().unwrap(),
        move |evt| match evt {
            LspEvent::LogMessage { message, .. } if log_kotlin => {
                println!("KLS: {}", message.chars().take(250).collect::<String>());
            }
            LspEvent::ShowMessage { message, .. } => println!("Server: {message}"),
            LspEvent::Diagnostics { diagnostics, .. } => {
                for d in diagnostics.iter().take(3) {
                    println!("Fixture diagnostic: {}", d.message);
                }
            }
            _ => {}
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
    if client.sync_kind() == TextDocumentSyncKind::INCREMENTAL {
        assert!(text.ends_with('\n'));
        let end = Position::new(text.lines().count() as u32, 0);
        let change = TextDocumentContentChangeEvent {
            range: Some(Range::new(end, end)),
            range_length: None,
            text: "\n".into(),
        };
        client.did_change(uri.clone(), 2, vec![change])?;
    } else if client.sync_kind() != TextDocumentSyncKind::NONE {
        client.did_change_full(uri.clone(), 2, edited.clone())?;
    }
    fs::write(&path, &edited)?;
    client.did_save(uri.clone(), Some(edited))?;

    // Servers legitimately return null or [] for individual requests.
    // At least one request must produce a useful answer for this fixture.
    let mut useful = false;
    let pos = Position::new(*line, *column);
    if !matches!(
        caps.hover_provider,
        None | Some(ferride_lsp::lsp_types::HoverProviderCapability::Simple(false))
    ) {
        let hover = client.hover(uri.clone(), pos)?;
        let sample: String = hover.as_deref().unwrap_or_default().chars().take(120).collect();
        println!("Hover text: {sample}");
        useful |= hover.is_some_and(|value| !value.trim().is_empty());
    }
    for references in [false, true] {
        let query = || match client.locations_with(uri.clone(), pos, references, None) {
            // rust-analyzer can invalidate a read when its workspace index first arrives.
            Err(LspError::Response { code: -32801, .. }) if language == "rust" => Ok(Some(Vec::new())),
            other => other,
        };
        let hits = query()?;
        let method = if references { "References" } else { "Definitions" };
        // Call sites with a known local target. Some servers only finish
        // indexing the new workspace after the first request has returned.
        let target = match language.as_str() {
            "go" => Some(1),
            "c" | "cpp" | "java" | "kotlin" | "python" | "rust" => Some(0),
            "typescript" | "javascript" if *line == 1 => Some(0),
            _ => None,
        };
        if let Some(declaration) = target {
            let line = if references { *line } else { declaration };
            let mut rows = hits.ok_or_else(|| format!("{method} unavailable"))?;
            for _ in 0..30 {
                if rows.iter().any(|r| r.range.start.line == line) {
                    break;
                }
                std::thread::sleep(Duration::from_millis(400));
                rows = query()?.unwrap_or_default();
            }
            println!("{method}: {}", rows.len());
            if !rows.iter().any(|r| r.range.start.line == line) {
                return Err(format!("{method} missing expected line {line}: {rows:?}").into());
            }
        } else if let Some(hits) = hits {
            println!("{method}: {}", hits.len());
        }
    }
    if caps.completion_provider.is_some() {
        let results = client.completion(uri.clone(), pos)?;
        println!("Completion items: {}", results.len());
        useful |= !results.is_empty();
    }
    if client.supports_formatting() {
        let edits = client.formatting(uri.clone(), 4, true)?;
        println!("Formatting edits: {}", edits.len());
        useful |= !edits.is_empty();
    }
    if !matches!(caps.document_symbol_provider, None | Some(OneOf::Left(false))) {
        let args = json!({"textDocument":{"uri":uri}});
        let result = client.request_raw("textDocument/documentSymbol", args)?;
        println!("Document symbols: {}", result.as_array().map_or(0, Vec::len));
        useful |= result.as_array().is_some_and(|items| !items.is_empty());
    }
    client.did_close(uri)?;
    client.shutdown()?;
    if !useful {
        return Err("no hover text, suggestions, edits or symbols returned".into());
    }
    Ok(())
}
