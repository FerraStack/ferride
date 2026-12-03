//! VS Code snippets: the JSON file format and the body syntax.
//!
//! A snippets file is JSONC (`//` and `/* */` comments, trailing commas):
//!
//! ```json
//! { "For loop": { "prefix": ["for", "fori"], "body": ["for ${1:item} in ${2:iter} {", "\t$0", "}"] } }
//! ```
//!
//! [`parse_snippets`] reads such a file. [`expand`] turns a body into the text
//! to insert plus its tab stops, with every offset in UTF-16 code units (what
//! the Android editor uses).
//!
//! Supported body syntax: `$1`, `${1}`, `${1:default}` (defaults may nest),
//! `${1|one,two|}` (choices; the first is inserted), `$0` (the final cursor,
//! at the end when absent), variables (`$NAME`, `${NAME}`, `${NAME:default}`),
//! and the escapes `\$`, `\}` and `\\` (plus `\,` and `\|` inside choices).
//! Mirrors (the same index twice) show the placeholder's default text, nested
//! placeholders included (each copy of `${1:a${2:b}}` has its own stop 2 range).
//! A nested stop shows the same text in every copy: the canonical default of its
//! index, the first one in the body (`${2:z} ${1:a${2:b}c} = $1` is `z azc = azc`).
//! The first placeholder of an index that has a default is the one Tab selects;
//! an empty `${1:}` before it is a mirror.
//! A variable VS Code doesn't define (`$SomeName`) is not dropped: like VS Code
//! it becomes a placeholder showing its name (or its default), one synthetic
//! tab stop per name, numbered after the snippet's own stops. A known variable
//! with no value (`$CLIPBOARD` without a clipboard) falls back to its default or
//! to nothing. Variable transforms (`${NAME/regex/format/flags}`) are not applied:
//! the whole form is consumed and the plain variable is used.

use std::collections::{BTreeMap, HashMap, HashSet};
use std::ops::Range;

use serde_json::Value;

#[cfg(test)]
mod tests;

/// One entry of a snippets file.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Snippet {
    /// The key in the file: what the snippet is called.
    pub name: String,
    /// What the user types to complete it (a string or an array in the file).
    pub prefixes: Vec<String>,
    /// The body, lines joined with `\n`.
    pub body: String,
    pub description: Option<String>,
}

#[derive(Debug, thiserror::Error)]
pub enum SnippetError {
    #[error("invalid snippets file: {0}")]
    Json(#[from] serde_json::Error),
    #[error("a snippets file must be a JSON object")]
    NotAnObject,
}

/// Parses a VS Code snippets file. Entries without a usable body are skipped;
/// the rest are ordered by name.
pub fn parse_snippets(source: &str) -> Result<Vec<Snippet>, SnippetError> {
    let cleaned = clean_jsonc(source);
    let Value::Object(entries) = serde_json::from_str(&cleaned)? else {
        return Err(SnippetError::NotAnObject);
    };
    Ok(entries
        .into_iter()
        .filter_map(|(name, entry)| {
            let entry = entry.as_object()?;
            let body = match entry.get("body")? {
                Value::String(s) => s.clone(),
                Value::Array(lines) => lines
                    .iter()
                    .filter_map(Value::as_str)
                    .collect::<Vec<_>>()
                    .join("\n"),
                _ => return None,
            };
            let prefixes = match entry.get("prefix") {
                Some(Value::String(p)) => vec![p.clone()],
                Some(Value::Array(ps)) => ps.iter().filter_map(Value::as_str).map(str::to_owned).collect(),
                _ => Vec::new(),
            }
            .into_iter()
            .filter(|p| !p.is_empty())
            .collect();
            let description = entry
                .get("description")
                .and_then(Value::as_str)
                .filter(|d| !d.is_empty())
                .map(str::to_owned);
            Some(Snippet {
                name,
                prefixes,
                body,
                description,
            })
        })
        .collect())
}

/// Drops a BOM, comments and trailing commas (outside strings) so `serde_json` can read it.
fn clean_jsonc(source: &str) -> String {
    let chars: Vec<char> = source.trim_start_matches('\u{feff}').chars().collect();
    let mut out = String::with_capacity(source.len());
    let mut i = 0;
    let mut in_string = false;
    while i < chars.len() {
        let c = chars[i];
        if in_string {
            out.push(c);
            if c == '\\' && i + 1 < chars.len() {
                out.push(chars[i + 1]);
                i += 1;
            } else if c == '"' {
                in_string = false;
            }
            i += 1;
        } else if c == '"' {
            in_string = true;
            out.push(c);
            i += 1;
        } else if c == '/' && chars.get(i + 1) == Some(&'/') {
            while i < chars.len() && chars[i] != '\n' {
                i += 1;
            }
        } else if c == '/' && chars.get(i + 1) == Some(&'*') {
            i += 2;
            while i < chars.len() && !(chars[i] == '*' && chars.get(i + 1) == Some(&'/')) {
                i += 1;
            }
            i = (i + 2).min(chars.len());
        } else if c == ',' && closes_next(&chars, i + 1) {
            i += 1; // trailing comma
        } else {
            out.push(c);
            i += 1;
        }
    }
    out
}

/// Whether the next significant character (past whitespace and comments) closes an object or array.
fn closes_next(chars: &[char], mut i: usize) -> bool {
    while i < chars.len() {
        match chars[i] {
            c if c.is_whitespace() => i += 1,
            '/' if chars.get(i + 1) == Some(&'/') => {
                while i < chars.len() && chars[i] != '\n' {
                    i += 1;
                }
            }
            '/' if chars.get(i + 1) == Some(&'*') => {
                i += 2;
                while i < chars.len() && !(chars[i] == '*' && chars.get(i + 1) == Some(&'/')) {
                    i += 1;
                }
                i = (i + 2).min(chars.len());
            }
            c => return c == '}' || c == ']',
        }
    }
    false
}

/// How a body is laid out into the document.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ExpandOptions<'a> {
    /// Added after every newline so a multi-line snippet follows the current line's indentation.
    pub indent: &'a str,
    /// What a leading tab of a body line becomes (spaces or a tab, per `editor.insertSpaces`).
    pub tab: &'a str,
}

