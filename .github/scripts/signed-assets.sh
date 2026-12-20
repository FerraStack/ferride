#!/usr/bin/env bash
set -euo pipefail
bt="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)"
mkdir results
verify_release() {
  local repo=$1 version=$2 package=$3 expected=$4 out=$5 file hash actual
  local folder="artifacts/$out/$repo"
  mkdir -p "$folder"
  gh api "repos/FerraStack/$repo/releases/tags/v$version" > "$folder/meta.json"
  jq -e --arg tag "v$version" '.tag_name == $tag and .draft == false and .prerelease == false' \
    "$folder/meta.json" >/dev/null
  gh release download "v$version" -R "FerraStack/$repo" -D "$folder" -p '*.apk'
  if [[ "$out" == updated || "$VERSIONS" == baseline ]]; then
    local prefix target path digest
    gh release download "v$version" -R "FerraStack/$repo" -D "$folder" -p SHA256SUMS
    if [[ "$repo" != lomio ]]; then
      gh release download "v$version" -R "FerraStack/$repo" -D "$folder" -p '*.aab'
    fi
    python3 - "$repo" "$version" "$folder" <<'FILES'
import hashlib, json, sys
from pathlib import Path
repo, v, name = sys.argv[1:]
folder = Path(name)
if repo == 'ferride':
    required = {f'ferride-{kind}-{abi}-{v}.apk' for kind in ('foss', 'play') for abi in ('arm64-v8a', 'x86_64')}
    required.add(f'ferride-play-{v}.aab')
elif repo == 'lomio':
    required = {f'lomio-{v}-arm64-v8a.apk'}
else:
    required = {f'{repo}-{v}.apk', f'{repo}-{v}.aab'}
meta = json.loads((folder / 'meta.json').read_text())
assets = {f['name']: f for f in meta['assets'] if f['state'] == 'uploaded'}
assert {n for n in assets if n.endswith(('.apk','.aab'))} == required
sums = (folder / 'SHA256SUMS').read_bytes()
assert assets['SHA256SUMS']['digest'] == 'sha256:' + hashlib.sha256(sums).hexdigest()
assert sorted(sums.decode().splitlines()) == sorted(assets[n]['digest'][7:]+'  '+n for n in required)
FILES
    for file in "$folder"/*.apk "$folder"/*.aab; do
      [[ -f "$file" ]] || continue
      hash="$(jq -er --arg n "${file##*/}" '.assets[]|select(.name==$n)|.digest' "$folder/meta.json")"
      [[ "$hash" =~ ^sha256:[a-f0-9]{64}$ ]]
      grep -Fx "${hash#sha256:}  ${file##*/}" "$folder/SHA256SUMS"
      echo "${hash#sha256:}  $file" | sha256sum -c -
      prefix=''
      if [[ "$file" == *.aab ]]; then
        prefix=base/
        jarsigner -verify "$file"
        actual="$(keytool -J-Duser.language=en -printcert -jarfile "$file" |
          sed -n 's/^[[:space:]]*SHA256: //p' | tr -d ':[:space:]' | tr A-F a-f)"
        [[ "$actual" == "$expected" ]] || { echo "::error::Unexpected signer for ${file##*/}"; exit 1; }
        printf '%s\t%s\t%s\n' "${file##*/}" "$hash" "$actual" >> results/bundles.tsv
      fi
      if [[ "$out" != updated ]]; then continue; fi
      while IFS=$'\t' read -r target path digest; do
        if [[ "$repo" != "$target" ]]; then continue; fi
        echo "Checking ${file##*/} · $prefix$path"
        unzip -p "$file" "$prefix$path" | sha256sum --check <(printf '%s  -\n' "$digest")
        printf '%s\t%s\t%s\n' "${file##*/}" "$path" "$digest" >> results/notices.tsv
      done < .github/scripts/signed-notices.tsv
    done
  fi
  for file in "$folder"/*.apk; do
    hash="$(jq -er --arg n "${file##*/}" '.assets[]|select(.name==$n)|.digest' "$folder/meta.json")"
    [[ "$hash" =~ ^sha256:[a-f0-9]{64}$ ]]
    echo "${hash#sha256:}  $file" | sha256sum -c -
    pkg="$("$bt/aapt2" dump packagename "$file")"
    echo "Package $pkg, expected $package"
    test "$pkg" = "$package"
    "$bt/aapt2" dump badging "$file" > "$file.badging"
    local required="$version" fingerprint
    if [[ "${file##*/}" == ferride-foss-* ]]; then required+="-foss"; fi
    fingerprint="$(grep "^package: " "$file.badging")"
    [[ "$fingerprint" == *"versionName='$required'"* ]] || { echo "::error::$fingerprint"; exit 1; }
    printf '%s\t%s\t%s\n' "$out" "${file##*/}" "$fingerprint" >> results/versions.tsv
    "$bt/zipalign" -c -P 16 4 "$file"
    "$bt/apksigner" verify --print-certs "$file" > "$file.certs"
    grep -E 'certificate.*SHA-256' "$file.certs" || head -5 "$file.certs"
    actual="$(sed -n 's/^.*certificate SHA-256 digest: //p' "$file.certs" | sort -u | tr -d '[:space:]' | tr A-F a-f)"
    if [[ "$actual" != "$expected" ]]; then
      echo "::error::$repo signing certificate digest reported as '$actual', expected '$expected'"
      exit 1
    fi
    printf '%s\t%s\t%s\t%s\n' "$package" "${file##*/}" "$hash" "$actual" | tee -a results/verified.tsv
  done
}
if [[ "$PROJECT_TEST" == true ]]; then
  [[ "$VERSIONS" == 1.2.0 || "$VERSIONS" == 1.2.1 ]]
  verify_release ferride 1.3.0 dev.ferride 7074323ff60a47bb09a92ecfba9108d2930e2e3b648e450627583872659347b6 updated
  verify_release ferrux "$VERSIONS" dev.ferrux 69feea703d182ad6190b761c674ed15646a09c63892a87c9ac6908ede658fb83 updated
  exit 0
