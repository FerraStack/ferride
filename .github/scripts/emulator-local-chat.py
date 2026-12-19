"""Two real debug apps with one throwaway CI signer. Run only on the job's disposable device."""
from pathlib import Path
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

out, model = map(Path, sys.argv[1:])
fe = "dev.ferride.debug"
lo = "dev.lomio.debug"
coding = os.environ.get("TEST_EDIT") == "true"
filename = "ferride-coder.gguf" if coding else "ferride-tiny.gguf"
title = "ferride coder" if coding else "ferride tiny"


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


def launch(package):
    shell("am", "start", "-W", "-n", package + "/" + package.removesuffix(".debug") + ".MainActivity")
    time.sleep(2)


def editor_text():
    return wait("^android.widget.EditText$").get("text")


def verify_edit(before):
    wait("^Edit$", 150)
    if match(dump(), "^Attach code$") is not None:
        tap("^Attach code$")
        tap("Selection or cursor")
    wait("Cursor · main.rs")
    tap("^Edit$")
    tap("^android.widget.EditText$")
    shell("input", "text", "Write%sa%sRust%sfunction%snamed%sdouble%sthat%sdoubles%sa%su32.%sReturn%sonly%sone%sfenced%sRust%scode%sblock.")
    tap("^Send locally$")
    wait("^Send locally$", 480)
    frame("coding-answer")
    tap("^Review changes$")
    wait("^Insert$")
    wait(r"fn\s+double\s*\(")
    frame("coding-review")
    tap("^Apply change$")
    wait("^Open Local Chat$")
    text = editor_text()
    assert re.search(r"fn\s+double\s*\(", text), "The reviewed function was not inserted"
    frame("coding-applied")
    shell("input", "keycombination", 113, 54)  # Ctrl+Z
    time.sleep(1)
    assert editor_text() == before, "One undo should restore the original document"
    frame("coding-undone")
    print("Local Chat: Qwen generated a function, user review, insert and one-step undo OK", flush=True)


def verify_extensions():
    shell("input", "keycombination", 113, 59, 52)  # Ctrl+Shift+X
    wait("^GitHub Theme$")
    frame("extensions-catalog")
    tap("^Preview$")
    wait("Open VSX · SHA-256 checked", 90)
    frame("extensions-review")
    tap("^Install$")
    wait(r"Installed \(1\)")
    tap("^Use$")
    wait("^Open Local Chat$")
    frame("extensions-theme")
    shell("am", "force-stop", fe)
    launch(fe)
    wait("^Open Local Chat$")
    shell("input", "keycombination", 113, 59, 52)
    tap(r"^Installed \(1\)$")
    wait("^Active$")
    frame("extensions-persisted")
    print("Open VSX: real download, preview, install, apply theme and relaunch OK", flush=True)


def verify():
    # The real transfer test has left an edited, unsent draft on the screen in Lomio.
    adb("push", str(model), "/sdcard/Download/" + filename, timeout=240)
    shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
          "-d", "file:///sdcard/Download/" + filename)
    shell("am", "force-stop", fe)
    launch(fe)
    before = editor_text() if coding else None
    tap("^Open Local Chat$")
    wait("Allow Ferride to use local models")
    frame("local-off")
    print("Local Chat: off by default", flush=True)

    launch(lo)
    tap("^Open menu$")
    tap("^Settings$")
    wait("^Appearance$")
    # Change a real palette, then give access. No manipulation of either app's private storage.
    tap("^Iris$")
    frame("local-palette")
    for _ in range(12):
        toggle = match(dump(), "Allow Ferride to use local models")
        if toggle is not None and height * .08 < point(toggle)[1] < height * .95:
            shell("input", "tap", *point(toggle))
            time.sleep(1)
            break
        shell("input", "swipe", width // 2, int(height * .79), width // 2, int(height * .28), 450)
    else:
        raise RuntimeError("No editor opt-in")
    frame("local-enabled")
    tap("^Open menu$")
    tap("^Models$")
    wait("^On this device$")
    button = match(dump(), "^Add model$")
    coords = point(button) if button is not None else (int(width * .79), int(height * .93))
    shell("input", "tap", *coords)
    tap("^From PocketPal AI$")
    tap("^Choose a GGUF file$")
    try:
        tap("^" + re.escape(filename) + "$", 20)
    except RuntimeError:
        tap("Show roots")
        tap("^Downloads$")
        tap("^" + re.escape(filename) + "$", 60)
    wait(title, 180)
    frame("local-model")
    print("Lomio: system picker and GGUF import OK", flush=True)

    launch(fe)
    if match(dump(), "^Open Local Chat$") is not None:
        tap("^Open Local Chat$")
    tap("^Choose a model$")
    tap(title)
    if coding:
        verify_edit(before)
        verify_extensions()
        return
    tap(r"^android.widget.EditText$", 120)
    shell("input", "text", "Once%supon%sa%stime")
    tap("^Send locally$")
    wait("^Send locally$", 240)
    wait("^Lomio$")
    root = dump()
    # A final reply is rendered below the assistant label. An empty/error/cancelled stream must fail.
    texts = [n.get("text", "") for n in root.iter("node") if n.get("package") == fe and n.get("text")]
    answer = texts[texts.index("Lomio") + 1]
    assert answer not in ("Generating…", "Ask", "Edit", "Attach code") and answer.strip(), texts
    frame("local-answer")
    tap("^Chat options$")
    tap("^Link to Lomio")
    tap("^Link chat$")
    wait("Local Chat · linked")
    frame("local-linked")
    shell("am", "force-stop", fe)
    launch(fe)
    tap("^Open Local Chat$")
    tap("^Resume linked chat$")
    wait("Local Chat · linked")
    wait("^Lomio$")
    texts = [n.get("text") for n in dump().iter("node") if n.get("package") == fe]
    assert answer in texts, "The resumed model reply differs"
    # A long response fills the viewport. Scroll back to the preceding turn
    # before comparing its full text, just as a reader would.
    if "Once upon a time" not in texts:
        shell("input", "swipe", width // 2, int(height * .23), width // 2, int(height * .77), 500)
    wait("^You$")
    wait("^Once upon a time$")
    frame("local-resumed")
    print("Ferride: select model, real inference, link to Lomio and resume after process death OK")


try:
    verify()
except Exception:
    frame("local-failure")
    try:
        (out / "local-failure.xml").write_bytes(ET.tostring(dump(), encoding="utf-8"))
    finally:
        (out / "local-crashes.txt").write_bytes(adb("logcat", "-b", "crash", "-d"))
    raise
