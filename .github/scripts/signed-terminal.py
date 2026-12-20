"""Set up the existing official Ferrux exclusively through its normal terminal UI."""
from collections import Counter
import os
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
            root = ET.fromstring(adb("exec-out", "cat", "/sdcard/local-chat.xml"))
            # The stock launcher can hang during a cold AVD boot. Only dismiss
            # the unrelated launcher prompt. App ANRs remain fatal.
            if match(root, r"^Pixel Launcher isn't responding$") is not None:
                button = match(root, r"^Wait$")
                if button is not None:
                    frame("launcher-dialog")
                    shell("input", "tap", *point(button))
                    time.sleep(1)
                    continue
            return root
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
    fresh = os.environ.get("TERMINAL_ONLY") == "true"
    if fresh:
        wait("^Ferrux package sources")
        frame("terminal-before-install")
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
    if fresh:
        type_line("echo project-120 > saved")
        type_line("cat saved")
        wait(r"^project-120\s*$")
        before = about("previous")
        shell("am", "force-stop", pkg)
        info = adb("install", "-r", "artifacts/updated/ferrux/ferrux-1.2.1.apk")
        print(info.decode(), flush=True)
        assert "versionName=1.2.1" in shell("dumpsys", "package", pkg)
        shell("am", "start", "-W", "-n", "dev.ferrux/dev.ferrux.app.MainActivity")
        wait(r"~\s*\$\s*$")
        type_line("cat saved")
        wait(r"^project-120\s*$")
        print("1.2.0 to 1.2.1 retained the installed environment and home", flush=True)
        return sessions(before)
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


