#!/usr/bin/env bash
# Installs the debug APK on the running emulator, launches it (it opens the
# sample project's src/main.rs), checks it didn't crash, and saves dark/light
# screenshots. Usage: emulator-screenshots.sh <apk> <out-dir> [--lomio-only <Lomio APK>]
# In the optional, separate share job the selection is sent to a freshly
# installed Lomio. The regular job continues with Copy and all editor checks.
set -euo pipefail
apk="$1"
out="$2"
mkdir -p "$out"

if [ "$#" -gt 2 ]; then
  [[ "$#" == 4 && "$3" == --lomio-only ]] || { echo "::error::Expected --lomio-only <Lomio APK>"; exit 1; }
  adb install "$4"
fi
adb install -r "$apk"
# The slow CI emulator often shows "Pixel Launcher isn't responding" over the
# app under test; hide system crash/ANR dialogs (Settings.Global.HIDE_ERROR_DIALOGS).
adb shell settings put global hide_error_dialogs 1 || true

shoot() {
  local mode="$1"
  adb shell am force-stop dev.ferride.debug || true
  adb shell cmd uimode night "$([ "$mode" = dark ] && echo yes || echo no)"
  adb shell am start -W -n dev.ferride.debug/dev.ferride.MainActivity
  sleep 8
  if ! adb shell pidof dev.ferride.debug >/dev/null; then
    echo "::error::Ferride is not running after launch ($mode)"
    adb logcat -d -t 400 | tee "$out/logcat.txt"
    exit 1
  fi
  expect_text 'hello-ferride' "the editor is visible without a system dialog ($mode)"
  adb exec-out screencap -p > "$out/emulator_editor_${mode}.png"
}

# Tab lifecycle smoke test (regression for a use-after-close crash): open two
# files in a row through Quick Open (the second replaces the preview tab), then
# close tabs with Ctrl+W. Key codes: CTRL_LEFT=113, P=44, W=51, ENTER=66.
quick_open() {
  adb shell input keycombination 113 44
  sleep 1
  adb shell input text "$1"
  sleep 1
  adb shell input keyevent 66
  sleep 2
}
alive() {
  if ! adb shell pidof dev.ferride.debug >/dev/null; then
    echo "::error::Ferride crashed during: $1"
    adb logcat -d -t 400 | tee "$out/logcat.txt"
    exit 1
  fi
}

# UI tree helpers (uiautomator sees Compose text nodes).
ui_dump() {
  # UI_DUMP_FLAGS=--windows also dumps the other windows (a Compose Popup is a window of its own, which the default dump of the
  # active window does not list). Without the flag nothing changes; a build that rejects it falls back to the default dump.
  for _ in 1 2 3; do
    if [ -n "${UI_DUMP_FLAGS:-}" ] && adb shell uiautomator dump $UI_DUMP_FLAGS /sdcard/ui.xml >/dev/null 2>&1; then
      adb shell cat /sdcard/ui.xml
      return 0
    fi
    if adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; then
      adb shell cat /sdcard/ui.xml
      return 0
    fi
    sleep 1
  done
  echo "::warning::uiautomator dump failed" >&2
  return 0
}
# Center "x y" of the first node whose text is exactly $1, read from a dump on stdin.
center_of() {
  grep -o "text=\"$1\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" | head -1 |
    sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' |
    awk '{ print int(($1 + $3) / 2), int(($2 + $4) / 2) }'
}
# The CI emulator sometimes shows "Pixel Launcher isn't responding" over our
# app; it's not ours, so dismiss it ("Wait") instead of failing on it.
dismiss_system_dialogs() {
  local dump
  dump="$(ui_dump)"
  if grep -q "isn't responding" <<<"$dump"; then
    echo "dismissing a system ANR dialog"
    read -r wx wy < <(center_of "Wait" <<<"$dump") && adb shell input tap "$wx" "$wy"
    sleep 2
  fi
}
expect_text() {
  local want="$1" desc="$2" i found=0 dump
  for i in $(seq 1 10); do
    dismiss_system_dialogs
    dump="$(ui_dump)"
    if grep -Fq "$want" <<<"$dump"; then
      found=1
      break
    fi
    sleep 1
  done
  if [ "$found" -eq 0 ]; then
    echo "::error::Expected \"$want\" on screen: $desc"
    adb exec-out screencap -p > "$out/failure.png" || true
    adb logcat -d -t 400 > "$out/logcat.txt" || true
    exit 1
  fi
}
expect_no_text() {
  local unwanted="$1" desc="$2" i found=1 dump
  for i in $(seq 1 10); do
    dump="$(ui_dump)"
    if [ -n "$dump" ] && ! grep -Fq "$unwanted" <<<"$dump"; then
      found=0
      break
    fi
    sleep 1
  done
  if [ "$found" -ne 0 ]; then
    echo "::error::Did not expect \"$unwanted\" on screen: $desc"
    adb exec-out screencap -p > "$out/failure.png" || true
    exit 1
  fi
}

