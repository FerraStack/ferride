"""Google APIs AVD with separately signed GitHub APKs. Run only on the job's disposable device."""
from pathlib import Path
import hashlib
import json
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

out, model = map(Path, sys.argv[1:])
fe = os.environ.get("EDITOR_APP", "dev.ferride")
lo = "dev.lomio"
coding = os.environ.get("TEST_EDIT") == "true"
replacing = os.environ.get("REPLACE_CODE") == "true"
access_probe = os.environ.get("ACCESS_TEST") == "true"
filename = "ferride-coder.gguf" if coding else "ferride-tiny.gguf"
catalog = os.environ.get("CATALOG_TEST") == "true"
title = r"qwen2\.5 coder 0\.5b instruct" if catalog else ("ferride coder" if coding else "ferride tiny")


def adb(*args, timeout=60):
    return subprocess.run(["adb", *args], check=True, timeout=timeout, capture_output=True).stdout


def shell(*args):
    return adb("shell", *map(str, args)).decode().strip()


width, height = (int(n) for n in re.findall(r"(\d+)x(\d+)", shell("wm", "size"))[-1])


def dump():
    for _ in range(4):
        try:
            # Public storage can be the directory DocumentsUI is currently watching.
            # Keep test dumps outside the picker's list so it never refreshes mid-tap.
            xml = "/data/local/tmp/ferrastack-chat-ui.xml"
            shell("rm", "-f", xml)
            shell("uiautomator", "dump", xml)
            root = ET.fromstring(adb("exec-out", "cat", xml))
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


def launch(package):
    shell("am", "start", "-W", "-n", package + "/" + package.removesuffix(".debug") + ".MainActivity")
    time.sleep(2)


def wait_for_clear_composer(send, prompt, timeout):
    # The Send label can briefly survive the preceding tap in the accessibility
    # tree. Also require the draft to clear after a complete exchange.
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        root = dump()
        field = match(root, "^android.widget.EditText$")
        if (match(root, send) is not None and field is not None and field.get("text") != prompt
                and match(root, "^Generating…$|^Stop response$|^Stop$") is None):
            return
        time.sleep(.8)
    raise RuntimeError("Timed out waiting for the end of generation")


def editor_text():
    return wait("^android.widget.EditText$").get("text")


def verify_offline(stage):
    # Only inside this one-shot AVD. Use the platform's network state and
    # ordinary settings. A working default network invalidates this check.
    assert shell("getprop", "ro.kernel.qemu") == "1"
    if stage == "before":
        shell("cmd", "connectivity", "airplane-mode", "enable")
        shell("svc", "wifi", "disable")
        shell("svc", "data", "disable")
    for _ in range(12):
        time.sleep(1)
        report = shell("dumpsys", "connectivity")
        lines = [l.strip() for l in report.splitlines() if "active default network" in l.lower()]
        ready = shell("settings", "get", "global", "airplane_mode_on") == "1"
        if ready and lines and all(re.search(r":\s*(none|null|-1)$", l, flags=re.I) for l in lines):
            result = "Airplane mode on. " + ", ".join(lines)
            print("Local Chat", stage, result, flush=True)
            (out / ("offline-" + stage + ".txt")).write_text(result + "\n")
            return
    raise AssertionError(("Cannot confirm an offline device", ready, lines))


