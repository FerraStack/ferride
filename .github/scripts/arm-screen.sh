#!/usr/bin/env bash
set -eu
mkdir -p results
adb shell settings put global hide_error_dialogs 1
adb shell getprop ro.product.cpu.abilist
echo "Bridge $(adb shell getprop ro.dalvik.vm.native.bridge)"
apk=android/app/build/outputs/apk/play/release/app-play-arm64-v8a-release.apk
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
adb install "$apk"
adb logcat -c
adb shell am start -W -n dev.ferride.debug/dev.ferride.MainActivity
sleep 9
adb logcat -d > results/main-log.txt
adb logcat -b crash -d > results/crashes.txt
adb exec-out screencap -p > results/start.png
adb shell uiautomator dump /sdcard/trace.xml
adb exec-out cat /sdcard/trace.xml > results/ui.xml
grep -E 'armtrace|ferride_ffi|panicked at|FATAL EXCEPTION|[F] libc' results/main-log.txt | head -32
if grep -q 'Fatal signal' results/crashes.txt; then
  symbols="$(find target/aarch64-linux-android/release -name libferride_ffi.so | head -1)"
  addrs="$(sed -nE 's/^.*#[0-9]+ pc ([0-9a-f]+) .*dev\.ferride\.debug.*\.apk.*/0x\1/p' results/crashes.txt | head -25)"
  echo "$symbols $addrs"
  if [[ -n "$addrs" ]]; then
    "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-addr2line" -p -i -C -f -e "$symbols" $addrs | tee results/symbols.txt
  fi
  exit 1
fi
adb shell pidof dev.ferride.debug
grep -q hello-ferride results/ui.xml
bash .github/scripts/emulator-release-smoke.sh "$apk" results
