#!/usr/bin/env bash
# Only the disposable Google APIs x86_64 emulator. Lomio uses the ARM64 native bridge.
set -euo pipefail
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
trap 'adb exec-out screencap -p > results/last.png || true; adb logcat -d -b crash > results/crash.txt || true' EXIT
adb shell getprop ro.product.cpu.abilist | tee results/abi.txt
adb shell settings put global hide_error_dialogs 1
check_crashes() {
  # Save the full crash buffer. Only exempt identified system apps on the stock
  # Google image. Unattributed errors and all app failures must still fail CI.
  adb logcat -d -b crash > results/crash.txt
  python3 - <<'CHECKCRASH'
from pathlib import Path
import re
log = Path("results/crash.txt").read_text(errors="replace")
for crash in re.split(r"(?=FATAL EXCEPTION|Fatal signal)", log)[1:]:
    process = re.search(r"Process: ([^,\n]+), PID:", crash)
    if crash.startswith("FATAL EXCEPTION") and process and process[1] == "com.google.android.apps.youtube.music":
        print("Unrelated crash in the bundled YouTube Music app. See results/crash.txt")
        continue
    # On the API 34 image Google Search can SIGILL during boot. Require the
    # matching pid and full process name from its tombstone, never a substring.
    native = re.match(r"Fatal signal 4 \(SIGILL\),.*?, pid (\d+) \(", crash)
    tombstone = re.search(r"pid: (\d+), tid: \d+, name: .*?>>> (\S+) <<<", crash)
    if (native and tombstone and native[1] == tombstone[1]
            and tombstone[2] == "com.google.android.googlequicksearchbox:search"
            and "Cmdline: " + tombstone[2] + "\n" in crash):
        print(f"Google Search SIGILL in emulator system process {native[1]}. See results/crash.txt")
        continue
    raise SystemExit(crash[:2000])
CHECKCRASH
}
start() {
  local pkg=$1 stage=$2 entry=$1.MainActivity
  [[ "$pkg" != dev.ferrux ]] || entry=dev.ferrux.app.MainActivity
  adb shell am start -W -n "$pkg/$entry"
  sleep 7
  adb shell pidof "$pkg"
  adb exec-out screencap -p > "results/$stage-$pkg.png"
  adb shell am force-stop "$pkg"
}
if [[ "$PROJECT_TEST" == true ]]; then
  adb install --abi x86_64 artifacts/updated/ferrux/ferrux-*.apk
  adb install --abi arm64-v8a artifacts/updated/ferride/ferride-play-arm64-v8a-1.3.0.apk
  adb shell dumpsys package dev.ferrux | grep -F 'primaryCpuAbi=x86_64'
  adb shell dumpsys package dev.ferride | grep -F 'primaryCpuAbi=arm64-v8a'
  adb shell dumpsys package dev.ferride | grep -F 'dev.ferrux.permission.API: granted=true'
  python3 -I -B .github/scripts/signed-terminal.py results
  bash .github/scripts/signed-navigate.sh
  check_crashes
  exit 0
fi
if [[ "$ACCESS_TEST" == true ]]; then
  adb install artifacts/updated/lomio/lomio-1.3.0-arm64-v8a.apk
  adb install artifacts/updated/ferride/ferride-foss-x86_64-1.3.0.apk
  python3 -I -B .github/scripts/emulator-local-chat.py results model.gguf
  check_crashes
  exit 0
fi
if [[ "$PALETTE_TEST" == true ]]; then
  adb install --abi arm64-v8a artifacts/editor.apk
  python3 -I -B .github/scripts/emulator-local-chat.py results unused
  check_crashes
  exit 0
fi
if [[ "$POCKET_TEST" == true ]]; then
  adb install artifacts/updated/lomio/lomio-1.3.0-arm64-v8a.apk
  adb install artifacts/pocket.apk
  python3 -I -B .github/scripts/emulator-local-chat.py results unused
  check_crashes
  exit 0
fi
if [[ "$LOCALES" == true ]]; then
  adb install artifacts/updated/lomio/lomio-1.3.0-arm64-v8a.apk
  python3 -I -B .github/scripts/signed-terminal.py results
  check_crashes
  exit 0
fi
if [[ "$TERMINAL_ONLY" == true ]]; then
  adb install artifacts/baseline/ferrux/ferrux-1.2.0.apk
  python3 -I -B .github/scripts/signed-terminal.py results
  check_crashes
  exit 0