impl Default for ExpandOptions<'_> {
    fn default() -> Self {
        Self {
            indent: "",
            tab: "\t",
        }
    }
}

/// A snippet body ready to insert.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Expanded {
    pub text: String,
    /// In tab order: 1, 2, …, then 0 (the final cursor) last.
    pub stops: Vec<TabStop>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TabStop {
    /// The number after `$`; 0 is the final cursor.
    pub index: u32,
    /// UTF-16 ranges into [`Expanded::text`]; the first is the one Tab selects, the others are mirrors.
    pub ranges: Vec<Range<usize>>,
    /// The options of `${1|a,b|}`, empty otherwise.
    pub choices: Vec<String>,
}

#[derive(Debug, Clone)]
enum Node {
    Text(String),
    Tabstop(u32),
    Placeholder(u32, Vec<Node>),
    Choice(u32, Vec<String>),
    Variable {
        name: String,
        default: Option<Vec<Node>>,
    },
}

/// Expands `body`. `variables` answers `$NAME`: `None` or an empty string means
/// unset, which falls back to the default of `${NAME:default}` (or nothing).
pub fn expand(
    body: &str,
    options: ExpandOptions<'_>,
    variables: &dyn Fn(&str) -> Option<String>,
) -> Expanded {
    let chars: Vec<char> = body.chars().collect();
    let mut pos = 0;
    let nodes = parse_nodes(&chars, &mut pos, false);
    let mut defaults = HashMap::new();
    collect_defaults(&nodes, &mut defaults);
    let next_synthetic = max_index(&nodes).saturating_add(1);
    let mut r = Renderer {
        options,
        variables,
        defaults,
        defined: HashSet::new(),
        active: HashSet::new(),
        out: String::new(),
        len16: 0,
        at_line_start: false,
        stops: BTreeMap::new(),
        choices: BTreeMap::new(),
        next_synthetic,
        unknown: HashMap::new(),
    };
    r.render(&nodes, false);
    r.finish()
}

// ----- parsing -------------------------------------------------------------------------------

/// Parses until an unescaped `}` when `nested` (left unconsumed), else to the end.
fn parse_nodes(c: &[char], i: &mut usize, nested: bool) -> Vec<Node> {
    let mut nodes = Vec::new();
    let mut text = String::new();
    let flush = |text: &mut String, nodes: &mut Vec<Node>| {
        if !text.is_empty() {
            nodes.push(Node::Text(std::mem::take(text)));
        }
    };
    while *i < c.len() {
        let ch = c[*i];
        match ch {
            '\\' if matches!(c.get(*i + 1), Some('$' | '}' | '\\')) => {
                text.push(c[*i + 1]);
                *i += 2;
            }
            '}' if nested => break,
            '$' if c.get(*i + 1).is_some_and(char::is_ascii_digit) => {
                *i += 1;
                let n = read_number(c, i);
                flush(&mut text, &mut nodes);
                nodes.push(Node::Tabstop(n));
            }
            '$' if c.get(*i + 1) == Some(&'{') => {
                let start = *i;
                *i += 2;
                let node = parse_braced(c, i);
                match node {
                    Some(node) => {
                        flush(&mut text, &mut nodes);
                        nodes.push(node);
                    }
                    None => {
                        // Not a placeholder or variable: keep the "${" as text.
                        *i = start + 2;
                        text.push_str("${");
                    }
                }
            }
            '$' if c.get(*i + 1).is_some_and(|n| is_name_start(*n)) => {
                *i += 1;
                let name = read_name(c, i);
                flush(&mut text, &mut nodes);
                nodes.push(Node::Variable { name, default: None });
            }
            _ => {
                text.push(ch);
                *i += 1;
            }
        }
    }
    flush(&mut text, &mut nodes);
    nodes
}

