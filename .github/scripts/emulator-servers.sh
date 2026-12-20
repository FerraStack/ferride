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

adb shell /system/bin/toybox nc --help 2>&1 | head -8 || true
python3 -I -B .github/scripts/android-host.py "$TARGET" "$OUT" &
helper=$!
trap 'kill "$helper" 2>/dev/null || true' EXIT
for _ in {1..30}; do
  if [[ -f results/cases.tsv ]]; then break; fi
  sleep 1
done
cat results/cases.tsv
entry="$(cut -f1 results/cases.tsv | head -1)"
suite=host
# Use the built-in commands in order, without pre-seeding settings.
adb shell am start -W -n "$FERRIDE/dev.ferride.MainActivity" >/dev/null
sleep 7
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
while IFS=$'\t' read -r file name line col action <&3; do
  check_file "$file" "$name"
  test -e "$OUT/$file.didOpen" || fail "No real document open for $file"
  # Stock Pixel 6 at the default 14 sp font. Tap relative to the code view
  # so the toolbar and soft keyboard state cannot shift the selected line.
  sleep 4
  xml="$(ui_dump)"
  printf %s "$xml" > "$OUT/$file-editor.xml"
  top="$(python3 -c '
import re, sys, xml.etree.ElementTree as ET
node = next(n for n in ET.fromstring(sys.stdin.read()).iter("node") if n.get("class") == "android.widget.EditText")
print(re.findall(r"[0-9]+",node.get("bounds"))[1])
' <<<"$xml")"
  adb shell input tap "$((173 + col * 23))" "$((top + 30 + line * 60))"
  sleep 2
  if [[ "$action" == refs ]]; then
    adb exec-out screencap -p > "$OUT/$file-cursor.png"
    run_palette_command "Find%sAll%sReferences"
    expect_text "$file:$((line+1)):" "references to the original symbol"
    adb exec-out screencap -p > "$OUT/$file-references.png"
    log "verified call site on Android via $name server"
    adb shell input keyevent 111
    sleep 1
  else
    run_palette_command "Show%sHover"
    sleep 2
    adb exec-out screencap -p > "$OUT/$file-hover.png"
    adb shell input keyevent 111
    sleep 1
  fi
done 3< results/cases.tsv
