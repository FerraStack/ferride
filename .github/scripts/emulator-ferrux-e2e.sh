#!/usr/bin/env bash
# Cross-app E2E test with the debug Ferride (dev.ferride.debug) and a Ferrux
# installed as dev.ferrux (CONTRIBUTING.md, "Debug builds") on the emulator: verifies Ferrux API permission grant (knownSigner/signature),
# live LSP over Ferrux pipes (diagnostics, quick fix, completion, hover, formatting, save),
# live Terminal PTY execution in Ferrux, and Open Ferrux Home file tree.
# Usage: emulator-ferrux-e2e.sh <ferride-apk> <ferrux-apk> <out-dir>
set -euo pipefail

FERRIDE_APK="${1:?usage: emulator-ferrux-e2e.sh <ferride-apk> <ferrux-apk> <out-dir>}"
FERRUX_APK="${2:?usage: emulator-ferrux-e2e.sh <ferride-apk> <ferrux-apk> <out-dir>}"
OUT="${3:?usage: emulator-ferrux-e2e.sh <ferride-apk> <ferrux-apk> <out-dir>}"
mkdir -p "$OUT"

FERRIDE=dev.ferride.debug
FERRUX=dev.ferrux

log() { echo "== e2e: $*"; }
fail() {
  echo "::error::Ferrux E2E: $1" >&2
  adb exec-out screencap -p > "$OUT/e2e_failure.png" || true
  ui_dump > "$OUT/e2e_failure.xml" || true
  adb logcat -d -t 600 > "$OUT/e2e_logcat.txt" || true
  exit 1
}
alive() {
  adb shell pidof "$FERRIDE" >/dev/null || fail "Ferride crashed during: $1"
}

ui_dump() {
  for _ in 1 2 3 4 5; do
    adb shell rm -f /sdcard/e2e-ui.xml >/dev/null 2>&1 || true
    adb shell uiautomator dump /sdcard/e2e-ui.xml >/dev/null 2>&1 || true
    if adb shell cat /sdcard/e2e-ui.xml 2>/dev/null | grep -q '<hierarchy'; then
      adb shell cat /sdcard/e2e-ui.xml
      return 0
    fi
    sleep 1
  done
}

center_of() {
  grep -o "text=\"$1\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" | head -1 |
    sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' |
    awk '{ print int(($1 + $3) / 2), int(($2 + $4) / 2) }'
}

center_of_desc() {
  grep -o "content-desc=\"$1\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" | head -1 |
    sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' |
    awk '{ print int(($1 + $3) / 2), int(($2 + $4) / 2) }'
}

dismiss_system_dialogs() {
  local dump
  dump="$(ui_dump || true)"
  if grep -q "isn't responding" <<<"$dump"; then
    log "dismissing system ANR dialog"
    read -r wx wy < <(center_of "Wait" <<<"$dump") && adb shell input tap "$wx" "$wy"
    sleep 2
  fi
}

# On a compact window the status bar is replaced by the status panel button: its description starts with "Status panel"
# and then the diagnostic counts. The open file's language is a tile in the panel's sheet, so open the sheet, check the
# text, and close it again with Back.
expect_language_in_panel() {
  local want="$1" desc="$2" xy x y tile
  # The panel's tile for the language merges its title and subtitle: its description is exactly "<Language>, Language".
  # Matching that, not the bare word, means the editor's text or a branch name cannot pass for the tile.
  tile="content-desc=\"$want, Language\""
  xy="$(ui_dump | center_of_desc 'Status panel[^"]*')" || true
  [ -n "$xy" ] || fail "no status panel button on screen ($desc)"
  read -r x y <<< "$xy"
  adb shell input tap "$x" "$y"
  sleep 2
  expect_text "$tile" "$desc"
  adb shell input keyevent 4
  expect_no_text "$tile" "the language tile is gone after Back ($desc)"
}

expect_text() {
  local want="$1" desc="$2" i found=0 dump
  for i in $(seq 1 15); do
    dismiss_system_dialogs
    dump="$(ui_dump || true)"
    if grep -Fq -- "$want" <<< "$dump"; then
      found=1
      break
    fi
    sleep 1
  done
  if [ "$found" -eq 0 ]; then
    fail "expected \"$want\" on screen ($desc)"
  fi
}

