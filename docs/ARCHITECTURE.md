# Ferride architecture

**Status:** living document, describes what's built and what's planned.
**Date:** 2026-11-07
**Decision context:** [`RESEARCH.md`](RESEARCH.md) → "Decision update (2026-11-07): own editor".

Ferride is a phone-first code editor for Android: a **Rust core** for everything about text, syntax, search, language servers and (later) git, and a **Kotlin + Jetpack Compose** app for everything Android. Programs (terminals, language servers, build tools) never run inside Ferride; they run in **Ferrux**, FerraStack's Linux environment, reached over a signature-protected AIDL service.

```
┌──────────────────────────── Ferride app (Kotlin) ────────────────────────────┐
│ Compose UI: drawer/file tree · tabs · search · symbols row · terminal panel  │
│        │                                                                     │
│ CodeEditorView (android.view.View + InputConnection)  ← IME, touch, keys     │
│        │  EditorModel interface (RustEditorModel / FakeEditorModel)          │
│        ▼                                                                     │
│ UniFFI Kotlin bindings (dev.ferride.core, JNA)                               │
├────────────────────────────── libferride_ffi.so ─────────────────────────────┤
│ ferride-ffi ── ferride-buffer  (rope, edits, undo, selections, offsets)      │
│            ├── ferride-syntax  (tree-sitter, incremental parse, highlights)  │
│            ├── ferride-workspace (folder, tree, fuzzy find, ripgrep search)  │
│            ├── ferride-lsp     (JSON-RPC client over any byte stream)        │
│            └── ferride-host    (ProcessHost trait; stub until Ferrux API)    │
└──────────────────────────────────────────────────────────────────────────────┘
                  │ Binder (control) + ParcelFileDescriptor (bytes)
┌─────────────────▼──────────── Ferrux app ────────────────────────────────────┐
│ Host service: spawn / PTY / resize / signal · language servers · shells · git│
└──────────────────────────────────────────────────────────────────────────────┘
```

## Rust crates (`crates/`)

