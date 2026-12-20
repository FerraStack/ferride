#!/usr/bin/env bash
# Source-built real servers for Android phones and a disposable x86_64 emulator. No binaries uploaded.
set -euo pipefail
case "$1" in
  device-sql)
    repository=sqls-server/sqls
    revision=7fcf633d482b0ff85001a14e470f1e5c32c94840
    program=sqls
    ;;
  device-toml)
    repository=tamasfe/taplo
    revision=20a9145169437bb1a5629577094f20c01e83369b
    program=taplo
    ;;
  *) exit 2 ;;
esac
arch=${2:-x86_64}
case "$arch" in
  x86_64) go_arch=amd64 ;;
  aarch64) go_arch=arm64 ;;
  *) exit 2 ;;
esac
ndk=30.0.16248370
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --install "ndk;$ndk" >/dev/null
toolchain=$ANDROID_HOME/ndk/$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin
triple=$arch-linux-android
output=$PWD/device-bin/$arch
mkdir -p "$output"
source_dir=$RUNNER_TEMP/$program
if [[ ! -d "$source_dir" ]]; then
  git init -q "$source_dir"
  git -C "$source_dir" fetch -q --depth=1 "https://github.com/$repository.git" "$revision"
  git -C "$source_dir" checkout -q --detach FETCH_HEAD
fi
[[ "$(git -C "$source_dir" rev-parse HEAD)" == "$revision" ]]
export CC=$toolchain/${triple}30-clang
export CXX=$toolchain/${triple}30-clang++
export AR=$toolchain/llvm-ar
if [[ "$program" == taplo ]]; then
  rustup toolchain install || rustup show
  rustup target add "$triple"
  tool="$(rustup show active-toolchain | cut -d ' ' -f1)"
  cd "$source_dir"
  key="${triple^^}"
  # Build scripts running on the Linux host must use the host compiler.
  unset CC CXX AR
  env "CC_${triple//-/_}=$toolchain/${triple}30-clang" \
    "CXX_${triple//-/_}=$toolchain/${triple}30-clang++" \
    "AR_${triple//-/_}=$toolchain/llvm-ar" \
    "CARGO_TARGET_${key//-/_}_LINKER=$toolchain/${triple}30-clang" \
    CARGO_PROFILE_RELEASE_LTO=false CARGO_PROFILE_RELEASE_OPT_LEVEL=1 \
    CARGO_PROFILE_RELEASE_CODEGEN_UNITS=16 CARGO_PROFILE_RELEASE_STRIP=symbols \
    cargo +"$tool" build --locked --release -p taplo-cli --target "$triple" --bin taplo
  cp "target/$triple/release/taplo" "$output/$program"
else
  cd "$source_dir"
  go version
  # sqlite3's Linux build flag also applies to Android. Bionic supplies pthread in libc.
  mkdir -p "$RUNNER_TEMP/bionic"
  printf 'INPUT(-lc)\n' > "$RUNNER_TEMP/bionic/libpthread.so"
  CGO_LDFLAGS="-L$RUNNER_TEMP/bionic" CGO_ENABLED=1 GOOS=android GOARCH="$go_arch" go build -mod=readonly -trimpath \
    -ldflags="-s -w" -o "$output/$program" .
fi
file "$output/$program"
"$toolchain/llvm-readelf" -d "$output/$program" | grep NEEDED
python3 - "$toolchain/llvm-readelf" "$output/$program" "$arch" <<'CHECK'
import subprocess, sys
elf, exe, arch = sys.argv[1:]
header = subprocess.check_output([elf, '-h', exe], text=True)
assert ('AArch64' if arch == 'aarch64' else 'X86-64') in header, header
loads = subprocess.check_output([elf, '-lW', exe], text=True).splitlines()
align = [int(line.split()[-1],16) for line in loads if line.strip().startswith('LOAD ')]
assert len(align) and min(align) >= 16384, align
print('Android', arch, 'load alignments', align)
CHECK
sha256sum "$output/$program"
