#!/usr/bin/env bash
# Sourced by emulator-ferrux-e2e.sh after installing both debug apps and
# checking signature permissions. All commands run on the disposable emulator.
receiver="$FERRUX/dev.ferrux.app.debug.DebugReceiver"
screen() {
  adb shell am broadcast -n "$receiver" -a dev.ferrux.debug.DUMP_SCREEN >/dev/null
  adb exec-out run-as "$FERRUX" cat files/debug-screen.txt
}
tap_text() {
  local xy x y
  xy="$(ui_dump | center_of "$1" || true)"
  [[ -n "$xy" ]] || return 1
  read -r x y <<<"$xy"
  adb shell input tap "$x" "$y"
}
terminal_input() {
  adb shell am broadcast -n "$receiver" -a dev.ferrux.debug.TYPE \
    --es b64 "$(printf '%s' "$1" | base64 -w0)" >/dev/null
}
log "installing the public bootstrap and real language servers in Ferrux"
adb shell pm grant "$FERRUX" android.permission.POST_NOTIFICATIONS
adb shell am start -W -n "$FERRUX/dev.ferrux.app.MainActivity" >/dev/null
expect_text "Download and install" "Ferrux first run"
tap_text "Download and install" || fail "missing bootstrap action"
attempts=0
started=$SECONDS
while true; do
  grid="$(screen || true)"
  if grep -qE 'sessions=1 .*bootstrap=installed setup=installed' <<<"$grid"; then break; fi
  if [[ "$grid" == *setup=failed* && "$attempts" -lt 2 ]]; then
    attempts=$((attempts+1))
    tap_text "Try again" || true
  fi
  if (( SECONDS - started > 600 )); then
    printf '%s\n' "$grid" > "$OUT/terminal.txt"
    fail "Ferrux bootstrap timeout"
  fi
  sleep 5
done
printf 'Acquire::Retries "8";\nAPT::Update::Error-Mode "any";\n' |
  adb shell "run-as $FERRUX sh -c 'cat > files/usr/etc/apt/apt.conf.d/99-ci'"
if [[ "${WEB_SERVERS:-}" == candidate ]]; then
  adb shell "run-as $FERRUX mkdir files/home/.debs"
  for package in nodejs npm libicu c-ares; do
    adb shell "run-as $FERRUX sh -c 'cat > files/home/.debs/$package.deb'" < "node-debs/$package.deb"
  done
fi
adb shell "run-as $FERRUX sh -c 'cat > files/home/install-lsp.sh'" <<'DEVICE'
set -eu
trap 'echo "$?" > "$HOME/.install-result"' EXIT
export DEBIAN_FRONTEND=noninteractive
cd "$HOME"
pkg update
if [[ "$1" == web ]]; then
  if [[ -d .debs ]]; then
    apt install -y ./.debs/*.deb
  else
    pkg install -y nodejs npm
  fi
  node --version
  npm --version
  npm install --prefix "$PREFIX" -g --no-fund --no-audit --ignore-scripts --fetch-retries=2 \
    typescript@5.9.3 typescript-language-server@6.1.0 vscode-langservers-extracted@4.10.0 \
    yaml-language-server@2.0.0 bash-language-server@5.8.1 pyright@1.1.414
  for bin in typescript-language-server vscode-{html,css,json}-language-server yaml-language-server bash-language-server pyright-langserver; do
    command -v "$bin"
    head -n1 "$(command -v "$bin")"
  done
  mkdir "01-sample project" && cd "01-sample project"
  cat > arithmetic.ts <<'TS'
/** Twice the original quantity from a sibling file. */
export function double(quantity: number) { return 2 * quantity; }
TS
  printf 'import { double } from "./arithmetic";\ndouble(21);\n' > alpha.ts
  printf 'const value = 3;\n' > bravo.js
  printf 'const Button = () => <button/>;\n' > charlie.tsx
  printf '<html><body>Hello</body></html>\n' > delta.html
  printf '.box { display: flex; }\n' > echo.css
  printf '{"test": true}\n' > foxtrot.json
  printf 'list: [a, b]\n' > golf.yaml
  printf '#!/bin/bash\necho ok\n' > hotel.sh
  printf 'print("ok")\n' > india.py
  exit 0
fi
pkg install -y python python-pip
python -V
python -m pip install --only-binary=:all: jedi-language-server==0.47.0
command -v jedi-language-server
head -n1 "$(command -v jedi-language-server)"
mkdir "01-sample project" && cd "01-sample project"
cat > arithmetic.py <<'PYTHON'
def double(quantity: int) -> int:
    """Twice the original quantity from a sibling file."""
    return 2 * quantity
PYTHON
printf 'from arithmetic import double\ndouble(21)\n' > alpha.py
cat > check.sh <<'SCRIPT'
echo 'arithmetic.py:1:5'
printf ran > "$HOME/command-entered"
SCRIPT
DEVICE
adb shell am broadcast -n "$receiver" -a dev.ferrux.debug.SHOW_IME >/dev/null
sleep 3
suite=jedi
entry=alpha.py
if [[ -n "${WEB_SERVERS:-}" ]]; then suite=web; entry=alpha.ts; fi
terminal_input "bash ~/install-lsp.sh $suite > ~/.install-log 2>&1"
terminal_input $'\n'
started=$SECONDS
while true; do
  rc="$(adb exec-out run-as "$FERRUX" cat files/home/.install-result 2>/dev/null || true)"
  if [[ "$rc" =~ ^[0-9]+$ ]] || (( SECONDS - started > 900 )); then break; fi
  sleep 6
done
screen > "$OUT/terminal.txt" || true
adb exec-out run-as "$FERRUX" cat files/home/.install-log > "$OUT/install.log" || true
tail -22 "$OUT/install.log"
[[ "$rc" == 0 ]] || fail "server installation in Ferrux failed or timed out"

# Use the built-in commands in order, without pre-seeding settings.
adb shell am start -W -n "$FERRIDE/dev.ferride.MainActivity" >/dev/null
sleep 7
alive "launch"
run_palette_command "Open%sFerrux%sHome"
sleep 3
run_palette_command "Show%sExplorer"
folder="01-sample project"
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
  marker() {
    adb exec-out run-as "$FERRUX" cat files/home/command-entered 2>/dev/null || true
  }
  [[ "$(marker)" != ran ]] || fail "pasting a shortcut must not send Enter"
  adb shell input keyevent 66
  sleep 2
  adb exec-out screencap -p > "$OUT/terminal-output.png"
  [[ "$(marker)" == ran ]] || fail "project command did not run after Enter"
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
