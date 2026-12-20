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
for artifact in target/android-servers/x86_64/ujson*.whl target/android-servers/x86_64/ujson.sha256; do
  adb shell "run-as $FERRUX sh -c 'cat > files/home/${artifact##*/}'" < "$artifact"
done
adb shell "run-as $FERRUX sh -c 'cat > files/home/install-lsp.sh'" <<'DEVICE'
set -eu
trap 'echo "$?" > "$HOME/.install-result"' EXIT
export DEBIAN_FRONTEND=noninteractive
cd "$HOME"
pkg update
pkg install -y python python-pip
python -V
python -c 'from pip._vendor.packaging.tags import sys_tags; print(list(sys_tags())[:2])'
sha256sum -c ujson.sha256
python -m pip install --no-index ./ujson-6.1.0-cp314-cp314-android_30_x86_64.whl
python -c 'import ujson; print(ujson.__version__); assert ujson.loads(ujson.dumps(["🧪", 42])) == ["🧪", 42]'
python -m pip install --only-binary=:all: python-lsp-server==1.15.0
command -v pylsp
python -m pip check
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
suite=pylsp
entry=alpha.py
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
if "(ready)" in rows[1]: print(sys.argv[1],rows[1],flush=True)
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
check_file "$entry" Python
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
