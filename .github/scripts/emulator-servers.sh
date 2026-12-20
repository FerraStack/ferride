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

if [[ "$TARGET" =~ ^device-(java|kotlin|clang|marksman)$ ]]; then
  folder=files/home/01-project
  adb shell run-as "$FERRUX" mkdir "$folder"
  adb shell -T "run-as dev.ferrux sh -c 'cd files/home && /system/bin/toybox tar -xf -'" < compat.tar
  adb shell run-as "$FERRUX" ls -l files/home/compat/lib
  trap 'adb exec-out run-as dev.ferrux cat files/home/compat.stderr > "$OUT/server-log.txt" || true; adb exec-out run-as dev.ferrux cat files/home/jdt-data/.metadata/.log > "$OUT/java-log.txt" || true' EXIT
  case "$TARGET" in
    device-clang)
      bin=clangd
      printf 'main.c\tC\t1\t20\trefs\nmain.cpp\tC++\t1\t20\trefs\n' > results/cases.tsv
      for f in main.c main.cpp; do
        printf 'int square(int n){return n*n;}\nint main(){return square(2);}\n' |
          adb shell -T "run-as dev.ferrux sh -c 'cat > $folder/$f'"
      done
      ;;
    device-marksman)
      bin=marksman
      printf 'README.md\tMarkdown\t2\t9\tmd-link\n' > results/cases.tsv
      printf '# Title\n\n[link](other.md)\n' | adb shell -T "run-as dev.ferrux sh -c 'cat > $folder/README.md'"
      printf '# The other Markdown document\n' | adb shell -T "run-as dev.ferrux sh -c 'cat > $folder/other.md'"
      adb shell run-as "$FERRUX" mkdir "$folder/.git"
      ;;
    device-java)
      bin=jdtls
      printf 'Main.java\tJava\t1\t28\trefs\n' > results/cases.tsv
      printf 'public class Main { public int value() {return 1;}\n public int test(){return value();} }\n' |
        adb shell -T "run-as dev.ferrux sh -c 'cat > $folder/Main.java'"
      ;;
    device-kotlin)
      bin=kotlin-language-server
      printf 'main.kt\tKotlin\t1\t21\trefs\n' > results/cases.tsv
      printf 'fun double(n: Int) = n * 2\nfun main(){ println(double(21)) }\n' |
        adb shell -T "run-as dev.ferrux sh -c 'cat > $folder/main.kt'"
      adb shell run-as dev.ferrux mkdir -p files/home/.config/kotlin-language-server
      printf '%s\n' '#!/system/bin/sh' 'echo "$HOME"/compat/kotlin/lib/kotlin-stdlib-[0-9]*.jar' |
        adb shell -T "run-as dev.ferrux sh -c 'cat > files/home/.config/kotlin-language-server/classpath'"
      adb shell run-as dev.ferrux chmod 700 files/home/.config/kotlin-language-server/classpath
      ;;
  esac
  adb shell -T "run-as dev.ferrux sh -c 'cat > files/usr/bin/$bin'" < .github/scripts/compat-launch.sh
  adb shell run-as dev.ferrux chmod 700 "files/usr/bin/$bin"
elif [[ "$TARGET" == device-go ]]; then
  adb shell run-as "$FERRUX" mkdir files/home/01-project
  for artifact in target/android-servers/x86_64/go-tools.{tar.gz,sha256}; do
    adb shell -T "run-as dev.ferrux sh -c 'cat > files/home/${artifact##*/}'" < "$artifact"
  done
  printf 'package arithmetic\n\nfunc call() int { return double(21) }\n' |
    adb shell -T "run-as dev.ferrux sh -c 'cat > files/home/01-project/alpha.go'"
  printf 'package arithmetic\n\n// Twice the quantity from a Go file.\nfunc double(n int) int { return 2 * n }\n' |
    adb shell -T "run-as dev.ferrux sh -c 'cat > files/home/01-project/arithmetic.go'"
  printf 'module example.org/arithmetic\n\ngo 1.27\n' |
    adb shell -T "run-as dev.ferrux sh -c 'cat > files/home/01-project/go.mod'"
  adb shell -T "run-as dev.ferrux sh -c 'cat > files/home/install-go.sh'" <<'DEVICE'
set -eu
trap 'echo "$?" > "$HOME/.go-result"' EXIT
cd "$HOME"
sha256sum -c go-tools.sha256
tar -xzf go-tools.tar.gz -C "$PREFIX"
cd 01-project
go version
go env GOROOT GOARCH GOOS
go env -w GOTOOLCHAIN=local CGO_ENABLED=0 GOPROXY=off
go list .
gopls version
DEVICE
  adb shell am broadcast -n "$receiver" -a dev.ferrux.debug.SHOW_IME >/dev/null
  sleep 3
  terminal_input 'bash ~/install-go.sh > ~/.go-log 2>&1'
  terminal_input $'\n'
  for i in {1..60}; do
    rc="$(adb exec-out run-as "$FERRUX" cat files/home/.go-result 2>/dev/null || true)"
    if [[ "$rc" =~ ^[0-9]+$ ]]; then break; fi
    sleep 3
  done
  adb exec-out run-as "$FERRUX" cat files/home/.go-log | tee "$OUT/go-install.log"
  [[ "$rc" == 0 ]] || fail "Go tooling was not ready"
  printf 'alpha.go\tGo\t2\t27\trefs\n' > results/cases.tsv
