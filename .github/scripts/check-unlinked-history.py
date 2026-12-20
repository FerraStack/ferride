"""Check persistence with the stock export UI on a clean CI emulator.

All messages here belong to one synthetic, disposable conversation. No chat data or phone
files are copied into the job artifacts. Only the count and success flags are recorded.
"""
assert shell("getprop", "ro.kernel.qemu") == "1"
marker = "The pale fern 4872"
tap("^Chat options$")
tap("^Stop saving to Lomio$")
wait("Future messages stay in Ferride")
assert match(dump(), "Local Chat · linked") is None
tap(r"^android.widget.EditText$")
shell("input", "text", marker.replace(" ", "%s"))
wait("^" + marker + "$")
tap("^Send locally$")
wait_for_clear_composer("^Send locally$", marker, 540)
if "mInputShown=true" in shell("dumpsys", "input_method"):
    shell("input", "keyevent", 4)
    time.sleep(1)
for _ in range(22):
    tree = dump()
    texts = [n.get("text") for n in tree.iter("node") if n.get("text") and n.get("package")==fe]
    if marker in texts and texts[texts.index(marker)+1:texts.index(marker)+2] == ["Lomio"]:
        assert texts[texts.index(marker)+2].strip()
        break
    if match(tree, "^Latest reply$") is not None and _ == 0:
        tap("^Latest reply$")
    else:
        shell("input", "swipe", width//2, int(.21*height), width//2, int(.65*height), 550)
else:
    raise RuntimeError("No completed in-memory second turn")
print("Ferride generated the next turn with saving stopped.", flush=True)
launch(lo)
tap("^Open menu$")
wait("^Ferride · Once upon a time$")
tap("^Settings$")
for _ in range(20):
    export = match(dump(),"^Export chats$")
    if export is not None and height * .12 < point(export)[1] < height * .93:
        break
    shell("input","swipe",width//2,int(.78*height), width//2,int(.32*height),420)
else:
    raise RuntimeError("Cannot find the Lomio export action")
tap("^Export chats$")
tap("^JSON$")
wait("^Save$")
tap("^Save$")
for _ in range(30):
    paths = [s for s in shell("ls", "/sdcard/Download").splitlines()
             if re.fullmatch(r"lomio-chats-\d{4}-\d\d-\d\d\.json",s)]
    if len(paths)==1:
        raw=adb("exec-out","cat","/sdcard/Download/"+paths[0])
        try:
            contents=json.loads(raw)
        except json.JSONDecodeError:
            time.sleep(1)
            continue
        break
    time.sleep(1)
else:
    raise RuntimeError("No exported JSON in Downloads")
assert marker not in json.dumps(contents), "Unlinked follow-up found in the saved history"
stored=[c for c in contents["conversations"] if c["title"]=="Ferride · Once upon a time"]
assert len(stored)==1, "Saved conversation missing or duplicated"
messages=stored[0]["messages"]
assert len(messages)==2 and messages[0]["content"]=="Once upon a time"
assert messages[1]["content"].strip()==first_answer.strip(), "First saved reply has changed"
summary="Lomio exported the original question and answer exactly. The later question and answer stayed out of saved history."
(out/"privacy-result.txt").write_text(summary+"\n")
print(summary,flush=True)
