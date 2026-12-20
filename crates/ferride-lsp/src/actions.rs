//! Read-only code action requests. The editor previews one ordinary text edit at a time.
//! Do not turn a multi-part action into a partial fix or execute a server command.

use lsp_types::{
    CodeActionClientCapabilities, CodeActionKind, CodeActionKindLiteralSupport, CodeActionLiteralSupport,
    CodeActionProviderCapability, Diagnostic, TextEdit, Uri,
};
use serde_json::{Value, json};

use crate::{CancelToken, LspClient, LspError};

pub(crate) fn capabilities() -> CodeActionClientCapabilities {
    CodeActionClientCapabilities {
        code_action_literal_support: Some(CodeActionLiteralSupport {
            code_action_kind: CodeActionKindLiteralSupport {
                value_set: vec![CodeActionKind::QUICKFIX.as_str().to_owned()],
            },
        }),
        is_preferred_support: Some(true),
        disabled_support: Some(true),
        ..Default::default()
    }
}

/// Preserve the server's original diagnostic, including typed code and opaque data, across
/// the Android boundary. Skip unusually large contexts without losing the diagnostic itself.
pub fn diagnostic_context(diagnostic: &Diagnostic) -> Option<String> {
    serde_json::to_string(diagnostic)
        .ok()
        .filter(|s| s.len() <= 16 * 1024)
}

impl LspClient {
    /// Ask the current server about a diagnostic only when its review sheet opens.
    pub fn quick_fixes_with(
        &self,
        uri: Uri,
        version: i32,
        context: &str,
        cancel: Option<&CancelToken>,
    ) -> Result<Vec<(String, TextEdit)>, LspError> {
        if !matches!(
            self.server_capabilities().and_then(|c| c.code_action_provider),
            Some(CodeActionProviderCapability::Simple(true) | CodeActionProviderCapability::Options(_))
        ) {
            return Ok(Vec::new());
        }
        let diagnostic: Diagnostic =
            serde_json::from_str(context).map_err(|e| LspError::Protocol(e.to_string()))?;
        // Inspect the response before deserialization: LSP's untagged edits otherwise
        // silently drop annotationId and extension fields when parsed as a TextEdit.
        let response = self.request_raw_with(
            "textDocument/codeAction",
            json!({
                "textDocument": {"uri": uri},
                "range": diagnostic.range,
                "context": {"diagnostics": [diagnostic], "only": ["quickfix"], "triggerKind": 1},
            }),
            cancel,
        )?;
        let Value::Array(actions) = response else {
            return Ok(Vec::new());
        };
        let mut fixes = Vec::new();
        for action in actions {
            if let Some(edit) = single_edit(&action, &uri, version) {
                fixes.push((action["isPreferred"] != true, edit));
                if fixes.len() >= 16 {
                    break;
                }
            }
        }
        fixes.sort_by_key(|(secondary, _)| *secondary);
        Ok(fixes.into_iter().map(|(_, edit)| edit).collect())
    }
}

fn single_edit(action: &Value, uri: &Uri, version: i32) -> Option<(String, TextEdit)> {
    let title = action["title"].as_str()?.trim();
    if title.is_empty()
        || title.len() > 256
        || title.chars().any(char::is_control)
        || !action["disabled"].is_null()
        || !action["command"].is_null()
    {
        return None;
    }
    if let Some(kind) = action.get("kind") {
        let kind = kind.as_str()?;
        if kind != "quickfix" && !kind.starts_with("quickfix.") {
            return None;
        }
    }
    let workspace = &action["edit"];
    if !workspace["changeAnnotations"].is_null() {
        return None;
    }
    let edits = match (workspace.get("changes"), workspace.get("documentChanges")) {
        (Some(files), None) if files.as_object()?.len() == 1 => files.get(uri.as_str())?,
        (None, Some(documents)) => {
            let [doc] = documents.as_array()?.as_slice() else {
                return None;
            };
            let target = &doc["textDocument"];
            if doc.get("kind").is_some()
                || target["uri"].as_str()? != uri.as_str()
                || (!target["version"].is_null() && target["version"].as_i64()? != i64::from(version))
            {
                return None;
            }
            &doc["edits"]
        }
        _ => return None,
    };
    let [raw] = edits.as_array()?.as_slice() else {
        return None;
    };
    if raw.as_object()?.len() != 2 || raw["newText"].as_str()?.len() > 4096 {
        return None;
    }
    let edit: TextEdit = serde_json::from_value(raw.clone()).ok()?;
    if edit.range.end < edit.range.start
        || edit.range.end.line > i32::MAX as u32
        || edit.range.start.character > i32::MAX as u32
        || edit.range.end.character > i32::MAX as u32
    {
        return None;
    }
    Some((title.to_owned(), edit))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_commands_other_documents_partial_edits_and_outdated_versions() {
        let uri = crate::file_uri("/a b.rs").unwrap();
        let target = json!({"uri": uri, "version": 2});
        let pos = json!({"line": 7, "character": 1});
        let edit = json!({"range": {"start": pos, "end": pos}, "newText": "let "});
        let doc = json!({"textDocument": target, "edits": [edit]});
        let action = json!({"title": "Bind name", "kind": "quickfix", "edit": {"documentChanges": [doc]}});
        assert_eq!(single_edit(&action, &uri, 2).unwrap().1.new_text, "let ");
        assert!(single_edit(&action, &uri, 3).is_none());
        let other = crate::file_uri("/other.rs").unwrap();
        assert!(single_edit(&action, &other, 2).is_none());
        for (key, field) in [
            ("disabled", json!({"reason": "unavailable"})),
            ("command", json!({"command": "test", "title": "Test"})),
            ("kind", json!("source.fixAll")),
            ("edit", json!({"documentChanges": [doc, doc]})),
            (
                "edit",
                json!({"documentChanges": [doc, {"kind":"delete", "uri":uri}]}),
            ),
            ("edit", json!({"changes": {(uri.as_str()): [edit, edit]}})),
            (
                "edit",
                json!({"changes": {(uri.as_str()): [edit], (other.as_str()): [edit]}}),
            ),
            (
                "edit",
                json!({"changes": {(uri.as_str()): [edit]}, "documentChanges":[doc]}),
            ),
        ] {
            let mut bad = action.clone();
            bad[key] = field;
            assert!(single_edit(&bad, &uri, 2).is_none(), "{bad}");
        }
        let mut annotated = action;
        annotated["edit"]["documentChanges"][0]["edits"][0]["annotationId"] = json!("required");
        assert!(single_edit(&annotated, &uri, 2).is_none());
    }
}
