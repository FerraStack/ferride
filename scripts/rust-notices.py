#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Rebuild the offline Rust notices with Python 3.11+. Run after updating Cargo.lock.

Uses verified registry archives, preferring ~/.cargo/registry/cache. A directory
passed as an argument may contain <package>-<version>.crate and <commit>.LICENSE*
for offline generation. Never unpacks or executes the downloaded source.
"""

import hashlib
import io
import json
import re
import sys
import tarfile
import tomllib
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DEST = ROOT / "android/app/src/main/assets/licenses/Ferride-Rust.txt"
CACHE = Path(sys.argv[1]) if len(sys.argv) > 1 else None
REGISTRIES = sorted((Path.home() / ".cargo/registry/cache").glob("index.crates.io-*"))
# A few publishers only include the license at the repository root. Use the
# exact source revisions recorded inside those archives, with reviewed paths.
EXTRA = {
    "252e25161a91af476cbea620e29d277592d27ec7": (
        "rustls/rustls-platform-verifier", "LICENSE-MIT",
        "1c7cf76689c837a68ed8d704994e52a0f2940c087958f860d17f3186afbdcc0c",
    ),
    "2eeb1e88e7fbc2423b1b1d363be926731c94f82e": (
        "Byron/dua-cli", "LICENSE",
        "61a0c6474f57e5e67c4c1aa5684d1acf5bd775f98ad3f888791117f9cf62b18c",
    ),
    "33045a124105c939d1e2cbdcb5a39e5d868ffa03": (
        "jni-rs/jni-rs", "LICENSE-MIT",
        "fea1d5bf3dd71605ce5d7d2ff695c1837e914c77195e523a86b5391716477960",
    ),
    "41ff24a6c775492c543b09228aeb98d1cd2b3a0f": (
        "tree-sitter-grammars/tree-sitter-markdown", "LICENSE",
        "52ec8a1bf8256511e2a92613e0bb41ffefba3897f16fa958d7bb28c466dd4804",
    ),
    "5a5ca8551a179998360b4a4ca2c0f366a35acc03": (
        "tree-sitter/tree-sitter-html", "LICENSE",
        "2e0110e07abef7c2548b26ec9d6969775617ca539a0dc8dbeeb14d6452c711d1",
    ),
    "5ae9458a4ec44c5318f37ddc7569c1d4ae8a69e7": (
        "jni-rs/jni-rs", "LICENSE-MIT",
        "fea1d5bf3dd71605ce5d7d2ff695c1837e914c77195e523a86b5391716477960",
    ),
    "64b56832c2cffe41758f28e05c756a3a98d16f41": (
        "tree-sitter-grammars/tree-sitter-toml", "LICENSE",
        "b727eee929bee836e8102cecf749a795b199f291b58c885bcd81cae727ac5a46",
    ),
    "64d77b7a5f119d7b55b4e2c169a4668067ff59e6": (
        "jni-rs/jni-sys", "LICENSE-MIT",
        "1d85bd754b04ceec93e98e890edd1fa3c6a22e81bcb32135806beeccefa51cd1",
    ),
    "719491ca3529abd07205165b9b10e4d988552bc2": (
        "knurling-rs/defmt", "LICENSE-MIT",
        "0d17b75c1867fd568bcbb735f329d0d4253846c4b756a65e4d440c1e4bd59187",
    ),
    "77dd60ea0a9003ce062c9728a513ffe1aaff8c82": (
        "tree-sitter-grammars/tree-sitter-kotlin", "LICENSE",
        "0eea8dc45e89deeb03c7799bbbc7b4688f365fb274562f4540ecfebdea82e727",
    ),
    "7b51ecda191d36b92f5a90a8d1bc3faef1c7b8b8": (
        "derekstride/tree-sitter-sql", "LICENSE",
        "3b3e4e4252d5d7d1c18e1257005f23242bf0580ad619204fd093c99b8c56748d",
    ),
    "7bc621ee9d0d15371d792612707ba5ed4111f950": (
        "mozilla/uniffi-rs", "LICENSE",
        "1f256ecad192880510e84ad60474eab7589218784b9a50bc7ceee34c2b91f1d5",
    ),
    "94703d5a6bed02b98e438d7cad1136c01a60ba2c": (
        "tree-sitter/tree-sitter-java", "LICENSE",
        "52ed137b039cd9c46409bc22e89938af911c95b157feae2d040b51e6084369a7",
    ),
    "ee35a6ebefcef0c5c416c0d1ccec7370cfca5a24": (
        "tree-sitter/tree-sitter-json", "LICENSE",
        "2e0110e07abef7c2548b26ec9d6969775617ca539a0dc8dbeeb14d6452c711d1",
    ),
    "f41e1a044c8a84ea9fa8577fdd2eab92ec96de02": (
        "tree-sitter/tree-sitter-cpp", "LICENSE",
        "2e0110e07abef7c2548b26ec9d6969775617ca539a0dc8dbeeb14d6452c711d1",
    ),
    "f975a621f4e7f532fe322e13c4f79495e0a7b2e7": (
        "tree-sitter/tree-sitter-typescript", "LICENSE",
        "49bf33cf78ef5897e4e161ce1517df7de1ae5042a65b6bcfd44401e0fc606559",
    ),
}
NOTICE = re.compile(
    r"^(?:licen[sc]e|copyright|authors|notice|copying|unlicense|ofl|patents|legal|third.party)(?:[.\-_]|$)", re.I
)


def read(name, url, digest, normalize=False):
    paths = ([CACHE] if CACHE else []) + REGISTRIES
    path = next((folder / name for folder in paths if (folder / name).is_file()), None)
    if path:
        raw = path.read_bytes()
    else:
        with urllib.request.urlopen(url, timeout=60) as source:
            raw = source.read(128 * 1024 * 1024)
    if normalize:
        raw = raw.rstrip() + b"\n"
    if hashlib.sha256(raw).hexdigest() != digest:
        raise ValueError(f"Unexpected contents of {name}")
    return raw


def gather():
    packages = tomllib.loads((ROOT / "Cargo.lock").read_text())["package"]
    for package in packages:
        if not package.get("source", "").startswith("registry+"):
            continue
        name, version = package["name"], package["version"]
        base = f"{name}-{version}"
        url = f"https://static.crates.io/crates/{name}/{base}.crate"
        raw = read(base + ".crate", url, package["checksum"])
        texts = []
        with tarfile.open(fileobj=io.BytesIO(raw), mode="r:gz") as archive:
            def content(filename):
                return archive.extractfile(f"{base}/{filename}").read()

            spec = tomllib.loads(content("Cargo.toml").decode())["package"]
            for entry in archive:
                if entry.isfile() and NOTICE.match(Path(entry.name).name):
                    texts.append(archive.extractfile(entry).read().decode())
            if not texts and name in ("winapi-i686-pc-windows-gnu", "winapi-x86_64-pc-windows-gnu"):
                # Import libraries for Windows only. Use the Apache option.
                assert "Apache-2.0" in spec["license"]
                texts.append((ROOT / "LICENSE").read_text())
            if not texts:
                rev = json.loads(content(".cargo_vcs_info.json"))["git"]["sha1"]
                repo, filename, expected = EXTRA[rev]
                assert spec["repository"].removesuffix(".git") == "https://github.com/" + repo
                link = f"https://raw.githubusercontent.com/{repo}/{rev}/{filename}"
                texts.append(read(f"{rev}.{filename}", link, expected, normalize=True).decode())
        yield base, spec["license"], url, texts


def generate():
    parts = [
        "Rust components",
        "This inventory covers the registry packages in Cargo.lock, including build",
        "tools, tests and other platforms. A given device uses only a subset.",
        "Source archives are linked by version. Identical texts are printed once.",
    ]
    numbered = {}
    for base, term, url, texts in gather():
        refs = []
        for value in texts:
            clean = "\n".join(line.rstrip() for line in value.strip().splitlines())
            if not clean:
                raise ValueError(f"Empty notice in {base}")
            refs.append(str(numbered.setdefault(clean, len(numbered) + 1)))
        parts.extend(("", f"{base}  ·  {term}", url, "Texts  " + ", ".join(refs)))
    for value, index in numbered.items():
        parts.extend(("", f"—— Text {index} ——", "", value))
    DEST.write_text("\n".join(parts) + "\n", encoding="utf-8")


if __name__ == "__main__":
    generate()
