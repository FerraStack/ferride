#!/usr/bin/env bash
# Personal Android editor check only. Build gopls and a minimal local Go
# installation for standard-library work. No package signing or publication.
set -euo pipefail
case "${1:-}" in
  aarch64) arch=arm64 ;;
  x86_64) arch=amd64 ;;
  *) echo "Usage: bash $0 aarch64|x86_64" >&2; exit 2 ;;
esac
ndk=${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}/ndk/30.0.16248370
tool=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin
cc=$tool/$1-linux-android30-clang
test -x "$cc"
output=$PWD/target/android-servers/$1
mkdir -p "$output"
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
cd "$tmp"
# This is a read-only checkout of the existing Ferrux Go recipe. Its paths
# address dev.ferrux on Android. Do not use the ordinary Termux prefix.
revision=1b0cae64d3054695bdd1e98253fd79a672805706
TERMUX_PREFIX=/data/data/dev.ferrux/files/usr
TERMUX_SCRIPTDIR=$tmp/recipes
git init -q recipes
git -C recipes fetch --no-tags --depth 1 -q \
  https://github.com/FerraStack/ferrux-packages.git "$revision"
test "$(git -C recipes rev-parse FETCH_HEAD)" = "$revision"
git -C recipes checkout -q FETCH_HEAD -- packages/golang
recipes=$TERMUX_SCRIPTDIR/packages/golang
hash=ecbadb99091a3f46e31f5f934b068b1864eafa7995211b39eaddf76996045fe5
curl -fsSL --retry 4 --proto '=https' --max-time 300 https://go.dev/dl/go1.27.2.linux-amd64.tar.gz -o go.tgz
echo "$hash  go.tgz" | sha256sum --check -
tar xzf go.tgz
termux_error_exit() { echo "$1" >&2; exit 1; }
(
  cd go
  # The same transformations as scripts/build/setup/termux_setup_golang.sh.
  for name in fix-hardcoded-etc-resolv-conf remove-pidfd remove-futex_time64 fix-android-netlink; do
    source "$recipes/patch-script/$name.sh"
  done
  for name in src-cgocfg src-os-exec_posix.go src-os-executable_procfs.go src-runtime-runtime1.go; do
    sed "s|@TERMUX_PREFIX@|$TERMUX_PREFIX|g" "$recipes/$name.patch" | patch --silent -p1
  done
)
export GOROOT=$tmp/go PATH=$tmp/go/bin:$PATH GOTOOLCHAIN=local GOPATH=$tmp/gopath GOCACHE=$tmp/cache
export GOOS=android GOARCH=$arch CGO_ENABLED=1 GOENV=off GO_LDSO=/system/bin/linker64
export CC=$cc CXX=$cc++ AR=$tool/llvm-ar CGO_LDFLAGS="-Wl,-z,max-page-size=16384"
prefix=$tmp/prefix
root=$prefix/lib/go
tools=$root/pkg/tool/android_$arch
mkdir -p "$root/bin" "$tools" "$root/pkg/include" "$prefix/bin"
cp -r go/{VERSION,LICENSE,PATENTS,src,lib,go.env} "$root"
cp go/pkg/include/* "$root/pkg/include/"
find "$root/src" -name testdata -type d -prune -exec rm -rf -- {} +
opts=(-trimpath -ldflags "-s -w -X runtime.defaultGOROOT=$TERMUX_PREFIX/lib/go")
go version
go build "${opts[@]}" -o "$root/bin/" cmd/go cmd/gofmt
go build "${opts[@]}" -o "$tools/" cmd/compile cmd/asm cmd/link cmd/buildid cmd/vet
ln -s ../lib/go/bin/go "$prefix/bin/go"
ln -s ../lib/go/bin/gofmt "$prefix/bin/gofmt"
# The temporary GOPATH, including downloaded modules, is removed on exit.
go install -modcacherw "${opts[@]}" golang.org/x/tools/gopls@v0.25.0
cp "$GOPATH/bin/android_$arch/gopls" "$prefix/bin/"
for program in "$prefix/bin/gopls" "$root"/bin/* "$tools"/*; do
  echo "Checking $program"
  "$tool/llvm-readelf" --program-headers "$program" | grep '^  LOAD' | awk '
    $NF !~ /^0x(4000|8000|10000)$/ { bad=1 } END { exit (NR==0 || bad) }'
done
tar -C "$prefix" -czf "$output/go-tools.tar.gz" bin lib
cd "$output"
sha256sum go-tools.tar.gz | tee go-tools.sha256
