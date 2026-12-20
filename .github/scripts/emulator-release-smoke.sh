#!/usr/bin/env bash
# Smoke test of the R8-minified release build (signed with the debug key for
# CI only, so installed as dev.ferride.debug): launch, check the Rust core loaded (the status panel shows the
# grammar's language, which comes from the native document), open a file
# through Quick Open, filter the Command Palette and run Change Language Mode,
# then Snippets: Import Snippets File… through the system document picker (a
# snippets file, one that is not made of snippets, and one whose prefix is too long), in both themes: a frame of the command in the
# palette, one of the system picker listing the file, one of the result, and one of the snippet in the
# editor (the light run inserts text of its own, so its frame cannot be the dark run's).
# Usage: emulator-release-smoke.sh <apk> <out-dir>
set -euo pipefail
apk="$1"
out="$2"
mkdir -p "$out"

fail() {
  echo "::error::Release build: $1"
  adb exec-out screencap -p > "$out/release_failure.png" || true
  adb shell uiautomator dump /sdcard/ui_failure.xml > /dev/null 2>&1 && adb pull /sdcard/ui_failure.xml "$out/release_failure.xml" > /dev/null 2>&1 || true
  adb logcat -d -t 600 > "$out/release_logcat.txt" || true
  exit 1
}
editor=${EDITOR_PACKAGE:-dev.ferride.debug}
[[ "$editor" == dev.ferride || "$editor" == dev.ferride.debug ]]
alive() { adb shell pidof "$editor" > /dev/null || fail "crashed during: $1"; }
ui_dump() {
  for _ in 1 2 3 4 5; do
    adb shell rm -f /sdcard/ui.xml > /dev/null 2>&1 || true
    adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1 || true
    if adb shell cat /sdcard/ui.xml 2> /dev/null | grep -q '<hierarchy'; then
      adb shell cat /sdcard/ui.xml
      return 0
    fi
    sleep 2
  done
}
expect_text() { ui_dump | grep -q "text=\"$1\"" || fail "expected \"$1\" on screen: $2"; }
# Like expect_text, for text that is only part of a node's text (a message with a count, a file name).
expect_part() {
  local want="$1" i
  for i in 1 2 3; do
    grep -Fq "$want" <<<"$(ui_dump)" && return 0
    sleep 1
  done
  fail "expected \"$want\" on screen: $2"
}
# Center "x y" of the first node whose attributes match the pattern $1 (up to its bounds), from a dump on stdin.
center_of() {
  grep -o "$1[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" | head -1 |
    sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' |
    awk '{ print int(($1 + $3) / 2), int(($2 + $4) / 2) }'
}
tap_matching() {
  local xy
  xy="$(ui_dump | center_of "$1")" || true
  [ -n "$xy" ] || return 1
  read -r x y <<< "$xy"
  adb shell input tap "$x" "$y"
}

# On a compact window the status bar is replaced by the status panel button: its description starts with "Status panel"
# and then the diagnostic counts. The open file's language is a tile in the panel's sheet, so open the sheet, check the
# text (any attribute: the tile merges its title and subtitle), and close it again with Back.
expect_language_in_panel() {
  local tile="content-desc=\"$1, Language\"" xy x y i found=0 gone=0
  # The tile's merged description is exactly "<Language>, Language": the bare word could be the editor's text or a
  # branch name, which would pass a looser match.
  xy="$(ui_dump | center_of 'content-desc="Status panel')" || true
  [ -n "$xy" ] || fail "no status panel button on screen: $2"
  read -r x y <<< "$xy"
  adb shell input tap "$x" "$y"
  for i in 1 2 3; do
    if ui_dump | grep -Fq "$tile"; then found=1; break; fi
    sleep 1
  done
  [ "$found" = 1 ] || fail "expected the language tile \"$1, Language\" in the status panel: $2"
  adb shell input keyevent 4
  for i in 1 2 3; do
    if ! ui_dump | grep -Fq "$tile"; then gone=1; break; fi
    sleep 1
  done
  [ "$gone" = 1 ] || fail "the status panel did not close: \"$1, Language\" is still on screen: $2"
}