| Crate | Role | Key dependencies |
|---|---|---|
| `ferride-buffer` | Text model: `ropey` rope, batched edits, undo/redo with typing/IME coalescing, multi-cursor `Selections`, offset conversions char ↔ byte ↔ UTF-16 ↔ line/column, CRLF awareness, grapheme cluster boundaries (cursor Left/Right and Delete skip whole clusters; Backspace removes a whole emoji sequence, otherwise one code point, like VS Code's `deleteLeft`). Emits `ByteEdit`s for tree-sitter. | `ropey`, `unicode-segmentation` |
| `ferride-syntax` | One `Syntax` per document: tree-sitter parser, incremental reparse from the rope (no copy), highlight queries → viewport-scoped style spans (bytes or per-line UTF-16 columns). Grammars: Rust, Python, JavaScript/JSX, TypeScript, TSX, JSON, Markdown (block), C, C++, Go, Java, Kotlin, HTML, CSS, YAML, TOML, Shell Script (Bash), SQL. Language detection by file name, extension and `#!` line. | `tree-sitter`, `tree-sitter-*` |
| `ferride-lsp` | LSP client: `Content-Length` codec, request/response correlation with timeouts and `$/cancelRequest`, default answers to server→client requests, events for diagnostics/messages, typed helpers (initialize, didOpen/didChange/didSave/didClose, completion, hover, shutdown). Transport is any `Read` + `Write`. | `lsp-types`, `serde_json` |
| `ferride-workspace` | Opened folder: path confinement, directory listing, atomic writes, create/rename/delete, gitignore-aware walk, fuzzy file finder, full-text search with ripgrep's engine, VS Code snippet files and body expansion. | `ignore`, `grep-searcher`, `grep-regex`, `serde_json` |
| `ferride-host` | `ProcessHost` / `HostProcess` traits (spawn, take I/O streams, resize PTY, kill, wait). `UnavailableHost` stub (what the app uses today), `LocalHost` for desktop dev/tests. `FerruxHost` comes with the Ferrux Host API. | — |
| `ferride-scm` | Source control on **gix** (pure Rust): discovery/`init`, status grouped like VS Code (Merge Changes / Staged Changes / Changes), file diffs with hunks and word highlights, gutter line changes, stage/unstage/discard per file and per hunk, commit/amend (identity from settings or repo config), paged log with ref decorations, branches (list, create, checkout that refuses to overwrite local changes), HTTPS clone/fetch/pull (fast-forward only)/push with progress, cancellation and app-supplied credentials. | `gix`, `gix-pack`, `reqwest` + `rustls` (`ring`) |
| `ferride-theme` | VS Code theme `tokenColors` matching (port of vscode-textmate's theme engine): scope-stack → foreground + font style. | `serde_json` |
| `ferride-ffi` | UniFFI surface: `Document`, `TokenTheme`, `WorkspaceHandle`, `LspSession` + `LspListener` callback, `ferruxStatus()`. All offsets crossing the FFI are **UTF-16 `Int`s**. Also builds the `uniffi-bindgen` binary (feature `bindgen`). | `uniffi` |

Planned: `ferride-term` glue around Ferrux's `ferrux-term` crate (git dependency) for the terminal emulator state, a `ferride-cli` package shipped into Ferrux (`ferride .` opens a folder in the app).

## Kotlin app (`android/`)

Single `:app` module for now (split into `:core-bindings`, `:editor-view`, `:feature-*` once the surface stabilises).

| Package | Contents |
|---|---|
| `dev.ferride.core` | UniFFI-generated bindings (build output, not committed). |
| `dev.ferride.editor` | `CodeEditorView` (custom `View`), `EditorInputConnection`, `EditorModel` interface with `RustEditorModel` (wraps `Document`) and `FakeEditorModel` (pure Kotlin, for previews and JVM screenshot tests), `EditorActions`, `EditorStyle`. |
| `dev.ferride.workbench` | `WorkbenchState` (views, tabs, panel, palette, search, settings), `CommandRegistry` + `CommandIds` + `KeyChord`, `Settings` (`settings.json`), `WorkspaceBackend` (`RustWorkspaceBackend` / `FakeWorkspaceBackend`), `SampleProject`. |
| `dev.ferride.theme` | `WorkbenchColors` (VS Code color ids), built-in *Ferride Dark/Light Modern*, `VsCodeTheme` loader (`colors` + `tokenColors`). |
| `dev.ferride.ui` | Compose workbench shell: Activity Bar, Side Bar views, editor area (tabs, breadcrumbs), Panel, Status Bar, Command Palette, symbols row. |
| `dev.ferride` | `MainActivity` (edge-to-edge, hardware keybindings → command registry), `FerrideViewModel`. |

### Threading

- **UI thread:** all `Document` calls (`replace`, `viewport`, offsets). They are short: an edit is a rope operation plus an incremental tree-sitter reparse, and `viewport()` runs the highlight query only over visible lines. `Document` is internally locked, so it's safe from any thread.
- **`Dispatchers.IO`:** workspace listing, file read/write, fuzzy find and text search, LSP requests (they block until the response or timeout).
- **Rust background threads:** one reader thread per LSP session; it calls `LspListener` (Kotlin), which must hop to the main thread before touching UI state.
- **Parse budgets & background reparsing:** the initial parse (on the IO thread, together with reading the file) gets 1.5 s; an incremental reparse after an edit gets 40 ms on the UI thread. If a budget runs out the edited old tree is kept (highlights stay aligned) and an O(1) snapshot of the rope + edited tree (`ParseSnapshot`) is parsed on a worker thread, replaying any newer edits, installing the finished tree, and notifying `DocumentListener` so the editor invalidates and redraws.
- **Poisoned locks:** if a call panics while holding a `Document`'s lock (e.g. inside a grammar during `Syntax::update`), the next call drops the possibly half-updated syntax tree, reparses from the rope (always consistent: edits reach the rope first), logs a warning and clears the poison.
- **Model lifetime:** closing or replacing a tab only *retires* its native `Document`; it's freed after the editor view has switched to the next model, so neither drawing nor late IME callbacks can touch a freed object.

## The editor view and the IME

Compose's `BasicTextField` is not built for 10k-line documents, per-token styling, a gutter or multi-cursor, so the editor is a classic Android `View` hosted with `AndroidView`, in the same spirit as sora-editor and Squircle's editor (ideas only; no code is copied from either).

- **Drawing:** the view asks the model for the visible lines (`viewport(first, count)`), draws a gutter with line numbers, current-line highlight, selection rectangles, text runs per style span, and a blinking caret. Monospace font; x positions come from `Paint.measureText` on the line prefix, so wide glyphs and emoji still line up with the caret. Lines are cached per document version.
- **Scrolling:** `GestureDetector` + `OverScroller` (drag, fling), vertical and horizontal.
- **Touch:** tap places the caret and shows the keyboard (plus a caret handle that hides after 4 s); double tap / long press selects a word, and keeping the finger down after a long press extends the selection word by word. Selections get Android-style teardrop **handles** (accent color = `focusBorder`) that can be dragged with the platform magnifier and edge auto-scroll; handles never cross. A floating **selection toolbar** (Cut / Copy / Paste / Select All, VS Code's labels and `menu.*` colors) sits above the selection, or below it when there's no room; it hides while scrolling and comes back afterwards, and tapping the caret toggles Paste / Select All. Typing, hardware keys, IME cursor moves, focus loss and tab switches dismiss the handles; Back closes the toolbar. The view reports the toolbar anchor (`SelectionUi`) and Compose draws the bar in the same window, so it shows up in Roborazzi and UI Automator.
- **IME:** `onCreateInputConnection` returns `EditorInputConnection`, a `BaseInputConnection` subclass that does **not** use an `Editable` mirror. It implements `commitText`, `setComposingText`, `setComposingRegion`, `finishComposingText`, `deleteSurroundingText(InCodePoints)`, `getTextBefore/AfterCursor`, `getSelectedText`, `setSelection`, `sendKeyEvent`, `performContextMenuAction` (select all / cut / copy / paste), `replaceText` (API 34 autocorrect/grammar suggestions: finishes the composition, replaces the range as typing), `getExtractedText` (a ±2000-char window around the selection; with `GET_EXTRACTED_TEXT_MONITOR` the view pushes `updateExtractedText` after edits and when the selection leaves that window) and batch edits directly against the Rust document, using UTF-16 offsets end to end. The composing region is tracked in the view and underlined. After every change the view calls `InputMethodManager.updateSelection` with the selection and composing range so keyboards (Gboard, SwiftKey, Samsung) stay in sync. Composition updates are sent as `typing` edits, which the buffer coalesces into one undo step. Typing is grouped **per word**: a new undo step starts when a word character follows a non-word one, after a pause of more than 500 ms (`TYPING_PAUSE`), on a newline or a cursor move; composition updates merge regardless of pauses.
- **Input type:** `TYPE_CLASS_TEXT | TYPE_TEXT_FLAG_MULTI_LINE | TYPE_TEXT_FLAG_NO_SUGGESTIONS`, `IME_FLAG_NO_EXTRACT_UI | IME_FLAG_NO_FULLSCREEN`: code doesn't want autocorrect, and landscape must not switch to the full-screen extract UI.
- **Hardware keyboards:** `onKeyDown` handles arrows (with Shift to extend), Home/End, Page Up/Down, Tab, Enter (auto-indent), Backspace/Delete, Ctrl+Z/Y/A/C/X/V/S, and printable characters via `KeyEvent.unicodeChar`.
- **Symbols row:** a Compose row pinned above the keyboard (`imePadding`) with Tab, brackets, quotes, arrows, undo and redo, calling the view's public API.
- **CursorAnchorInfo:** `requestCursorUpdates` (`IMMEDIATE`/`MONITOR`, API 33 filter overload) gets the selection, the insertion marker, the composing text with per-character bounds (for CJK candidate windows), editor/handwriting bounds (API 33+) and visible line bounds (API 34+); while monitored it's re-sent after edits, selection changes, scrolls and resizes.
- **Accessibility (TalkBack):** the editor reports itself as an editable multi-line `EditText` named "<file>, editor", with its text (first 100k chars), selection and actions: set selection, move by character/word/line/paragraph (with extend), copy/cut/paste, set text. Edits and cursor moves send text-changed / selection-changed events, and moving to another line announces "Line N".

## Workbench UX: VS Code look and feel, phone-first

Ferride is its own engine, but it should **look and feel like VS Code / VSCodium** so people coming from VS Code feel at home. Every surface below uses VS Code's names, layout and defaults, adapted for touch.

### Layout

| Part | Expanded (tablet, landscape, DeX) | Compact (phone, portrait) |
|---|---|---|
| Activity Bar (Explorer, Search, Source Control, Languages, Settings) | left rail | bottom bar (hidden while the keyboard is up); Medium width uses the rail |
| Side Bar | docked, 280 dp | drawer over the editor |
| Editor group | tabs (preview tabs in italic, dirty dot, close button), breadcrumbs, editor | same; a "command center" title bar on top opens Quick Open |
| Panel (Problems, Output, Terminal) | docked bottom, 220 dp | bottom section, ~40% height |
| Status Bar | Ferrux status, branch, errors/warnings, Ln/Col, indentation, encoding, EOL, language mode, LSP status | the same, fewer items |
| Extra keys | — (hardware keyboard) | symbols row above the keyboard |

Width classes follow Material breakpoints (compact < 600 dp ≤ medium < 840 dp ≤ expanded). The "Languages" view is Ferride's equivalent of Extensions: one entry per language with its bundled grammar and the language server it will run in Ferrux.

### Commands, palette, keybindings

- Every action is a **command with a VS Code id** (`workbench.action.files.save`, `workbench.action.showCommands`, `editor.action.formatDocument`, …) in one `CommandRegistry`. The palette, keybindings, toolbar buttons and menus all execute commands by id.
- **Command Palette / Quick Open** with VS Code prefixes: no prefix = files (fuzzy), `>` = commands, `:` = go to line, `@` = symbols (stub until LSP/tree-sitter symbols land).
- **Keybinding contexts:** text-editing chords (Ctrl+C/V/X/A/Z/Y) carry VS Code's `when: editorTextFocus` and only fire while the editor view has focus, so they keep their normal meaning in the palette, search box and settings fields.
- **Keybindings** match VS Code's defaults for hardware keyboards (Ctrl+Shift+P, Ctrl+P, Ctrl+S, Ctrl+B, Ctrl+J, Ctrl+\`, Ctrl+G, Ctrl+Shift+E/F/G/X/M, Ctrl+W, Ctrl+PageUp/PageDown, Ctrl+Z/Y, Ctrl+=/-, …). `MainActivity.dispatchKeyEvent` routes chords to the registry before the focused view. User `keybindings.json` (VS Code format) is planned.

### Settings and themes

- **Settings editor** opens as an editor tab (gear icon) with a search box, a table of contents on wide screens (Commonly Used / Text Editor / Workbench / Files / Ferride), checkboxes, compact number fields and dropdowns, and an "Open Settings (JSON)" title action. UI changes are written into `settings.json` as **minimal JSONC edits** (comments, ordering and unknown keys are preserved); if the file doesn't parse, Ferride never overwrites it and opens it for fixing.
- `settings.json` with VS Code key names (`editor.fontSize`, `editor.tabSize`, `editor.insertSpaces`, `editor.wordWrap`, `editor.lineNumbers`, `editor.minimap.enabled`, `editor.guides.indentation`, `editor.renderLineHighlight`, `editor.bracketPairColorization.enabled`, `files.autoSave`, `workbench.colorTheme`, `window.autoDetectColorScheme`); unknown keys are preserved. A settings UI edits the same file.
- Built-in **Ferride Dark Modern / Light Modern** (our own colors in that style), following the system light/dark mode by default.
- **VS Code color themes** (`*-color-theme.json`) load as-is: `colors` map to `WorkbenchColors` by their VS Code ids. For `tokenColors`, every highlighted token carries the **TextMate scope stack** VS Code's grammar would most likely give it. The stack is the root scope (`source.rust`), any embedding (`meta.embedded.block.css source.css` inside HTML), then token scopes derived from the capture name, refined by the token text and syntax tree (`if` → `keyword.control`, `fn` → `keyword.other`, call vs definition, quotes as `punctuation.definition.string.begin`). Scopes nest like TextMate's: an escape inside a string, emphasis inside a heading. `ferride-theme` is a port of vscode-textmate's theme matching (trie by scope segments, specificity order, descendant and `>` child selectors, per-property inheritance down the stack, `fontStyle` italic/bold/underline/strikethrough). Spans carry an interned scope id; the app caches one style per id. Built-in themes keep their per-class colors and take only VS Code's Markdown font styles. Fidelity is measured against VS Code itself: `ferride-theme`'s `vscode_parity` test compares every sample, character by character, with vscode-textmate's output for Dracula, One Dark Pro and Night Owl. Drop files into `files/themes/` for now; an import UI comes later.

### Editor behaviors

Done now: current line highlight, indent guides, bracket pair colorization (bracket tokens and depths come from the tree-sitter tree in Rust, so brackets in strings/comments are ignored), line numbers, **word wrap** (`editor.wordWrap`; the default is on for compact/phone windows and off otherwise, continuation rows indented like the line, numbers only on the first visual row), thin scrollbars (horizontal when wrap is off), find/replace widget (case/word/regex, n of m, replace/replace all), diagnostics squiggles + Problems panel, VS Code-style copy/cut of the whole line without a selection, smart Home, auto-indent on Enter, unsaved-changes prompt on close.
Done in M1: selection handles and floating toolbar (#8).
Done: **minimap** (`editor.minimap.enabled`; default on for wide windows, off on phones): VS Code's scale-1 minimap (2 dp per line, 1 dp per column, colored runs, up to 120 columns) right of the text with a `minimapSlider.background` slider; rendered into a cached bitmap rebuilt when the text or the minimap's first line changes (throttled to 100 ms while typing); tap or drag it to scroll.
Done: **snippets** in VS Code's snippet JSON, parsed and expanded in Rust (`ferride-workspace`'s `snippets` module, exposed as `parse_snippets` / `expand_snippet`; offsets are UTF-16). The built-in files are `assets/snippets/<language>.json` (Rust, Python, JavaScript, TypeScript, Markdown); the user's own are `files/snippets/<language>.json`, which is private to the app, so they are installed with **Snippets: Import Snippets File…** (`ferride.snippets.import`): pick a VS Code snippets file, named after its language (`rust.json`, `rust.code-snippets`) or imported while a file of that language is active; it replaces that language's user snippets (the previous file stays beside it as `<language>.json.bak`) and the picker and the completion popup offer the new prefixes at once. A file that isn't a snippets file is refused and changes nothing. Typing a word that starts a snippet prefix opens the completion popup with the language's snippets (Trigger Suggest lists them all, and a language server's items share the same list); Enter or Tab expands the chosen one over the typed prefix, and **Snippets: Insert Snippet** (`editor.action.insertSnippet`) lists them in a quick pick. Supported syntax: tab stops, placeholders (nested), mirrors, choices, variables (`TM_FILENAME`, `TM_SELECTED_TEXT`, `CURRENT_YEAR`, `CLIPBOARD` (the foreground clipboard), `WORKSPACE_FOLDER` (the folder's path; unset for a storage-access-framework tree), `UUID`, …; a name VS Code doesn't define becomes an editable placeholder showing its name; `LINE_COMMENT` and the other comment variables are not filled in yet) and escapes. A snippet prefix may hold spaces or punctuation (`fenced codeblock`) and is typed and replaced whole. Bodies follow the line's indentation and `editor.insertSpaces`; after the insert the first stop is selected, Tab walks the stops to `$0` and Shift+Tab goes back to the previous one. Every stop is placed on the text the document really holds: the buffer converts the body's line endings to the file's (`\r\n`, `\r`, `\n`), and the editor maps the expanded offsets onto the stored text. The stops follow the edits (`SnippetSession`): a stop whose text was overwritten is skipped, repeated stops (`${1:name} = $1`) stay equal as the first is edited (a stop nested in a placeholder shows its canonical text in every copy, `${2:z} ${1:a${2:b}c} = $1` is `z azc = azc`; the caret stays with the stop being typed into when a mirror is empty and adjacent, `$1$1`), and a choice stop lists its options in the popup (Up/Down and Enter pick one, Tab keeps the shown one). Esc or moving out of the snippet ends the walk, and so does Format Document (its edits are positioned against the text before the batch, which a live mirror would move). Not done yet: variable transforms and `.code-snippets` files with a `scope`.
Planned: multi-cursor UI (the buffer already supports it), sticky scroll, code folding.

## Syntax highlighting

1. The document creates `Syntax::new(language, rope)` on open. The language comes from `LanguageId::detect`, like VS Code: well-known file names first (`.bashrc`, `PKGBUILD`, `Cargo.lock`, `.clang-format`), then the extension (`.h` is C++, as in VS Code), then a `#!` line (`#!/usr/bin/env -S python3` → Python). Ids are VS Code's language ids (`shellscript`, `typescriptreact`, …). **Change Language Mode** (`workbench.action.editor.changeLanguageMode`, also the status bar's language item) lists Auto Detect and every language by name with its id; Plain Text turns highlighting off.
2. Each edit returns `ByteEdit`s (start/old end/new end in bytes and rows/byte-columns); `Syntax::update` calls `Tree::edit` for each and reparses with the old tree, reading the rope chunk by chunk.
3. `line_spans(first..last)` runs a `QueryCursor` restricted to the visible byte range and flattens nested captures: **inner nodes win over outer ones; for the same node the later pattern wins**, so the generic patterns at the top of upstream queries are refined by specific ones below. Go's upstream query is written the other way round (generic patterns last, tree-sitter-highlight's first-match rule), so it is flagged `first_wins`. Capture names map to a small fixed set of `StyleKind`s; the app's theme picks colors.
4. Queries are upstream's where they work as-is. Ferride's own live in `crates/ferride-syntax/queries/<lang>/`: Kotlin (tree-sitter-kotlin-ng ships none), TOML (upstream relies on Neovim painting a whole `pair` over its key), plus small appended fixes for CSS (class/id selectors as attribute names like VS Code; `--custom` properties as variables) and SQL (upstream's number patterns use Lua `%d`).
5. **Golden tests:** every file in `crates/ferride-syntax/samples/` (one per language) is highlighted and compared with `tests/golden/<file>.golden`, which lists each line and its tokens with their class. `FERRIDE_BLESS=1 cargo test -p ferride-syntax --test golden` regenerates them after an intended change. The same samples are the app's per-language screenshots.
6. **Injections** (`injection.rs`) follow tree-sitter's `injections.scm` conventions (`@injection.content`, `@injection.language` or `#set! injection.language`, `injection.combined`, `injection.include-children`; named children such as Markdown's `> ` continuations are cut out of the content). Bundled: Markdown → its inline grammar (emphasis, code spans, links) in paragraphs and headings, fenced code by info string (` ```rs `, ` ```sh `, ` ```c++ `…), HTML blocks; HTML → `<script>` (JavaScript) and `<style>` (CSS); JavaScript/TypeScript → tagged templates (`` sql`…` ``, `` css`…` ``, `` html`…` ``); Rust → macro arguments. Injected trees are parsed lazily **for the highlighted range only** (one parser, included ranges over the rope, 20 ms budget per region), cached until the host tree changes, and nest up to 3 levels (HTML → script → `sql` template). The embedded language owns its region (host paint is reset first), except Markdown inline, which refines its host (a heading stays a heading with emphasis on top).
7. **Symbols** (`symbols.rs`, `queries/<lang>/symbols.scm`): one query per language, `@symbol.<LSP kind>` on the definition and `@name` on its name; symbols nest by containment, and when several patterns capture one node the later wins. They feed the Explorer's **OUTLINE** section, the breadcrumbs' symbol segments, **Go to Symbol in Editor** (`@`, Ctrl+Shift+O), **sticky scroll** (`editor.stickyScroll.enabled`, every multi-line symbol, up to 5 lines, drawn by the editor view through `StickyScroll`) and **Go to Symbol in Workspace** (`#`, Ctrl+T). Workspace symbols come from `ferride-workspace`'s `SymbolIndex`, which parses every file that has a grammar (≤ 512 KB, ≤ 5000 files), re-parses only files whose size or mtime changed, and refreshes at most every 5 s while typing. Golden outlines per sample live in `tests/golden/<file>.symbols`.
8. Next: folding ranges and indentation from tree-sitter.

**Grammar size.** Grammars are compiled C parse tables and are most of `libferride_ffi.so`; CI's "Native size report" step lists the `.so` per ABI, the APK and each grammar's arm64 objects. Parse tables are static data that the OS pages in on first use, so a grammar that's never opened costs disk/APK size but no RAM; queries are compiled lazily per language on first open.

## LSP

- Language servers run **inside Ferrux** (rust-analyzer, pyright/basedpyright, typescript-language-server, …). Ferride spawns them through the process host and gets a socketpair fd; `LspSession.connectFds(fd, fd, listener)` wraps it.
- Positions are UTF-16 (we advertise only `utf-16` in `general.positionEncodings`), matching both LSP's default and Android's strings.
- Text sync: **incremental** when the server supports it. With `Document.enableLspSync(true)` the buffer records every applied change (edits, multi-cursor typing, undo/redo) as a UTF-16 range in the text before it plus the new text; `LspSession.didChangeDocument(path, version, document)` drains them into one `didChange`, or sends the full text to servers that only do full sync.
- Cancellation: `completion`/`hover` take an `LspCancellation`; cancelling stops waiting at once (polled every 20 ms) and sends `$/cancelRequest`.
- Features in this round: initialize/shutdown, open/change/save/close, completion, hover, diagnostics and messages as events. Next: signature help, go to definition, references, rename, formatting, code actions, semantic tokens (merged over tree-sitter spans).

## Workspace, file tree and search

- A workspace is a folder path. Today the app uses app-private storage (`filesDir/projects`, seeded with a sample project); folders in Ferrux's `$HOME` come through the host (and its `DocumentsProvider`) once the Host API exists. SAF trees would need a mirror (VSCodroid's approach, which breaks `.git`); not planned for the MVP.
- The tree is loaded lazily, one directory per expand (`listDir`), dirs first, `.git` hidden.
- **Explorer actions** (VS Code ids): title actions New File… (`explorer.newFile`), New Folder… (`explorer.newFolder`), Refresh Explorer, Collapse Folders in Explorer (Codicons, always visible on touch); long press on a row opens VS Code's context menu (New File…, New Folder… for folders · Copy Path, Copy Relative Path · Rename…, Delete), drawn in the workbench window so it's in screenshots. Names are typed in an inline box in the tree with VS Code's validation messages (`inputValidation.*`); `a/b/c.txt` creates the folders. Delete asks "Are you sure you want to permanently delete …? This action is irreversible!" (no trash on Android) and closes editors under the path; rename moves open editors. File: Reveal Active File in Explorer View, Copy Path of Active File (Shift+Alt+C), Copy Relative Path of Active File.
- **Welcome page** (Help: Welcome, `workbench.action.showWelcomePage`), an editor tab like VS Code's Get Started: Start (New File…, Open Folder…, Clone Git Repository… once Source Control registers `git.clone`), Recent folders (local, system-picker and app projects; newest first, max 10; long press → Remove from Recently Opened; entries that can't be reopened are dropped with a message) and Help shortcuts with keycaps; two columns on wide screens. It opens at launch and after Open Folder per `workbench.startupEditor` (`welcomePage` default, `none`), toggled by "Show welcome page on startup".
- Icons: the Codicons font (`res/font/codicon.ttf`, CC BY 4.0, attributed in `NOTICE`), drawn with `CodiconIcon`.
- Quick open: gitignore-aware walk + fuzzy subsequence scoring (file-name and word-start bonuses).
- Text search: ripgrep's `grep-searcher`/`grep-regex` (literal or regex, case, whole word), binary files and ignored paths skipped, results capped, match ranges as UTF-16 columns. A newer query cancels the running one (`SearchCancellation`, checked between files and matching lines) and the workbench drops results from any older query that finishes late (generation counter).
- File watching (`notify`, inotify) is optional and off for now; the tree refreshes on demand. It's unreliable on FUSE shared storage anyway.

