//! Symbol navigation over the same session and document version as hover.
use lsp_types::request::{GotoDefinition, References};
use lsp_types::{
    GotoDefinitionParams, GotoDefinitionResponse, Location, OneOf, Position, ReferenceContext,
    ReferenceParams, TextDocumentIdentifier, TextDocumentPositionParams, Uri,
};

use crate::{CancelToken, LspClient, LspError, file_uri, server_file_uri};
use serde_json::{Value, json};

/// JDT LS and Marksman can emit unescaped Unicode alongside valid escapes.
/// Normalize only document identifiers, never source text or opaque server data.
pub(crate) fn normalize_location(value: &mut serde_json::Value) {
    const HEX: &[u8] = b"0123456789ABCDEF";
    for field in ["uri", "targetUri"] {
        let Some(serde_json::Value::String(uri)) = value.get_mut(field) else {
            continue;
        };
        if !uri.starts_with("file:/") || (uri.is_ascii() && !uri.contains(' ')) {
            continue;
        }
        let mut encoded = String::with_capacity(uri.len());
        for b in uri.bytes() {
            if b.is_ascii() && b != b' ' {
                encoded.push(char::from(b));
            } else {
                encoded.push('%');
                encoded.push(char::from(HEX[(b >> 4) as usize]));
                encoded.push(char::from(HEX[(b & 15) as usize]));
            }
        }
        *uri = encoded;
    }
}

// fwcd 1.3.13 sometimes throws Bad escape when it tries to resolve its
// own result through java.nio (GoToDefinition.kt, isInsideArchive). Match
// the semantic highlights against actual declaration name ranges. Never
// guess based on a matching string, order of highlights or proximity.
fn highlighted_declaration(symbols: Value, highlights: Value) -> Option<lsp_types::Range> {
    let symbols = symbols.as_array()?;
    let highlights = highlights.as_array()?;
    let ranges: std::collections::HashSet<lsp_types::Range> = highlights
        .iter()
        .filter_map(|item| serde_json::from_value(item["range"].clone()).ok())
        .collect();
    let mut pending: Vec<_> = symbols.iter().collect();
    let mut target = None;
    while let Some(symbol) = pending.pop() {
        if let Some(children) = symbol["children"].as_array() {
            pending.extend(children);
        }
        let Ok(span) = serde_json::from_value::<lsp_types::Range>(symbol["selectionRange"].clone()) else {
            continue;
        };
        if ranges.contains(&span) {
            if target.is_some_and(|previous| previous != span) {
                return None;
            }
            target = Some(span);
        }
    }
    target
}

impl LspClient {
    /// Use the same server-specific URI for all reads of an open document.
    pub fn file_locations_with(
        &self,
        path: &str,
        executable: &str,
        position: Position,
        references: bool,
        cancel: Option<&CancelToken>,
    ) -> Result<Option<Vec<Location>>, LspError> {
        let uri = server_file_uri(path, executable).map_err(LspError::Protocol)?;
        let result = self.locations_with(uri.clone(), position, references, cancel);
        if references
            || executable.rsplit('/').next() != Some("kotlin-language-server")
            || !matches!(result, Err(LspError::Response { code: -32603, .. }))
        {
            return result;
        }
        let highlights = self.request_raw_with(
            "textDocument/documentHighlight",
            json!({"textDocument":{"uri":uri}, "position":position}),
            cancel,
        )?;
        let symbols = self.request_raw_with(
            "textDocument/documentSymbol",
            json!({"textDocument":{"uri":uri}}),
            cancel,
        )?;
        let Some(range) = highlighted_declaration(symbols, highlights) else {
            return result;
        };
        let original = file_uri(path).map_err(LspError::Protocol)?;
        Ok(Some(vec![Location::new(original, range)]))
    }

    /// None means the server did not advertise this operation. A supported
    /// operation with no matches returns an empty list.
    pub fn locations_with(
        &self,
        uri: Uri,
        position: Position,
        references: bool,
        cancel: Option<&CancelToken>,
    ) -> Result<Option<Vec<Location>>, LspError> {
        let Some(caps) = self.server_capabilities() else {
            return Ok(None);
        };
        let target = TextDocumentPositionParams {
            text_document: TextDocumentIdentifier { uri },
            position,
        };
        if references {
            if !matches!(
                caps.references_provider,
                Some(OneOf::Left(true) | OneOf::Right(_))
            ) {
                return Ok(None);
            }
            let params = ReferenceParams {
                text_document_position: target,
                context: ReferenceContext {
                    include_declaration: true,
                },
                work_done_progress_params: Default::default(),
                partial_result_params: Default::default(),
            };
            return Ok(Some(
                self.request_with::<References>(params, cancel)?
                    .unwrap_or_default(),
            ));
        }
        if !matches!(
            caps.definition_provider,
            Some(OneOf::Left(true) | OneOf::Right(_))
        ) {
            return Ok(None);
        }
        let params = GotoDefinitionParams {
            text_document_position_params: target,
            work_done_progress_params: Default::default(),
            partial_result_params: Default::default(),
        };
        let locations = match self.request_with::<GotoDefinition>(params, cancel)? {
            None => Vec::new(),
            Some(GotoDefinitionResponse::Scalar(location)) => vec![location],
            Some(GotoDefinitionResponse::Array(locations)) => locations,
            Some(GotoDefinitionResponse::Link(links)) => links
                .into_iter()
                .map(|link| Location::new(link.target_uri, link.target_selection_range))
                .collect(),
        };
        Ok(Some(locations))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use lsp_types::Range;

    #[test]
    fn kotlin_fallback_requires_a_single_highlighted_declaration() {
        let a = Range::new(Position::new(1, 4), Position::new(1, 10));
        let b = Range::new(Position::new(3, 4), Position::new(3, 10));
        let symbols = json!([{"children":[{"selectionRange":a},{"selectionRange":b}]}]);
        let one = json!([{"range":a}]);
        let both = json!([{"range":a},{"range":b}]);
        assert_eq!(highlighted_declaration(symbols.clone(), one), Some(a));
        assert_eq!(highlighted_declaration(symbols.clone(), both), None);
        assert_eq!(highlighted_declaration(symbols, json!([])), None);
    }
}