/// After `${`: a placeholder, choice, tab stop or variable. `None` when it is none of these.
fn parse_braced(c: &[char], i: &mut usize) -> Option<Node> {
    if c.get(*i).is_some_and(char::is_ascii_digit) {
        let n = read_number(c, i);
        return Some(match c.get(*i) {
            Some(':') => {
                *i += 1;
                let children = parse_nodes(c, i, true);
                close_brace(c, i);
                Node::Placeholder(n, children)
            }
            Some('|') => {
                *i += 1;
                let options = read_choices(c, i);
                close_brace(c, i);
                Node::Choice(n, options)
            }
            _ => {
                skip_transform(c, i);
                close_brace(c, i);
                Node::Tabstop(n)
            }
        });
    }
    if !c.get(*i).is_some_and(|n| is_name_start(*n)) {
        return None;
    }
    let name = read_name(c, i);
    let default = if c.get(*i) == Some(&':') {
        *i += 1;
        Some(parse_nodes(c, i, true))
    } else {
        skip_transform(c, i);
        None
    };
    close_brace(c, i);
    Some(Node::Variable { name, default })
}

fn close_brace(c: &[char], i: &mut usize) {
    if c.get(*i) == Some(&'}') {
        *i += 1;
    }
}

/// `${1/regex/format/flags}` isn't applied: the form is consumed up to (not including) its closing
/// brace and the plain value is used. A `/` ends the regex and the format unless it is escaped, and
/// in the format unless it sits inside a `${…}` (as in `${1:/upcase}`).
fn skip_transform(c: &[char], i: &mut usize) {
    if c.get(*i) != Some(&'/') {
        return;
    }
    *i += 1;
    let mut part = 0; // 0: the regex, 1: the format, 2: the flags
    let mut depth = 0; // open `${` in the format
    while *i < c.len() {
        match (part, c[*i]) {
            (_, '\\') => *i += 2,
            (1 | 2, '}') if depth == 0 => break,
            (1, '}') => {
                depth -= 1;
                *i += 1;
            }
            (1, '$') if c.get(*i + 1) == Some(&'{') => {
                depth += 1;
                *i += 2;
            }
            (0, '/') => {
                part = 1;
                *i += 1;
            }
            (1, '/') if depth == 0 => {
                part = 2;
                *i += 1;
            }
            _ => *i += 1,
        }
    }
    *i = (*i).min(c.len());
}

/// The options of `${1|a,b|}` up to and including the closing `|`. `\,`, `\|` and `\\` escape.
fn read_choices(c: &[char], i: &mut usize) -> Vec<String> {
    let mut options = vec![String::new()];
    while *i < c.len() {
        match c[*i] {
            '\\' if matches!(c.get(*i + 1), Some(',' | '|' | '\\')) => {
                if let Some(o) = options.last_mut() {
                    o.push(c[*i + 1]);
                }
                *i += 2;
            }
            '|' => {
                *i += 1;
                break;
            }
            ',' => {
                options.push(String::new());
                *i += 1;
            }
            ch => {
                if let Some(o) = options.last_mut() {
                    o.push(ch);
                }
                *i += 1;
            }
        }
    }
    options
}

fn read_number(c: &[char], i: &mut usize) -> u32 {
    let mut n: u32 = 0;
    while let Some(d) = c.get(*i).and_then(|ch| ch.to_digit(10)) {
        n = n.saturating_mul(10).saturating_add(d);
        *i += 1;
    }
    n
}

fn is_name_start(ch: char) -> bool {
    ch.is_ascii_alphabetic() || ch == '_'
}

fn read_name(c: &[char], i: &mut usize) -> String {
    let start = *i;
    while c
        .get(*i)
        .is_some_and(|ch| ch.is_ascii_alphanumeric() || *ch == '_')
    {
        *i += 1;
    }
    c[start..*i].iter().collect()
}