### Storage: where workspaces live

Decision (2026-11-08). Google Play's All files access policy (`MANAGE_EXTERNAL_STORAGE`) lists file managers, backup, antivirus and "document management" apps that justify why SAF is insufficient; code editors aren't named and the review outcome is uncertain, while the policy steers user-picked folders to the Storage Access Framework. The core therefore reads files through a **VFS** (`ferride_workspace::vfs::Vfs`: list / stat / read / write / create / rename / delete, watch to come) with three backends, all addressed by workspace-relative paths:

| Backend | What | Real path? | Text search, Git |
|---|---|---|---|
| `LocalVfs` | App-private `files/projects/` (default home of new, copied and cloned projects); in the **foss** build also any device folder once the user grants all-files access (the picked tree URI on `com.android.externalstorage.documents` is mapped to `/storage/...`) | yes | yes (ripgrep, gix) |
| `SafVfs` | A folder from the system picker (`ACTION_OPEN_DOCUMENT_TREE`, persisted grant), served by the Kotlin `SafDocumentTree` (`DocumentsContract`) through the UniFFI callback `SafTree` | no | no: Search and Source Control show "Copy into Ferride Projects", which copies the tree into `files/projects/<name>` and opens the copy |
| `FerruxVfs` | Ferrux's home, the intended "real" dev workspace | via Ferrux | yes, once Ferrux ships its file API (stub today: every call says it isn't available) |

