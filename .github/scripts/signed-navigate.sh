#!/usr/bin/env bash
# The project and Python service came from the previous build's interactive terminal.
set -euo pipefail
FERRIDE=dev.ferride
FERRUX=dev.ferrux
OUT=results
suite=jedi
entry=alpha.py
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

tap_text() {
  local xy x y
  xy="$(ui_dump | center_of "$1" || true)"
  [[ -n "$xy" ]] || return 1
  read -r x y <<<"$xy"
  adb shell input tap "$x" "$y"
}

adb shell am force-stop dev.ferride
adb shell am start -W -n dev.ferride/dev.ferride.MainActivity
sleep 6
alive "launch"
run_palette_command "Open%sFerrux%sHome"
sleep 3
run_palette_command "Show%sExplorer"
folder="01-project"
expect_text "$folder" "Ferrux Home lists the project directory"
read -r x y < <(ui_dump | center_of "$folder") || fail "project folder is missing"
adb shell input swipe "$x" "$y" "$x" "$y" 920
expect_text "Open as Project" "folder action in the Explorer"
tap_text "Open as Project" || fail "project action is missing"
expect_text "$entry" "Explorer now shows the chosen project"
adb exec-out screencap -p > "$OUT/project.png"
check_file() {
  local file="$1" name="$2" state attempt
  if [[ "$file" != "$entry" ]]; then run_palette_command "Show%sExplorer"; fi
  expect_text "$file" "Project lists $file"
  tap_text "$file" || fail "$file is off screen"
  sleep 4
  run_palette_command "Show%sLanguages"
  for attempt in {1..16}; do
    state="$(ui_dump || true)"
    # Only accept the active language's first row. A previously started
    # server elsewhere in the list may also be ready.
    if python3 -c '
import re, sys, xml.etree.ElementTree as ET
texts = [n.get("text", "") for n in ET.fromstring(sys.stdin.read()).iter("node") if n.get("text")]
rows = texts[texts.index("Browse Extensions") + 1:]
if sys.argv[2] == "jedi" and "jedi" not in rows[1].lower(): sys.exit(1)
sys.exit(0 if rows[0] == sys.argv[1] and re.search(r"Language server: .+ [(]ready[)]", rows[1]) else 1)
' "$name" "$suite" <<< "$state"; then
      adb exec-out screencap -p > "$OUT/$file-languages.png"
      log "$name ready through Ferrux for $file"
      if [[ "${PROJECT_TEST:-}" == true ]]; then
        python3 -I -B .github/scripts/emulator-local-chat.py "$OUT" unused
      fi
      adb shell input keyevent 111
      sleep 1
      return
    fi
    sleep 2
  done
  printf '%s' "$state" > "$OUT/$file-languages.xml"
  tap_text "Configure" || true
  sleep 1
  fail "no active $name server for $file"
}
if [[ "$suite" == web ]]; then
  check_file "$entry" TypeScript
else
  check_file "$entry" Python
fi
# Pixel 6, default font. Tap the call on the second line, relative to
# the top of the editor (the tab strip height varies with the build).
editor_top="$(ui_dump | python3 -c '
import re, sys, xml.etree.ElementTree as ET
node = next(n for n in ET.parse(sys.stdin).iter("node") if "double(21)" in n.get("text", ""))
print(re.findall(r"[0-9]+", node.get("bounds"))[1])
')"
adb shell input tap 212 "$((editor_top + 92))"
sleep 2
run_palette_command "Show%sHover"
expect_text "Twice the original quantity" "Resolved a symbol imported from a sibling file"
adb exec-out screencap -p > "$OUT/$suite-hover.png"
alive "$suite hover"
log "$suite project navigation verified with a live cross-file hover"
# Follow the action from the hover card, return to the call, then ask for usages.
tap_text "Definition" || fail "definition action is missing in the hover"
expect_text "arithmetic.${entry##*.}" "definition file tab"
expect_no_text 'double(21)' "opened another editor"
expect_text "Twice the original quantity" "source containing the definition"
adb exec-out screencap -p > "$OUT/$suite-definition.png"
run_palette_command "Go%sBack"
expect_text "double(21)" "return to original editor"
run_palette_command "Find%sAll%sReferences"
expect_text "$entry:2:" "source coordinates for the call"
adb exec-out screencap -p > "$OUT/$suite-references.png"
adb shell input keyevent 111
sleep 1
alive "$suite navigation"
log "$suite cross-file definition, return and references verified"
if [[ "$suite" == web ]]; then
  check_file bravo.js JavaScript
  check_file charlie.tsx "TypeScript JSX"
  check_file delta.html HTML
  check_file echo.css CSS
  check_file foxtrot.json JSON
  check_file golf.yaml YAML
  check_file hotel.sh "Shell Script"
  check_file india.py Python
