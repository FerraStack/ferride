"""Exercise the local VSIX picker on a fresh device using the archive as delivered."""
import csv

pack, = out.glob("*.vsix")
colors = list(csv.DictReader((out / "palettes.tsv").open(), delimiter="\t"))
assert len(colors) == 12
assert all(float(row["min_contrast"]) >= 4.5 for row in colors)
folder = "/sdcard/Download/" + pack.name
adb("push", str(pack), folder)
shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", "file://" + folder)


def extensions():
    shell("input", "keycombination", 113, 59, 52)
    wait("^Import VSIX$")


def installed():
    extensions()
    tap(r"^Installed \(1\)$")
    wait("Local VSIX · publisher unverified")


def scroll_to(label):
    for _ in range(7):
        root = dump()
        if (node := match(root, label)) is not None and point(node)[1] < int(height * .925):
            return node, root
        shell("input", "swipe", width // 2, int(height * .81), width // 2, int(height * .46), 650)
        time.sleep(.9)
    raise RuntimeError("Could not scroll to " + label)


def area(color):
    raw = adb("exec-out", "screencap")
    total = width * height
    assert len(raw) >= total * 4
    pixel = bytes.fromhex(color.lstrip("#") + "ff")
    return raw[-total * 4:].count(pixel) / total


def apply(row):
    label = row["name"]
    node, root = scroll_to("^" + label + "$")
    buttons = [n for n in root.iter("node") if n.get("text") == "Use" and point(n)]
    x, y = point(node)
    chosen = min(buttons, key=lambda n: abs(point(n)[1] - y))
    assert abs(point(chosen)[1] - y) < height * .035, (label, point(chosen), y)
    shell("input", "tap", *point(chosen))
    wait("^Open Local Chat$")
    time.sleep(.8)
    frame(label.replace(" ", "-"))
    coverage = area(row["background"])
    print("Local VSIX", label, row["background"], round(coverage, 3), flush=True)
    assert coverage > .15, "The editor background differs from the VSIX"
    # All OLED variants share the same background. Check the palette as well.
    import zipfile
    with zipfile.ZipFile(pack) as archive:
        data = json.loads(archive.read("extension/themes/" + label.lower().replace(" ", "-") + "-color-theme.json"))
        accent = data["colors"]["tab.activeBorderTop"]
    assert area(accent) * width * height > 150, "Accent is not visible for " + label
    assert editor_text() == original, "Switching a theme changed the editor text"


launch(fe)
wait("^Open Local Chat$", 110)
original = editor_text()
extensions()
tap("^Import VSIX$")
if match(dump(), r"^lomio-palettes-1\.0\.0") is None:
    tap("Show roots")
    tap("^Downloads$")
tap(r"^lomio-palettes-1\.0\.0")
wait("Local VSIX · publisher unverified")
frame("theme-archive-preview")
assert match(dump(), "^Use$") is None
tap("^Install$")
wait("^Installed Lomio Palettes$")
frame("theme-pack-installed")
for i, row in enumerate(colors):
    if i:
        installed()
    apply(row)
    if i == 0:
        shell("am", "force-stop", fe)
        launch(fe)
        wait("^Open Local Chat$")
        time.sleep(.8)
        assert area(row["background"]) > .15, "Theme lost after restart"
        print("Local VSIX survives process restart", flush=True)

installed()
enabled = wait("^Enabled$")
switch, = [node for node in dump().iter("node")
           if node.get("checkable") == "true" and node.get("checked") == "true" and point(node)
           and abs(point(node)[1] - point(enabled)[1]) < height * .02]
shell("input", "tap", *point(switch))
wait("^Disabled$")
assert match(dump(), "^Use$") is None
frame("theme-disabled")
button, _ = scroll_to("^Uninstall$")
shell("input", "tap", *point(button))
wait(r"Remove Lomio Palettes\?")
tap("^Uninstall$")
wait("^No extensions installed$")
tap("^Back$")
wait("^Open Local Chat$")
assert area(colors[-1]["background"]) < .15
assert editor_text() == original
frame("theme-restored")
print("Imported a local package, applied 12 themes, persisted, disabled and uninstalled it", flush=True)