fi
if [[ "$ACCESS_TEST" == true ]]; then
  verify_release lomio 1.3.0 dev.lomio c446124ae30802f97a63b9f81c9396ff11118328263f2e918a728018ab1c2572 updated
  verify_release ferride 1.3.0 dev.ferride 7074323ff60a47bb09a92ecfba9108d2930e2e3b648e450627583872659347b6 updated
  curl -fsSL --proto '=https' --retry 4 'https://huggingface.co/mradermacher/llama2.c-stories15M-GGUF/resolve/main/llama2.c-stories15M.Q4_K_M.gguf' -o model.gguf
  echo "212ddc793f14a6f0c90e6c2a8a22dc8138bc6535f4c468fe94954aa4ac7de509  model.gguf" | sha256sum -c -
  exit 0
fi
if [[ "$PALETTE_TEST" == true ]]; then
  python3 -I -B .github/scripts/make-palettes.py
  (cd results && sha256sum --check palettes.sha256)
  mkdir -p artifacts
  if [[ "$VERSIONS" == editor ]]; then
    gh api repos/FerraStack/ferride/actions/runs/50618791963 | jq -e '
      select(.head_repository.full_name == "FerraStack/ferride" and .head_sha == "7c0a5dd34ce12fac54df2f6cb877853d5701fa5c" and .conclusion == "success")
      | [.id,.head_sha]'
    gh run download 50618791963 -R FerraStack/ferride -n ferride-release-apks-debug-signed -D artifacts/candidate
    cp artifacts/candidate/app-play-arm64-v8a-release.apk artifacts/editor.apk
    test "$("$bt/aapt2" dump packagename artifacts/editor.apk)" = dev.ferride.debug
    "$bt/apksigner" verify artifacts/editor.apk
    echo EDITOR_APP=dev.ferride.debug >> "$GITHUB_ENV"
  else
    verify_release ferride 1.3.0 dev.ferride 7074323ff60a47bb09a92ecfba9108d2930e2e3b648e450627583872659347b6 updated
    cp artifacts/updated/ferride/ferride-foss-arm64-v8a-1.3.0.apk artifacts/editor.apk
    echo EDITOR_APP=dev.ferride >> "$GITHUB_ENV"
  fi
  exit 0