def verify_edit(before):
    wait("^Edit$", 150)
    if match(dump(), "^Attach code$") is not None:
        tap("^Attach code$")
        tap("Selection or cursor")
    if replacing:
        tap(r"^Selection · main\.rs:1$")
        tap("^Preview attached code$")
        wait("^" + re.escape(before.splitlines()[0]) + "$")
        frame("selection-preview")
        tap("^Keep attached$")
        parts = ("Make this Rust import ", "public by adding pub ", "before use. Keep the ", "rest unchanged.")
    else:
        wait("Cursor · main.rs")
        parts = ("Write a Rust fn ", "double for u32. ", "No comments.")
    tap("^Edit$")
    tap("^android.widget.EditText$")
    prompt = "".join(parts)
    for part in parts:
        shell("input", "text", part.replace(" ", "%s"))
        time.sleep(.45)
    wait("^" + re.escape(prompt) + "$")
    tap("^Send locally$")
    wait("^Review changes$", 1200)
    if "mInputShown=true" in shell("dumpsys", "input_method"):
        shell("input", "keyevent", 4)
        time.sleep(1)
    frame("coding-answer")
    tap("^Review changes$")
    if replacing:
        wait("^Before$")
        wait("^After$")
        wait("^" + re.escape(before.splitlines()[0]) + "$")
        wait("^pub " + re.escape(before.splitlines()[0]) + "$")
    else:
        wait("^Insert$")
        wait(r"fn\s+double\s*\(")
    frame("coding-review")
    tap("^Apply change$")
    wait("^Open Local Chat$")
    text = editor_text()
    if replacing:
        assert text == "pub " + before, "The edit must replace the selection without changing the surrounding file"
    else:
        assert re.search(r"fn\s+double\s*\(", text), "The reviewed function was not inserted"
    frame("coding-applied")
    shell("input", "keycombination", 113, 54)  # Ctrl+Z
    time.sleep(1)
    assert editor_text() == before, "One undo should restore the original document"
    frame("coding-undone")
    action = "replaced the selected Rust import" if replacing else "inserted a new function"
    print(f"Local Chat: Qwen {action}, preview, review and one-step undo OK", flush=True)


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
    tap("^Open VSX$")
    tap("^Snippets$")
    wait("^Python Snippets 3$")
    tap("^Preview$")
    wait("Open VSX · SHA-256 checked", 90)
    wait(r"^\d+ snippets$")
    frame("snippets-review")
    tap("^Browse snippets$")
    wait("^Name, prefix or language$")
    frame("snippets-library")
    # Pick the top template without hard-coding a third party's title.
    entries = [point(node) for node in dump().iter("node")
               if node.get("clickable") == "true" and point(node)
               and height * .24 < point(node)[1] < height * .85]
    assert entries, "No templates in the preview"
    shell("input", "tap", *min(entries, key=lambda p: p[1]))
    wait("^Snippet template$")
    frame("snippets-template")
    assert match(dump(), "^Insert into ") is None, "Uninstalled templates must not offer insertion"
    tap("^Back to snippets$")
    tap("^Back to extension$")
    tap("^Install$")
    wait(r"Installed \(2\)")
    wait("pythonsnippets3")
    frame("snippets-installed")
    tap("^Back$")
    wait("^Open Local Chat$")
    print("Open VSX: real theme, restart, browse raw Python templates and install a snippet pack OK", flush=True)


def verify_snippet_use(before):
    # Change the language only for this test buffer. Leave the on-disk Rust
    # file alone and make sure insertion is a single undoable editor change.
    shell("input", "keycombination", 113, 59, 44)
    time.sleep(1)
    shell("input", "keyevent", 123)
    shell("input", "text", "Change%sLanguage%sMode")
    wait("^Change Language Mode$")
    shell("input", "keyevent", 66)
    wait("^Auto Detect$")
    shell("input", "text", "Python")
    # The query itself also has text "Python". Select the filtered row.
    wait(r"^\(python\)$")
    shell("input", "keyevent", 66)
    wait("^Open Local Chat$")
    # Wait for the editor to regain keyboard focus after the picker, and
    # only repeat if there is no extension view and the document is intact.
    time.sleep(1.2)
    assert editor_text() == before
    for attempt in range(2):
        shell("input", "keycombination", 113, 59, 52)
        try:
            wait(r"^Installed \(2\)$", 10)
            break
        except RuntimeError:
            frame("shortcut-" + str(attempt))
            if attempt or match(dump(), "^Open Local Chat$") is None:
                raise
            assert editor_text() == before
            if "mInputShown=true" in shell("dumpsys", "input_method"):
                shell("input", "keyevent", 4)
                time.sleep(1)
    tap(r"^Installed \(2\)$")
    tap("^Browse snippets$")
    wait("^Name, prefix or language$")
    # The featured version is pinned and 'all' has a single tab stop.
    tap("^all$")
    wait(r"^all\(\$\{1:iterable\}\)$")
    tap(r"^Insert into main\.rs$")
    wait("^Open Local Chat$")
    after = editor_text()
    assert "all(iterable)" in after and "${1:iterable}" not in after, "Expected an expanded template"
    frame("snippets-inserted")
    shell("input", "keycombination", 113, 54)
    time.sleep(1)
    assert editor_text() == before, "One undo should also revert a template"
    print("Open VSX: language switch, installed snippet expansion and undo OK", flush=True)


