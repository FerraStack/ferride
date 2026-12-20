#!/usr/bin/env bash
# Install the optional host compatibility suite's language servers. Never used
# in an app build. All workspaces and tool installations are disposable.
set -euo pipefail
root="$RUNNER_TEMP/servers"
mkdir -p "$root/bin"
export PATH="$root/bin:$root/node_modules/.bin:$root/venv/bin:$PATH"
download() {
  curl --retry 4 --max-time 180 -fsSL "$1" -o "$root/$2"
  echo "$3  $root/$2" | sha256sum -c -
}
case "$FERRIDE_LSP_GROUP" in
  web)
    npm install --prefix "$root" --no-fund --no-audit --ignore-scripts \
      typescript@5.9.3 typescript-language-server@6.1.0 @vtsls/language-server@0.3.0 \
      vscode-langservers-extracted@4.10.0 yaml-language-server@2.0.0 bash-language-server@5.8.1
    # Both TS clients discover TypeScript next to a workspace or on PATH.
    ;;
  python)
    python3 -m venv "$root/venv"
    "$root/venv/bin/python" -m pip install --only-binary=:all: python-lsp-server==1.15.0 jedi-language-server==0.47.0
    npm install --prefix "$root" --no-fund --no-audit --ignore-scripts \
      basedpyright@1.40.2 pyright@1.1.414
    ;;
  kotlin)
    download 'https://github.com/fwcd/kotlin-language-server/releases/download/1.3.13/server.zip' kotlin.zip \
      4fe7d71d087b307c7869036171bd9d8c6a4284cd7c25b89098b0a24eb2d9b6d2
    unzip -q "$root/kotlin.zip" -d "$root/kotlin"
    kotlin="$(find "$root/kotlin" -type f -name kotlin-language-server -print -quit)"
    chmod +x "$kotlin"
    export PATH="$(dirname "$kotlin"):$PATH"
    # Supply the distribution's stdlib for the standalone .kt fixture.
    # A normal Gradle or Maven project will provide its own classpath.
    stdlib="$(find "$root/kotlin" -type f -name 'kotlin-stdlib-[0-9]*.jar' -print -quit)"
    [[ -n "$stdlib" ]]
    export XDG_CONFIG_HOME="$root/kls-config"
    mkdir -p "$XDG_CONFIG_HOME/kotlin-language-server"
    printf '#!/bin/sh\necho %q\n' "$stdlib" > "$XDG_CONFIG_HOME/kotlin-language-server/classpath"
    chmod +x "$XDG_CONFIG_HOME/kotlin-language-server/classpath"
    ;;
  java)
    download 'https://download.eclipse.org/jdtls/milestones/1.64.0/jdt-language-server-1.64.0-202612071418.tar.gz' jdt.tar.gz \
      3621cbc4649c676873676bfde8bcf07bf3ed08da19e04bd98ab8aff5debdf6fd
    mkdir -p "$root/jdt"
    tar -xzf "$root/jdt.tar.gz" -C "$root/jdt"
    export PATH="$root/jdt/bin:$PATH"
    ;;
  tools)
    download 'https://github.com/artempyanykh/marksman/releases/download/2026-12-18/marksman-linux-x64' bin/marksman \
      17fefa47545f798cea8b92fe28a4a1e12c9bde016035c0f040a9cca363ca2f84
    download 'https://github.com/tamasfe/taplo/releases/download/0.10.0/taplo-linux-x86_64.gz' taplo.gz \
      8fe196b894ccf9072f98d4e1013a180306e17d244830b03986ee5e8eabeb6156
    gzip -dc "$root/taplo.gz" > "$root/bin/taplo"
    download 'https://github.com/sqls-server/sqls/releases/download/v0.2.48/sqls-linux-0.2.48.zip' sqls.zip \
      30047b92c41658c821b7803d2c2a3a1ce4e17ee769ceff6f24bb9e3daaf5d4dc
    unzip -q "$root/sqls.zip" -d "$root/sql"
    cp "$(find "$root/sql" -type f -name sqls -print -quit)" "$root/bin/sqls"
    chmod +x "$root"/bin/*
    ;;
  native)
    if ! command -v clangd; then
      sudo apt-get update -q
      sudo apt-get install -y --no-install-recommends clangd
    fi
    rustup component add rust-analyzer rust-src
    GOBIN="$root/bin" go install golang.org/x/tools/gopls@v0.25.0
    ;;
  *) exit 2 ;;
esac
cargo test --locked -p ferride-lsp --test real_servers -- --ignored --nocapture --test-threads=1