fi
if [[ "$POCKET_TEST" == true ]]; then
  verify_release lomio 1.3.0 dev.lomio c446124ae30802f97a63b9f81c9396ff11118328263f2e918a728018ab1c2572 updated
  # Use the public upstream APK only on the disposable emulator. No private storage access.
  curl --proto '=https' -fsSL --max-time 360 --max-filesize 305000000 --retry 4 \
    'https://github.com/a-ghorbani/pocketpal-ai/releases/download/v1.25.1/app-prod-release.apk' -o artifacts/pocket.apk
  echo '265315304782b39950fae2acbb6d2fe0545a976da0d08bb7c763319d0e09bd3e  artifacts/pocket.apk' | sha256sum -c -
  test "$("$bt/aapt2" dump packagename artifacts/pocket.apk)" = com.pocketpalai
  "$bt/aapt2" dump badging artifacts/pocket.apk > results/pocket-identity.txt
  grep -F "versionName='1.25.1'" results/pocket-identity.txt
  "$bt/apksigner" verify --print-certs artifacts/pocket.apk >> results/pocket-identity.txt
  exit 0
fi
if [[ "$LOCALES" == true ]]; then
  verify_release lomio 1.3.0 dev.lomio c446124ae30802f97a63b9f81c9396ff11118328263f2e918a728018ab1c2572 updated
  exit 0
fi
if [[ "$TERMINAL_ONLY" == true ]]; then
  for entry in baseline:1.2.0 updated:1.2.1; do
    verify_release ferrux "${entry#*:}" dev.ferrux 69feea703d182ad6190b761c674ed15646a09c63892a87c9ac6908ede658fb83 "${entry%:*}"
  done
  exit 0
fi
if [[ "$GITLAB_TABS" == true ]]; then
  if [[ "$LATENCY_TEST" == true ]]; then
    curl -fsSL --proto '=https' --max-time 180 --retry 3 \
      https://github.com/google/perfetto/releases/download/v60.0/linux-amd64.zip -o perfetto.zip
    echo '62c848fba22e66fb870e2832f697ba0a6a7ce91305b2b16454dadf20051d8e10  perfetto.zip' | sha256sum --check -
    unzip -Z1 perfetto.zip
    unzip -jp perfetto.zip '*/trace_processor_shell' > trace_processor_shell
    chmod 700 trace_processor_shell
    ./trace_processor_shell --version
  fi
  for pair in baseline:1.6.1 updated:1.6.2; do
    verify_release gitlab-mobile "${pair#*:}" com.cboyxd.gitlab dac226a9a8cae13a9761c26ce0e692a063e8514f33df46ec15c2a098b3587b38 "${pair%:*}"
  done
  exit 0