shoot dark
expect_text "Welcome" "the Welcome tab opens on first launch"

# Touch selection (#8): long press in the editor shows the floating toolbar;
# Select All keeps it open with Cut/Copy; Copy closes it.
size="$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1)"
sw="${size%x*}"
sh="${size#*x}"
lx=$((sw / 2))
ly=$((sh * 3 / 10))
long_press() {
  adb shell input swipe "$lx" "$ly" "$lx" "$ly" 1200
  sleep 2
}
dismiss_system_dialogs
long_press
if ! ui_dump | grep -q 'text="Select All"'; then
  # A system dialog may have eaten the gesture; clear it and retry once.
  dismiss_system_dialogs
  adb shell input tap "$lx" "$ly"
  sleep 1
  long_press
fi
alive "long press in the editor"
expect_text "Select All" "selection toolbar after a long press"
read -r ax ay < <(ui_dump | center_of "Select All") || { echo "::error::Select All has no bounds"; exit 1; }
adb shell input tap "$ax" "$ay"
sleep 2
expect_text "Copy" "toolbar stays open with Cut/Copy after Select All"
expect_text "Cut" "toolbar stays open with Cut/Copy after Select All"
adb exec-out screencap -p > "$out/emulator_selection_dark.png"
if [[ "${3:-}" == --lomio-only ]]; then
  # Reuse the same long press, selection and UI helpers as the regular smoke test.
  source "$(dirname "$0")/emulator-lomio-share.sh"
  verify_lomio_share
  python3 -I -B "$(dirname "$0")/emulator-local-chat.py" "$out" model.gguf
  exit 0
fi
read -r cx cy < <(ui_dump | center_of "Copy") || { echo "::error::Copy has no bounds"; exit 1; }
adb shell input tap "$cx" "$cy"
sleep 2
expect_no_text "Cut" "toolbar closes after Copy"
alive "selection toolbar"
echo "selection toolbar: OK"

quick_open lib
alive "open lib.rs"
quick_open app
alive "replace preview tab with app.ts"
adb exec-out screencap -p > "$out/emulator_quickopen_dark.png"

# File: Open Folder… launches the system folder picker (SAF); Back returns.
dismiss_system_dialogs
adb shell input keycombination 113 59 44   # Ctrl+Shift+P (SHIFT_LEFT=59)
sleep 1
adb shell input keyevent 123   # MOVE_END: type after the ">" prefix
adb shell input text "openfolder"
sleep 1
adb shell input keyevent 66
sleep 4
if ! adb shell dumpsys activity activities | grep -iE "(topResumedActivity|mResumedActivity).*documentsui" >/dev/null; then
  echo "::error::Open Folder did not show the system folder picker"
  adb exec-out screencap -p > "$out/failure.png" || true
  exit 1
fi
adb exec-out screencap -p > "$out/emulator_open_folder_picker.png"
adb shell input keyevent 4   # BACK
sleep 2
alive "cancel the folder picker"
echo "open folder picker: OK"

