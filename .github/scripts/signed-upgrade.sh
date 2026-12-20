#!/usr/bin/env bash
# Only the disposable Google APIs x86_64 emulator. Lomio uses the ARM64 native bridge.
set -euo pipefail
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
trap 'adb exec-out screencap -p > results/last.png || true; adb logcat -d -b crash > results/crash.txt || true' EXIT
adb shell getprop ro.product.cpu.abilist | tee results/abi.txt
adb shell settings put global hide_error_dialogs 1
start() {
  local pkg=$1 stage=$2 entry=$1.MainActivity
  [[ "$pkg" != dev.ferrux ]] || entry=dev.ferrux.app.MainActivity
  adb shell am start -W -n "$pkg/$entry"
  sleep 7
  adb shell pidof "$pkg"
  adb exec-out screencap -p > "results/$stage-$pkg.png"
  adb shell am force-stop "$pkg"
}
install_set() {
  local stage=$1
  for key in fe fx gl lo; do adb install -r "artifacts/$stage/$key.apk"; done
  for p in dev.ferride dev.ferrux com.cboyxd.gitlab dev.lomio; do
    adb shell dumpsys package "$p" | grep -E 'versionName=|versionCode=' | tee "results/$stage-$p-version.txt"
  done
  adb shell dumpsys package dev.ferride | grep -F 'dev.ferrux.permission.API: granted=true'
}
if [[ "$TEST_EDIT" == true ]]; then
  install_set updated
  bash .github/scripts/emulator-screenshots.sh artifacts/updated/fe.apk results --lomio-only artifacts/updated/lo.apk
  test -z "$(adb logcat -d -b crash | grep -E 'FATAL EXCEPTION|Fatal signal' || true)"
  exit 0
fi
install_set baseline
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
test -z "$(adb logcat -d -b crash | grep -E 'FATAL EXCEPTION|Fatal signal' || true)"