def verify_export():
    # Remove only our disposable test input. The newly exported document must
    # be reconstructed from Lomio's own copy, through Android's Save dialog.
    folder = "/sdcard/Download/"
    shell("rm", folder + filename)
    tap("^" + title + "$")
    tap("^Export GGUF$")
    tap("^" + re.escape(filename) + "$")
    tap("^Save$")
    wait("^Saved ·", 120)
    frame("model-export")
    actual = shell("sha256sum", folder + filename).split()[0]
    assert actual == hashlib.sha256(model.read_bytes()).hexdigest(), "Exported model differs"
    tap("^Dismiss$")
    print("Lomio: SAF export reproduced the original GGUF byte for byte", flush=True)


def first_exchange():
    # The timeline follows streaming replies. Scroll to the beginning of this
    # one-turn test, then compare both full strings in the accessibility tree.
    if "mInputShown=true" in shell("dumpsys", "input_method"):
        shell("input", "keyevent", 4)
    for _ in range(18):
        root = dump()
        texts = [n.get("text", "") for n in root.iter("node") if n.get("package") == fe and n.get("text")]
        if "Once upon a time" in texts and "You" in texts and "Lomio" in texts:
            return texts
        shell("input", "swipe", width // 2, int(height * .20), width // 2, int(height * .76), 410)
        time.sleep(.7)
    raise RuntimeError("Could not read the complete exchange")


def verify_continuation():
    # Continue in the other app's UI, then bring the new turn back. The
    # original conversation in the editor must stay intact across refresh.
    launch(lo)
    tap("^Open menu$")
    tap("^Ferride · Once upon a time$")
    wait("^Message$")
    frame("linked-in-lomio")
    tap("^android.widget.EditText$")
    shell("input", "text", "A%sblue%sbird")
    wait("^A blue bird$")
    tap("^Send$")
    wait_for_clear_composer("^Send$", "A blue bird", 540)
    frame("linked-continued")
    launch(fe)
    if match(dump(), "^Open Local Chat$") is not None:
        tap("^Open Local Chat$")
    wait("Local Chat · linked")
    # Returning to a saved chat should be enough, without touching Refresh.
    checked_end = False
    for _ in range(22):
        root = dump()
        texts = [n.get("text", "") for n in root.iter("node") if n.get("package") == fe and n.get("text")]
        if "A blue bird" in texts:
            answer = texts[texts.index("A blue bird") + 1:]
            if len(answer) >= 2 and answer[0] == "Lomio" and answer[1].strip():
                frame("linked-refreshed")
                tap("^Chat options$")
                tap("^Stop saving to Lomio$")
                wait("Future messages stay in Ferride")
                print("Linked chat: continue in Lomio, auto-refresh in Ferride, stop saving OK", flush=True)
                return
        # For very long answers, do not jump back to the bottom on every
        # scroll. Once there, read backwards until the question is visible.
        if not checked_end and match(root, "^Latest reply$") is not None:
            tap("^Latest reply$")
            checked_end = True
        elif match(root, r"Generating|Saving|Refreshing|Connecting") is None:
            shell("input", "swipe", width // 2, int(height * .20), width // 2, int(height * .62), 480)
        time.sleep(1)
    raise RuntimeError("The new turn from Lomio did not appear")


def verify_pal_lookup():
    # Synthetic Pal with the upstream export fields. No private app paths
    # or messages, and no second model download.
    repo = "Qwen/Qwen2.5-Coder-0.5B-Instruct-GGUF"
    gguf = "qwen2.5-coder-0.5b-instruct-q4_k_m.gguf"
    pal = out / "test-pal.json"
    pal.write_text(json.dumps({"version": "2.0", "defaultModel": {
        "id": repo + "/" + gguf, "hfUrl": "https://huggingface.co/" + repo,
        "hfModelFile": {"rfilename": gguf}
    }}))
    path = "/sdcard/Download/" + pal.name
    adb("push", str(pal), path)
    shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", "file://" + path)
    wait("^On this device$")
    tap("^Add model$")
    tap("^From PocketPal AI$")
    tap("^Choose Pal JSON$")
    tap(r"^test-pal\.json$")
    wait("^" + re.escape(repo + "/" + gguf) + "$")
    frame("pal-references")
    tap("^" + re.escape(repo + "/" + gguf) + "$")
    wait("PocketPal · matching file name", 75)
    wait("^" + re.escape(gguf) + "$")
    frame("pal-match")
    for _ in range(3):
        if match(dump(), "^On this device$") is not None:
            break
        shell("input", "keyevent", 4)
        time.sleep(.8)
    wait("^On this device$")
    print("PocketPal: Pal JSON through the picker matched the exact file on Hugging Face", flush=True)


def verify_shared_pal():
    # Use the OS share sheet and its real one-file grant, never the source app's private directory.
    pal = out / "pal_x_v2.0_2026-12-11_15-42-00.json"
    ref = "Qwen/Qwen2.5-Coder-0.5B-Instruct-GGUF/qwen2.5-coder-0.5b-instruct-q4_k_m.gguf"
    pal.write_text(json.dumps({
        "version": "2.0", "id": "review", "name": "X", "defaultModel": {"id": ref, "origin": "hf"},
        "promptGenerationModel": {"id": "private/server", "origin": "remote"},
        "systemPrompt": "This must never appear in the model picker or the chat.",
    }))
    path = "/sdcard/Download/" + pal.name
    adb("push", str(pal), path)
    shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", "file://" + path)
    shell("am", "start", "-W", "-a", "android.intent.action.VIEW_DOWNLOADS")
    x, y = point(wait(r"^pal_x_v2"))
    shell("input", "swipe", x, y, x, y, 900)
    tap("^Share$")
    if match(dump(), "^Lomio") is None:
        shell("input", "swipe", width // 2, int(height * .90), width // 2, int(height * .13), 520)
    tap("^Lomio")
    wait("^Choose a model to view its files")
    wait("^" + re.escape(ref) + "$")
    review = dump()
    assert match(review, "This must never appear|private/server") is None
    buttons = [node for node in review.iter("node") if node.get("clickable") == "true"
               and any(child.get("text") == "Find model" for child in node.iter("node"))]
    assert len(buttons) == 1 and buttons[0].get("enabled") == "true", "No primary action for a unique GGUF"
    frame("pal-share-review")
    tap("^Cancel$")
    wait("^On this device$")
    print("PocketPal: Android share sheet opened local review; cancelling restored the model list", flush=True)


def verify_appearance():
    def settings():
        launch(lo)
        if match(dump(), "^Appearance$") is None:
            tap("^Open menu$")
            tap("^Settings$")
        wait("^Appearance$")

    def check(name, selected, unselected, background):
        # Read both the accessibility state and the rendered background.
        # This job uses an API 34 Pixel 6 with a fixed RGBA8888 framebuffer.
        root = dump()
        for label in selected + unselected:
            # Android reports an already selected radio button as non-clickable.
            rows = [n for n in root.iter("node") if n.get("checkable") == "true"
                    and any(child.get("text") == label for child in n.iter("node"))]
            assert len(rows) == 1, (name, label, len(rows))
            chosen = rows[0].get("checked") == "true"
            assert chosen == (label in selected), (name, label, chosen)
        frame(name)
        buffer = adb("exec-out", "screencap")
        size = width * height * 4
        assert len(buffer) >= size
        pixel = bytes.fromhex(background + "ff")
        assert buffer[-size:].count(pixel) > width * height // 5, name + " wrong background"

    settings()
    tap("^Dark$")
    tap("^Iris$")
    tap("^Black background$")
    night = ["Dark", "Iris", "Black background"]
    others = ["Light", "System", "Dynamic color", "Lagoon", "Grove", "Ember"]
    check("theme-black", night, others, "000000")
    shell("am", "force-stop", lo)
    settings()
    check("theme-persisted", night, others, "000000")
    tap("^Light$")
    tap("^Grove$")
    check("theme-light", ["Light", "Grove", "Black background"],
          ["Dark", "System", "Dynamic color", "Iris"], "f5fbf5")
    tap("^Dark$")
    tap("^Black background$")
    tap("^Ember$")
    check("theme-ember", ["Dark", "Ember"], ["Light", "Grove", "Black background"], "1c1512")
    print("Lomio: manual palette, OLED, process restart and light/dark background pixels OK", flush=True)


def bound_reply():
    # A stories model may continue indefinitely. Bound its reply through
    # Lomio's public settings so a complete second turn always fits.
    for _ in range(9):
        root = dump()
        slider = next((n for n in root.iter("node")
                       if n.get("content-desc", "").startswith("Max tokens") and point(n)), None)
        if slider is not None and height * .18 < point(slider)[1] < height * .89:
            left, _, right, _ = map(int, re.findall(r"-?\d+", slider.get("bounds")))
            shell("input", "tap", left + (right - left) // 16, point(slider)[1])
            time.sleep(1)
            wait("^(128|256|384)$", 12)
            frame("bounded-continue")
            break
        shell("input", "swipe", width // 2, int(height * .77), width // 2, int(height * .40), 650)
    else:
        raise RuntimeError("No maximum response length slider")


def verify_revocation():
    def access_switch(enabled):
        launch(lo)
        if match(dump(), "^Appearance$") is None:
            tap("^Open menu$")
            wait("^Ferride · Once upon a time$")
            frame("retained-in-lomio-" + str(enabled))
            tap("^Settings$")
        for _ in range(14):
            label = match(dump(), "Allow Ferride to use local models")
            if label is not None and height * .08 < point(label)[1] < height * .94:
                shell("input", "tap", *point(label))
                time.sleep(2)
                tap("^Open menu$")
                tap("^Models$")
                wait("^On this device$")
                frame("retained-model-" + str(enabled))
                return
            shell("input", "swipe", width // 2, int(height * .8), width // 2, int(height * .3), 440)
        raise RuntimeError("Cannot find the access setting")

    def restart():
        shell("am", "force-stop", fe)
        launch(fe)
        tap("^Open Local Chat$")

    def no_history(tree):
        assert match(tree, r"Resume linked chat|Local Chat · linked|Once upon a time") is None

    access_switch(False)
    restart()
    wait("Allow Ferride to use local models")
    no_history(dump())
    frame("revoked")
    access_switch(True)
    restart()
    wait("Choose a model|ferride tiny")
    no_history(dump())
    tap("^Chat options$")
    wait("^Reconnect$")
    no_history(dump())
    frame("reopened-without-link")
    print("Opting out blocked the editor. Re-enabling did not restore the link. Chat and model retained in Lomio.", flush=True)


def verify():
    if access_probe:
        launch(lo)
        tap("^Get started$")
        tap("^Skip for now$")
        wait("^Open menu$")
    # The ordinary transfer test has left an edited, unsent draft on the screen in Lomio.
    if not catalog:
        adb("push", str(model), "/sdcard/Download/" + filename, timeout=240)
        shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
              "-d", "file:///sdcard/Download/" + filename)
    shell("am", "force-stop", fe)
    launch(fe)
    if coding and not replacing:
        verify_extensions()
    before = editor_text() if coding else None
    if replacing:
        assert before.splitlines()[0] == "use std::collections::HashMap;"
        # Opening the tab after a cold start does not automatically give the editor
        # keyboard focus. Put the caret on its first line before using Shift+End.
        field = wait("^android.widget.EditText$")
        x0, y0, x1, y1 = map(int, re.findall(r"-?\d+", field.get("bounds")))
        shell("input", "tap", x0 + (x1 - x0) // 3, y0 + int(height * .012))
        time.sleep(1)
        assert wait("^android.widget.EditText$").get("focused") == "true"
        shell("input", "keyevent", 122)  # Home on the first line of the sample file
        shell("input", "keycombination", 59, 123)  # Shift+End selects exactly this line
        time.sleep(.6)
        frame("selection-original")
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
    if not coding:
        bound_reply()
    tap("^Open menu$")
    tap("^Models$")
    wait("^On this device$")
    if catalog:
        tap("^For coding$")
        first = wait(r"^Qwen2\.5 Coder 0\.5B$")
        wait(r"^Qwen/Qwen2\.5-Coder-0\.5B-Instruct-GGUF$")
        frame("for-coding")
        models = [n for n in dump().iter("node") if n.get("text") == "Download" and point(n)]
        # The smallest card comes first. Do not download a larger model by mistake.
        target = min(models, key=lambda n: point(n)[1])
        assert 0 < point(target)[1] - point(first)[1] < height * .36
        shell("input", "tap", *point(target))
        time.sleep(2)
        if match(dump(), "^Allow$") is not None:
            tap("^Allow$")
        frame("coder-download")
        # The Hub can return HTTP 429 to a public CI machine. Keep the same
        # download and wait out an entire rate-limit window before one UI retry.
        for attempt in range(2):
            wait("^Load$|^Retry$", 600)
            state = dump()
            if match(state, "^Load$") is not None:
                break
            frame("download-interrupted-" + str(attempt))
            if attempt or match(state, "HTTP 429") is None:
                raise RuntimeError("Catalog download did not finish")
            print("Hub HTTP 429. Waiting 310 seconds for the public limit to reset.", flush=True)
            time.sleep(310)
            if match(dump(), "^Retry$") is not None:
                tap("^Retry$")
                time.sleep(3)
        wait("^Load$", 20)
        wait(title, 30)
        frame("coder-in-library")
        print("Lomio: downloaded Qwen2.5 Coder 0.5B from the For coding tab on the emulator", flush=True)
    else:
        tap("^Add model$")
        tap("^From PocketPal AI$")
        tap("^Choose a GGUF file$")
        exact_model = "^" + re.escape(filename) + "$"
        try:
            wait(exact_model, 20)
        except RuntimeError:
            tap("Show roots")
            tap("^Downloads$")
            wait(exact_model, 60)
        # Android 11 shows tiles while the navigation drawer is still closing.
        # Wait for the file list to settle and tap its row, away from the preview button.
        time.sleep(1)
        if match(dump(), "^List view$") is not None:
            tap("^List view$")
            time.sleep(1)
        frame("model-picker")
        if access_probe and shell("getprop", "ro.build.version.sdk") == "30":
            # The API 30 file list ignores synthetic pointer taps. Use its
            # hardware keyboard navigation, checking the row before opening.
            for step in range(20):
                tree = dump()
                focus = next((node for node in tree.iter("node") if node.get("focused") == "true"), None)
                if focus is not None:
                    rid = focus.get("resource-id", "")
                    print("DocumentsUI focus", step, rid, focus.get("text"), focus.get("content-desc"), flush=True)
                    if rid.endswith(":id/item_root") and match(focus, exact_model) is not None:
                        frame("model-picker-selected")
                        shell("input", "keyevent", "KEYCODE_ENTER")
                        time.sleep(2)
                        break
                shell("input", "keyevent", "KEYCODE_TAB")
            else:
                raise RuntimeError("Cannot focus the file in the Android 11 picker")
        else:
            tap(exact_model)
        wait(title, 180)
        frame("local-model")
        print("Lomio: system picker and GGUF import OK", flush=True)
    if not coding and not access_probe:
        verify_export()
        verify_pal_lookup()
        verify_shared_pal()

    if replacing:
        verify_offline("before")
    launch(fe)
    if match(dump(), "^Open Local Chat$") is not None:
        tap("^Open Local Chat$")
    tap("^Choose a model$")
    tap(title)
    if coding:
        verify_edit(before)
        if replacing:
            verify_offline("after")
        else:
            verify_snippet_use(before)
        return
    tap(r"^android.widget.EditText$", 120)
    shell("input", "text", "Once%supon%sa%stime")
    tap("^Send locally$")
    wait_for_clear_composer("^Send locally$", "Once upon a time", 540)
    # A final reply is rendered below the assistant label. An empty/error/cancelled stream must fail.
    texts = first_exchange()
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
    texts = first_exchange()
    assert answer == texts[texts.index("Lomio") + 1], "The resumed model reply differs"
    frame("local-resumed")
    print("Ferride: select model, real inference, link to Lomio and resume after process death OK", flush=True)
    if os.environ.get("STOP_TEST") == "true":
        import runpy
        runpy.run_path(str(Path(__file__).with_name("check-unlinked-history.py")),
                       init_globals=dict(globals(), first_answer=answer))
        return
    if access_probe:
        verify_revocation()
        return
    verify_continuation()
    verify_appearance()


def verify_history(stage):
    prompt = "Once upon a time"
    marker = out / "previous-answer.txt"
    if stage == "seed":
        adb("push", str(model), "/sdcard/Download/" + filename, timeout=240)
        shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
              "-d", "file:///sdcard/Download/" + filename)
        launch(lo)
        tap("^Get started$")
        tap("^Skip for now$")
        tap("^Open menu$")
        tap("^Settings$")
        tap("^Dark$")
        frame("old-dark")
        bound_reply()
        tap("^Open menu$")
        tap("^Models$")
        wait("^On this device$")
        # 1.2.0 draws the Add model label but does not expose it to TalkBack.
        # Use its unique bottom-right clickable node. 1.3.0 also checks the actual label.
        buttons = [n for n in dump().iter("node") if n.get("package") == lo and
                   n.get("clickable") == "true" and point(n) and point(n)[0] > width * .60 and
                   point(n)[1] > height * .90]
        assert len(buttons) == 1, len(buttons)
        shell("input", "tap", *point(buttons[0]))
        tap("^Import local file$")
        try:
            tap("^" + re.escape(filename) + "$", 16)
        except RuntimeError:
            tap("Show roots")
            tap("^Downloads$")
            tap("^" + re.escape(filename) + "$")
        wait("^" + title + "$", 120)
        frame("old-gguf")
        tap("^Load$")
        wait("^(Unload|Message)$", 180)
        if match(dump(), "^Unload$") is not None:
            tap("^Open menu$")
            tap("^Chat$")
        tap("^android.widget.EditText$")
        shell("input", "text", prompt.replace(" ", "%s"))
        wait("^" + prompt + "$")
        tap("^Send$")
        wait_for_clear_composer("^Send$", prompt, 480)
        frame("old-answer")
        texts = [n.get("text", "") for n in dump().iter("node") if n.get("package") == lo]
        answer = max(texts, key=len)
        assert len(answer) > 32 and answer != prompt, texts
        marker.write_text(answer)
        shell("am", "force-stop", lo)
        print("Lomio 1.2.0: imported the GGUF, generated a reply and used Dark", flush=True)
        return

    launch(lo)
    tap("^Open menu$")
    tap("^" + prompt + "$")
    wait("^Message$")
    frame(stage + "-answer")
    assert any(n.get("text") == marker.read_text() for n in dump().iter("node")), "History changed"
    tap("^Open menu$")
    tap("^Settings$")
    wait("^Dark$")
    rows = [n for n in dump().iter("node") if n.get("checked") == "true" and
            any(c.get("text") == "Dark" for c in n.iter("node"))]
    assert rows, "Saved Dark preference was lost"
    frame(stage + "-dark")
    tap("^Open menu$")
    tap("^Models$")
    wait("^" + title + "$")
    frame(stage + "-model")
    if stage == "verify":
        verify_export()
    print(f"Lomio {stage}: same history, theme and GGUF available", flush=True)


try:
    if os.environ.get("PROJECT_TEST") == "true":
        import runpy
        runpy.run_path(str(Path(__file__).with_name("signed-configure.py")), init_globals=globals())
    elif os.environ.get("PALETTE_TEST") == "true":
        import runpy
        runpy.run_path(str(Path(__file__).with_name("signed-palettes.py")), init_globals=globals())
    elif os.environ.get("POCKET_TEST") == "true":
        import runpy
        runpy.run_path(str(Path(__file__).with_name("signed-pocket.py")), init_globals=globals())
    elif os.environ.get("HISTORY_STEP"):
        verify_history(os.environ["HISTORY_STEP"])
    else:
        verify()
except Exception:
    frame("local-failure")
    try:
        (out / "local-failure.xml").write_bytes(ET.tostring(dump(), encoding="utf-8"))
    finally:
        (out / "local-crashes.txt").write_bytes(adb("logcat", "-b", "crash", "-d"))
    raise
