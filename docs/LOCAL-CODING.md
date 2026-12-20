# Local coding on Android

The editor, highlighting and user snippets work on their own. Install the companion
apps from the same distribution on the same Android profile for the features below.

## A first local edit

1. Open [Lomio](https://github.com/FerraStack/lomio/releases/latest) and add a GGUF model.
   A small **Models → For coding** download is enough for a short test. To reuse
   a model from PocketPal, see [moving models](https://github.com/FerraStack/lomio#moving-models-from-pocketpal-ai).
2. Turn on **Settings → Ferride** in Lomio. You can leave the HTTP API off.
3. Open a source file in Ferride. Select a function, then tap the chat bubble or run
   **Open Local Chat**. Pick a model in the header. Loading another model also
   changes the active model in Lomio.
4. Use **Ask** for an explanation. For a change, choose **Edit** and describe the result.
   For example, select a short function and ask “Handle an empty list by returning zero.”
5. Read **Review changes** and tap **Apply change** to insert at the cursor or replace
   the selection. Undo reverses it in one step. Save the file when satisfied.

### What the model sees

Check the attachment label above the composer. Tap it to inspect or remove selected
text, attach a different selection or choose **Attach current file**. A cursor by
itself supplies the insertion point and edit language. A file or selection can contain
up to 12,000 UTF-16 units. Ferride sends the prompt and conversation to the verified
Lomio app when you tap **Send locally**. It does not index the project, run commands,
apply patches or save files in the background. Model context length can be smaller
than the transfer limit.

For review, the answer must contain one complete fenced code block. If the reply
was cut short, try a smaller change. If the tab or document changed, attach the
text again. Always review generated code before running it.

### Continuing in Lomio

An unlinked chat lives in memory for the current workspace. A process restart or
workspace switch can clear it. To keep a conversation, use **Chat options → Link to
Lomio…** and confirm. This saves the messages, including attached source text, in
Lomio and adds future completed turns to that conversation. When you return to
the editor, a fully saved linked chat checks for new messages. You can also use
**Refresh linked chat** or **Resume linked chat** after a restart. If both sides
changed, choose **Save as a copy** to keep both versions. **Stop saving to Lomio**
keeps subsequent turns in the editor. Previous messages stay in Lomio.

Only the latest linked chat can be resumed. The bridge accepts up to 48 text
messages and 64,000 UTF-16 units in total, reserving space for a reply. It excludes
photos, other attachments and hidden reasoning. Turning access off in Lomio
removes the association and leaves the saved chat in Lomio. **Explain** also
works as a separate one-way handoff to an unsent draft.

## Extensions

Choose **Browse Extensions** on Welcome, **Show Extensions** in the command palette
or **Ctrl+Shift+X**. Start with a featured theme or switch to **Snippets**. The
featured list is bundled metadata. Searching contacts [Open VSX](https://open-vsx.org/)
with your query. **Preview** fetches the selected version, checks its published
SHA-256 and shows its contents before installation. A digest checks file integrity
and does not establish who wrote the extension.

- Choose **Browse snippets** to search the pack by name, prefix or language and
  inspect the raw template before installation.
- Use **Install**, then **Installed → Use** for a theme. For snippets, type a prefix
  in a matching file or run **Insert Snippet**. With a cursor and no selection,
  you can also insert straight from an installed template in a matching language.
- **Import VSIX** opens the Android file picker. Check the source of a local package.
  The publisher is unverified. A replacement requires confirmation.
- From **Installed** you can disable or uninstall a pack, inspect its license
  and return to your own themes and snippets.

Ferride reads compatible JSON color themes and snippets, including theme files
that reference other files inside the same archive. Packages with JavaScript
entry points, extension hosts, debuggers and executable language features are
unsupported. The download limit is 8 MiB. Other limits apply to expanded JSON.
An Open VSX search result can require features unavailable on Android. Extension
snippets have no access to the clipboard.

## Language servers

For the GitHub builds, the Ferrux connection requires **Android 12 or later**.
Android 11 only grants the service permission to an app with the same signing
key. See [Ferrux service permissions](https://github.com/FerraStack/ferrux/blob/main/docs/API.md).
Use trusted workspaces. A language server can run build scripts from a project.
Turn LSP off in Settings before opening an untrusted project.

1. Install [Ferrux](https://github.com/FerraStack/ferrux/releases/latest), open it and
   complete setup. Install a trusted server in its terminal. For a tested starting
   point, run the following commands in Ferrux.

   ```sh
   pkg update
   pkg install python python-pip
   python -m pip install --only-binary=:all: jedi-language-server==0.47.0
   ```

2. In Ferride run **Open Ferrux Home**. In Explorer, long-press the directory
   containing your project and choose **Open as Project**. This sets the root
   for language servers and new terminals. Open a Python file from there.
   Keeping the project in Ferrux lets the server read sibling files. Android
   can restrict project-wide analysis for files outside Ferrux.
3. Select **Show Languages**. The current language is listed first. Wait for
   **ready**, place the cursor on a symbol and run **Show Hover**. Check the
   Problems panel for diagnostics.
   Tap **Definition** or **References** on the hover card, or use **View** →
   **Go to Definition** (F12) or **Find All References** (Shift+F12).
   If several files match, filter the results by path and select a line.
   **Go Back** (Alt+Left) returns to the previous selection in an unchanged file.
   Only locations inside the current project can be opened. Available actions
   depend on the server. To use a location from a build log directly, press
   **Ctrl+G** and type a line number or a line and column, for example
   **12:4**. Both start at one. Columns use UTF-16 units, like the editor's
   language server results. **Go Back** returns to the previous selection.
4. Use **Configure** for the launch error, available commands and runtime notes.
   **Try defaults in order** tries the next candidate if startup fails. **Use**
   pins a particular executable. Enter one literal argument per line. Saving can
   start the program for open files. For Python and Node-based servers you can
   copy a setup command, review it and paste it into the terminal. Ferride never
   runs an installation automatically. Use **Restart** after installing a missing tool.

The equivalent setting for a custom command is

```json
{
  "ferride.lsp.enabled": true,
  "ferride.lsp.servers": {
    "python": ["jedi-language-server"]
  }
}
```

### Terminal commands and build errors

In a project opened through Ferrux, choose **View → Terminal Tools** or search
for **Terminal Tools** in the command palette. Save up to 16 single-line commands
for that folder. The list is stored in Ferride's private, non-backed-up files.
Keep passwords and access tokens out of it. Tap a saved line to review it, then
choose **Paste into terminal**. Check the active program and working directory
before pasting. In a shell, press Enter yourself to run the command. Changing
folders leaves the old session alive and disables pasting into that session.

The sheet also lists common file locations from visible terminal output, such as
error lines from a compiler and Python tracebacks. Tap a location to open the
source. Relative paths are interpreted from the project root. For older output
or paths broken across terminal lines, type **src/main.rs:12:4** in **Go to File**
(Ctrl+P), choose the matching file, then use **Go Back** to return. A missing
column defaults to 1. Some compilers count byte offsets, which can differ from
the editor's UTF-16 columns.

### Which tools are needed?

| Files | Server command in Ferrux |
| --- | --- |
| Python | `basedpyright-langserver --stdio`, `pyright-langserver --stdio`, `pylsp` or `jedi-language-server` |
| JavaScript, TypeScript, TSX | `typescript-language-server --stdio` or `vtsls --stdio`, with TypeScript |
| HTML, CSS, JSON | `vscode-html-language-server --stdio`, `vscode-css-language-server --stdio`, `vscode-json-language-server --stdio` |
| YAML, Shell Script | `yaml-language-server --stdio`, `bash-language-server start` |
| C, C++ | `clangd` |
| Go, Rust | `gopls`, `rust-analyzer` |
| Java, Kotlin | `jdtls`, `kotlin-language-server` and compatible JDKs |
| Markdown, SQL, TOML | `marksman server`, `sqls`, `taplo lsp stdio` |

Servers must run on the device and speak LSP over standard input and output.
Install them separately. A desktop Linux binary can need a different CPU or C
library. The Node-based commands require a working Node.js runtime. Package
availability varies with the Ferrux repository. The December 10, 2026 snapshot
includes Python and pip. It does not include Node.js or npm. Check both with
`node -v` and `npm -v` before using an npm command. Check **Toggle Output** if a
server exits. Features such as formatting and code actions vary by server.

The [compatibility suite](../crates/ferride-lsp/tests/servers.json) covers each
built-in language and alternative command with a real process on Linux. Optional
Android checks exercise the Ferrux package, permissions, pipes and interface
separately. A passing host check does not imply an Android package exists.