# Explorer: File: New File… opens the inline name box; typing a name creates
# the file in the sample project (real VFS) and opens it in a tab.
dismiss_system_dialogs
adb shell input keycombination 113 59 44
sleep 1
adb shell input keyevent 123
adb shell input text "newfile"
sleep 1
adb shell input keyevent 66
sleep 2
adb shell input text "notes.md"
adb shell input keyevent 66
sleep 3
alive "create a file from the Explorer"
expect_text "notes.md" "new file appears in the Explorer and opens in a tab"
adb exec-out screencap -p > "$out/emulator_explorer_new_file.png"
echo "explorer new file: OK"
adb shell input keycombination 113 51
sleep 1
adb shell input keycombination 113 51
sleep 2
alive "close tabs with Ctrl+W"
# Source Control (git on gix, real native core): initialize a repository in the
# sample project, stage everything, commit with Ctrl+Enter (answering the
# identity prompt), and check the commit exists on disk and the view moved on.
# Key codes: SHIFT_LEFT=59, G=35, ENTER=66.
palette_command() {
  adb shell input keycombination 113 59 44
  sleep 1
  adb shell input keyevent 123   # MOVE_END: type after the ">" prefix
  adb shell input text "$1"
  sleep 1
  adb shell input keyevent 66
  sleep 3
}
center_of_prefix() {
  grep -o "text=\"$1[^\"]*\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" | head -1 |
    sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' |
    awk '{ print int(($1 + $3) / 2), int(($2 + $4) / 2) }'
}
repo_dir=files/projects/hello-ferride
palette_command "Initialize%sRepository"
alive "git init"
adb shell input keycombination 113 59 35
sleep 2
expect_text "Changes" "Source Control view lists the untracked sample files"
palette_command "Stage%sAll%sChanges"
alive "stage all"
expect_text "Staged Changes" "files moved to Staged Changes"
mx=
my=
for _ in $(seq 1 10); do
  dismiss_system_dialogs
  dump="$(ui_dump)"
  if read -r mx my < <(center_of_prefix "Message" <<< "$dump") && [ -n "${mx:-}" ]; then
    break
  fi
  if read -r mx my < <(grep -o 'class="android.widget.EditText"[^>]*bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' <<< "$dump" | head -1 | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | awk '{ print int(($1 + $3) / 2), int(($2 + $4) / 2) }') && [ -n "${mx:-}" ]; then
    break
  fi
  if read -r bx by < <(center_of "Commit" <<< "$dump") && [ -n "${bx:-}" ]; then
    mx="$bx"
    my="$((by - 110))"
    break
  fi
  sleep 1
done
if [ -z "${mx:-}" ]; then
  echo "::error::commit message box not found"
  adb exec-out screencap -p > "$out/failure.png" || true
  adb logcat -d -t 400 > "$out/logcat.txt" || true
  exit 1
fi
adb shell input tap "$mx" "$my"
sleep 1
adb shell input text "First%scommit%sfrom%sthe%ssmoke%stest"
sleep 1
adb shell input keycombination 113 66
sleep 2
expect_text "git.user.name" "commit asks for git.user.name"
adb shell input text "Ferride%sSmoke"
adb shell input keyevent 66
sleep 2
adb shell input text "smoke@example.com"
adb shell input keyevent 66
sleep 4
alive "commit"
expect_text "Publish Branch" "after the commit the view offers to publish the branch"
expect_no_text "Staged Changes" "nothing is staged after the commit"
if ! adb shell run-as dev.ferride.debug cat "$repo_dir/.git/logs/HEAD" | grep -q "commit (initial): First commit from the smoke test"; then
  echo "::error::the commit is not in .git/logs/HEAD"
  adb shell run-as dev.ferride.debug ls -la "$repo_dir/.git" || true
  exit 1
fi
adb exec-out screencap -p > "$out/emulator_scm_dark.png"
echo "source control: OK"
shoot light

