"""Test adapter for a single disposable GitHub runner + AVD. Never installed with the app."""
from pathlib import Path
import os
import socket
import subprocess
import sys
import threading
import json
import time

target = sys.argv[1]
out = Path(sys.argv[2])
project = Path("/data/data/dev.ferrux/files/home/01-project")
project.mkdir()
names = dict(c="C", cpp="C++", go="Go", rust="Rust", java="Java", kotlin="Kotlin", sql="SQL", toml="TOML",
             markdown="Markdown", javascript="JavaScript", typescript="TypeScript", typescriptreact="TypeScript JSX",
             python="Python")


def write_device(path, contents, script=False):
    assert all(c.isalnum() or c in "/._-" for c in path)
    subprocess.run(["adb", "shell", "-T", f"run-as dev.ferrux sh -c 'cat > {path}'"], input=contents.encode(), check=True)
    if script:
        subprocess.run(["adb", "shell", "run-as", "dev.ferrux", "chmod", "700", path], check=True)


def serve(connection, argv):
    print("Opening real host server on stdio", argv, flush=True)
    with connection, open(out / (argv[0]+".stderr"), "ab") as log:
        with subprocess.Popen(argv, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=log, cwd=project) as proc:
            def inbound():
                data = b""
                with proc.stdin:
                    while True:
                        block = connection.recv(65536)
                        if not block:
                            break
                        proc.stdin.write(block)
                        proc.stdin.flush()
                        data += block
                        while b"\r\n\r\n" in data:
                            head, payload = data.split(b"\r\n\r\n", 1)
                            length = int(next(h.split(b":", 1)[1] for h in head.splitlines() if h.lower().startswith(b"content-length:")))
                            if len(payload) < length:
                                break
                            msg = json.loads(payload[:length])
                            data = payload[length:]
                            method = msg.get("method")
                            if method == "textDocument/didOpen":
                                uri = msg["params"]["textDocument"]["uri"]
                                print("didOpen", uri, flush=True)
                                file = uri.rsplit("/", 1)[-1]
                                if (project / file).is_file():
                                    (out / (file+".didOpen")).write_text(uri)
                            if method in ("textDocument/definition", "textDocument/references", "textDocument/hover"):
                                position = msg["params"].get("position")
                                file = msg["params"]["textDocument"]["uri"].rsplit("/", 1)[-1]
                                print(method, file, position, flush=True)
                                if file in positions and position == positions[file]:
                                    (out / (file + ".position")).write_text(json.dumps(msg["params"]))
            threading.Thread(target=inbound, daemon=True).start()
            while True:
                data = os.read(proc.stdout.fileno(), 65536)
                if not data:
                    break
                connection.sendall(data)


def bind(command):
    argv = command.split()
    # A loopback socket is reserved for one fixed command. It only relays stdio bytes.
    server = socket.socket()
    server.bind(("127.0.0.1", 0))
    server.listen(4)
    port = server.getsockname()[1]
    subprocess.run(["adb", "reverse", f"tcp:{port}", f"tcp:{port}"], check=True)
    script = f"#!/system/bin/sh\nexec /system/bin/toybox nc 127.0.0.1 {port}\n"
    write_device("files/usr/bin/"+argv[0], script, True)
    def listen():
        for _ in range(4):
            connection, _ = server.accept()
            threading.Thread(target=serve, args=(connection, argv), daemon=True).start()
    threading.Thread(target=listen, daemon=True).start()


subprocess.run(["adb","shell","run-as","dev.ferrux","mkdir","files/home/01-project"],check=True)
rows = []
tools = set()
positions = {}
cases = json.loads(Path("crates/ferride-lsp/tests/servers.json").read_text())
for group, lang, command, path, code, line, col in cases:
    if group == "native" and lang == "go":
        group = "go"
    if group == "web" and not command.startswith("vtsls "):
        continue
    if group == "python":
        if command == "pylsp":
            group = "pylsp"
        elif not command.startswith("basedpyright-"):
            continue
    if target != group:
        continue
    file = Path(path).name
    (project / file).write_text(code)
    action = "refs" if target != "tools" and lang != "typescriptreact" else "hover"
    positions[file] = {"line":line, "character":col}
    rows.append(f"{file}\t{names[lang]}\t{line}\t{col}\t{action}\n")
    tools.add(command)
if target == "native":
    (project / "Cargo.toml").write_text("[package]\nname='sample'\nversion='0.1.0'\nedition='2021'\n[[bin]]\nname='sample'\npath='main.rs'\n")
if target == "go":
    (project / "go.mod").write_text("module example.org/sample\n\ngo 1.22\n")
if target == "web":
    (project / "tsconfig.json").write_text('{"compilerOptions":{"allowJs":true,"jsx":"preserve","moduleDetection":"force"}}')
if target == "tools":
    (project / ".git").mkdir()
for file in project.iterdir():
    if file.is_file():
        write_device("files/home/01-project/"+file.name, file.read_text())
for command in tools:
    bind(command)
assert rows
(out / "cases.tsv").write_text("".join(rows))
while True:
    time.sleep(5)
