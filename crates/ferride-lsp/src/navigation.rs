//! Symbol navigation over the same session and document version as hover.
use lsp_types::request::{GotoDefinition, References};
use lsp_types::{
    GotoDefinitionParams, GotoDefinitionResponse, Location, OneOf, Position, ReferenceContext,
    ReferenceParams, TextDocumentIdentifier, TextDocumentPositionParams, Uri,
};

use crate::{CancelToken, LspClient, LspError};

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

impl LspClient {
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