// ----- rendering -----------------------------------------------------------------------------

/// What a tab stop shows where it has no text of its own: its first placeholder's default.
#[derive(Clone, Copy)]
enum Fallback<'a> {
    Nodes(&'a [Node]),
    Text(&'a str),
}

/// The first placeholder (with a default) or choice of each index, in document order.
fn collect_defaults<'a>(nodes: &'a [Node], defaults: &mut HashMap<u32, Fallback<'a>>) {
    for node in nodes {
        match node {
            Node::Placeholder(n, children) => {
                // An empty `${1:}` defines nothing: a later `${1:default}` does.
                if !children.is_empty() {
                    defaults.entry(*n).or_insert(Fallback::Nodes(children));
                }
                collect_defaults(children, defaults);
            }
            Node::Choice(n, options) => {
                defaults
                    .entry(*n)
                    .or_insert_with(|| Fallback::Text(options.first().map_or("", String::as_str)));
            }
            Node::Variable {
                default: Some(children),
                ..
            } => collect_defaults(children, defaults),
            _ => {}
        }
    }
}

/// The highest tab stop number used in `nodes` (0 when there are none).
fn max_index(nodes: &[Node]) -> u32 {
    nodes
        .iter()
        .map(|node| match node {
            Node::Tabstop(n) | Node::Choice(n, _) => *n,
            Node::Placeholder(n, children) => (*n).max(max_index(children)),
            Node::Variable {
                default: Some(children),
                ..
            } => max_index(children),
            _ => 0,
        })
        .max()
        .unwrap_or(0)
}

/// The variables VS Code defines (https://code.visualstudio.com/docs/editing/userdefinedsnippets#_variables).
/// Any other name is the snippet author's own and becomes a placeholder.
fn is_known_variable(name: &str) -> bool {
    matches!(
        name,
        "TM_SELECTED_TEXT"
            | "SELECTION"
            | "TM_CURRENT_LINE"
            | "TM_CURRENT_WORD"
            | "TM_LINE_INDEX"
            | "TM_LINE_NUMBER"
            | "TM_FILENAME"
            | "TM_FILENAME_BASE"
            | "TM_DIRECTORY"
            | "TM_FILEPATH"
            | "RELATIVE_FILEPATH"
            | "CLIPBOARD"
            | "WORKSPACE_NAME"
            | "WORKSPACE_FOLDER"
            | "CURSOR_INDEX"
            | "CURSOR_NUMBER"
            | "CURRENT_YEAR"
            | "CURRENT_YEAR_SHORT"
            | "CURRENT_MONTH"
            | "CURRENT_MONTH_NAME"
            | "CURRENT_MONTH_NAME_SHORT"
            | "CURRENT_DATE"
            | "CURRENT_DAY_NAME"
            | "CURRENT_DAY_NAME_SHORT"
            | "CURRENT_HOUR"
            | "CURRENT_MINUTE"
            | "CURRENT_SECOND"
            | "CURRENT_SECONDS_UNIX"
            | "CURRENT_TIMEZONE_OFFSET"
            | "RANDOM"
            | "RANDOM_HEX"
            | "UUID"
            | "BLOCK_COMMENT_START"
            | "BLOCK_COMMENT_END"
            | "LINE_COMMENT"
    )
}

struct Renderer<'a> {
    options: ExpandOptions<'a>,
    variables: &'a dyn Fn(&str) -> Option<String>,
    defaults: HashMap<u32, Fallback<'a>>,
    /// Indices whose placeholder has been rendered (later ones are mirrors).
    defined: HashSet<u32>,
    /// Placeholders being written right now: `$1` inside `${1:…}` has nothing to mirror yet.
    active: HashSet<u32>,
    out: String,
    len16: usize,
    /// Only a body line's leading tabs become the editor's indentation.
    at_line_start: bool,
    stops: BTreeMap<u32, Vec<Range<usize>>>,
    choices: BTreeMap<u32, Vec<String>>,
    /// The next number for an unknown variable's synthetic stop.
    next_synthetic: u32,
    /// Unknown variable name -> its synthetic stop and the text it shows.
    unknown: HashMap<String, (u32, String)>,
}

impl<'a> Renderer<'a> {
    fn finish(mut self) -> Expanded {
        let end = self.len16;
        self.stops
            .entry(0)
            .or_insert_with(|| std::iter::once(end..end).collect());
        let mut order: Vec<u32> = self.stops.keys().copied().filter(|n| *n > 0).collect();
        order.push(0);
        let stops = order
            .into_iter()
            .map(|index| TabStop {
                index,
                ranges: self.stops.remove(&index).unwrap_or_default(),
                choices: self.choices.remove(&index).unwrap_or_default(),
            })
            .collect();
        Expanded {
            text: self.out,
            stops,
        }
    }

