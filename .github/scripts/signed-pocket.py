"""Run with emulator-local-chat.py on a new AVD. All profiles and messages are synthetic.

Import a local Pal in the real, unmodified PocketPal release. Export it from that
app into Lomio, resolve and download its model, then save it with SAF for verification.
"""
pp = "com.pocketpalai"
repo = "mradermacher/llama2.c-stories15M-GGUF"
gguf = "llama2.c-stories15M.Q4_K_M.gguf"
ref = repo + "/" + gguf
digest = "212ddc793f14a6f0c90e6c2a8a22dc8138bc6535f4c468fe94954aa4ac7de509"


def record(name):
    root = dump()
    (out / (name + ".xml")).write_bytes(ET.tostring(root, encoding="utf-8"))
    frame(name)
    print("PocketPal → Lomio:", name, flush=True)
    return root


def by_id(root, part):
    return next((n for n in root.iter("node") if part in n.get("resource-id", "") and point(n)), None)


def hit(n):
    assert n is not None and point(n)
    shell("input", "tap", *point(n))
    time.sleep(1.1)


def test_pal():
    source = out / "sample.json"
    source.write_text(json.dumps({
        "version": "2.0", "name": "Pine", "description": "Local sharing check",
        "systemPrompt": "Private canary 49761", "useAIPrompt": False,
        "defaultModel": {"id": ref, "origin": "hf", "filename": gguf,
                         "hfUrl": "https://huggingface.co/" + repo,
                         "hfModelFile": {"rfilename": gguf}},
        "parameters": {}, "parameterSchema": [], "source": "local"
    }))
    path = "/sdcard/Download/" + source.name
    adb("push", str(source), path)
    shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", "file://" + path)

    launch(lo)
    tap("^Get started$")
    tap("^Skip for now$")
    tap("^Open menu$")
    tap("^Models$")
    wait("^On this device$")
    print("Lomio is ready with an empty model list", flush=True)

    shell("am", "start", "-W", "-n", pp + "/com.pocketpal.MainActivity")
    time.sleep(4)
    wait(r"^Skip( for now)?$|Show me Around", 90)
    for step in range(8):
        tree = record("start-" + str(step))
        skip = match(tree, "^Skip( for now)?$")
        if skip is not None:
            hit(skip)
            time.sleep(4)
            break
        go = match(tree, r"^(Show me Around|Next|Got it|Get Started)$")
        if go is None:
            break
        hit(go)
    tree = record("upstream")
    if match(tree, "^Pals$") is None:
        menu = match(tree, r"^(Open (navigation )?(drawer|menu)|Show navigation menu)$")
        if menu is None:
            menu = by_id(tree, "menu-button")
        if menu is None:
            shell("input", "tap", width // 14, int(height * .061))
        else:
            hit(menu)
    time.sleep(1)
    record("drawer")
    tap("^Pals$", 12)
    time.sleep(2)
    tree = record("pals")
    menu = by_id(tree, "pal-menu-button")
    if menu is None:
        shell("input", "tap", width * 93 // 100, int(height * .061))
    else:
        hit(menu)
    record("actions")
    tap("Export/Import", 12)
    tap("^Import pals$")
    if match(dump(), r"^sample(\.json)?$") is None:
        tap("Show roots")
        tap("^Downloads$")
    tap(r"^sample(\.json)?$")
    wait("Successfully imported 1")
    tap("^OK$")
    time.sleep(2)
    root = record("imported")
    if match(root, "Pine") is None and match(root, "^My Pals") is not None:
        tap("^My Pals")
        root = record("my-pals")
    wait("^Pine$", 10)
    root = dump()
    card, = [n for n in root.iter("node") if "local-pal-card-" in n.get("resource-id", "")
             and "Pine" in n.get("content-desc", "")]
    name, = [n for n in card.iter("node") if n.get("text") == "Pine"]
    left, top, right, bottom = map(int, re.findall(r"\d+", name.get("bounds")))
    # The first action to the right of the name shares a local Pal. The other
    # is Delete. Require both and stay in this exact row on the disposable AVD.
    row = sorted([point(n) for n in card.iter("node") if n.get("resource-id") == "icon-button"
                  and point(n) and n.get("clickable") == "true" and point(n)[0] > right
                  and abs(point(n)[1] - (top + bottom)//2) < height * .02])
    assert len(row) == 2, row
    shell("input", "tap", *row[0])
    wait(r"^Share$|^Lomio", 20)
    record("pal-export")
    if match(dump(), "^Share$") is not None:
        tap("^Share$")
    time.sleep(2)
    if match(dump(), "^Lomio") is None:
        shell("input", "swipe", width // 2, int(height * .90), width // 2, int(height * .13), 520)
    record("sharesheet")
    tap("^Lomio")
    wait("^Choose a model to view its files")
    wait("^" + re.escape(ref) + "$")
    tree = record("review")
    assert match(tree, r"Private canary 49761|PocketPal AI Chat Export") is None
    tap("^Find model$")
    wait("PocketPal · matching file name", 90)
    tree = record("matching")
    exact = match(tree, "^" + re.escape(gguf) + "$")
    assert exact is not None
    buttons = [n for n in tree.iter("node") if n.get("text") == "Download" and point(n)]
    target = min(buttons, key=lambda n: abs(point(n)[1] - point(exact)[1]))
    assert abs(point(exact)[1] - point(target)[1]) < height * .064
    hit(target)
    time.sleep(2)
    if match(dump(), "^Allow$") is not None:
        tap("^Allow$")
    time.sleep(2)
    wait("^Added$", 90)
    record("downloading")
    # The share owns a separate activity. Back can return to Chat or the
    # originating app instead of the previously open model library.
    for step in range(6):
        root = record("return-" + str(step))
        if match(root, "^On this device$") is not None:
            break
        if match(root, "^Open menu$") is not None:
            tap("^Open menu$")
            tap("^Models$")
            break
        if not any(n.get("package") == lo for n in root.iter("node")):
            launch(lo)
        else:
            shell("input", "keyevent", 4)
            time.sleep(1)
    wait("^On this device$")
    wait("^Load$", 240)
    tree = record("downloaded")
    if match(tree, "^Export GGUF$") is None:
        tap("stories15M")
    tap("^Export GGUF$")
    tap("^" + re.escape(gguf) + "$")
    tap("^Save$")
    wait("^Saved ·", 120)
    record("saved-copy")
    actual = shell("sha256sum", "/sdcard/Download/" + gguf).split()[0]
    assert actual == digest, "Downloaded GGUF differs from the reference"
    print("PocketPal 1.25.1 share → Lomio 1.3.0 → Hub → GGUF export, verified SHA-256", actual, flush=True)


test_pal()