expect_no_text() {
  local unwanted="$1" desc="$2" i found=1 dump
  for i in $(seq 1 15); do
    dump="$(ui_dump || true)"
    if [[ "$dump" == *'<hierarchy'* ]] && ! grep -Fq -- "$unwanted" <<< "$dump"; then
      found=0
      break
    fi
    sleep 1
  done
  if [ "$found" -ne 0 ]; then
    fail "did not expect \"$unwanted\" on screen ($desc)"
  fi
}

# The Command Palette is open in Commands mode: its placeholder, or a command only it lists. Not "Open Folder": the Welcome
# page shows that text too, and the palette was then taken to be open when it was not.
palette_in_commands_mode() {
  grep -Eq "Search commands|Focus Problems|Change File Encoding|Change Language Mode" <<<"$1"
}

run_palette_command() {
  local query="$1" attempt dump cx cy opened=0
  for attempt in 1 2 3; do
    dismiss_system_dialogs
    dump="$(ui_dump || true)"
    if palette_in_commands_mode "$dump"; then
      opened=1
      break
    fi
    if grep -Fq "Search files by name" <<<"$dump"; then
      # Quick Open (Files mode) is open, not the Commands mode asked for: close it and start again.
      adb shell input keyevent 111 # ESCAPE
      sleep 1
      dump="$(ui_dump || true)"
    fi
    if read -r cx cy < <(center_of_desc "Show All Commands" <<<"$dump") && [ -n "${cx:-}" ]; then
      adb shell input tap "$cx" "$cy"
    else
      # Fallback to Ctrl+Shift+P: CTRL_LEFT=113, SHIFT_LEFT=59, P=44
      adb shell input keycombination 113 59 44
    fi
    sleep 1
    if palette_in_commands_mode "$(ui_dump || true)"; then
      opened=1
      break
    fi
  done
  if [ "$opened" -eq 0 ]; then
    fail "Command Palette did not open in Commands mode for query: $query"
  fi
  # MOVE_END=123 so typed text always follows the ">" command prefix.
  adb shell input keyevent 123
  adb shell input text "$query"
  sleep 1
  # ENTER=66
  adb shell input keyevent 66
  sleep 2
}

log "installing Ferride and Ferrux APKs"
adb uninstall "$FERRIDE" >/dev/null 2>&1 || true
adb uninstall "$FERRUX" >/dev/null 2>&1 || true
adb install -r "$FERRIDE_APK" >/dev/null
adb install -r "$FERRUX_APK" >/dev/null
adb shell settings put global hide_error_dialogs 1 || true
adb shell cmd uimode night yes

# Check signature|knownSigner permission grant on API 34.
pkg_dump="$(adb shell dumpsys package "$FERRIDE")"
grep -q "$FERRUX.permission.API: granted=true" <<< "$pkg_dump" \
  || fail "$FERRIDE was not granted $FERRUX.permission.API"
log "ok: $FERRUX.permission.API granted to $FERRIDE"

if [[ "${4:-}" == --servers ]]; then
  # shellcheck source=emulator-servers.sh
  source "$(dirname "$0")/emulator-servers.sh"
  exit 0
fi