elif [[ "$TARGET" == device-* ]]; then
  case "$TARGET" in
    device-rust)
      bin=rust-analyzer
      sample=$'mod arithmetic;\nfn main() {\n    let n = arithmetic::double(21);\n}'
      printf 'main.rs\tRust\t2\t26\trefs\n' > results/cases.tsv ;;
    device-toml)
      bin=taplo
      sample='answer=42'
      printf 'main.toml\tTOML\t0\t0\tformat\n' > results/cases.tsv ;;
    device-sql)
      bin=sqls
      sample='SELECT     1    AS     answer;'
      printf 'main.sql\tSQL\t0\t0\tformat\n' > results/cases.tsv ;;
    *) fail "unsupported native group" ;;
  esac
  adb shell run-as "$FERRUX" mkdir files/home/01-project
  adb shell -T "run-as dev.ferrux sh -c 'cat > files/usr/bin/$bin'" < "target/android-servers/x86_64/$bin"
  adb shell run-as "$FERRUX" chmod 700 "files/usr/bin/$bin"
  local_hash="$(sha256sum "target/android-servers/x86_64/$bin"|cut -d' ' -f1)"
  actual_hash="$(adb shell run-as "$FERRUX" /system/bin/toybox sha256sum "files/usr/bin/$bin"|cut -d' ' -f1)"
  [[ "$local_hash" == "$actual_hash" ]] || fail 'binary differs on device'
  entry="$(cut -f1 results/cases.tsv)"
  printf '%s\n' "$sample" | adb shell -T "run-as dev.ferrux sh -c 'cat > files/home/01-project/$entry'"
  adb shell run-as "$FERRUX" ls -l "files/usr/bin/$bin"
  if [[ "$TARGET" == device-rust ]]; then
    printf '%s\n' '{"crates":[{"root_module":"main.rs","edition":"2021","deps":[]}]}' |
      adb shell -T "run-as dev.ferrux sh -c 'cat > files/home/01-project/rust-project.json'"
    printf '%s\n' '/// Twice the quantity from a Rust module.' 'pub fn double(n: i32) -> i32 { n * 2 }' |
      adb shell -T "run-as dev.ferrux sh -c 'cat > files/home/01-project/arithmetic.rs'"
  fi
else
  adb shell /system/bin/toybox nc --help 2>&1 | head -8 || true
python3 -I -B .github/scripts/android-host.py "$TARGET" "$OUT" &
helper=$!
trap 'kill "$helper" 2>/dev/null || true' EXIT
for _ in {1..30}; do
  if [[ -f results/cases.tsv ]]; then break; fi
  sleep 1
done
fi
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
  for attempt in {1..26}; do
    state="$(ui_dump || true)"
    if [[ "$TARGET" =~ ^device-(java|kotlin|clang|marksman)$ ]] && ((attempt >= 3)); then
      reason="$(adb exec-out run-as dev.ferrux cat files/home/compat.stderr 2>/dev/null | head -c 700 || true)"
      if grep -Eiq 'CANNOT LINK EXECUTABLE|Error: Could not|: Permission denied|Error occurred during initialization|Error: unable to|Failed to load|^The required library' <<<"$reason"; then
        printf '%s\n' "$reason"
        break
      fi
    fi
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
  if [[ "$action" == format ]]; then
    log "native $bin formatting a document inside Ferrux"
    expect_text "$sample" "unformatted initial text"
    run_palette_command "Format%sDocument"
    sleep 3
    ui_dump > "$OUT/formatted.xml"
    adb exec-out screencap -p > "$OUT/formatted.png"
    python3 - "$OUT/formatted.xml" "$sample" "$bin" <<'CHECK' || fail "missing formatting result"