# Start a fresh process with a saved theme that disagrees with the emulator.
# These captures show the application's first stable frame (they wait for the
# editor, so after Compose), not the OS starting window (Android chooses that
# surface before reading the app's settings). The window painted before Compose
# is covered separately by UiAuditTest.coldStartWindowIsPaintedBeforeComposeContentExists.
audit_settings="$(adb shell run-as dev.ferride.debug cat files/settings.json 2>/dev/null || true)"
audit_ime_setting="$(adb shell settings get secure show_ime_with_hard_keyboard | tr -d '\r')"
write_audit_settings() {
  printf '%s\n' "$1" | adb shell -T 'run-as dev.ferride.debug sh -c "cat > files/settings.json"'
}
restore_audit_settings() {
  adb shell am force-stop dev.ferride.debug >/dev/null 2>&1 || true
  if [ -n "$audit_settings" ]; then
    write_audit_settings "$audit_settings" || true
  else
    adb shell run-as dev.ferride.debug rm -f files/settings.json || true
  fi
  if [ "$audit_ime_setting" = null ]; then
    adb shell settings delete secure show_ime_with_hard_keyboard || true
  else
    adb shell settings put secure show_ime_with_hard_keyboard "$audit_ime_setting" || true
  fi
  adb shell run-as dev.ferride.debug rm -f files/themes/ui-audit-theme.json || true
  adb shell cmd uimode night no || true
}
trap restore_audit_settings EXIT
adb shell settings put secure show_ime_with_hard_keyboard 1

wait_for_ime() {
  local wanted="$1" shown
  for _ in $(seq 1 12); do
    shown=false
    if adb shell dumpsys input_method | grep 'mInputShown=true' >/dev/null; then
      shown=true
    fi
    if [ "$shown" = "$wanted" ]; then return 0; fi
    sleep 1
  done
  echo "::error::Expected IME visibility $wanted"
  adb exec-out screencap -p > "$out/failure.png" || true
  return 1
}

