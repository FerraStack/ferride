#!/usr/bin/env bash
# Sourced by emulator-screenshots.sh --lomio-only. Only the built-in sample is
# selected. The test uses the toolbar and Android's real activity dispatch.
tap_share_action() {
  local label="$1" x y
  expect_text "text=\"$label\"" "visible share action"
  read -r x y < <(ui_dump | center_of "$label") || {
    echo "::error::No visible bounds for $label"
    return 1
  }
  adb shell input tap "$x" "$y"
}

verify_lomio_share() {
  local x y
  tap_share_action "Explain"
  expect_text "Explain this code:" "the preview contains the question"
  expect_text "Open draft in Lomio" "the confirmation is visible"
  ui_dump > "$out/preview.xml"
  adb exec-out screencap -p > "$out/share_preview.png"
  tap_share_action "Open draft in Lomio"
  expect_text "Explore without downloading" "Lomio opened for the first time"
  expect_no_text "Explain this code:" "the welcome screen does not expose the draft"
  adb exec-out screencap -p > "$out/share_welcome.png"
  tap_share_action "Explore without downloading"
  expect_text "What you shared is saved as a draft" "onboarding kept the text without loading a model"
  expect_text "Explain this code:" "the draft is in the composer"
  ui_dump > "$out/draft.xml"
  adb exec-out screencap -p > "$out/share_draft.png"

  # Compare the approved text, including the beginning and end of the sample,
  # with the editable value. Android may escape line breaks in its UI dump.
  read -r x y < <(python3 - "$out" <<'PY'
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

out = Path(sys.argv[1])
def nodes(file, package):
    return [n for n in ET.parse(out / file).iter("node") if n.get("package") == package]

previews = [n.get("text") for n in nodes("preview.xml", "dev.ferride.debug")
            if n.get("text", "").startswith("Explain this code:")]
assert len(previews) == 1 and "collections::HashMap;" in previews[0] and "println!" in previews[0], previews
assert "hello-ferride" not in previews[0] and "main.rs" not in previews[0]
draft = nodes("draft.xml", "dev.lomio.debug")
editors = [n.attrib for n in draft if n.get("class") == "android.widget.EditText"]
assert len(editors) == 1 and editors[0]["text"].strip() == previews[0].strip(), editors
# An unmerged Compose semantics tree puts the label on the icon and the
# enabled state on its clickable parent. A merged tree may use one node.
send = [n for n in draft if n.get("clickable") == "true"
        and any(child.get("content-desc") == "Send" for child in n.iter("node"))]
assert len(send) == 1 and send[0].get("enabled") == "false", "Send must be disabled"
l, t, r, b = map(int, re.findall(r"\d+", editors[0]["bounds"]))
assert l < r and t < b
print((l + r) // 2, (t + b) // 2)
PY
  ) || { echo "::error::Lomio draft or Send state was incorrect"; return 1; }
  adb shell input tap "$x" "$y"
  sleep 1
  adb shell input keycombination 113 123 # Ctrl+End
  adb shell input text "%s//%sExplain%sthe%ssort"
  expect_text "Explain the sort" "the shared draft accepts changes before sending"
  adb exec-out screencap -p > "$out/share_edited.png"
  echo "Lomio: selection preview, cold start, unsent draft and editing OK"
}