fi

# The command below was saved by the previous version in an actual project.
if [[ "$suite" == jedi ]]; then
  # Project shortcuts are reviewed and pasted without a newline. The command
  # runs only after Enter. Its output points back to the other project file.
  run_palette_command "Terminal%sTools"
  expect_text "Project commands" "Terminal Tools and the project shortcut field"
  tap_text "Command" || fail "command field is missing"
  sleep 1
  adb shell input text "sh%scheck.sh"
  sleep 1
  if adb shell dumpsys input_method | grep -q 'mInputShown=true'; then
    adb shell input keyevent 4
    sleep 1
  fi
  tap_text "Save command" || fail "saving a project shortcut"
  expect_text "Remove" "A saved command can be removed"
  adb exec-out screencap -p > "$OUT/project-shortcuts.png"
  tap_text "Close" || fail "closing the shortcuts sheet"
  sleep 2
  run_palette_command "Terminal%sTools"
  expect_text "sh check.sh" "Restored the command for the current directory"
  tap_text "sh check.sh" || fail "review saved command"
  expect_text "Saved" "reviewing the saved command"
  tap_text "Paste into terminal" || fail "paste action is absent"
  expect_no_text "Paste into terminal" "Pasted in the current project"
  expect_text 'content-desc="Terminal slash"' "the keyboard row controls the shell"
  expect_no_text 'content-desc="Undo"' "editor actions are hidden while typing in the terminal"
  adb exec-out screencap -p > "$OUT/terminal-paste.png"
  read -r tx ty < <(ui_dump | center_of_desc "Terminal slash") || fail "terminal punctuation missing"
  adb shell input tap "$tx" "$ty"
  expect_text "sh check.sh/" "punctuation went to the terminal prompt"
  expect_text "double(21)" "the editor was untouched"
  adb shell input keyevent 67
  expect_no_text "sh check.sh/" "backspace undid the extra character in the shell"
  expect_no_text 'arithmetic.py:1:5' "No output until Enter"
  adb shell input keyevent 66
  expect_text 'arithmetic.py:1:5' "file created in the old release reached the updated terminal"
  adb exec-out screencap -p > "$OUT/terminal-output.png"
  run_palette_command "Terminal%sTools"
  expect_text "Locations on screen" "extracted source positions from the visible PTY"
  adb exec-out screencap -p > "$OUT/terminal-location.png"
  tap_text "arithmetic.py:1:5" || fail "no project location for the trace"
  expect_text "Twice the original quantity" "the project file opened from terminal output"
  expect_no_text "double(21)" "the destination file is active"
  adb shell input keycombination 113 44
  sleep 1
  adb shell input text "alpha.py:2:3"
  expect_text 'text="2:3"' "Quick Open offers the requested coordinates"
  adb exec-out screencap -p > "$OUT/file-location.png"
  adb shell input keyevent 66
  expect_text "double(21)" "Quick Open moved back to the caller"
  run_palette_command "Go%sBack"
  expect_text "Twice the original quantity" "Go Back remembers the terminal location"
  alive "project commands and navigation"
  log "project command persistence, paste, explicit Enter, terminal error jump and path:line:column verified"
fi