if [[ "$editor" == dev.ferride.debug ]]; then adb uninstall "$editor" >/dev/null 2>&1 || true; fi
adb install -r "$apk"
adb shell cmd uimode night yes
adb logcat -c || true
adb shell am start -W -n "$editor/dev.ferride.MainActivity"
sleep 8
alive "launch"
# main.rs opens at start; "Rust" in the status panel means libferride_ffi loaded
# and the UniFFI bindings survived R8.
expect_language_in_panel "Rust" "language of main.rs (native document)"
adb exec-out screencap -p > "$out/emulator_release_editor_dark.png"

# Quick Open (Ctrl+P): open web/app.ts. Key codes: CTRL_LEFT=113, SHIFT_LEFT=59, P=44, ENTER=66, ESCAPE=111.
quick_file() {
  local query=$1 filename=$2
  if [[ "$query" == app ]]; then
    adb shell input keycombination 113 44
  else
    # Open Editors is either the file header or a dedicated button on the tab strip.
    tap_matching 'content-desc="Open editors in ' || tap_matching 'text="app.ts"' || fail "missing editor header"
    expect_part 'content-desc="Search files"' "phone editor list"
    tap_matching 'content-desc="Search files"' || fail "missing file search button"
  fi
  expect_part "Search files by name" "Quick Open is ready before typing"
  adb shell input text "$query"
  expect_part "text=\"$filename\"" "Quick Open found the requested file"
  adb shell input keyevent 66
  sleep 2
}
quick_file app app.ts
alive "Quick Open"
expect_language_in_panel "TypeScript" "language after opening app.ts"

# Command Palette (Ctrl+Shift+P).
open_commands() {
  local attempt dump
  adb shell input keycombination 113 59 44
  for attempt in 1 2 3; do
    sleep 1
    dump="$(ui_dump || true)"
    if grep -Eq 'Search commands|Focus Problems|Change File Encoding|Change Language Mode' <<<"$dump"; then
      adb shell input keyevent 123
      return 0
    fi
    if grep -Fq "Search files by name" <<<"$dump"; then
      adb shell input keyevent 111
      sleep 1
    fi
    tap_matching 'content-desc="Show All Commands"' || true
  done
  fail "the Commands palette did not open"
}
open_commands
alive "Command Palette"
adb shell input text "language"
sleep 2
expect_text "Change Language Mode" "the Command Palette filtering commands"
adb exec-out screencap -p > "$out/emulator_release_palette_dark.png"

# Run the highlighted command (Enter): Change Language Mode opens its picker.
adb shell input keyevent 66
sleep 2
alive "running Change Language Mode from the palette"
expect_text "Auto Detect" "Change Language Mode picker"
adb shell input keyevent 111
sleep 1
# Escape can close Gboard while leaving the language picker open.
# Advance only after returning to app.ts. Avoid switching the file language.
if grep -Fq "Auto Detect" <<<"$(ui_dump)"; then
  echo "Picker still open after Escape. Tap Auto Detect in the sample."
  tap_matching 'text="Auto Detect"' || fail "missing Auto Detect option"
  sleep 2
fi
expect_part "app.ts" "returned to the editor after Change Language Mode"
alive "closing the picker"

# ---- Snippets: Import Snippets File… through the system document picker (the release build) ----------
# The real route: the palette command opens the document picker, the app reads the file and installs
# it. A snippets file reports its count and its prefix is usable at once; a file that is not made of
# snippets, or has a prefix over 64 UTF-16 units, is refused with that wording and the installed ones
# stay. Dark, then light.
fixtures="$(dirname "$0")/../fixtures/snippets"
adb shell mkdir -p /sdcard/Download
for f in rust.json rust-light.json python.json long-prefix.json; do
  adb push "$fixtures/$f" "/sdcard/Download/$f" > /dev/null
  adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file:///sdcard/Download/$f" > /dev/null 2>&1 || true
done

# Looks for $1 on screen until it is there, and takes the screenshot at once: the message of an import
# stays up for four seconds. (The dump writes an apostrophe as &apos;: $1 has none.)
expect_text_shot() {
  local want="$1" shot="$2" i
  for i in 1 2 3 4 5 6 7 8; do
    if ui_dump | grep -Fq "$want"; then
      adb exec-out screencap -p > "$out/$shot.png"
      return 0
    fi
  done
  adb exec-out screencap -p > "$out/${shot}_failure.png" || true
  fail "expected \"$want\" on screen: $3"
}