fi
if [[ "$GITLAB_TABS" == true ]]; then
  python3 -I -B .github/scripts/signed-tabs.py
  check_crashes
  exit 0
fi
if [[ "$PHONE_CHECK" == true ]]; then
  level="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  [[ "$level" == 35 || "$level" == 36 ]]
  echo "Native bridge $(adb shell getprop ro.dalvik.vm.native.bridge)"
  apk=artifacts/updated
  adb install -r --abi arm64-v8a "$apk/fx.apk"
  adb install -r --abi arm64-v8a "$apk/lo.apk"
  adb install -r "$apk/gl.apk"
  adb shell pm grant dev.ferrux android.permission.POST_NOTIFICATIONS
  for pkg in dev.ferrux dev.lomio com.cboyxd.gitlab; do
    if [[ "$pkg" != com.cboyxd.gitlab ]]; then
      adb shell dumpsys package "$pkg" | grep -F 'primaryCpuAbi=arm64-v8a'
    fi
    start "$pkg" "api-$level"
    check_crashes
  done
  flavor=foss
  if [[ "$level" == 35 ]]; then flavor=play; fi
  EDITOR_PACKAGE=dev.ferride bash .github/scripts/emulator-release-smoke.sh \
    "$apk"/ferride/ferride-$flavor-arm64-v8a-*.apk results
  adb shell dumpsys package dev.ferride | grep -F 'primaryCpuAbi=arm64-v8a'
  adb shell dumpsys package dev.ferride | grep -F 'dev.ferrux.permission.API: granted=true'
  check_crashes
  echo "Verified signed Android $level APKs using ARM64 translation and $flavor editor"
  exit 0
