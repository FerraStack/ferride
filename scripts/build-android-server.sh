#!/usr/bin/env bash
# Build a standalone language server for personal use on Android. No install, signing or upload.
set -euo pipefail

usage() {
  echo "Run bash scripts/build-android-server.sh <sqls|taplo|rust-analyzer> <aarch64|x86_64>" >&2
  exit 2
}

[[ $# == 2 ]] || usage
program=$1
arch=$2
case "$program" in
  sqls)
    repository=sqls-server/sqls
    revision=7fcf633d482b0ff85001a14e470f1e5c32c94840 # v0.2.48
    ;;
  rust-analyzer)
    repository=rust-lang/rust-analyzer
    revision=5ec20d044dbf04895877a55921ddc0ae6e73e127 # 2026-10-19
    ;;
  taplo)
    repository=tamasfe/taplo
    revision=20a9145169437bb1a5629577094f20c01e83369b # taplo-cli 0.10.0
    ;;
  *) usage ;;
esac
case "$arch" in
  x86_64) go_arch=amd64 ;;
  aarch64) go_arch=arm64 ;;
  *) usage ;;
esac

cd "$(dirname "$0")/.."
ndk=30.0.16248370
toolchain=${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}/ndk/$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin
triple=$arch-linux-android
cc=$toolchain/${triple}30-clang
[[ -x "$cc" ]] || { echo "Install ndk;$ndk in the Linux x86_64 Android SDK" >&2; exit 1; }
output=$PWD/target/android-servers/$arch
temp="$(mktemp -d)"
trap 'rm -rf -- "$temp"' EXIT
source_dir=$temp/source
git init -q "$source_dir"
git -C "$source_dir" fetch -q --depth=1 "https://github.com/$repository.git" "$revision"
git -C "$source_dir" checkout -q --detach FETCH_HEAD
[[ "$(git -C "$source_dir" rev-parse HEAD)" == "$revision" ]]

if [[ "$program" == taplo || "$program" == rust-analyzer ]]; then
  crate=taplo-cli
  if [[ "$program" == rust-analyzer ]]; then crate=rust-analyzer; fi
  # Resolve the pinned toolchain from Ferride before changing directories.
  tool="$(rustup show active-toolchain | cut -d ' ' -f1)"
  key="${triple^^}"
  (
    cd "$source_dir"
    env "CC_${triple//-/_}=$cc" \
      "CXX_${triple//-/_}=${cc}++" \
      "AR_${triple//-/_}=$toolchain/llvm-ar" \
      "CARGO_TARGET_${key//-/_}_LINKER=$cc" \
      CARGO_PROFILE_RELEASE_LTO=false CARGO_PROFILE_RELEASE_OPT_LEVEL=1 \
      CARGO_PROFILE_RELEASE_CODEGEN_UNITS=16 CARGO_PROFILE_RELEASE_STRIP=symbols \
      CARGO_TARGET_DIR="$temp/target" \
      cargo +"$tool" build --locked --release -p "$crate" --target "$triple" --bin "$program"
  )
  binary=$temp/target/$triple/release/$program
else
  binary=$temp/sqls
  # The sqlite3 Linux flags include -lpthread. Android provides these functions in libc.
  printf 'INPUT(-lc)\n' > "$temp/libpthread.so"
  (
    cd "$source_dir"
    CC="$cc" CXX="${cc}++" AR="$toolchain/llvm-ar" CGO_LDFLAGS="-L$temp" \
      CGO_ENABLED=1 GOOS=android GOARCH="$go_arch" \
      go build -mod=readonly -trimpath -ldflags="-s -w" -o "$binary" .
  )
fi

# Verify the ABI and 16 KiB page alignment before replacing a previous build.
python3 - "$toolchain/llvm-readelf" "$binary" "$arch" <<'CHECK'
import subprocess, sys
elf, exe, arch = sys.argv[1:]
def read(flag):
    return subprocess.check_output([elf, flag, exe], text=True)

header = read('-h')
if ('AArch64' if arch == 'aarch64' else 'X86-64') not in header:
    sys.exit(f'Unexpected ELF architecture\n{header}')
loads = read('-lW').splitlines()
align = [int(line.split()[-1], 16) for line in loads if line.strip().startswith('LOAD ')]
if not align or min(align) < 16384:
    sys.exit(f'ELF segments not aligned for 16 KiB pages {align}')
print('Android', arch, 'load alignments', align)
CHECK
mkdir -p "$output"
install -m 0755 "$binary" "$output/$program"
(cd "$output" && sha256sum "$program" | tee "$program.sha256")
echo "Built $output/$program from $repository@$revision"
