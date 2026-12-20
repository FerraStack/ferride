//! Language Server Protocol client for Ferride.
//!
//! - [`codec`]: `Content-Length` framing.
//! - [`LspClient`]: request/response correlation, server→client requests,
//!   notifications as [`LspEvent`]s, and typed helpers for the features the
//!   editor uses (text sync, completion, hover, diagnostics).
//!
//! The transport is any `Read` + `Write` pair, so the same client runs over a
//! child process' stdio (desktop, tests) or a socket fd obtained from Ferrux.
//! Positions use UTF-16 code units (LSP's default encoding), which
//! `ferride-buffer` converts to and from.

mod actions;
mod client;
pub mod codec;
mod navigation;

pub use actions::diagnostic_context;
pub use client::{CancelToken, LspClient, LspError, LspEvent};
pub use lsp_types;

use lsp_types::Uri;

fn is_fwcd(executable: &str) -> bool {
    executable.rsplit('/').next() == Some("kotlin-language-server")
}

/// Builds a `file://` URI for an absolute path, percent-encoding everything
/// outside the unreserved set (and keeping `/`).
pub fn file_uri(path: &str) -> Result<Uri, String> {
    server_file_uri(path, "")
}

/// fwcd/kotlin-language-server URL-decodes *before* parsing with java.net.URI.
/// Preserve percent escapes through that first pass so the server gets the
/// same key as Path.toUri() when indexing its own workspace. Otherwise a
/// Unicode path can resolve to two copies of the same file in the compiler.
pub fn server_file_uri(path: &str, executable: &str) -> Result<Uri, String> {
    if !path.starts_with('/') {
        return Err(format!("not an absolute path: {path}"));
    }
    let kotlin = is_fwcd(executable);
    let mut s = String::from("file://");
    for b in path.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'.' | b'_' | b'~' | b'/' => s.push(b as char),
            // java.nio's path encoder leaves these characters unescaped.
            b'+' if kotlin => s.push_str("%2B"),
            b'!' | b'$' | b'&' | b'\'' | b'(' | b')' | b'*' | b',' | b';' | b'=' | b':' | b'@' if kotlin => {
                s.push(b as char);
            }
            _ if kotlin => s.push_str(&format!("%25{b:02X}")),
            _ => s.push_str(&format!("%{b:02X}")),
        }
    }
    s.parse().map_err(|e| format!("{e:?}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn file_uris() {
        assert_eq!(file_uri("/a/b.rs").unwrap().as_str(), "file:///a/b.rs");
        assert_eq!(
            file_uri("/my dir/ü.rs").unwrap().as_str(),
            "file:///my%20dir/%C3%BC.rs"
        );
        assert!(file_uri("rel/path").is_err());
        let kotlin = server_file_uri("/моя папка/$+%#App.kt", "/bin/kotlin-language-server").unwrap();
        assert!(kotlin.as_str().starts_with("file:///%25D0%25BC"));
        assert!(kotlin.as_str().ends_with("/$%2B%2525%2523App.kt"));
    }
}