import xml.etree.ElementTree as ET,sys
nodes = ET.parse(sys.argv[1]).iter("node")
texts = [n.get("text","") for n in nodes if n.get("class")=="android.widget.EditText"]
print("after format", texts)
s = next(v for v in texts if v.strip())
assert s.strip() != sys.argv[2] and "answer" in s.lower()
if sys.argv[3]=="taplo":assert s.strip()=="answer = 42"
else:assert "select" in s.lower() and "1" in s
CHECK
    # Capture each stage. One key press must be sufficient, retries only observe UI state.
    check_snapshot() {
      local check=$1 expected=$2
      sleep 1
      ui_dump > "$OUT/$check.xml"
      adb exec-out screencap -p > "$OUT/$check.png"
      adb shell dumpsys input_method | grep -E 'mCurFocusedWindow|mInputShown|mServed|mCurAttribute|mShowInput' > "$OUT/$check-ime.txt" || true
      adb logcat -d -b main -b system | grep -iE 'ferride|InputMethod|ImeTracker|InputDispatcher|FocusEvent' > "$OUT/$check-focus.txt" || true
      python3 - "$OUT" "$sample" "$check" "$expected" <<'CHECK' || fail "formatting did not round trip at $check"
from xml.etree import ElementTree
from pathlib import Path
import sys
def read(state):
    xml = ElementTree.parse(Path(sys.argv[1]) / (state + '.xml'))
    n = next(n for n in xml.iter('node') if n.get('class') == 'android.widget.EditText' and n.get('text'))
    print(state, n.get('focused'), repr(n.get('text')))
    return n.get('text')
wanted = sys.argv[2] + '\n' if sys.argv[4]=='source' else read('formatted')
assert read(sys.argv[3]) == wanted
CHECK
    }
    adb shell dumpsys input_method | grep -E 'mCurFocusedWindow|mInputShown|mServed|mCurAttribute|mShowInput' > "$OUT/before-ime.txt" || true
    adb shell input keycombination -t 80 113 54
    check_snapshot undone source
    adb shell input keycombination -t 80 113 53
    check_snapshot redone formatted
    # Bring up the actual phone strip. Use its buttons, then recheck Ctrl+Z/Y under the IME.
    read -r ex ey < <(python3 - "$OUT/redone.xml" <<'XY'
import re,sys,xml.etree.ElementTree as ET
editor = next(n for n in ET.parse(sys.argv[1]).iter('node') if n.get('class') == 'android.widget.EditText')
l,t,r,b = map(int,re.findall(r'\d+',editor.attrib['bounds']))
print((l+r)//2,t+40)
XY
)
    adb shell input tap "$ex" "$ey"
    expect_text 'content-desc="Undo"' 'visible keyboard extra keys'
    for button in Undo Redo; do
      read -r bx by < <(ui_dump | center_of_desc "$button") || fail "missing $button"
      adb shell input tap "$bx" "$by"
      if [[ "$button" == Undo ]]; then
        check_snapshot phone-undo source
      else
        check_snapshot phone-redo formatted
      fi
    done
    adb shell input keycombination 113 54
    check_snapshot keyboard-undo source
    adb shell input keycombination 113 53
    check_snapshot keyboard-redo formatted
    log "on-device $bin formatting, phone strip and single-step Ctrl+Z and Ctrl+Y verified"
    continue
  fi
  if [[ "$TARGET" != device-* ]]; then
    test -e "$OUT/$file.didOpen" || fail "No real document open for $file"
  fi
  # Navigate using the same logical UTF-16 position as the host compatibility
  # check, including on long lines that wrap in the Android editor.
  sleep 3
  adb shell input keycombination 113 35
  sleep 1
  adb shell input keyevent 123
  adb shell input text "$((line + 1)):$((col + 1))"
  expect_text "Go to line $((line + 1)), column $((col + 1))" "Go to a logical source position"
  adb shell input keyevent 66
  sleep 2
  if [[ "$action" == md-link ]]; then
    run_palette_command "Go%sto%sDefinition"
    expect_text "The other Markdown document" "opened Markdown link"
    adb exec-out screencap -p > "$OUT/markdown-definition.png"
    run_palette_command "Go%sBack"
    expect_text "[link](other.md)" "returned to the Markdown link"
    log "verified an on-device Markdown link using Marksman"
    continue
  elif [[ "$action" == refs ]]; then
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
  if [[ "$TARGET" == device-go ]]; then
    run_palette_command "Go%sto%sDefinition"
    expect_text "Twice the quantity from a Go file" "opened the defining Go file"
    adb exec-out screencap -p > "$OUT/go-definition.png"
    run_palette_command "Go%sBack"
    expect_text "return double(21)" "returned to the Go call"
    log "gopls in Ferrux with go.mod, cross-file definitions, references and return"
  elif [[ "$TARGET" == device-rust ]]; then
    run_palette_command "Go%sto%sDefinition"
    expect_text "Twice the quantity from a Rust module" "opened the defining Rust module"
    adb exec-out screencap -p > "$OUT/rust-definition.png"
    run_palette_command "Go%sBack"
    expect_text "arithmetic::double(21)" "returned to the Rust call"
    log "rust-analyzer in Ferrux with rust-project.json, definitions, references and return"
  elif [[ "$TARGET" != device-* ]]; then
    test -e "$OUT/$file.position" || fail "no request at the chosen position for $file"
  fi
done 3< results/cases.tsv
