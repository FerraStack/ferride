<div align="center">

<img src="branding/icon/icon-512.png" width="128" alt="Ferride logo">

# Ferride

**A VS Code-style code editor built for Android phones and tablets.**

[![Latest release](https://img.shields.io/github/v/release/FerraStack/ferride)](https://github.com/FerraStack/ferride/releases/latest)
[![License](https://img.shields.io/github/license/FerraStack/ferride)](LICENSE)
[![CI](https://github.com/FerraStack/ferride/actions/workflows/ci.yml/badge.svg)](https://github.com/FerraStack/ferride/actions/workflows/ci.yml)

<a href="https://github.com/FerraStack/ferride/releases/latest"><img src="https://img.shields.io/badge/Download-latest%20APK-FF5A2B?style=for-the-badge&logo=android&logoColor=white" height="48" alt="Download the latest APK"></a>

Android 11 or newer · arm64-v8a or x86_64 · free and open source (Apache-2.0)

<img src="docs/screenshots/editor-dark.png" width="200" alt="Editing Rust in the dark theme">
<img src="docs/screenshots/editor-light.png" width="200" alt="Editing Rust in the light theme">
<img src="docs/screenshots/explorer-dark.png" width="200" alt="The file explorer">
<img src="docs/screenshots/source-control-dark.png" width="200" alt="Source control with staged and unstaged changes">

<img src="docs/screenshots/tablet-split-light.png" width="820" alt="Two editors side by side on a tablet">

<sub>Screenshots from our Android UI tests with sample projects. See <a href="docs/LOCAL-CODING.md">local coding on the Android emulator</a>.</sub>

</div>

## Download

### ⬇️ [Get the latest release](https://github.com/FerraStack/ferride/releases/latest)

**On a phone, download `ferride-foss-arm64-v8a-<version>.apk`** (the arm64-v8a build). Android 11 or newer.

| File | For |
|---|---|
| `ferride-foss-arm64-v8a-<version>.apk` | **Phones and tablets**, with optional all-files access (recommended) |
| `ferride-play-arm64-v8a-<version>.apk` | Phones and tablets, folders through the system picker and app-private storage only |
| `ferride-foss-x86_64-<version>.apk`, `ferride-play-x86_64-<version>.apk` | x86_64: emulators and Chromebooks, not phones |
| `ferride-play-<version>.aab` | App-store bundle; **not installable** on a device |
| `SHA256SUMS` | Checksums, see [Verify your download](#verify-your-download) |

### Install

1. On your phone, open the [latest release](https://github.com/FerraStack/ferride/releases/latest) and download `ferride-foss-arm64-v8a-<version>.apk`.
2. Open the downloaded file. If Android asks, allow your browser or file manager to
   **install unknown apps**, then go back.
3. Tap **Install**, then **Open**.

For the terminal and language servers, also install
[Ferrux](https://github.com/FerraStack/ferrux/releases/latest). The two GitHub builds
need Android 12 or newer to connect to each other. To chat with a model
on your phone, enable **Settings → Ferride** in [Lomio](https://github.com/FerraStack/lomio/releases/latest).
Both companions are optional. See [local chat, extensions and language server setup](docs/LOCAL-CODING.md).

### Update

To update, install the new APK over the old one. If Android says the package conflicts with an
existing one, you have a non-release (development) build installed — uninstall it first; in-app
data is lost.

### Verify your download

Each release carries a `SHA256SUMS` file next to the APK. With both in one folder:

```sh
sha256sum --check --ignore-missing SHA256SUMS
```

To check who signed it, run `apksigner verify --print-certs` on the APK (from the Android SDK
build tools). The certificate SHA-256 digest of the current release is:

```
7074323ff60a47bb09a92ecfba9108d2930e2e3b648e450627583872659347b6
```

## Features

- **Phone layout** keeps the filename, Undo and Redo visible while you type. Tap the filename or the files icon for open editors and **Back to Last Edit**. Choose `auto`, `focus`, `tabs` or `classic` in Settings → Phone Layout.
- **Quick fix** opens from a problem or the lightbulb at the cursor. Review a suggested local spelling correction or a single text edit from the active language server, then tap **Apply fix**. One Undo reverses it. Server commands, multi-file changes and compound edits are excluded.
- **Source Control** shows a modified text file's diff. Use **Stage change** or **Unstage change** to move one hunk at a time. Save any pending edits to that file first.
- **Local Chat** uses a model in Lomio. Ask about selected code, review a highlighted replacement or insert a block at the cursor. Apply and undo in the editor. You can link a single conversation to continue in either app.
- **Extensions** (Ctrl+Shift+X) searches Open VSX and imports local VSIX packages. Preview a theme or snippet pack, check its license, then install, disable or remove it.
- **Explain** previews the selected code before opening an editable draft in [Lomio](https://github.com/FerraStack/lomio). Confirm the handoff, then send the draft from Lomio when ready.
- **Editor & syntax highlighting**: `ropey` buffer with coalesced undo/redo, UTF-16/char/byte offset conversions, custom Android editor view with gutter, sticky scroll, indent guides, bracket pair colors, selection handles/toolbar, composing-text IME support, and a touch symbols row. Incremental tree-sitter highlighting across 17 languages (Rust, Python, JavaScript/JSX, TypeScript/TSX, JSON, Markdown, C, C++, Go, Java, Kotlin, HTML, CSS, YAML, TOML, Shell Script, SQL) with automatic language detection.
- **LSP via Ferrux**: Live language server integration over Ferrux pipes (`ferride-lsp`) supporting diagnostics (inline squiggles + Problems panel), quick fixes, completions, hover cards, document formatting, go-to-definition (F12), references (Shift+F12), navigation back (Alt+Left), server restart, and per-language status in the Languages sidebar.
- **Go to Symbol** uses the bundled syntax trees. Type `@` in Quick Open to search the file or `#` to search the project, even without a language server.
- **Terminal** opens a shell in the bottom panel through [Ferrux](https://github.com/FerraStack/ferrux). Open a project inside Ferrux Home to save commands for the folder, review and paste a line, or jump from compiler output to a source file.
- **Git / Source Control**: Native Git engine (`ferride-scm` on `gix`) with status, inline diffs, staging/unstaging, commits, branch switching/creation, and clone/pull/push with Android Keystore-backed credentials.
- **Search & navigation**: Ripgrep-powered workspace text search, file and line shortcuts like `src/main.rs:12:4`, fuzzy Quick Open (`Ctrl+P`), Command Palette (`>`, `:`, `@`, `#`), in-editor Find & Replace widget, and symbol outline.
- **Workspaces, encodings & themes**: App-private projects, SAF folder picker, optional all-files access (`foss`), Ferrux `$HOME`, configurable file encodings (UTF-8, UTF-16, Latin-1, Windows-125x, etc.) and line endings (LF/CRLF), `settings.json`, automatic Ember and Dawn themes, Dark/Light Modern, and VS Code color theme loading.
- **Split editor**: two files side by side on wide screens (`Ctrl+\`), usable with TalkBack.
- **Markdown preview**: in its own tab or to the side, rendered natively (no WebView, no scripts).
- **Snippets**: VS Code snippet format with tab stops, and import of your own snippet file.

## Why not just VS Code?

Running real VS Code on Android works (see [VSCodroid](https://github.com/rmyndharis/VSCodroid)), but it means a ~200 MB APK, 400–700 MB of RAM, a WebView workbench that wasn't designed for touch, and rebasing dozens of patches every few weeks. Ferride takes the opposite trade: a small native app (tens of MB) designed for thumbs and soft keyboards, that *looks* like VS Code so it's instantly familiar. Ferride imports static VS Code themes and snippets. Executable extensions require an extension host that Ferride does not include. Language features come from LSP servers. The full reasoning is in [docs/RESEARCH.md](docs/RESEARCH.md) ("Decision update").

## About

**A code editor for Android that feels like VS Code, built for phones.** Ferride has its own engine, a **Rust core** (rope buffer, tree-sitter highlighting, LSP client, ripgrep-powered search, `gix` Git support), and a native **Kotlin + Jetpack Compose** UI laid out like VS Code: Activity Bar, Side Bar, tabs, Panel, Status Bar, Command Palette, VS Code command ids, keybindings, `settings.json` keys and color themes. Terminals and language servers run in **[Ferrux](https://github.com/FerraStack/ferrux)**, FerraStack's Linux environment for Android.

Ferride is part of [FerraStack](https://github.com/FerraStack). It uses Ferrux for terminals and project tools and Lomio for on-device model inference.

## Architecture

```
Kotlin/Compose workbench ── CodeEditorView (+ InputConnection)
        │ UniFFI (JNA)
ferride-ffi ─┬─ ferride-buffer     rope, edits, undo, selections, offsets, encodings
             ├─ ferride-syntax     tree-sitter, incremental parse, viewport highlights
             ├─ ferride-workspace  file tree (local / SAF / Ferrux), fuzzy find, ripgrep search
             ├─ ferride-lsp        JSON-RPC/LSP client over Ferrux process streams
             ├─ ferride-scm        git on gix: status, diff, stage, commit, branches, clone/pull/push
             └─ ferride-host       ProcessHost / Terminal / Ferrux API v1 bridge
                     │ AIDL + file descriptors
                   Ferrux: shells, PTYs, language servers, toolchains
```

Details, threading, IME design and milestones: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Building

GitHub Actions builds the APK and posts screenshots on each PR.
Use the compiler and Android targets in [rust-toolchain.toml](rust-toolchain.toml)
for native builds. The release checks exercise both ARM64 and x86_64.

The Android build resolves `dev.ferrux:terminal-view` and `dev.ferrux:ferrux-client`
from GitHub Packages using `gpr.user` and `gpr.key` in your user Gradle properties.
See [Ferrux library setup](https://github.com/FerraStack/ferrux/blob/main/docs/REUSE.md#consuming-the-packages)
for read access and the local Maven alternative. Keep credentials out of the project.
For a local build, use the Ferrux revision in [the FFI manifest](crates/ferride-ffi/Cargo.toml)
and set `-Pferrux.publishVersion` to the Ferrux version in
[the Android version catalog](android/gradle/libs.versions.toml). The terminal widget
and its native methods must match.

**Rust core** (any Linux/macOS with Rust 1.88+):

```sh
cargo fmt --check
cargo clippy --all-targets -- -D warnings
cargo test
```

**Android app** needs JDK 17–25 (Gradle 9.8 doesn't run on JDK 26+; JDK 21 or 25 recommended), the Android SDK (platform 37), an NDK r28+ (16 KB page alignment), Rust Android targets and `cargo-ndk`:

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk
export ANDROID_HOME=~/Android/Sdk
export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/<version>
export JAVA_HOME=/path/to/jdk-21   # if your default JDK is newer than 25
cd android
./gradlew assemblePlayDebug        # runs cargo ndk + uniffi-bindgen first (assembleFossDebug for the foss build)
./gradlew testPlayDebugUnitTest -Proborazzi.test.record=true   # unit + screenshot tests
```

Gradle builds `libferride_ffi.so` for `arm64-v8a` and `x86_64` with `cargoNdkBuild`. `uniffiBindgen` reads the native host build to generate Kotlin bindings. Each app variant runs both tasks.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) and the [Apache-2.0 license](LICENSE).
**Welcome → Credits and Licenses** includes the [attributions](NOTICE), font terms
and a searchable list of Rust packages with versioned source links. Licenses for
downloaded themes and snippets are in **Extensions → Installed**.
