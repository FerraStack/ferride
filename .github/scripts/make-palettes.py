"""Create an offline color-theme extension and check contrast without invoking third-party code.

The first six values of each theme come from Lomio v1.3.0's Material color schemes.
The workbench, Git indicators and TextMate colors are specific to this extension.
"""
import hashlib
import json
from pathlib import Path
from xml.etree import ElementTree
from zipfile import ZipFile, ZipInfo, ZIP_STORED

# deep, light accent, ink, paper, night, light surface
palettes = {
    "Iris":   ("53398E", "D1B7FF", "281548", "EEE5FF", "15121F", "FBF8FF"),
    "Grove":  ("235B37", "97DEAD", "0E2A18", "D9F6DF", "101915", "F5FBF5"),
    "Ember":  ("873B09", "FFB681", "381600", "FFE6D1", "1C1512", "FFF9F4"),
    "Lagoon": ("006A6A", "80D5D4", "003737", "D1F3F3", "10141B", "F9FAFC"),
}
# function, type, string, number, property, builtin, special
swatches = {
    "Iris": ("8BD6FF 87E4D0 E0E9A3 FFADCB B8C9FF FFCD92 F7B1FE", "035980 006557 486512 9A254A 324C8C 854400 8A248D"),
    "Grove": ("8ADBE8 F4D390 C3EBAA FFB5A7 B5CDFF DBBCFF F5B0D2", "005F6F 875211 48631A 9C3925 284D99 6933A5 932B64"),
    "Ember": ("8CDBFB F1D78E A5E8B8 EFB5FE FFBEA2 AEE8E3 FFACBC", "075A84 805803 1C6636 813392 974425 006764 9B2049"),
    "Lagoon": ("99C8FF E1BBFF BFE4A6 FFC59E ACDDEC F5DF99 FFAFCF", "175693 74378F 476017 96420D 225877 81550B 982A63"),
}
root = Path("results")
root.mkdir(exist_ok=True)
name = "lomio-palettes"
version = "1.0.0"
pack = root / f"{name}-{version}.vsix"
manifest = {"name": name, "displayName": "Lomio Palettes",
            "publisher": "local", "version": version, "license": "Apache-2.0",
            "description": "Four matching palettes for the editor, sidebars and syntax highlighting.",
            "engines": {"vscode": "^1.75.0"}, "categories": ["Themes"], "contributes": {"themes": []}}
notice = """Lomio Palettes for Ferride
Local color themes. No extension host or network access required.
Based on the accent and surface colors in Lomio v1.3.0.
Lomio
Copyright 2026 FerraStack contributors
Apache License, Version 2.0 (LICENSE.txt)
https://github.com/FerraStack/lomio/tree/v1.3.0/android/app/src/main/kotlin/dev/lomio/ui/theme
Adapted for editor controls, version control and syntax highlighting.
"""
metadata = """<?xml version="1.0" encoding="utf-8"?>
<PackageManifest Version="2.0.0" xmlns="http://schemas.microsoft.com/developer/vsx-schema/2011">
  <Metadata>
    <Identity Language="en-US" Id="lomio-palettes" Version="1.0.0" Publisher="local" />
    <DisplayName>Lomio Palettes</DisplayName>
    <Description xml:space="preserve">Local editor themes in four palettes.</Description>
    <Categories>Themes</Categories>
    <Properties>
      <Property Id="Microsoft.VisualStudio.Code.Engine" Value="^1.75.0" />
      <Property Id="Microsoft.VisualStudio.Code.ExtensionKind" Value="ui" />
    </Properties>
    <License>extension/LICENSE.txt</License>
  </Metadata>
  <Installation><InstallationTarget Id="Microsoft.VisualStudio.Code" /></Installation>
  <Dependencies />
  <Assets>
    <Asset Type="Microsoft.VisualStudio.Code.Manifest" Path="extension/package.json" Addressable="true"/>
    <Asset Type="Microsoft.VisualStudio.Services.Content.License" Path="extension/LICENSE.txt" Addressable="true"/>
  </Assets>
</PackageManifest>
"""
types = """<?xml version="1.0" encoding="utf-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="json" ContentType="application/json"/>
  <Default Extension="txt" ContentType="text/plain"/>
  <Default Extension="vsixmanifest" ContentType="text/xml"/>
</Types>
"""