- SAF is slow (each query is a Binder round trip), so a directory is listed with **one** `query()` and the core caches listings per directory; lookups walk the cache, mutations drop the affected entries, Explorer refresh drops a subtree. Quick Open on SAF walks the cached tree (capped at 20k files, skipping `node_modules`/`target`).
- Moves across folders aren't offered on SAF (providers differ); rename in place is.
- The same text rules apply on every backend (8 MiB limit, binary sniffing; UTF-16 with a BOM may contain NULs).
- **Encodings** (`ferride_workspace::encoding`): files open in their detected encoding (BOM → UTF-8/UTF-16; valid UTF-8; else a `chardetng` guess decoded with `encoding_rs`) and are saved in it again; the status bar shows it (VS Code's short label, e.g. "Windows 1252") and opens *Change File Encoding* → Reopen with Encoding / Save with Encoding (VS Code ids such as `windows1252`, `shiftjis`). Saving refuses characters the encoding can't represent instead of writing escapes; a lossy decode is reported.
- The last folder is remembered (`path:` or `saf:` + URI) and reopened on launch if its grant is still held.
- `File: Open Folder…` (`workbench.action.files.openFolder`) opens the picker in both flavors; in foss, `Ferride: Allow Access to All Files` opens the system setting, after which picked device folders open as local paths.

## Git

`ferride-scm` is built on **gix** and is path based: it works on a working tree on a real file system path (app-private projects, folders with all-files access, later Ferrux's home). System-picker (SAF) folders can't host a usable `.git`, so the Source Control view shows the "Copy into Ferride Projects" welcome (the VFS command `ferride.workspace.copyIntoProjects`); Git starts again whenever the workspace folder changes. Clones go into `files/projects/<name>` and "Would you like to open the cloned repository?" switches the workspace to it.

- **Repositories** are opened *isolated*: only `.git/config` counts (no `~/.gitconfig`, `/etc/gitconfig` or `GIT_*` variables), so behaviour doesn't depend on the device. The commit identity comes from the `git.user.name` / `git.user.email` settings, else the repository's `user.name` / `user.email`; without either, commit fails with VS Code's "Make sure you configure your user.name and user.email in git."
- **Status** = `git status -uall` without renames: `HEAD`↔index ("Staged Changes"), index↔working tree plus untracked files ("Changes"), unmerged paths ("Merge Changes"). Letters and tooltips are VS Code's (`M`, `A`, `D`, `U`, `T`, `!`, "Index Modified", "Conflict: Both Modified", …).
- **Diffs** use gix's imara-diff (histogram, line post-processing) with a word diff inside replaced blocks; ranges cross the FFI as UTF-16 columns. Gutter decorations compare the editor text with the *index* version, like VS Code's quick diff. Hunk staging applies selected hunks to the index text (or reverts them in the working tree) and is verified against `git` in tests.
- **Index writes** go through `gix-index`; trees are built from the index with gix's tree editor; commits and ref updates write reflogs like git (`commit (initial): …`, `checkout: moving from a to b`).
- **Checkout / fast-forward** update only the paths that differ between the two trees and refuse (git's "Your local changes … would be overwritten by checkout") when one of them has local changes; unrelated local changes are carried over.
- **Network:** HTTPS through gix's reqwest transport with rustls and the `ring` provider (no aws-lc / cmake in the NDK build). Roots come from Android's system store (`/apex/com.android.conscrypt/cacerts`, `/system/etc/security/cacerts`), falling back to Mozilla's (`webpki-roots`). Credentials are asked from the app (`CredentialProvider`) on 401, never sent over plain `http://`, never logged, and stripped from URLs in error messages. Clone and fetch are gix's; **push is ours** (gix has no push yet): ref advertisement from `git-receive-pack`, a non-thin pack of the new commits' objects built with `gix-pack`, `report-status` parsing. Pull is `fetch` + fast-forward only. Progress is polled from gix's progress tree; cancellation is an `AtomicBool`.
- **Source Control view** (Kotlin `dev.ferride.scm` + `ui/SourceControlView.kt`): VS Code's layout and wording: commit message box (`Message (Ctrl+Enter to commit on "main")`), Commit / Sync Changes / Publish Branch button, "Merge Changes" / "Staged Changes" / "Changes" with inline Open File, Stage (+), Unstage (−) and Discard (↶) actions and the decoration letter in `gitDecoration.*` colors, title actions (Commit, Refresh, More Actions). The Activity Bar icon carries the change-count badge (`activityBarBadge.*`); the status bar shows the branch (`main*+`, opens "Select a branch or tag to checkout") and the sync item (`1↓ 2↑`, or the cloud to publish). Git commands use VS Code's ids (`git.commit`, `git.checkout`, `git.clone`, …) and run on the IO dispatcher through `ScmRepo` (`RustScmRepo` / `FakeScmRepo`). Discard asks VS Code's confirmations; smart commit asks "There are no staged changes to commit." unless `git.enableSmartCommit`; a missing identity asks for `git.user.name` / `git.user.email` and saves them in settings.json. Credentials are asked in a "Sign in" dialog (username + personal access token) while the network call waits on its IO thread, and stored per host encrypted with an Android Keystore AES-GCM key. Icons are VS Code's Codicons (CC BY 4.0, see NOTICE).
- **Tests** run against temp repositories and cross-check with the `git` CLI (`status --porcelain`, `show :path`, `fsck --strict`), including clone/push/pull through `file://` and through a local smart-HTTP server (`git http-backend`) that requires a token.

## Terminal and the Ferrux host

- **Rust side:** `ferride_host::ProcessHost` (`status`, `spawn(SpawnSpec { argv, env, cwd, pty })` → `HostProcess { take_io, resize, kill, wait }`). The app currently uses `UnavailableHost`, so `ferruxStatus()` reports `NotInstalled` and the terminal panel says **"Requires Ferrux"**.
- **Kotlin side:** `FerruxConnector` will bind Ferrux's host service (`<queries>` + `bindService`, permission `signature|knownSigner`, caller-UID checks on the Ferrux side), call `spawn`, receive `ParcelFileDescriptor`s, and pass raw fds (`detachFd()`) into Rust. The PTY master stays in Ferrux; Ferride gets a socketpair plus `resize()` over Binder (RESEARCH.md §5, §10).
- **Emulator:** reuse Ferrux's `ferrux-term` crate (git dependency) for VT parsing and the screen model, rendered by a Kotlin `TerminalView` like the editor view. Shared sessions (`ferrux attach`) let a shell started in Ferrux show up in Ferride and vice versa.
- **Phantom-process budget:** language servers and shells count against Android's 32-process limit shared by both apps; Ferride starts servers lazily and stops idle ones.

## Build

- `cargo test`, `cargo clippy --all-targets -- -D warnings`, `cargo fmt --check` on Linux.
- Android: Gradle task `cargoNdkBuild` runs `cargo ndk -t arm64-v8a -t x86_64 build --release -p ferride-ffi` into a build directory registered as generated `jniLibs`; `uniffiBindgen` builds the host `uniffi-bindgen` and generates Kotlin from the arm64 `.so` (library mode) into a generated source dir. Both are wired through the AGP Variant API, so `assemblePlayDebug` / `assembleFossDebug` trigger them.
- Product flavors (dimension `distribution`): **`play`** (Google Play) and **`foss`** (F-Droid, GitHub releases; adds `MANAGE_EXTERNAL_STORAGE`, see Storage). `BuildConfig.ALL_FILES_ACCESS` tells them apart. CI builds both; unit tests, screenshots and the emulator run use `play`.
- Toolchains are pinned: Rust in `rust-toolchain.toml`, NDK r30 (`30.0.16248370`) in CI, third-party actions by commit SHA; cargo runs with `--locked`.
- 16 KB page alignment: NDK r28+ links with 16 KB max page size by default; CI checks `zipalign -c -P 16`. Native libraries stay uncompressed and page-aligned in the APK (mmapped in place).
- **Release size:** the Rust release profile is tuned for size (`lto = "fat"`, `codegen-units = 1`, `strip = "symbols"`); UniFFI bindings are generated from the unstripped host build. Release builds run R8 (minify + resource shrinking; JNA and the UniFFI bindings are kept whole, see `proguard-rules.pro`), and CI smoke-tests the minified release build on the emulator (launch, native core loaded, Quick Open, Command Palette, Change Language Mode). `assemble*Release` produces one APK per ABI (arm64-v8a, x86_64) for GitHub releases; Play gets per-ABI APKs from the App Bundle. CI's "Release size report" lists the per-ABI release APKs (native library vs dex), the bundletool download estimate for an arm64 phone, and each grammar's share.
- Heavy builds run in GitHub Actions (see `.github/workflows/ci.yml`); local work is limited to fmt/clippy/tests of single crates.
- **Screenshots:** Robolectric + Roborazzi render the main screens on the JVM with the fake backend (phone and tablet, light and dark); an emulator job installs the real APK, opens the sample file and captures it. JVM tests can also use the **real Rust core**: the Gradle task `cargoHostBuild` builds `libferride_ffi` for the build machine and the unit tests load it through JNA (`jna.library.path`), so the per-language screenshots (`lang_<id>_dark`, `lang_<id>_night_owl`) show actual tree-sitter highlighting. On pull requests CI pushes the PNGs to the `ci-screenshots` branch and keeps one PR comment with a light/dark table up to date.

## MVP milestones

| # | Milestone | Scope | Exit criteria |
|---|---|---|---|
| **M0** | Skeleton (this round) | Rust core crates with tests; UniFFI; VS Code-style workbench shell (Activity Bar, Side Bar, tabs, breadcrumbs, Panel, Status Bar), command registry + palette + keybindings, settings.json, Dark/Light Modern + VS Code theme loading; `CodeEditorView` with highlighting and IME; symbols row; workspace search; terminal placeholder; CI building the APK with screenshots on PRs | APK installs; open/edit/save a file with highlighting and undo on a device; IME matrix recorded (Gboard, SwiftKey, Samsung) |
| **M1** | Editing polish | Selection handles + floating toolbar, CursorAnchorInfo, find/replace widget, bracket matching, auto-close pairs, indentation from tree-sitter, word wrap, pinch zoom, `keybindings.json`, theme import UI, sticky scroll, folding, more grammars | Comfortable one-handed editing of a 5k-line file at 60 fps on a mid-range phone |
| **M2** | Ferrux Host API v1 | Agree `ferrux-host-proto` with Ferrux; `FerruxConnector` + `FerruxHost`; pairing/permission UX; open folders in Ferrux `$HOME` | Ferride lists and edits files in Ferrux's home; `ferruxStatus()` = Ready |
| **M3** | Terminal | `ferrux-term` integration, `TerminalView`, PTY via host, multiple sessions, attach to Ferrux sessions, extra-keys for the terminal | Run `cargo build`/`python` in the panel; sessions survive app switches |
| **M4** | LSP on device | Server registry (per language, command in Ferrux), lazy start/stop, diagnostics in gutter and squiggles, completion popup, hover, go to definition, rename, formatting, incremental sync | rust-analyzer, pyright and typescript-language-server usable on a 6 GB phone |
| **M5** | Git | `ferride-scm` (gix): status, diff gutter, stage/commit, branches; push/pull | Daily commit workflow without leaving the app |
| **M6** | Release 0.1 | Crash/ANR hardening, state restore, accessibility pass, split editors on tablets/foldables/DeX, snippets (VS Code JSON), minimap, multi-cursor UI, reproducible signed builds, F-Droid + GitHub, Play listing | Public 0.1 |

## Non-goals (for now)

VS Code extension compatibility, a plugin system (revisit with WASM later), debugging (DAP is possible after M4), remote/SSH workspaces.