    /// `mirror` is true while writing the text of a mirror: every stop met there is another
    /// occurrence of a stop that has its own placeholder, never the one Tab selects.
    fn render(&mut self, nodes: &'a [Node], mirror: bool) {
        for node in nodes {
            match node {
                Node::Text(t) => self.text(t),
                Node::Tabstop(n) => {
                    let start = self.len16;
                    self.mirror_text(*n);
                    self.add_range(*n, start, false);
                }
                Node::Placeholder(n, children) => {
                    let start = self.len16;
                    if mirror {
                        // Another copy of a stop that has its own placeholder: it shows that stop's
                        // canonical text, not this copy's own default (`${2:z} ${1:a${2:b}} $1`).
                        self.mirror_text(*n);
                        self.add_range(*n, start, false);
                    } else if !(children.is_empty() && self.defaults.contains_key(n))
                        && self.defined.insert(*n)
                    {
                        self.active.insert(*n);
                        self.render(children, false);
                        self.active.remove(n);
                        self.add_range(*n, start, true);
                    } else {
                        self.mirror_text(*n);
                        self.add_range(*n, start, false);
                    }
                }
                Node::Choice(n, options) => {
                    let start = self.len16;
                    if !mirror && self.defined.insert(*n) {
                        self.verbatim(options.first().map_or("", String::as_str));
                        self.add_range(*n, start, true);
                        self.choices.insert(*n, options.clone());
                    } else {
                        self.mirror_text(*n);
                        self.add_range(*n, start, false);
                    }
                }
                Node::Variable { name, default } => match (self.variables)(name).filter(|v| !v.is_empty()) {
                    Some(value) => self.verbatim(&value),
                    None if is_known_variable(name) => {
                        if let Some(children) = default {
                            self.render(children, mirror);
                        }
                    }
                    None => self.unknown_variable(name, default.as_deref(), mirror),
                },
            }
        }
    }

    /// A variable VS Code doesn't know: an editable placeholder showing its default or its name.
    /// Every use of one name shares one synthetic stop.
    fn unknown_variable(&mut self, name: &'a str, default: Option<&'a [Node]>, mirror: bool) {
        let known = self.unknown.get(name).cloned();
        let start = self.len16;
        match known {
            Some((index, text)) => {
                self.verbatim(&text);
                self.add_range(index, start, false);
            }
            None => {
                let from = self.out.len();
                match default {
                    Some(children) => self.render(children, mirror),
                    None => self.verbatim(name),
                }
                let index = self.next_synthetic;
                self.next_synthetic = index.saturating_add(1);
                self.add_range(index, start, true);
                let text = self.out[from..].to_owned();
                self.unknown.insert(name.to_owned(), (index, text));
            }
        }
    }

    /// Writes the default text of index `n`, if its placeholder defines one.
    fn mirror_text(&mut self, n: u32) {
        if !self.active.insert(n) {
            return;
        }
        match self.defaults.get(&n).copied() {
            Some(Fallback::Nodes(children)) => self.render(children, true),
            Some(Fallback::Text(t)) => self.verbatim(t),
            None => {}
        }
        self.active.remove(&n);
    }

    fn add_range(&mut self, n: u32, start: usize, primary: bool) {
        let range = start..self.len16;
        let ranges = self.stops.entry(n).or_default();
        if primary {
            ranges.insert(0, range);
        } else {
            ranges.push(range);
        }
    }

    /// Body text: newlines gain the indentation, leading tabs become the editor's tab.
    fn text(&mut self, t: &str) {
        for ch in t.chars() {
            match ch {
                '\n' => {
                    self.push('\n');
                    let indent = self.options.indent;
                    self.out.push_str(indent);
                    self.len16 += indent.encode_utf16().count();
                    self.at_line_start = true;
                }
                '\t' if self.at_line_start => {
                    let tab = self.options.tab;
                    self.out.push_str(tab);
                    self.len16 += tab.encode_utf16().count();
                }
                _ => {
                    self.push(ch);
                    self.at_line_start = false;
                }
            }
        }
    }

    /// Text that is inserted as it is (variable values, choice options).
    fn verbatim(&mut self, t: &str) {
        if !t.is_empty() {
            self.out.push_str(t);
            self.len16 += t.encode_utf16().count();
            self.at_line_start = false;
        }
    }

    fn push(&mut self, ch: char) {
        self.out.push(ch);
        self.len16 += ch.len_utf16();
    }
}
