"""Set up the existing official Ferrux exclusively through its normal terminal UI."""
import shlex
from pathlib import Path
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

out = Path(sys.argv[1])


def adb(*args, timeout=60):
    return subprocess.run(["adb", *args], check=True, timeout=timeout, capture_output=True).stdout


def shell(*args):
    return adb("shell", *map(str, args)).decode().strip()


width, height = (int(n) for n in re.findall(r"(\d+)x(\d+)", shell("wm", "size"))[-1])


def dump():
    for _ in range(4):
        try:
            shell("uiautomator", "dump", "/sdcard/local-chat.xml")
            return ET.fromstring(adb("exec-out", "cat", "/sdcard/local-chat.xml"))
        except (ET.ParseError, subprocess.CalledProcessError):
            time.sleep(1)
    raise RuntimeError("No UI tree")


def frame(name):
    (out / (name + ".png")).write_bytes(adb("exec-out", "screencap", "-p"))


def point(node):
    l, t, r, b = map(int, re.findall(r"-?\d+", node.get("bounds", "")))
    if r > l and b > t and 0 < (l + r) // 2 < width and 0 < (t + b) // 2 < height:
        return (l + r) // 2, (t + b) // 2
    return None


def match(root, pattern):
    return next((n for n in root.iter("node")
                 if any(re.search(pattern, n.get(k, ""), flags=re.I) for k in ("text", "content-desc", "class"))
                 and point(n)), None)


def wait(pattern, timeout=45):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        node = match(dump(), pattern)
        if node is not None:
            return node
        time.sleep(0.6)
    raise RuntimeError("Timed out waiting for " + pattern)


def tap(pattern, timeout=45):
    node = wait(pattern, timeout)
    shell("input", "tap", *point(node))
    time.sleep(.8)



def type_line(command):
    # A single Android input text call occasionally delivers characters out of order to a PTY.
    print("Terminal:", command, flush=True)
    for char in command:
        shell("input", "text", "%s" if char == " " else shlex.quote(char))
    shell("input", "keyevent", 66)
    time.sleep(1)


def setup():
    pkg = "dev.ferrux"
    shell("pm", "grant", pkg, "android.permission.POST_NOTIFICATIONS")
    shell("am", "start", "-W", "-n", "dev.ferrux/dev.ferrux.app.MainActivity")
    tap("^Download and install$")
    retries = 2
    limit = time.monotonic() + 540
    while time.monotonic() < limit:
        root = dump()
        if match(root, "Try again") is not None and retries:
            tap("Try again")
            retries -= 1
        if match(root, r"~\s*\$\s*$|^New session$|^Sessions$") is not None or "dev.ferrux.terminal.TerminalView" in shell("dumpsys", "activity", "top"):
            break
        time.sleep(4)
    else:
        raise RuntimeError("The terminal did not open")
    time.sleep(4)
    frame("previous-terminal")
    type_line("pwd")
    wait(r"^/data/(data|user/0)/dev\.ferrux/files/home\s*$")
    type_line("mkdir 01-project && cd 01-project")
    type_line("echo 'def double(n):' > arithmetic.py")
    type_line("echo '    \"\"\"Twice the original quantity.\"\"\"' >> arithmetic.py")
    type_line("echo '    return n * 2' >> arithmetic.py")
    type_line("echo 'from arithmetic import double' > alpha.py")
    type_line("echo 'double(21)' >> alpha.py")
    type_line("echo 'echo arithmetic.py:1:5' > check.sh")
    type_line("cat alpha.py")
    wait(r"^double\(21\)\s*$")
    frame("previous-source")
    type_line("export DEBIAN_FRONTEND=noninteractive")
    type_line("pkg update && pkg install -y python python-pip && echo python-ready")
    wait(r"^python-ready\s*$", 540)
    type_line("python -m pip install --only-binary=:all: jedi-language-server==0.47.0 && echo jedi-ready")
    wait(r"^jedi-ready\s*$", 360)
    type_line("command -v jedi-language-server && python -c 'from arithmetic import double; print(double(21))'")
    wait(r"^42\s*$", 360)
    frame("previous-live-python")
    print("Ferrux: real device setup, an existing two-file project and 42 from Python", flush=True)
    shell("am", "force-stop", pkg)


try:
    setup()
except Exception:
    frame("terminal-failure")
    (out / "terminal-failure.xml").write_bytes(ET.tostring(dump(), encoding="utf-8"))
    raise