fi
verify_set() {
  local dir=$1 fe=$2 lo=$3 fx=$4 gl=$5
  verify_release ferride "$fe" dev.ferride 7074323ff60a47bb09a92ecfba9108d2930e2e3b648e450627583872659347b6 "$dir"
  verify_release lomio "$lo" dev.lomio c446124ae30802f97a63b9f81c9396ff11118328263f2e918a728018ab1c2572 "$dir"
  verify_release ferrux "$fx" dev.ferrux 69feea703d182ad6190b761c674ed15646a09c63892a87c9ac6908ede658fb83 "$dir"
  verify_release gitlab-mobile "$gl" com.cboyxd.gitlab dac226a9a8cae13a9761c26ce0e692a063e8514f33df46ec15c2a098b3587b38 "$dir"
  cd "artifacts/$dir"
  # Test the phone download through the native bridge. Use native x86_64 for
  # the separate upgrade test that exercises the Android terminal and LSP.
  local arch=x86_64
  if [[ "$ARM_PROBE" == true || "$TEST_EDIT" == true ]]; then arch=arm64-v8a; fi
  ln -s "ferride/ferride-foss-$arch-$fe.apk" fe.apk
  ln -s "lomio/lomio-$lo-arm64-v8a.apk" lo.apk
  ln -s "ferrux/ferrux-$fx.apk" fx.apk
  ln -s "gitlab-mobile/gitlab-mobile-$gl.apk" gl.apk
  for apk in {fe,lo,fx,gl}.apk; do test -s "$apk"; done
  cd ../..
}
if [[ "$LOMIO_ONLY" == true ]]; then
  for pair in baseline:1.2.0 updated:1.3.0; do
    verify_release lomio "${pair#*:}" dev.lomio c446124ae30802f97a63b9f81c9396ff11118328263f2e918a728018ab1c2572 "${pair%:*}"
    ln -s "lomio/lomio-${pair#*:}-arm64-v8a.apk" "artifacts/${pair%:*}/lo.apk"
  done
  bash .github/scripts/verify-lomio-repro.sh
  curl -fsSL --retry 4 'https://huggingface.co/mradermacher/llama2.c-stories15M-GGUF/resolve/main/llama2.c-stories15M.Q4_K_M.gguf' -o model.gguf
  echo "212ddc793f14a6f0c90e6c2a8a22dc8138bc6535f4c468fe94954aa4ac7de509  model.gguf" | sha256sum -c -
  exit 0
fi
if [[ "$TEST_EDIT" != true && "$PHONE_CHECK" != true && "$CHECK_BUNDLES" != true ]]; then
  verify_set baseline 1.2.0 1.2.0 1.1.1 1.6.1
else
  [[ "$VERSIONS" != baseline ]]
fi
if [[ "$TEST_HISTORY" == true && "$VERSIONS" == baseline ]]; then
  curl -fsSL --retry 4 'https://huggingface.co/mradermacher/llama2.c-stories15M-GGUF/resolve/main/llama2.c-stories15M.Q4_K_M.gguf' -o model.gguf
  echo "212ddc793f14a6f0c90e6c2a8a22dc8138bc6535f4c468fe94954aa4ac7de509  model.gguf" | sha256sum -c -
fi
if [[ "$VERSIONS" != baseline ]]; then
  [[ "$VERSIONS" =~ ^([0-9]+\.[0-9]+\.[0-9]+/){3}[0-9]+\.[0-9]+\.[0-9]+$ ]]
  IFS=/ read -r fe lo fx gl <<< "$VERSIONS"
  verify_set updated "$fe" "$lo" "$fx" "$gl"
  if [[ "$TEST_HISTORY" == true && "$lo" == "1.3.0" ]]; then
    bash .github/scripts/verify-lomio-repro.sh
  fi
  if [[ "$PROBE_PERMISSIONS" == true || "$PHONE_CHECK" == true || "$CHECK_BUNDLES" == true ]]; then exit 0; fi
  if [[ "$CATALOG_TEST" == true ]]; then exit 0; fi
  if [[ "$TEST_EDIT" == true ]]; then
    curl -fsSL --retry 4 --max-time 420 'https://huggingface.co/Qwen/Qwen2.5-Coder-0.5B-Instruct-GGUF/resolve/ebb2015119c907b064c512bf053e945850b5875f/qwen2.5-coder-0.5b-instruct-q4_k_m.gguf' -o model.gguf
    echo "1d9614638d18024d0fbb36575a15f1302a3adf044df10345688ec4f6e1c4ff32  model.gguf" | sha256sum -c -
    exit 0
  fi
  curl -fsSL --retry 4 'https://huggingface.co/mradermacher/llama2.c-stories15M-GGUF/resolve/main/llama2.c-stories15M.Q4_K_M.gguf' -o model.gguf
  echo "212ddc793f14a6f0c90e6c2a8a22dc8138bc6535f4c468fe94954aa4ac7de509  model.gguf" | sha256sum -c -
fi