fi
if [[ "$ARM_PROBE" == true ]]; then
  echo "Native bridge $(adb shell getprop ro.dalvik.vm.native.bridge)"
  check_arm() {
    local variant=$1 apk=$2 pkg=$3 activity="${4:-dev.ferride.MainActivity}" label="${5:-hello-ferride}"
    adb install -r --abi arm64-v8a "$apk"
    adb shell dumpsys package "$pkg" | grep 'primaryCpuAbi=arm64-v8a'
    if [[ "$pkg" == dev.ferrux ]]; then
      adb shell pm grant "$pkg" android.permission.POST_NOTIFICATIONS
    fi
    adb logcat -c
    adb shell am start -W -n "$pkg/$activity"
    sleep 10
    for attempt in 1 2 3; do
      adb shell rm -f /sdcard/ui.xml
      if ! adb shell uiautomator dump /sdcard/ui.xml >/dev/null ||
         ! adb exec-out cat /sdcard/ui.xml > "results/$variant.xml"; then
        sleep 1
        continue
      fi
      if grep -Fq "Pixel Launcher isn't responding" "results/$variant.xml"; then
        cp "results/$variant.xml" "results/launcher-$attempt.xml"
        echo "Waiting for the unrelated Pixel Launcher on the emulator"
        python3 - "results/$variant.xml" <<'WAITBTN'
import re, subprocess, sys, xml.etree.ElementTree as ET
wait = next(n for n in ET.parse(sys.argv[1]).iter("node") if n.get("text") == "Wait")
l, t, r, b = map(int, re.findall(r"\d+", wait.get("bounds")))
subprocess.run(["adb", "shell", "input", "tap", str((l+r)//2), str((t+b)//2)], check=True)
WAITBTN
        sleep 2
        continue
      fi
      if grep -q "$label" "results/$variant.xml"; then break; fi
      sleep 2
    done
    adb exec-out screencap -p > "results/$variant.png"
    adb logcat -d > "results/$variant-logcat.txt"
    if adb shell pidof "$pkg" && grep -q "$label" "results/$variant.xml"; then
      echo "$variant opened the expected screen" | tee -a results/arm-status.txt
    else
      echo "$variant startup failed" | tee -a results/arm-status.txt
      grep -Ei '(fatal|abort|rust|failed to|SIG[A-Z]{3,}|ndk_translation|libffi|jni|panicked|linker|F DEBUG)' "results/$variant-logcat.txt" | tail -60 || true
    fi
    adb shell am force-stop "$pkg"
  }
  check_arm terminal artifacts/baseline/fx.apk dev.ferrux dev.ferrux.app.MainActivity "Download and install"
  grep -q 'terminal opened' results/arm-status.txt
  check_arm candidate artifacts/candidate/app-play-arm64-v8a-release.apk dev.ferride.debug
  grep -q 'candidate opened' results/arm-status.txt
  check_crashes
  bash .github/scripts/emulator-release-smoke.sh artifacts/candidate/app-play-arm64-v8a-release.apk results
  check_crashes
  exit 0
fi
if [[ "$PROBE_PERMISSIONS" == true ]]; then
  level="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  [[ "$level" == 30 || "$level" == 31 ]]
  for stage in baseline updated; do
    path="artifacts/$stage"
    [[ -d "$path" ]] || continue
    adb install -r "$path/fx.apk"
    start dev.ferrux "$stage"
    for flavor in foss play; do
      adb install -r "$path"/ferride/ferride-"$flavor"-x86_64-*.apk
      start dev.ferride "$stage-$flavor"
      adb shell dumpsys package dev.ferride | grep -F 'dev.ferrux.permission.API' | tee "results/$stage-$flavor-permission.txt"
      if [[ "$level" == 30 ]]; then
        if grep -q 'granted=true' "results/$stage-$flavor-permission.txt"; then
          echo "::error::Unexpected access on Android 11 with different production certificates"
          exit 1
        fi
        echo "Android 11 · $stage $flavor: Ferrux correctly unavailable with distinct signing keys"
      else
        grep -q 'granted=true' "results/$stage-$flavor-permission.txt"
        echo "Android 12 · $stage $flavor: Ferrux recognized the production Ferride signer"
      fi
    done
  done
  check_crashes
  exit 0
fi
install_set() {
  local stage=$1
  if [[ "$LOMIO_ONLY" == true ]]; then
    adb install -r "artifacts/$stage/lo.apk"
    adb shell dumpsys package dev.lomio | grep -E 'versionName=|versionCode=|primaryCpuAbi=' | tee "results/$stage-dev.lomio-version.txt"
    grep -F 'primaryCpuAbi=arm64-v8a' "results/$stage-dev.lomio-version.txt"
    return
  fi
  for key in fe fx gl lo; do adb install -r "artifacts/$stage/$key.apk"; done
  for p in dev.ferride dev.ferrux com.cboyxd.gitlab dev.lomio; do
    adb shell dumpsys package "$p" | grep -E 'versionName=|versionCode=|primaryCpuAbi=' | tee "results/$stage-$p-version.txt"
  done
  adb shell dumpsys package dev.ferride | grep -F 'dev.ferrux.permission.API: granted=true'
}
if [[ "$TEST_EDIT" == true ]]; then
  install_set updated
  grep -F 'primaryCpuAbi=arm64-v8a' results/updated-dev.ferride-version.txt
  grep -F 'primaryCpuAbi=arm64-v8a' results/updated-dev.lomio-version.txt
  bash .github/scripts/emulator-screenshots.sh artifacts/updated/fe.apk results --lomio-only artifacts/updated/lo.apk
  check_crashes
  exit 0
fi
install_set baseline
if [[ "$TEST_HISTORY" == true ]]; then
  HISTORY_STEP=seed python3 -I -B .github/scripts/emulator-local-chat.py results model.gguf
  adb shell am force-stop dev.lomio
  if [[ -d artifacts/updated ]]; then
    install_set updated
    HISTORY_STEP=verify python3 -I -B .github/scripts/emulator-local-chat.py results model.gguf
  else
    HISTORY_STEP=restart python3 -I -B .github/scripts/emulator-local-chat.py results model.gguf
  fi
  check_crashes
  exit 0
fi
for app in dev.ferride dev.lomio dev.ferrux com.cboyxd.gitlab; do start "$app" baseline; done
python3 -I -B .github/scripts/signed-terminal.py results
if [[ -d artifacts/updated ]]; then
  install_set updated
  for app in dev.ferrux com.cboyxd.gitlab dev.lomio dev.ferride; do
    start "$app" updated
    ! cmp -s "results/baseline-$app-version.txt" "results/updated-$app-version.txt" || exit 1
  done
  echo "Installed the four updates without uninstalling or clearing app data"
  bash .github/scripts/emulator-screenshots.sh artifacts/updated/fe.apk results --lomio-only artifacts/updated/lo.apk
  bash .github/scripts/signed-navigate.sh
fi
check_crashes