# Seed settings.json with a lightweight /system/bin/sh mock LSP server for Rust
# so Ferride exercises real LspSession.spawn -> FerruxApiService.spawn -> pipes.
mock_lsp_sh="$(cat <<'LSP'
send() { printf "Content-Length: %d\r\n\r\n%s" "${#1}" "$1"; }
len=""
while IFS= read -r line; do
  line=$(printf "%s" "$line" | tr -d "\r")
  case "$line" in
    Content-Length:*) len=$(printf "%s" "${line#*:}" | tr -d " ") ;;
    "")
      [ -n "$len" ] || continue
      body=$(dd bs=1 count="$len" 2>/dev/null)
      len=""
      id=$(printf "%s" "$body" | sed -n "s/.*\"id\":\([0-9]*\).*/\1/p")
      case "$body" in
        *"\"method\":\"initialize\""*)
          send "{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{\"capabilities\":{\"textDocumentSync\":1,\"completionProvider\":{\"triggerCharacters\":[\".\"]},\"hoverProvider\":true,\"documentFormattingProvider\":true,\"codeActionProvider\":true},\"serverInfo\":{\"name\":\"e2e-mock-lsp\",\"version\":\"1.0\"}}}" ;;
        *"\"method\":\"textDocument/didOpen\""*|*"\"method\":\"textDocument/didChange\""*)
          uri=$(printf "%s" "$body" | sed -n "s/.*\"uri\":\"\([^\"]*\)\".*/\1/p")
          # Full sync: report the problem again only when the module comment is absent.
          diagnostics='[{"range":{"start":{"line":0,"character":0},"end":{"line":0,"character":2}},"severity":1,"source":"rustc","code":"missing_docs","message":"Missing crate documentation"}]'
          case "$body" in *'//! Counts words.'*) diagnostics='[]' ;; esac
          send "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/publishDiagnostics\",\"params\":{\"uri\":\"$uri\",\"diagnostics\":$diagnostics}}" ;;
        *"\"method\":\"textDocument/codeAction\""*)
          start='{"line":0,"character":0}'
          send "{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":[{\"title\":\"Document this module\",\"kind\":\"quickfix\",\"edit\":{\"changes\":{\"$uri\":[{\"range\":{\"start\":$start,\"end\":$start},\"newText\":\"//! Counts words.\\n\"}]}}}]}" ;;
        *"\"method\":\"textDocument/completion\""*)
          send "{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":[{\"label\":\"e2e_println\",\"detail\":\"e2e macro\",\"insertText\":\"e2e_println!()\"}]}" ;;
        *"\"method\":\"textDocument/hover\""*)
          send "{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{\"contents\":{\"kind\":\"plaintext\",\"value\":\"e2e hover info\"}}}" ;;
        *"\"method\":\"textDocument/formatting\""*) send "{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":[]}" ;;
        *"\"method\":\"shutdown\""*) send "{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":null}" ;;
        *"\"method\":\"exit\""*) exit 0 ;;
      esac ;;
  esac
done
LSP
)"

settings_json="$(python3 -c 'import json,sys; print(json.dumps({"ferride.lsp.enabled": True, "ferride.lsp.servers": {"rust": ["/system/bin/sh", "-c", sys.argv[1]]}}, indent=2))' "$mock_lsp_sh")"

printf '%s\n' "$settings_json" | adb shell "run-as $FERRIDE sh -c 'mkdir -p files && cat > files/settings.json'"

adb logcat -c || true
adb shell am start -W -n "$FERRIDE/dev.ferride.MainActivity" >/dev/null
sleep 8
alive "launch"
expect_language_in_panel "Rust" "language of main.rs, in the status panel"

# 1. Verify LSP server connected through Ferrux pipes and published diagnostics.
run_palette_command "Show%sLanguages"
expect_text "e2e-mock-lsp (ready)" "Languages sidebar shows live LSP ready"
adb exec-out screencap -p > "$OUT/e2e_lsp_languages.png"
log "ok: LSP server ready via Ferrux pipes"

# Close sidebar / check Problems panel for LSP diagnostic.
adb shell input keyevent 111
sleep 1
run_palette_command "Focus%sProblems"
expect_text "Missing crate documentation" "Problems panel shows LSP diagnostic"
adb exec-out screencap -p > "$OUT/e2e_lsp_problems.png"
log "ok: LSP diagnostics received"

# Exercise a real code action round trip and the review sheet before committing any edit.
read -r px py < <(ui_dump | center_of 'Missing crate documentation[^"]*') || fail "diagnostic row has no bounds"
# Manual CI runs also capture the interaction. An emulator without a video
# encoder still verifies the same UI and produces the same screenshots.
recorder=""
if [ "${GITHUB_EVENT_NAME:-}" = workflow_dispatch ]; then
  adb shell 'echo $$ > /data/local/tmp/ferride-demo.pid
    exec screenrecord --size 720x1600 --time-limit 70 --bit-rate 3000000 /sdcard/ferride-quick-fix.mp4' </dev/null &
  recorder=$!
  sleep 1