def rgb(s):
    return bytes.fromhex(s.lstrip("#"))


def mix(a, b, amount):
    return bytes(round(x + (y - x) * amount) for x, y in zip(rgb(a), rgb(b))).hex().upper()


def luminance(s):
    def linear(v):
        return v / 12.92 if v <= .04045 else ((v + .055) / 1.055) ** 2.4
    return sum(k * linear(x / 255) for k, x in zip((.2126, .7152, .0722), rgb(s)))


def ratio(a, b):
    x, y = sorted((luminance(a), luminance(b)))
    return (y + .05) / (x + .05)


def make_theme(family, mode):
    deep, bright, ink, pastel, night, day = palettes[family]
    dark = mode != "Light"
    bg = "000000" if mode == "Black" else night if dark else day
    fg = mix(pastel, "FFFFFF", .38) if dark else mix(ink, "161A20", .44)
    accent = bright if dark else deep
    strong = ink if dark else "FFFFFF"
    bar = mix(bg, fg, .036)
    panel = mix(bg, fg, .06)
    raised = mix(bg, fg, .092)
    hover = mix(bg, fg, .129)
    stroke = mix(bg, fg, .22)
    sel = mix(bg, accent, .23 if dark else .15)
    muted = mix(bg, fg, .69)
    error, warn, info, add, change = (
        ("FF9FAD", "FFD088", "8BCFFF", "97EAB1", "9FCDFF") if dark else
        ("A21D3A", "79450A", "18538D", "116233", "175999"))
    fn, ty, string, number, prop, builtin, special = swatches[family][0 if dark else 1].split()
    surfaces = (bg, bar, panel, raised, sel, hover)

    def legible(c):
        for step in range(21):
            value = mix(c, fg, step / 20)
            if min(ratio(value, surface) for surface in surfaces) >= 4.6:
                return value
        raise ValueError("No readable variant")

    c = {}

    def fill(value, keys):
        for key in keys.split():
            assert key not in c
            c[key] = "#" + value

    fill(bg, "editor.background tab.activeBackground input.background terminal.background")
    fill(fg, "foreground editor.foreground tab.activeForeground titleBar.activeForeground panelTitle.activeForeground "
         "sideBar.foreground sideBarTitle.foreground input.foreground menu.foreground list.activeSelectionForeground "
         "list.focusForeground list.hoverForeground menu.selectionForeground editorWidget.foreground statusBar.foreground "
         "terminal.foreground quickInput.foreground")
    fill(muted := legible(muted), "descriptionForeground breadcrumb.foreground editorLineNumber.foreground "
         "activityBar.inactiveForeground tab.inactiveForeground panelTitle.inactiveForeground input.placeholderForeground "
         "titleBar.inactiveForeground gitDecoration.ignoredResourceForeground")
    fill(bar, "statusBar.background titleBar.activeBackground titleBar.inactiveBackground activityBar.background "
         "panel.background editorGroupHeader.tabsBackground tab.inactiveBackground")
    fill(panel, "sideBar.background quickInput.background editorWidget.background menu.background editor.lineHighlightBackground")
    fill(raised, "keybindingLabel.background sideBarSectionHeader.background")
    fill(hover, "list.hoverBackground editor.inactiveSelectionBackground")
    fill(sel, "list.activeSelectionBackground list.focusBackground menu.selectionBackground "
         "list.inactiveSelectionBackground terminal.selectionBackground")
    fill(accent + ("39" if dark else "2B"), "editor.selectionBackground")
    fill(stroke, "panel.border sideBar.border activityBar.border tab.border editorIndentGuide.background1 "
         "menu.border editorWidget.border keybindingLabel.border menu.separatorBackground")
    fill(mix(bg, fg, .42), "editorWhitespace.foreground editorIndentGuide.activeBackground1 input.border "
         "keybindingLabel.bottomBorder")
    fill(accent, "button.background badge.background")
    fill(strong, "button.foreground badge.foreground")
    fill(legible(accent), "textLink.foreground activityBar.activeBorder activityBar.foreground panelTitle.activeBorder "
         "focusBorder tab.activeBorderTop editorLineNumber.activeForeground editorCursor.foreground "
         "keybindingLabel.foreground progressBar.background")
    fill(legible(error), "editorError.foreground errorForeground gitDecoration.deletedResourceForeground "
         "inputValidation.errorBorder gitDecoration.conflictingResourceForeground")
    fill(legible(warn), "editorWarning.foreground")
    fill(legible(info), "editorInfo.foreground gitDecoration.renamedResourceForeground")
    fill(legible(add), "gitDecoration.addedResourceForeground gitDecoration.untrackedResourceForeground")
    fill(legible(change), "gitDecoration.modifiedResourceForeground")
    fill(mix(bg, error, .13), "inputValidation.errorBackground")
    fill(accent + "29", "editor.findMatchHighlightBackground minimapSlider.background")
    fill(warn + "45", "editor.findMatchBackground")
    fill(muted + "68", "scrollbarSlider.background")
    fill("00000055" if dark else ink + "28", "widget.shadow")
    rules = []
    for shade, scopes in [
        (fg, "variable, meta.embedded, source, text"),
        (muted, "comment, punctuation.definition.comment, markup.quote"),
        (mix(fg, muted, .50), "punctuation, meta.brace"),
        (accent, "keyword, storage, keyword.control, storage.modifier, markup.heading, entity.name.section"),
        (special, "keyword.operator, constant.character.escape, entity.name.label, entity.name.tag"),
        (fn, "entity.name.function, support.function, meta.function-call, markup.underline.link, string.other.link"),
        (ty, "entity.name.type, entity.name.class, entity.name.namespace, support.type, support.class"),
        (string, "string, string.quoted, markup.inline.raw, markup.inserted"),
        (number, "constant, constant.numeric, constant.language, variable.other.constant"),
        (prop, "variable.other.property, support.type.property-name, meta.object-literal.key, entity.other.attribute-name, meta.attribute"),
        (builtin, "support.function.builtin, variable.language, support.type.primitive"),
        (error, "invalid, markup.deleted"),
    ]:
        rules.append({"scope": scopes.split(", "), "settings": {"foreground": "#" + legible(shade)}})
    checks = [ratio(fg, bg), ratio(strong, accent)] + [
        ratio(rule["settings"]["foreground"], surface) for rule in rules for surface in (bg, sel, panel)]
    assert len(c) > 72 and min(checks) >= 4.5
    label = family + " " + mode
    print(label, "text %.2f, minimum of %d samples %.2f" % (checks[0], len(checks), min(checks)))
    return {"name": label, "type": "dark" if dark else "light", "colors": c, "tokenColors": rules}, min(checks)


