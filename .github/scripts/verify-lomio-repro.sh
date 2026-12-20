#!/usr/bin/env bash
# Compare both independent builds of this revision with the actual signed download.
set -euo pipefail
run=50614314926
repo=FerraStack/lomio
gh api "repos/$repo/actions/runs/$run" | jq -e '
  .head_repository.full_name == "FerraStack/lomio" and
  .head_sha == "47867b305f48799d9e01e2edf49ca72ba8481bc4" and
  .head_branch == "main" and .event == "push" and .path == ".github/workflows/reproducible.yml" and
  .conclusion == "success"'
for copy in a b; do
  gh run download "$run" -R "$repo" -n "release-$copy" -D "artifacts/repro-$copy"
done
python3 - <<'PROOF' | tee results/verified-reproducibility.txt
from hashlib import sha256
from zipfile import ZipFile
from pathlib import Path
import re

def entries(path):
    result = {}
    with ZipFile(path) as z:
        for item in z.infolist():
            name = item.filename
            if item.is_dir() or re.fullmatch(r'META-INF/(?:[^/]+\.(?:SF|RSA|EC|DSA)|MANIFEST\.MF)', name):
                continue
            if name in result:
                raise RuntimeError(f'Duplicate entry {name} in {path}')
            result[name] = sha256(z.read(item)).hexdigest()
    return result

public = entries(Path('artifacts/updated/lo.apk'))
assert 'AndroidManifest.xml' in public and 'classes.dex' in public and any(n.endswith('.so') for n in public)
for copy in 'ab':
    expected = entries(Path('artifacts') / ('repro-' + copy) / 'app-release-unsigned.apk')
    if expected != public:
        raise RuntimeError([n for n in expected.keys() | public.keys() if expected.get(n) != public.get(n)])
    print(f'All {len(expected)} entries of the verified signed Lomio APK match independent build {copy} excluding signatures')
PROOF