fi
adb shell input tap "$px" "$py"
expect_text "Document this module" "the quick fix title came back from the server"
expect_text "//! Counts words." "the preview shows the proposed insertion"
expect_text "Apply fix" "the action is visible when the server answers"
adb exec-out screencap -p > "$OUT/e2e_lsp_quick_fix.png"
read -r px py < <(ui_dump | center_of "Apply fix") || fail "no Apply fix button"
adb shell input tap "$px" "$py"
expect_no_text "Apply fix" "the review is dismissed"
expect_text "//! Counts words." "the change is in the editor"
expect_no_text "Missing crate documentation" "the server cleared the resolved problem"
adb exec-out screencap -p > "$OUT/e2e_lsp_applied.png"
adb shell input keycombination 113 54 # Ctrl+Z
expect_no_text "//! Counts words." "one Undo reverts the change"
expect_text "collections::HashMap;" "the original import is still present"
expect_text "Missing crate documentation" "the server reported the problem again after Undo"
adb exec-out screencap -p > "$OUT/e2e_lsp_undone.png"
log "ok: reviewed an LSP edit, applied it and undid it"
if [ -n "$recorder" ]; then
  adb shell 'pid=$(cat /data/local/tmp/ferride-demo.pid)
    if grep -q ferride-quick-fix.mp4 /proc/"$pid"/cmdline; then kill -INT "$pid"; fi' || true
  wait "$recorder" || true
  adb pull /sdcard/ferride-quick-fix.mp4 "$OUT/" || true
fi

# Close panel via its Close button.
if read -r px py < <(ui_dump | center_of_desc "Close Panel") && [ -n "${px:-}" ]; then
  adb shell input tap "$px" "$py"
else
  adb shell input keycombination 113 38
fi
sleep 1

# 2. Hover + Completion + Format + Save.
run_palette_command "Show%sHover"
expect_text "e2e hover info" "Hover card shows LSP hover"
adb exec-out screencap -p > "$OUT/e2e_lsp_hover.png"
# The named close button is part of the hover card: no Escape fallback, a missing button fails the run.
if read -r hx hy < <(ui_dump | center_of_desc "Dismiss hover") && [ -n "${hx:-}" ]; then
  adb shell input tap "$hx" "$hy"
else
  fail "the hover card has no \"Dismiss hover\" button"
fi
sleep 1
expect_no_text "e2e hover info" "hover card closed by its Dismiss button"
log "ok: LSP hover displayed and dismissed from its button"
expect_no_text "Unsaved changes" "undo reached the saved revision"

# Undo restores the diagnostic selection within "use". Start completion on
# the empty line after the import so that selection cannot filter out the mock item.
adb shell input keyevent 123 # MOVE_END
adb shell input keyevent 22 # DPAD_RIGHT
run_palette_command "Trigger%sSuggest"
expect_text "e2e_println" "Completion popup shows LSP suggestion"
adb exec-out screencap -p > "$OUT/e2e_lsp_completion.png"
# Tap completion item directly to accept it and dismiss popup, then save File.
if read -r sx sy < <(ui_dump | center_of "e2e_println") && [ -n "${sx:-}" ]; then
  adb shell input tap "$sx" "$sy"
else
  adb shell input keyevent 66
fi
sleep 1
expect_text "e2e_println!()" "the completion was inserted into the editor"
run_palette_command "File:%sSave"
alive "LSP completion and save"
log "ok: LSP completion accepted and saved"

# 3. Verify live Terminal PTY via Ferrux: create a marker file in Ferrux $HOME.
if read -r fx fy < <(ui_dump | center_of "Ferrux") && [ -n "${fx:-}" ]; then
  adb shell input tap "$fx" "$fy"
  sleep 2
else
  run_palette_command "Toggle%sTerminal"
fi
term_ready=0
for _ in $(seq 1 15); do
  if adb shell dumpsys activity top 2>/dev/null | grep -Fq 'dev.ferrux.terminal.TerminalView'; then
    term_ready=1
    break
  fi
  dismiss_system_dialogs
  dump="$(ui_dump || true)"
  if grep -Fq 'text="Retry"' <<<"$dump"; then
    fail "Terminal PTY failed to start (Retry button shown)"
  fi
  sleep 1