def encoded(data):
    return json.dumps(data, ensure_ascii=False, indent=2) + "\n"


files = {"[Content_Types].xml": types, "extension.vsixmanifest": metadata,
         "extension/LICENSE.txt": Path("LICENSE").read_text(), "extension/NOTICE.txt": notice}
for text in (metadata, types):
    ElementTree.fromstring(text)
rows = []
for mode in ("Dark", "Light", "Black"):
    for family in palettes:
        theme, minimum = make_theme(family, mode)
        path = f"themes/{family.lower()}-{mode.lower()}-color-theme.json"
        manifest["contributes"]["themes"].append({"label": theme["name"], "uiTheme": "vs" if mode == "Light" else "vs-dark", "path": "./" + path})
        files["extension/" + path] = encoded(theme)
        rows.append((theme["name"], theme["colors"]["editor.background"], "%.2f" % minimum))
files["extension/package.json"] = encoded(manifest)
with ZipFile(pack, "w") as z:
    for path, data in sorted(files.items()):
        info = ZipInfo(path, date_time=(2026, 12, 20, 0, 0, 0))
        info.create_system = 3
        info.external_attr = 0o100644 << 16
        z.writestr(info, data, compress_type=ZIP_STORED)
with ZipFile(pack) as z:
    assert z.testzip() is None
    assert len(z.namelist()) == len(set(z.namelist())) == 17
    assert all(n.endswith((".json", ".xml", ".txt", ".vsixmanifest")) for n in z.namelist())
digest = hashlib.sha256(pack.read_bytes()).hexdigest()
(root / "palettes.sha256").write_text(digest + "  " + pack.name + "\n")
(root / "palettes.tsv").write_text("name\tbackground\tmin_contrast\n" + "".join("\t".join(row)+"\n" for row in rows))
print("Static VSIX", pack.name, digest)
