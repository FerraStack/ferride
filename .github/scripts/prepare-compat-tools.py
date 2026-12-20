"""Prepare x86_64 AVD-only test fixtures. No apt installation, publication or repo changes.

The list is from Android Termux main, 2026-12-20 08:42 UTC. Packages SHA256
d02b61511b501afe51d7e793640bbcb40b186cba3d9891d29e71665073d0a4e4 was
checked against the InRelease signed by Termux Releases. Keyring file:
termux/termux-packages@f48b870aab43ed53f87e8a5bc2c2a69063aed62e, termux-autobuilds.gpg.
Do not install these packages on a phone. They target a different app prefix.
"""
from hashlib import file_digest
from pathlib import Path
import json
import os
import subprocess
import tarfile
import tempfile
import zipfile

target = os.environ["TARGET"]
root = Path("compat")
root.mkdir()
tmp = Path(tempfile.mkdtemp(dir=os.environ["RUNNER_TEMP"]))
packages = {
    "device-clang": "clang libllvm libffi libxml2 ncurses libiconv libandroid-glob liblzma zstd",
    "device-marksman": "marksman dotnet-host-10.0 dotnet-hostfxr-10.0 dotnet-runtime-10.0 libicu openssl libandroid-posix-semaphore",
    "device-kotlin": "openjdk-21 libandroid-shmem libandroid-spawn libiconv libjpeg-turbo littlecms",
    "device-java": "openjdk-25 libandroid-shmem libandroid-spawn libiconv libjpeg-turbo littlecms",
}
manifest = json.loads(Path(__file__).with_name("termux-x86_64.json").read_text())
def fetch(url, name, digest, size=0):
    path = tmp / name
    subprocess.run(["curl", "-fsSL", "--proto", "=https", "--retry", "4", "--max-time", "320",
                    "--max-filesize", str(size or 320000000), url, "-o", str(path)], check=True)
    if size:
        assert path.stat().st_size == size
    with path.open("rb") as f:
        assert file_digest(f, "sha256").hexdigest() == digest, name
    print(name, digest, flush=True)
    return path

unpack = tmp / "files"
for name in (packages[target]+" zlib libc++").split():
    relative, size, sha = manifest[name]
    assert relative.startswith("pool/main/") and ".." not in relative
    archive = fetch("https://packages.termux.dev/apt/termux-main/"+relative, name+".deb", sha, size)
    # Extract data only. Maintainer scripts are never run.
    subprocess.run(["dpkg-deb", "-x", str(archive), str(unpack)], check=True)
base = unpack / "data/data/com.termux/files/usr"
for group in ("bin", "lib", "share/dotnet", "opt/dotnet"):
    src = base / group
    if not src.is_dir():
        continue
    for item in src.rglob("*"):
        rel = item.relative_to(base)
        if item.is_symlink():
            dest = Path(os.readlink(item))
            if dest.is_absolute() or not (item.parent/dest).resolve().is_relative_to(base):
                continue
        elif not item.is_file():
            continue
        if group == "bin" and item.name not in ("clangd", "dotnet"):
            continue
        if item.suffix in (".a", ".la", ".jmod") or item.name == "src.zip":
            continue
        to = root / rel
        to.parent.mkdir(parents=True, exist_ok=True)
        item.rename(to)
if target == "device-java":
    archive = fetch("https://download.eclipse.org/jdtls/milestones/1.64.0/jdt-language-server-1.64.0-202612071418.tar.gz",
                    "jdt.tar.gz", "3621cbc4649c676873676bfde8bcf07bf3ed08da19e04bd98ab8aff5debdf6fd")
    with tarfile.open(archive) as tar:
        tar.extractall(root / "jdt", filter="data")
if target == "device-kotlin":
    archive = fetch("https://github.com/fwcd/kotlin-language-server/releases/download/1.3.13/server.zip",
                    "kotlin.zip", "4fe7d71d087b307c7869036171bd9d8c6a4284cd7c25b89098b0a24eb2d9b6d2")
    with zipfile.ZipFile(archive) as z:
        z.extractall(root / "kls")
    script, = (root / "kls").rglob("bin/kotlin-language-server")
    print([s for s in script.read_text().splitlines() if "MainKt" in s or "org.javacs" in s])
    (root / "kotlin").symlink_to(script.parent.parent.relative_to(root))
for name in ("dotnet", "clangd", "java", "marksman.dll", "kotlin-language-server"):
    for path in root.rglob(name):
        if path.is_file():
            print(path)
            if name in ("clangd", "dotnet", "java"):
                subprocess.run(["readelf", "--dynamic", str(path)], check=True)
subprocess.run(["tar", "--format=gnu", "-cf", "compat.tar", "compat"], check=True)
print("Temporary emulator files", Path("compat.tar").stat().st_size)