tap_field() {
  local label="$1" x y
  for _ in $(seq 1 8); do
    if read -r x y < <(ui_dump | awk -v RS='<node ' -v label="$label" '
      index($0, "content-desc=\"" label "\"") && match($0, /bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"/) {
        b = substr($0, RSTART, RLENGTH); gsub(/[^0-9]+/, " ", b);
        split(b, a, " "); print int((a[1]+a[3])/2), int((a[2]+a[4])/2); exit
      }'); then
      adb shell input tap "$x" "$y"
      return 0
    fi
    sleep 1
  done
  echo "::error::Can't locate the $label field"
  return 1
}

tap_ime_search() {
  # The Search action key of the soft keyboard (not a hardware Enter). Find it in the UI dump among the nodes in the lower
  # part of the screen (the activity bar has a "Search" button of its own); when the keyboard does not describe its keys,
  # use where Gboard's Latin layout puts the action key on this emulator: lower right, about 92 % across and 91 % down
  # (the old fixed offset from the bottom edge landed in the gap under the keys).
  local x y
  if read -r x y < <(ui_dump | awk -v RS='<node ' -v minY="$((sh * 8 / 10))" '
    index($0, "content-desc=\"Search\"") && match($0, /bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"/) {
      b = substr($0, RSTART, RLENGTH); gsub(/[^0-9]+/, " ", b); split(b, a, " ")
      cy = int((a[2] + a[4]) / 2)
      if (cy > minY) { print int((a[1] + a[3]) / 2), cy; exit }
    }') && [ -n "${x:-}" ]; then
    adb shell input tap "$x" "$y"
  else
    adb shell input tap "$((sw * 92 / 100))" "$((sh * 91 / 100))"
  fi
}

audit_launch() {
  local system="$1" theme="$2"
  adb shell am force-stop dev.ferride.debug
  adb shell cmd uimode night "$system"
  write_audit_settings "{\"window.autoDetectColorScheme\":false,\"workbench.colorTheme\":\"$theme\"}"
  adb shell am start -W -n dev.ferride.debug/dev.ferride.MainActivity
  expect_text "main.rs" "the saved workbench opens on a fresh process"
}

# Locks the display to a real rotation: 0 portrait, 1 landscape.
set_rotation() {
  adb shell settings put system accelerometer_rotation 0
  adb shell settings put system user_rotation "$1"
  sleep 3
}

audit_find_ime() {
  local theme="$1"
  adb shell input keycombination 113 36 # Ctrl+H (Replace)
  tap_field Find
  wait_for_ime true
  adb shell input text HashMap
  expect_text '? of 3' 'Find sees three initial matches'
  tap_ime_search
  expect_text '1 of 3' 'the Find software-keyboard action selects the first match'
  adb exec-out screencap -p > "$out/emulator_audit_find_ime_${theme}.png"

  tap_field Replace
  wait_for_ime true
  adb shell input text Table
  tap_ime_search
  expect_text '1 of 2' 'the Replace software-keyboard action consumes one match'
  expect_text 'collections::Table;' 'Replace edits the selected match in the editor'
  adb exec-out screencap -p > "$out/emulator_audit_replace_ime_${theme}.png"

  # A real rotation (portrait -> landscape crosses the wide breakpoint, so Find is rebuilt) with the IME shown.
  # In landscape the keyboard takes most of the short display and the editor area (and with it Find) has no room left, so
  # Find is not in the UI dump there: check the rotation and the keyboard, and that Find is still open back in portrait.
  set_rotation 1
  wait_rotation 1 'the display is in landscape'
  wait_for_ime true
  alive 'rotating to landscape with the IME shown'
  adb exec-out screencap -p > "$out/emulator_audit_find_rotate_landscape_ime_${theme}.png"
  set_rotation 0
  wait_rotation 0 'the display is back in portrait'
  expect_text '1 of 2' 'Find stays open after rotating to landscape with the IME shown and back'
  adb exec-out screencap -p > "$out/emulator_audit_find_rotate_portrait_ime_${theme}.png"

  adb shell input keyevent 4
  wait_for_ime false
  expect_text '1 of 2' 'the first Back hides the IME without closing Find'
  # The same rotations with the IME dismissed: a dismissed keyboard must stay dismissed and Find must stay open.
  set_rotation 1
  expect_text '1 of 2' 'Find stays open after rotating to landscape with the IME dismissed'
  wait_for_ime false
  adb exec-out screencap -p > "$out/emulator_audit_find_rotate_landscape_${theme}.png"
  set_rotation 0
  expect_text '1 of 2' 'Find stays open after rotating back with the IME dismissed'
  wait_for_ime false
  adb exec-out screencap -p > "$out/emulator_audit_find_rotate_portrait_${theme}.png"
  adb shell input keyevent 4
  expect_no_text '1 of 2' 'the second Back closes Find'
  alive 'Back closes Find without leaving the workbench'
  expect_text 'main.rs' 'the workbench still shows the active editor after Back'
}

# Attribute $3 (text or focused) of the text field labelled $2, read from the uiautomator dump in $1. Compose puts the
# label ("Find", "Replace") on a View that sits inside the field and the text and focus on the android.widget.EditText
# around it, so take the smallest EditText whose bounds contain the labelled node's centre.
dump_attr() {
  awk -v RS='<node ' -v label="$2" -v attr="$3" '
    {
      if (!match($0, /bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"/)) next
      b = substr($0, RSTART, RLENGTH); gsub(/[^0-9]+/, " ", b); split(b, a, " ")
      if (index($0, "class=\"android.widget.EditText\"")) {
        n++; left[n] = a[1]; top[n] = a[2]; right[n] = a[3]; bottom[n] = a[4]
        v = ""
        if (match($0, / text="[^"]*"/)) v = substr($0, RSTART + 7, RLENGTH - 8)
        else if (match($0, / text=\x27[^\x27]*\x27/)) v = substr($0, RSTART + 7, RLENGTH - 8)
        txt[n] = v
        f = ""
        if (match($0, / focused="[^"]*"/)) f = substr($0, RSTART + 10, RLENGTH - 11)
        foc[n] = f
      }
      if (index($0, "content-desc=\"" label "\"")) { cx = (a[1] + a[3]) / 2; cy = (a[2] + a[4]) / 2; seen = 1 }
    }
    END {
      if (!seen) exit
      # The code editor is an EditText too, and its bounds cover the whole editor area: the innermost one is the field.
      best = 0; area = 0
      for (i = 1; i <= n; i++) {
        if (left[i] <= cx && cx <= right[i] && top[i] <= cy && cy <= bottom[i]) {
          size = (right[i] - left[i]) * (bottom[i] - top[i])
          if (!best || size < area) { best = i; area = size }
        }
      }
      if (best) print (attr == "text" ? txt[best] : foc[best])
    }' <<<"$1"
}
# The display rotation (0 portrait, 1 landscape) the dump was taken in.
dump_rotation() {
  grep -o 'rotation="[0-9]"' <<<"$1" | head -1 | tr -dc '0-9' || true
}

# Waits for the display rotation $1 (0 portrait, 1 landscape) to show in the UI dump.
wait_rotation() {
  local want="$1" desc="$2" dump="" i
  for i in $(seq 1 10); do
    dump="$(ui_dump)"
    if [ "$(dump_rotation "$dump")" = "$want" ]; then return 0; fi
    sleep 1
  done
  echo "::error::$desc: expected rotation $want, got '$(dump_rotation "$dump")'"
  adb exec-out screencap -p > "$out/failure.png" || true
  exit 1
}

# The Find or Replace field has to be the same live field after a rotation: $1 is focused and $2 is not, the display has
# the rotation $3, and the field holds $4 (so the caret survived: see the typed character landing where it was left).
assert_field_state() {
  local field="$1" other="$2" rotation="$3" text="$4" desc="$5" dump="" i
  for i in $(seq 1 10); do
    dump="$(ui_dump)"
    if [ "$(dump_rotation "$dump")" = "$rotation" ] && [ "$(dump_attr "$dump" "$field" focused)" = true ] &&
      [ "$(dump_attr "$dump" "$other" focused)" != true ] && [ "$(dump_attr "$dump" "$field" text)" = "$text" ]; then
      return 0
    fi
    sleep 1
  done
  echo "::error::$desc: expected rotation $rotation, $field focused (and not $other) holding '$text'; got rotation '$(dump_rotation "$dump")', focused '$(dump_attr "$dump" "$field" focused)', text '$(dump_attr "$dump" "$field" text)'"
  adb exec-out screencap -p > "$out/failure.png" || true
  printf '%s\n' "$dump" > "$out/failure-ui.xml" || true
  exit 1
}

# Find and Replace across a real rotation (the wide breakpoint) in both directions, with the keyboard shown and then
# dismissed. For each field: focus, the display rotation, the keyboard state and the caret are checked after each
# rotation, and a character is typed without tapping the field again: it must land at the caret the user left.
audit_find_focus_across_rotation() {
  local theme="$1" field other seed want rotation carried dump
  for field in Find Replace; do
    if [ "$field" = Find ]; then
      other=Replace
      seed=main
    else
      other=Find
      seed=Table
    fi
    adb shell input keycombination 113 36 # Ctrl+H (Replace): both fields are showing
    tap_field "$field"
    wait_for_ime true
    # Start from an empty field without depending on a Select All binding: End, then more Deletes than it can hold.
    adb shell input keyevent 123 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67
    adb shell input text "$seed"
    sleep 1
    adb shell input keyevent 21 # caret two characters before the end, one press at a time: the keyboard's composing text
    sleep 1                     # makes two quick presses land unevenly
    adb shell input keyevent 21
    sleep 1
    assert_field_state "$field" "$other" 0 "$seed" "$field holds its seed text before the rotations"
    # Where the caret really is is whatever the keyboard made of those presses, so read it back: type a marker character,
    # see where it lands, delete it. After each rotation the same character has to land in the same place.
    adb shell input text X
    want=""
    for _ in $(seq 1 10); do
      want="$(dump_attr "$(ui_dump)" "$field" text)"
      [ "$want" != "$seed" ] && [ -n "$want" ] && break
      sleep 1
    done
    case "$want" in
      *X*) ;;
      *)
        echo "::error::$field: the marker character did not land in the field (it holds '$want')"
        adb exec-out screencap -p > "$out/failure.png" || true
        exit 1
        ;;
    esac
    if [ "$want" = "${seed}X" ]; then
      echo "::error::$field: the caret is at the end ('$want'), so a caret left in the middle cannot be told apart"
      exit 1
    fi
    adb shell input keyevent 67
    assert_field_state "$field" "$other" 0 "$seed" "$field is back to its seed text after the marker is deleted"
    # Keyboard shown: rotate to landscape and back, typing a character at each stop.
    carried=0
    for rotation in 1 0; do
      set_rotation "$rotation"
      if [ "$rotation" = 1 ]; then
        # Landscape under the keyboard leaves the editor area, and Find with it, no room: its fields are not in the UI
        # dump. Check the rotation and that the keyboard stays up, type without a tap (the character goes to the field that
        # kept focus, at its caret) and read the field back in portrait.
        wait_rotation 1 "$field: the display is in landscape with the keyboard shown"
        wait_for_ime true
        adb exec-out screencap -p > "$out/emulator_audit_find_${field}_rotation${rotation}_shown_${theme}.png"
        adb shell input text X
        carried=1
        continue
      fi
      assert_field_state "$field" "$other" "$rotation" "$want" "$field took the character typed in landscape at its caret (keyboard shown)"
      adb shell input keyevent 67
      assert_field_state "$field" "$other" "$rotation" "$seed" "$field keeps focus after rotating back to portrait with the keyboard shown"
      wait_for_ime true
      adb exec-out screencap -p > "$out/emulator_audit_find_${field}_rotation${rotation}_shown_${theme}.png"
      adb shell input text X
      assert_field_state "$field" "$other" "$rotation" "$want" "$field takes the typed character at its caret in portrait (keyboard shown)"
      adb shell input keyevent 67
      assert_field_state "$field" "$other" "$rotation" "$seed" "$field is back to its seed text after delete (keyboard shown)"
    done

    # Keyboard dismissed with Back: it has to stay dismissed, and the field keep focus, through both rotations.
    adb shell input keyevent 4 # the first Back hides the keyboard and keeps Find open
    wait_for_ime false
    for rotation in 1 0; do
      set_rotation "$rotation"
      assert_field_state "$field" "$other" "$rotation" "$seed" "$field keeps focus after rotating to $rotation with the keyboard dismissed"
      wait_for_ime false
      adb exec-out screencap -p > "$out/emulator_audit_find_${field}_rotation${rotation}_dismissed_${theme}.png"
    done
    # Now the caret, after both rotations. The emulator has a hardware keyboard and this run turned "show the IME with a
    # hardware keyboard" on for the taps above, so a key injected into the focused field would raise the soft keyboard (the
    # platform does that, not the app); with the setting off no keyboard can appear and the key reaches the field directly.
    adb shell settings put secure show_ime_with_hard_keyboard 0
    adb shell input text X
    assert_field_state "$field" "$other" 0 "$want" "$field takes the typed character at its caret after both rotations (keyboard dismissed)"
    adb shell input keyevent 67
    assert_field_state "$field" "$other" 0 "$seed" "$field is back to its seed text after delete (keyboard dismissed)"
    # With the keyboard dismissed Back closes Find (the input method may take one Back first if typing made it report itself
    # as shown without a keyboard on screen, so allow a second press).
    for _ in 1 2 3; do
      adb shell input keyevent 4
      sleep 1
      dump="$(ui_dump)"
      grep -Fq "content-desc=\"$field\"" <<<"$dump" || break
    done
    expect_no_text "content-desc=\"$field\"" "Back closes Find after the rotation checks for $field"
    adb shell settings put secure show_ime_with_hard_keyboard 1 # back to what the taps of the next field need
    alive "Find focus across rotation ($field)"
  done
}

# "l t r b" of the first node whose content-desc or text is exactly $1.
node_bounds() {
  ui_dump | awk -v RS='<node ' -v label="$1" '
    (index($0, "content-desc=\"" label "\"") || index($0, "text=\"" label "\"")) &&
    match($0, /bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"/) {
      b = substr($0, RSTART, RLENGTH); gsub(/[^0-9]+/, " ", b);
      split(b, a, " "); print a[1], a[2], a[3], a[4]; exit
    }'
}

# The symbols row above the real keyboard: long press "(" and check that its
# alternates open above the key (so above the keyboard), then pick one.
audit_symbols_ime() {
  local theme="$1" kl kt kr kb al at ar ab
  # InputMethodManager can report shown before the IME insets settle,
  # especially after rotation. Require a visible key at stable coordinates.
  local UI_DUMP_FLAGS="" bounds="" previous="" ready=false
  adb shell input tap "$lx" "$ly"
  wait_for_ime true
  for _ in {1..10}; do
    bounds="$(node_bounds "(" || true)"
    if [[ -n "$bounds" && "$bounds" == "$previous" ]]; then
      read -r kl kt kr kb <<<"$bounds"
      if (( kr > kl && kb > kt && kb < sh )); then
        ready=true
        break
      fi
    fi
    previous="$bounds"
    sleep 0.4
  done
  if [[ "$ready" != true ]]; then
    echo "::error::The symbols row has no stable ( key while the keyboard is shown"
    ui_dump > "$out/failure.xml" || true
    adb exec-out screencap -p > "$out/failure.png" || true
    return 1
  fi
  # The alternates popup lives in a separate window.
  UI_DUMP_FLAGS=--windows
  adb shell input swipe "$(((kl + kr) / 2))" "$(((kt + kb) / 2))" "$(((kl + kr) / 2))" "$(((kt + kb) / 2))" 1200
  sleep 1
  expect_text '="()"' 'long press on ( opens its alternates'
  read -r al at ar ab < <(node_bounds "()") && [ -n "${al:-}" ] || { echo "::error::alternate () has no bounds"; return 1; }
  if [ "$ab" -gt "$kt" ] || [ "$al" -lt 0 ] || [ "$ar" -gt "$sw" ]; then
    echo "::error::The alternates [$al,$at][$ar,$ab] must sit above the key (top $kt) and inside the screen"
    adb exec-out screencap -p > "$out/failure.png" || true
    return 1
  fi
  adb exec-out screencap -p > "$out/emulator_audit_symbols_ime_${theme}.png"
  adb shell input tap "$(((al + ar) / 2))" "$(((at + ab) / 2))"
  expect_no_text '="()"' 'choosing an alternate closes the popup'
  alive "symbols alternates with the keyboard shown"
  adb shell input keyevent 4
  wait_for_ime false
}

audit_launch no "Ferride Dark Modern"
adb exec-out screencap -p > "$out/emulator_audit_dark_app_light_os.png"
audit_find_ime dark
# Focus, caret and keyboard across a rotation do not depend on the colour theme: once, in the dark one, keeps the run short.
audit_find_focus_across_rotation dark
audit_symbols_ime dark
audit_launch yes "Ferride Light Modern"
adb exec-out screencap -p > "$out/emulator_audit_light_app_dark_os.png"
audit_find_ime light
audit_symbols_ime light

# Dark-typed custom theme whose independently supplied chrome color is light.
adb shell run-as dev.ferride.debug mkdir -p files/themes
printf '%s\n' '{"name":"Audit Chrome","type":"dark","colors":{"activityBar.background":"#FFFFFF","activityBar.foreground":"#1F1F1F","activityBar.inactiveForeground":"#616161"}}' |
  adb shell -T 'run-as dev.ferride.debug sh -c "cat > files/themes/ui-audit-theme.json"'
audit_launch no "Audit Chrome"
adb exec-out screencap -p > "$out/emulator_audit_custom_white_chrome.png"
restore_audit_settings
trap - EXIT
adb logcat -d -t 400 > "$out/logcat.txt" || true
ls -la "$out"