palette_run() { # $1 = what to type after the ">" (spaces as %s)
  open_commands
  adb shell input text "$1"
  sleep 1
}

# In the system document picker: the file is listed in the folder it opens on, or under Downloads.
# $1 = the file, $2 = the screenshot of the picker with the file listed (taken before it is tapped).
pick_in_documents_ui() {
  local attempt
  for attempt in 1 2 3; do
    if ui_dump | grep -Fq "text=\"$1\""; then
      adb exec-out screencap -p > "$out/$2.png"
      tap_matching "text=\"$1\"" && return 0
    fi
    tap_matching 'content-desc="Show roots"' || true
    sleep 1
    tap_matching 'text="Downloads"' || true
    sleep 2
  done
  adb exec-out screencap -p > "$out/release_import_picker_failure.png" || true
  ui_dump > "$out/release_import_picker_failure.xml" || true
  return 1
}

# $1 = file in Downloads, $2 = text the message must hold, $3 = screenshot name (the command, the picker
# and the result are $3_command, $3_picker and $3).
import_through_picker() {
  palette_run "import%ssnippets"
  expect_part "Import Snippets File" "the palette lists the import command"
  adb exec-out screencap -p > "$out/$3_command.png"
  adb shell input keyevent 66
  sleep 3
  alive "opening the document picker"
  adb shell dumpsys activity activities | grep -iE "(topResumedActivity|mResumedActivity).*documentsui" > /dev/null ||
    fail "Import Snippets File did not show the system document picker"
  pick_in_documents_ui "$1" "$3_picker" || fail "the document picker does not list $1"
  expect_text_shot "$2" "$3" "the result of importing $1"
  alive "importing $1"
}

# Insert Snippet lists the imported snippet by its prefix and inserts it into the open Rust file.
# $1 = screenshot name, $2 = what only this run's file inserts after "imported ": it must not be in the
# document before, so the frame after is this run's own edit and not text an earlier run left.
use_imported_snippet() {
  if ui_dump | grep -Fq "imported $2"; then
    fail "\"imported $2\" is already in the document: the insertion would not be a fresh edit"
  fi
  palette_run "insert%ssnippet"
  expect_part "Insert Snippet" "the palette lists Insert Snippet"
  adb shell input keyevent 66
  sleep 2
  adb shell input text "zzimport"
  sleep 2
  expect_part "Imported by the smoke test" "the Insert Snippet picker lists the imported snippet"
  adb exec-out screencap -p > "$out/$1.png"
  adb shell input keyevent 66
  sleep 2
  alive "inserting the imported snippet"
  expect_part "imported $2" "the imported snippet is in the editor"
  adb exec-out screencap -p > "$out/$1_inserted.png"
}

# A Rust file is open, so the import has a language and Insert Snippet lists Rust snippets.
quick_file main main.rs
expect_language_in_panel "Rust" "language after opening main.rs"

import_through_picker rust.json "Imported 1 snippet for Rust" emulator_release_import_ok_dark
import_through_picker python.json "import python.json:" emulator_release_import_refused_dark
import_through_picker long-prefix.json "64 UTF-16 units" emulator_release_import_prefix_refused_dark
use_imported_snippet emulator_release_import_usable_dark name

adb shell cmd uimode night no
sleep 4
alive "switching to the light theme"
import_through_picker rust-light.json "Imported 1 snippet for Rust" emulator_release_import_ok_light
import_through_picker python.json "import python.json:" emulator_release_import_refused_light
import_through_picker long-prefix.json "64 UTF-16 units" emulator_release_import_prefix_refused_light
use_imported_snippet emulator_release_import_usable_light light
echo "snippet import through the document picker: OK"

if adb logcat -d | grep -E "FATAL EXCEPTION|UnsatisfiedLinkError|ClassNotFoundException|NoSuchMethodError" | grep -i ferride; then
  fail "runtime error in logcat"
fi
echo "release smoke test: OK"
