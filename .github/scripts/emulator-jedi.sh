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
log "installing the public bootstrap and a real Python server in Ferrux"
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
adb shell "run-as $FERRUX sh -c 'cat > files/home/install-lsp.sh'" <<'DEVICE'
set -eu
trap 'echo "$?" > "$HOME/.install-result"' EXIT
export DEBIAN_FRONTEND=noninteractive
pkg update
pkg install -y python python-pip
python -V
python -m pip install --only-binary=:all: jedi-language-server==0.47.0
command -v jedi-language-server
head -n1 "$(command -v jedi-language-server)"
cat > arithmetic.py <<'PYTHON'
def double(quantity: int) -> int:
    """Twice the original quantity from a sibling file."""
    return 2 * quantity
PYTHON
printf 'from arithmetic import double\ndouble(21)\n' > alpha.py
DEVICE
adb shell am broadcast -n "$receiver" -a dev.ferrux.debug.SHOW_IME >/dev/null
sleep 3
terminal_input 'bash ~/install-lsp.sh > ~/.install-log 2>&1'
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

# An explicit executable is also supported on builds predating the Jedi preset.
printf '%s\n' '{"ferride.lsp.servers":{"python":["jedi-language-server"]}}' |
  adb shell "run-as $FERRIDE sh -c 'mkdir -p files && cat > files/settings.json'"
adb shell am start -W -n "$FERRIDE/dev.ferride.MainActivity" >/dev/null
sleep 7
alive "launch"
run_palette_command "Open%sFerrux%sHome"
sleep 3
run_palette_command "Show%sExplorer"
expect_text "alpha.py" "Ferrux Home lists the new script"
tap_text "alpha.py" || fail "Python entry is off screen"
sleep 4
run_palette_command "Show%sLanguages"
expect_text "(ready)" "Python handshake in Languages"
state="$(ui_dump)"
grep -Eiq 'jedi[^"]+[(]ready[)]' <<<"$state" || fail "unexpected active language server"
adb exec-out screencap -p > "$OUT/jedi-languages.png"
log "Jedi initialized on Android via Ferrux pipes"
adb shell input keyevent 111
sleep 1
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
expect_text "Twice the original quantity" "Jedi resolved a symbol imported from a sibling file"
adb exec-out screencap -p > "$OUT/jedi-hover.png"
alive "Jedi hover"
log "Python project navigation verified with a live cross-file hover"