def about(stage):
    tap("^Manage sessions$")
    tap("^Settings$")
    for _ in range(9):
        if match(dump(), "^Credits and licenses$") is not None:
            break
        shell("input", "swipe", width//2, int(height*.78), width//2, int(height*.26), 400)
        time.sleep(1)
    label = wait("Independent terminal inspired by Termux")
    wait("^Termux project")
    wait("^Ferrux package sources")
    frame(stage + "-terminal-about")
    return contrast(stage, label)


def contrast(stage, label):
    left, top, right, bottom = map(int, re.findall(r"\d+", label.get("bounds")))
    assert 0 <= left < right <= width and 0 <= top < bottom <= height
    for attempt in range(3):
        data = adb("exec-out", "screencap")
        if len(data) - width * height * 4 in (12, 16):
            break
    offset = len(data) - width * height * 4
    assert offset in (12, 16)
    colors = Counter()
    for y in range(top, bottom):
        start = offset + (y*width + left)*4
        colors.update(data[i:i+3] for i in range(start, start + 4*(right-left), 4))

    def luminance(rgb):
        def linear(v):
            v /= 255
            return v/12.92 if v <= 0.04045 else ((v + 0.055)/1.055)**2.4
        return sum(w*linear(v) for w, v in zip((0.2126, 0.7152, 0.0722), rgb))

    bg = colors.most_common(1)[0][0]

    def ratio(rgb):
        lt, ht = sorted([luminance(bg), luminance(rgb)])
        return (ht + .05)/(lt + .05)
    fg = max((rgb for rgb, count in colors.items() if count >= 100), key=ratio)
    line = f"{stage} #{fg.hex()} on #{bg.hex()} = {ratio(fg):.2f}:1"
    print(line, flush=True)
    with (out / "readability.txt").open("a") as f:
        print(line, file=f)
    return ratio(fg)


def sessions(before):
    wait("^Terminal 1,")
    type_line("x=first")
    type_line("echo $x")
    wait("^first\\s*$")
    tap("^New session$")
    wait("^Terminal 2,")
    time.sleep(2)
    type_line("x=second")
    type_line("echo $x")
    wait("^second\\s*$")
    frame("terminal-second")
    for pos, value in [(1, "first"), (2, "second")]:
        tap(f"^Terminal {pos},")
        # Compose puts the label on a child of the selectable tab.
        tabs = dump()
        selected = [n.get("content-desc") for parent in tabs.iter("node")
                    if parent.get("selected") == "true" for n in parent.iter("node")
                    if n.get("content-desc", "").startswith("Terminal ")]
        assert len(selected) == 1 and selected[0].startswith(f"Terminal {pos},"), selected
        (out / f"terminal-active-{pos}.xml").write_bytes(ET.tostring(tabs, encoding="utf-8"))
        type_line("echo back-$x")
        wait(f"^back-{value}\\s*$")
        frame(f"terminal-active-{pos}")
        print(f"Tab {pos} sends commands to {value}", flush=True)
    tap("^Control$")
    assert wait("^Control$").get("checked") == "true"
    frame("terminal-ctrl-next")
    shell("input", "keyevent", "KEYCODE_L")
    time.sleep(1)
    assert wait("^Control$").get("checked") == "false"
    type_line("echo cleared-$x")
    wait(r"^cleared-second\s*$")
    frame("terminal-ctrl-done")
    after = about("updated")
    assert after >= 4.5 and after > before, (before, after)
    tap("^Credits and licenses$")
    wait("github.com/termux/termux-app")
    frame("terminal-notices")
    tap("^Rust components$")
    tap("Find a library")
    shell("input", "text", "libc")
    tap(r"^libc-0\.2\.")
    wait(r"static\.crates\.io/crates/libc/libc-")
    wait("MIT OR Apache-2.0")
    frame("terminal-libc")
    print("Confirmed latched modifier, package links, offline credits and Rust license lookup", flush=True)


def languages():
    pkg = "dev.lomio"
    for lang, menu, settings, theme, palette, about_page, credits, library, add, transfer, weights, pal in [
        ("en", "Open menu", "Settings", "Dark", "Iris", "About", "Credits and licenses", "Models",
         "Add model", "From PocketPal AI", "Choose a GGUF file", "Choose Pal JSON"),
        ("ru", "Открыть меню", "Настройки", "Светлая", "Хвоя", "О приложении", "Авторы и лицензии", "Модели",
         "Добавить модель", "Из PocketPal AI", "Выбрать файл GGUF", "Выбрать JSON профиля Pal"),
        ("uk", "Відкрити меню", "Налаштування", "Темна", "Бурштин", "Про застосунок", "Автори й ліцензії", "Моделі",
         "Додати модель", "З PocketPal AI", "Вибрати файл GGUF", "Вибрати JSON профілю Pal"),
    ]:
        shell("am", "force-stop", pkg)
        shell("cmd", "locale", "set-app-locales", pkg, "--user", 0, "--locales", lang)
        shell("am", "start", "-W", "-n", "dev.lomio/dev.lomio.MainActivity")
        if lang == "en":
            tap("^Get started$")
            tap("^Skip for now$")

        def select(*labels):
            for text in labels:
                tap("^" + re.escape(text) + "$")

        select(menu, settings, theme, palette)
        frame(lang+"-theme")
        select(menu, about_page)
        label = wait(r"^Lomio .*PocketPal AI")
        wait("PocketPal AI .*GitHub")
        frame(lang+"-about")
        assert contrast(lang, label) >= 4.5
        select(credits)
        wait("github.com/a-ghorbani/pocketpal-ai")
        frame(lang+"-notices")
        shell("input", "keyevent", 4)
        select(menu, library, add, transfer)
        wait("^" + weights + "$")
        wait("^" + pal + "$")
        frame(lang+"-pocketpal")
        print("Lomio 1.3.0", lang, "settings, About contrast, offline notices and both transfer options OK", flush=True)


try:
    if os.environ.get("LOCALES") == "true":
        languages()
    else:
        setup()
except Exception:
    frame("terminal-failure")
    (out / "terminal-failure.xml").write_bytes(ET.tostring(dump(), encoding="utf-8"))
    raise
