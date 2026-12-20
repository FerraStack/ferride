"""Pin a Python server, restart it and check the persisted command from Ferride's UI."""
def choose_jedi():
    tap("^Configure$")
    wait("^Python language server$")
    wait("Connected to .*jedi")
    frame("python-fallback")
    name = wait("^jedi-language-server$")
    actions = [point(n) for n in dump().iter("node") if point(n) and n.get("text") == "Use"]
    target = min(actions, key=lambda pt: abs(point(name)[1] - pt[1]))
    assert abs(target[1] - point(name)[1]) < height * .025
    shell("input", "tap", *target)
    wait("Executable or absolute path")
    frame("python-pinned")
    tap("^Save$")
    wait(r"^Language server: .*jedi.*\(ready\)", 90)
    tap("^Restart$")
    time.sleep(2)
    wait(r"^Language server: .*jedi.*\(ready\)", 90)
    tap("^Configure$")
    wait("^Python language server$")
    wait("Executable or absolute path")
    editors = [n.get("text") for n in dump().iter("node") if n.get("class") == "android.widget.EditText"]
    assert "jedi-language-server" in editors, editors
    frame("python-restarted")
    tap("^Cancel$")
    wait(r"^Language server: .*jedi.*\(ready\)")
    print("Signed Play editor: Python fallback, explicitly pinned Jedi, saved command, server restart OK", flush=True)


choose_jedi()
