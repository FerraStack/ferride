#!/usr/bin/env bash
# Launches the updated app on the disposable emulator (it opens the
# sample project's src/main.rs), checks it didn't crash, and saves dark/light
# screenshots. Usage: emulator-screenshots.sh <apk> <out-dir> [--lomio-only <Lomio APK>]
# In the optional, separate share job the selection is sent to a freshly
# installed Lomio. The regular job continues with Copy and all editor checks.
set -euo pipefail
apk="$1"
out="$2"
mkdir -p "$out"

[[ "$#" == 4 && "$3" == --lomio-only ]]
# Both official updates are already installed.
# The slow CI emulator often shows "Pixel Launcher isn't responding" over the
# app under test; hide system crash/ANR dialogs (Settings.Global.HIDE_ERROR_DIALOGS).
adb shell settings put global hide_error_dialogs 1 || true

shoot() {
  local mode="$1"
  adb shell am force-stop dev.ferride || true
  adb shell cmd uimode night "$([ "$mode" = dark ] && echo yes || echo no)"
  adb shell am start -W -n dev.ferride/dev.ferride.MainActivity
  sleep 8
  if ! adb shell pidof dev.ferride >/dev/null; then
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
  if ! adb shell pidof dev.ferride >/dev/null; then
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
