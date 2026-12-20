#!/usr/bin/env bash
# Build UltraJSON from its PyPI sources against the exact Ferrux Python
# distribution, for use by python-lsp-server on Android. Linux x86_64.
# No executable in the Python package runs on the build machine.
set -euo pipefail
case "${1:-}" in
  x86_64)
    arch=x86_64
    abi=x86_64
    sha=ab80cc3da6ac3e0525b0e516be77d2d6048ee3c4357d3cfd049496cff56b3a6b
    ;;
  aarch64)
    arch=aarch64
    abi=arm64_v8a
    sha=d0036a68dc5274036bed361a327e4c530da031a689e1abc3cd3019af2a20bc43
    ;;
  *) echo "usage: bash $0 aarch64|x86_64" >&2; exit 2 ;;
esac
sdk=${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}/ndk/30.0.16248370
tool=$sdk/toolchains/llvm/prebuilt/linux-x86_64/bin
cc=$tool/$arch-linux-android30-clang
test -x "$cc"
dest=$PWD/target/android-servers/$arch
mkdir -p "$dest"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
cd "$tmp"
fetch() {
  curl --fail --silent --show-error --location --retry 4 --proto '=https' --max-time 300 "$1" -o "$2"
  echo "$3  $2" | sha256sum --check -
}
fetch "https://github.com/FerraStack/ferrux-packages/releases/download/repo-$arch/python_3.14.8_$arch.deb" python.deb "$sha"
fetch https://files.pythonhosted.org/packages/e0/60/ad782f70ce03d12ec23288292a17549ca537f9d188227340ac0d082421b3/ujson-6.1.0.tar.gz \
  ujson.tar.gz aef7ea4cd9e2e9f8a35c4538a9780d58c80d76c5da66a8dad269b4cc6d930c29
dpkg-deb --extract python.deb native
tar xzf ujson.tar.gz
prefix=$tmp/native/data/data/dev.ferrux/files/usr
test -s "$prefix/include/python3.14/Python.h"
cd ujson-6.1.0
src=src/ujson
dconv=$src/deps/double-conversion/double-conversion
flags=(-fPIC -O2 -fvisibility=hidden -D_GNU_SOURCE '-DUJSON_VERSION="6.1.0"'
  -I"$prefix/include/python3.14" -I"$src" -I"$dconv")
"$cc" "${flags[@]}" -c "$src"/{ujson,encode,decode}.c
"$cc"++ "${flags[@]}" -c "$src"/dconv_wrapper.cc "$dconv"/*.cc
"$cc"++ -shared -Wl,-z,max-page-size=16384 -Wl,-z,defs -Wl,--strip-all \
  -o ujson.so ./*.o -L"$prefix/lib" -lpython3.14 -static-libstdc++ -lm
"$tool/llvm-readelf" -d ujson.so | grep NEEDED
"$tool/llvm-readelf" --dyn-syms ujson.so | grep -w PyInit_ujson
"$tool/llvm-readelf" --program-headers ujson.so | grep '^  LOAD' | awk '
  $NF !~ /^0x(4000|8000|10000)$/ { bad=1 } END { exit (NR == 0 || bad) }'
python3 - "$abi" "$dest" "$sdk" <<'WHEEL'
import base64
import hashlib
from pathlib import Path
import sys
import zipfile
abi, dest, sdk = sys.argv[1:]
tag = f"cp314-cp314-android_30_{abi}"
info = "ujson-6.1.0.dist-info"
wheel = Path(dest, f"ujson-6.1.0-{tag}.whl")
files = {
    "ujson.so": Path("ujson.so").read_bytes(),
    f"{info}/METADATA": Path("PKG-INFO").read_bytes(),
    f"{info}/licenses/LICENSE.txt": Path("LICENSE.txt").read_bytes(),
    f"{info}/licenses/NDK-NOTICE": Path(sdk, "NOTICE").read_bytes(),
    f"{info}/WHEEL": (
        f"Wheel-Version: 1.0\nGenerator: ferrux-ujson\nRoot-Is-Purelib: false\nTag: {tag}\n"
    ).encode(),
}
def record(path, data):
    digest = base64.urlsafe_b64encode(hashlib.sha256(data).digest()).rstrip(b"=").decode("ascii")
    return f"{path},sha256={digest},{len(data)}\n"
files[f"{info}/RECORD"] = ("".join(record(k, v) for k, v in files.items()) + f"{info}/RECORD,,\n").encode()
with zipfile.ZipFile(wheel, "w") as z:
    for name, contents in files.items():
        z.writestr(zipfile.ZipInfo(name), contents, compress_type=zipfile.ZIP_DEFLATED)
print(wheel.name)
WHEEL
cd "$dest"
sha256sum "ujson-6.1.0-cp314-cp314-android_30_$abi.whl" | tee ujson.sha256