done
if [ "$term_ready" -eq 0 ]; then
  fail "TerminalView did not appear after opening Terminal panel"
fi
sleep 2
alive "open terminal"
# TerminalView calls requestFocus() on attach; send command directly to PTY.
# One character per adb call: a single `input text` can deliver its first letters out of order to the terminal ("otuch"),
# which ran no command and left the Ferrux home without the marker file.
type_slowly() {
  local text="$1" i c
  for ((i = 0; i < ${#text}; i++)); do
    c="${text:i:1}"
    [ "$c" = " " ] && c="%s"
    adb shell input text "$c"
  done
}
type_slowly "touch e2e_pty_verified.txt"
adb shell input keyevent 66
sleep 2
adb exec-out screencap -p > "$OUT/e2e_terminal.png"
# Switch to Output tab via Ctrl+Shift+U (unmounts TerminalView cleanly), with tap fallback.
adb shell input keycombination 113 59 49
sleep 1
if ! ui_dump | grep -Fq "Started terminal shell"; then
  if read -r ox oy < <(ui_dump | center_of "OUTPUT") && [ -n "${ox:-}" ]; then
    adb shell input tap "$ox" "$oy"
    sleep 1
  else
    run_palette_command "Toggle%sOutput"
  fi
fi
expect_text "Started terminal shell" "Output panel confirms terminal PTY started"
log "ok: Terminal PTY started and executed command"

# Close panel via its Close button.
if read -r px py < <(ui_dump | center_of_desc "Close Panel") && [ -n "${px:-}" ]; then
  adb shell input tap "$px" "$py"
else
  adb shell input keycombination 113 38
fi
sleep 1

# 4. Verify Open Ferrux Home sees the marker file created in Terminal PTY.
run_palette_command "Open%sFerrux%sHome"
sleep 3
run_palette_command "Show%sExplorer"
# The Ferrux home is listed over a binder call that can answer after the Explorer is already on screen (an empty
# "FERRUX HOME" tree), so give it up to 24 s. It has to list on its own: a manual Refresh used to be tapped here until the
# file showed up, which hid a regression where Open Ferrux Home never lists by itself. Now a Refresh is only a diagnosis
# after the failure, and the run fails either way.
listed=false
for _ in $(seq 1 24); do
  if ui_dump | grep -Fq "e2e_pty_verified.txt"; then listed=true; break; fi
  sleep 1
done
if [ "$listed" != true ]; then
  reason="Ferrux Home did not list e2e_pty_verified.txt on its own within 24 s"
  if read -r rx ry < <(ui_dump | center_of_desc "Refresh Explorer") && [ -n "${rx:-}" ]; then
    adb shell input tap "$rx" "$ry"
    sleep 5
    if ui_dump | grep -Fq "e2e_pty_verified.txt"; then
      reason="$reason; it listed only after a manual Refresh Explorer tap (the automatic listing is broken)"
    else
      reason="$reason; a manual Refresh Explorer tap did not list it either"
    fi
  else
    reason="$reason; the Explorer has no Refresh button on screen"
  fi
  if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
    echo "### Ferrux E2E: Open Ferrux Home did not auto-list" >> "$GITHUB_STEP_SUMMARY"
    echo "$reason" >> "$GITHUB_STEP_SUMMARY"
  fi
  fail "$reason"
fi
expect_text "e2e_pty_verified.txt" "Ferrux Home explorer lists file created in Terminal PTY"
adb exec-out screencap -p > "$OUT/e2e_ferrux_home.png"
log "ok: Open Ferrux Home connected and listed PTY-created file"

if adb logcat -d | grep -E "FATAL EXCEPTION|UnsatisfiedLinkError|ClassNotFoundException|NoSuchMethodError|SecurityException" | grep -E "ferride|ferrux"; then
  fail "unexpected runtime/security error in logcat"
fi

log "all cross-app Ferrux + Ferride E2E checks passed"
