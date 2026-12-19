#!/usr/bin/env bash
# Optional, read-only CI input for an x86_64 emulator. Do not distribute the
# candidate in an app, add it to an APT source, or install it on the host.
set -euo pipefail
if [[ "$WEB_RUNTIME" == stable ]]; then
  echo "WEB_SERVERS=stable" >> "$GITHUB_ENV"
  exit 0
fi
[[ "$WEB_RUNTIME" =~ ^([0-9]+)@([0-9a-f]{64})$ ]]
id="${BASH_REMATCH[1]}"
digest="${BASH_REMATCH[2]}"
repo=FerraStack/ferrux-packages
gh api "repos/$repo/actions/runs/$id" | jq -e --arg repo "$repo" '
  .head_repository.full_name == $repo and .event == "push" and
  .path == ".github/workflows/ferrux-candidate.yml" and .conclusion == "success"'
artifact="$(gh api "repos/$repo/actions/runs/$id/artifacts" | jq -er --arg digest "sha256:$digest" '
  .artifacts[] | select(.name == "candidate-x86_64" and .expired == false and .digest == $digest) | .id')"
[[ "$artifact" =~ ^[0-9]+$ ]]
mkdir node-debs
cd node-debs
gh api "repos/$repo/actions/artifacts/$artifact/zip" > candidate.zip
echo "$digest  candidate.zip" | sha256sum -c -
python3 -I - <<'PY'
from pathlib import Path
from zipfile import ZipFile
import re
with ZipFile('candidate.zip') as archive:
    for pkg in ('nodejs', 'npm', 'libicu', 'c-ares'):
        match, = [file for file in archive.infolist() if re.fullmatch(
            r'(?:.*/)?debs/' + pkg + r'_[A-Za-z0-9.+:~-]+_(?:x86_64|all)\.deb', file.filename)]
        if match.file_size > 128 * 1024 * 1024:
            raise ValueError(pkg + ' package too big')
        Path(pkg + '.deb').write_bytes(archive.read(match))
PY
echo "WEB_SERVERS=candidate" >> "$GITHUB_ENV"
