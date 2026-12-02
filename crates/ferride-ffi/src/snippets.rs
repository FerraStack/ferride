//! VS Code snippets for the editor (see `ferride_workspace::snippets`).

use ferride_workspace::snippets::{self, ExpandOptions};

use crate::FerrideError;

/// One entry of a snippets file.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SnippetDef {
    pub name: String,
    pub prefixes: Vec<String>,
    /// Lines joined with `\n`.
    pub body: String,
    pub description: Option<String>,
}

/// A UTF-16 range of the expanded text.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct SnippetRange {
    pub start: i32,
    pub end: i32,
}

/// A tab stop: its number (0 = the final cursor) and every place it appears
/// (the first is the one Tab selects, the rest are mirrors).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SnippetStop {
    pub index: i32,
    pub ranges: Vec<SnippetRange>,
    pub choices: Vec<String>,
}

/// A snippet body ready to insert. Offsets are UTF-16 into `text`; the stops
/// are in Tab order (1, 2, … then 0).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SnippetExpansion {
    pub text: String,
    pub stops: Vec<SnippetStop>,
}

/// The value of one snippet variable (`TM_FILENAME`, `CURRENT_YEAR`, …). A
/// variable that is missing or empty is unset.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SnippetVariable {
    pub name: String,
    pub value: String,
}

/// Parses a VS Code snippets file (JSONC). Entries without a body are skipped.
#[uniffi::export]
pub fn parse_snippets(json: String) -> Result<Vec<SnippetDef>, FerrideError> {
    let list =
        snippets::parse_snippets(&json).map_err(|e| FerrideError::InvalidArgument { msg: e.to_string() })?;
    Ok(list
        .into_iter()
        .map(|s| SnippetDef {
            name: s.name,
            prefixes: s.prefixes,
            body: s.body,
            description: s.description,
        })
        .collect())
}

/// Expands a snippet body. `indent` follows every newline; `tab` replaces a
/// body line's leading tabs.
#[uniffi::export]
pub fn expand_snippet(
    body: String,
    indent: String,
    tab: String,
    variables: Vec<SnippetVariable>,
) -> SnippetExpansion {
    let lookup = |name: &str| variables.iter().find(|v| v.name == name).map(|v| v.value.clone());
    let e = snippets::expand(
        &body,
        ExpandOptions {
            indent: &indent,
            tab: &tab,
        },
        &lookup,
    );
    let offset = |n: usize| i32::try_from(n).unwrap_or(i32::MAX);
    SnippetExpansion {
        text: e.text,
        stops: e
            .stops
            .into_iter()
            .map(|s| SnippetStop {
                index: i32::try_from(s.index).unwrap_or(i32::MAX),
                ranges: s
                    .ranges
                    .into_iter()
                    .map(|r| SnippetRange {
                        start: offset(r.start),
                        end: offset(r.end),
                    })
                    .collect(),
                choices: s.choices,
            })
            .collect(),
    }
}
