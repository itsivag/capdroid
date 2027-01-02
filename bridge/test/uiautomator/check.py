"""adb shell uiautomator dump and screencap against a phone without a window: check.py FOLDER ROOT"""
import json, os, re, socket, struct, subprocess, sys, time, zlib
from pathlib import Path
from xml.etree import ElementTree

B, ROOT = Path(sys.argv[1]), Path(sys.argv[2]).resolve()
APP = "dev.apkbox.uitest"
NATIVE = os.environ.get("CAPDROID_ENGINE") or str(ROOT / "engine/build/out/home/bin/capdroid-engine")
home = B / "home"
(home / ".apkbox").mkdir(parents=True)
(home / ".android").mkdir(parents=True)  # adb keys of this phone only; never the Mac's ~/.android
(home / ".apkbox/config.json").write_text(json.dumps({"microg": False, "browser": False, "gallery": False, "camera": "off", "volume": 0}))
with socket.socket() as probe:  # an adb server of its own: the Mac's is left alone
    probe.bind(("127.0.0.1", 0))
    port = probe.getsockname()[1]
sdk = Path(os.environ.get("ANDROID_HOME") or "/Users/itsivag/Library/Android/sdk")
env = {k: v for k, v in os.environ.items() if not k.startswith(("APKBOX_", "DROIDSIM_", "ANDROID_SERIAL"))}
env.update(HOME=str(home), CFFIXED_USER_HOME=str(home), ANDROID_USER_HOME=str(home), ANDROID_ADB_SERVER_PORT=str(port),
           ADB_USB="0", ADB_MDNS="0", ADB_LOCAL_TRANSPORT_MAX_PORT="0")
env.pop("DYLD_INSERT_LIBRARIES", None)
env["CAPDROID_ENGINE"] = NATIVE
env["DROIDSIM_ROOT"] = str(B / "phone")
env["APKBOX_HOME"] = str(home / ".apkbox")
ADB = str(sdk / "platform-tools/adb")
serial = None
failed = 0


def check(good, what, seen=""):
    global failed
    failed += not good
    print("ok   " if good else "FAIL ", what, "" if good else f"\n        {str(seen)[:600]}", flush=True)


def adb(*args, raw=False):
    done = subprocess.run([ADB, *(["-s", serial] if serial else []), *args], env=env, capture_output=True, timeout=60)
    out = done.stdout if raw else done.stdout.decode(errors="replace")
    return done.returncode, out, done.stderr.decode(errors="replace")


def dump(*flags):
    code, out, err = adb("exec-out", "uiautomator", "dump", *flags, "/dev/tty")
    at = out.rfind("UI hierchary dumped to: /dev/tty")
    if at < 0:
        return ElementTree.fromstring("<nothing/>")
    return ElementTree.fromstring(out[:at].encode())


def nodes(tree, **wanted):
    return [n for n in tree.iter("node") if all(n.get(k.replace("_", "-")) == v for k, v in wanted.items())]


def one(tree, name):
    found = nodes(tree, resource_id=f"{APP}:id/{name}")
    return found[0] if found else ElementTree.Element("node", bounds="[0,0][0,0]")


def box(node):
    return list(map(int, re.findall(r"-?\d+", node.get("bounds"))))


def tap(node):
    left, top, right, bottom = box(node)
    adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))


def until(test, seconds=15):
    """The last dump, and whether it passes."""
    end = time.monotonic() + seconds
    while True:
        tree = dump()
        try:
            good = test(tree)
        except (IndexError, KeyError):
            good = False
        if good or time.monotonic() > end:
            return tree, good
        time.sleep(0.3)


def picture(data):
    """(width, height, pixels before unfiltering) of a PNG, or None if it is not whole."""
    if data[:8] != b"\x89PNG\r\n\x1a\n" or data[-8:-4] != b"IEND":
        return None
    at, packed = 8, b""
    while at < len(data):
        size, kind = struct.unpack_from(">I4s", data, at)
        body = data[at + 8:at + 8 + size]
        if zlib.crc32(kind + body) != struct.unpack_from(">I", data, at + 8 + size)[0]:
            return None
        if kind == b"IHDR":
            width, height = struct.unpack_from(">II", body)
        if kind == b"IDAT":
            packed += body
        at += 12 + size
    return width, height, zlib.decompress(packed)


def shot():
    return adb("exec-out", "screencap", "-p", raw=True)[1]


def turn(to):
    """Rotate the test app."""
    degrees = {"left": "90", "0": "0"}.get(to, to)
    subprocess.run([NATIVE, "ctl", APP, "rotate", degrees], env=env, capture_output=True, timeout=30)


def checks():
    code, out, err = adb("install", str(B / "uitest.apk"))
    check(code == 0, "install", out + err)

    tree, good = until(lambda t: nodes(t, package="dev.apkbox.home") and nodes(t, content_desc="UI test") + nodes(t, text="UI test"))
    check(good, "with no app open, the home screen is dumped", ElementTree.tostring(tree))

    adb("shell", "am", "start", "-n", f"{APP}/.Main")
    tree, good = until(lambda t: one(t, "title").get("text") and nodes(t, text="Web link"))
    check(good, "the app and its web page are dumped", ElementTree.tostring(tree))

    code, out, err = adb("shell", "uiautomator", "dump")
    check(code == 0 and out == "UI hierchary dumped to: /sdcard/window_dump.xml\n", "dump to the default file", (code, out, err))
    code, out, err = adb("pull", "/sdcard/window_dump.xml", str(B / "pulled.xml"))
    check(code == 0, "adb pull finds it", out + err)
    pulled = (B / "pulled.xml").read_text() if code == 0 else "<hierarchy/>"
    code, out, err = adb("shell", "cat", "/sdcard/window_dump.xml")
    check(out == pulled, "adb shell cat finds it", err)
    tree = ElementTree.fromstring(pulled.encode())
    check(tree.tag == "hierarchy" and tree.get("rotation") == "0", "it is a hierarchy, upright", pulled[:200])
    names = {"index", "text", "resource-id", "class", "package", "content-desc", "checkable", "checked", "clickable", "enabled",
             "focusable", "focused", "scrollable", "long-clickable", "password", "selected", "bounds"}
    check(all(set(n.keys()) == names for n in tree.iter("node")), "each node has Android's attributes")

    title = one(tree, "title")
    check(title.get("text") == "a<b> & \"c\" 'd' \u00fc \U0001f600 xy\nz", "special characters, without control characters", repr(title.get("text")))
    check(title.get("class") == "android.widget.TextView" and title.get("package") == APP, "class and package", title.attrib)
    check(one(tree, "picture").get("content-desc") == "A star", "content description", one(tree, "picture").attrib)
    check(one(tree, "check").get("checkable") == "true" and one(tree, "check").get("checked") == "true", "a checked box", one(tree, "check").attrib)
    check(one(tree, "off").get("enabled") == "false" and one(tree, "go").get("enabled") == "true", "enabled and disabled")
    secret = one(tree, "secret")
    check(secret.get("password") == "true" and secret.get("text") == "\u2022" * 7, "a password field shows dots", secret.attrib)
    check("hunter2" not in pulled and "websecret" not in pulled and len(nodes(tree, password="true")) == 2, "no password, also none of the web page's")
    rows = [n for n in one(tree, "list").findall("node")]
    check(one(tree, "list").get("scrollable") == "true" and len(rows) > 2 and [c.get("text") for c in rows[1]] == ["item 1", "  detail 1"], "a list with rows in it")
    check([n.get("text") for n in one(tree, "custom")] == ["virtual one", "virtual two"], "what a view draws itself (as Compose does)")
    check(nodes(tree, text="Web heading") != [], "a web page's text")

    code, out, err = adb("shell", "uiautomator dump /sdcard/x.xml && cat /sdcard/x.xml")
    check(code == 0 and out.startswith("UI hierchary dumped to: /sdcard/x.xml\n<?xml") and out.endswith("</hierarchy>"), "dump && cat", (code, out[:200], err))
    code, out, err = adb("shell", "-x", "uiautomator", "dump", "/data/local/tmp/y.xml")
    code2, out2, _ = adb("shell", "cat", "/data/local/tmp/y.xml")
    check("dumped to: /data/local/tmp/y.xml" in out and out2.startswith("<?xml"), "shell v1, and a file in /data/local/tmp", (out, out2[:100]))
    small = dump("--compressed")
    check(0 < len(list(small.iter("node"))) < len(list(tree.iter("node"))) and one(small, "title").get("text"), "--compressed leaves out what only lays out")

    tap(one(tree, "go"))
    _, good = until(lambda t: one(t, "title").get("text") == "tapped 1")
    check(good, "a tap in the middle of the bounds hits")
    tap(nodes(tree, text="virtual two")[0])
    check(until(lambda t: nodes(t, text="virtual tapped"))[1], "  also what a view draws")
    tap(nodes(tree, text="Web link")[0])
    check(until(lambda t: nodes(t, text="Web tapped"))[1], "  also in a web page")

    tap(one(tree, "ask"))
    tree, good = until(lambda t: nodes(t, text="A dialog on top"))
    check(good and not nodes(tree, text="item 0"), "a dialog on top is what is dumped", ElementTree.tostring(tree))
    every = dump("--windows")
    check(len(every.findall("display/window")) == 2 and nodes(every, text="item 0") and every.find("display/window").get("active") == "true",
          "--windows has the dialog and what is below", ElementTree.tostring(every)[:400])
    tap((nodes(tree, text="YES") + nodes(tree, text="Yes") + [ElementTree.Element("node", bounds="[0,0][0,0]")])[0])
    check(until(lambda t: one(t, "title").get("text") == "confirmed")[1], "  and its button can be tapped")

    data = shot()
    seen = picture(data)
    check(seen and seen[:2] == (720, 1600), "exec-out screencap -p: a whole PNG of the screen's size", (len(data), data[:80]))
    check("720x1600" in adb("shell", "wm", "size")[1], "  which wm size tells")
    code, out, err = adb("shell", "screencap", "-p", raw=True)
    check(code == 0 and picture(out) and picture(out)[:2] == (720, 1600), "shell screencap -p", (code, err))
    code, out, err = adb("shell", "screencap", "-p", "/sdcard/s.png")
    adb("pull", "/sdcard/s.png", str(B / "s.png"))
    check(code == 0 and (B / "s.png").exists() and picture((B / "s.png").read_bytes()), "screencap -p FILE, then adb pull", (code, out, err))

    code, out, err = adb("shell", "screencap")
    check(code == 1 and "screencap -p" in err and not out, "screencap without -p says what to use", (code, out, err))
    code, out, err = adb("shell", "-x", "screencap")
    check("screencap -p" in out, "  also with shell v1", (code, out, err))
    for words in (["uiautomator", "events"], ["uiautomator", "runtest", "x.jar"], ["am", "instrument", "-w", "x.uiautomator.test/x.Runner"]):
        code, out, err = adb("shell", *words)
        check(code == 1 and "CapDroid" in err, f"{' '.join(words[:2])}: a clear error", (code, out, err))
    code, out, err = adb("shell", "uiautomator", "dump", "/system/x.xml")
    check(code == 1 and "cannot write" in err, "a file that a phone would not take", (code, out, err))

    turn("left")
    tree, good = until(lambda t: t.get("rotation") != "0" and box(one(t, "title"))[2] > 1000 and one(t, "title").get("text") != "confirmed")
    check(good and tree.get("rotation") in ("1", "3"), "turned: the rotation and the wider bounds", ElementTree.tostring(tree)[:300])
    tap(one(tree, "go"))
    check(until(lambda t: one(t, "title").get("text") == "tapped 1")[1], "  a tap in the middle of the bounds hits")
    seen = picture(shot())
    check(seen and seen[:2] == (1600, 720), "  the picture is turned too", seen and seen[:2])
    turn("0")

    adb("shell", "am", "start", "-n", f"{APP}/.Other", "--es", "kind", "noise")
    until(lambda t: nodes(t, content_desc="whole screen"))
    time.sleep(1)
    data = shot()
    seen = picture(data)
    check(len(data) > 1 << 20 and seen and seen[:2] == (720, 1600), "a picture larger than one packet arrives whole", len(data))
    adb("shell", "input", "keyevent", "BACK")
    until(lambda t: one(t, "title").get("text"))
    adb("shell", "am", "start", "-n", f"{APP}/.Other", "--es", "kind", "secure")
    until(lambda t: nodes(t, content_desc="whole screen"))
    time.sleep(1)
    seen = picture(shot())
    check(seen and seen[:2] == (720, 1600) and not any(seen[2]), "a secure window gives a black picture", seen and seen[2][:40])

    # The app goes on without a window, and was started after the home screen: commands are for the one on screen.
    adb("shell", "input", "keyevent", "HOME")
    tree, good = until(lambda t: nodes(t, package="dev.apkbox.home") and nodes(t, content_desc="UI test") + nodes(t, text="UI test"))
    check(good, "with an app in the background, the home screen is dumped", ElementTree.tostring(tree)[:300])
    running = subprocess.run([NATIVE, "ctl", APP, "ping"], env=env, capture_output=True, text=True, timeout=30).stdout.strip()
    check(running == "pong", "  while that app still runs", running)
    time.sleep(1)
    seen = picture(shot())
    check(seen and any(seen[2]), "  and the picture is not black")
    check("dev.apkbox.home" in adb("shell", "dumpsys", "window")[1], "  and dumpsys tells of its window")
    code, out, err = adb("exec-out", "screencap -p; true", raw=True)   # the engine's own shell answers what has shell syntax
    check(picture(out) and any(picture(out)[2]), "  also for a picture from the engine's own shell", (code, err))
    icon = (nodes(tree, content_desc="UI test") + nodes(tree, text="UI test") + [ElementTree.Element("node", bounds="[0,0][0,0]")])[0]
    tap(icon)
    check(until(lambda t: nodes(t, package=APP))[1], "  and a tap on its icon opens the app")

    adb("shell", "am", "force-stop", APP)
    check(until(lambda t: nodes(t, package="dev.apkbox.home"))[1], "after the app has ended, the home screen is dumped")
    adb("shell", "monkey", "-p", APP, "-c", "android.intent.category.LAUNCHER", "1")
    check(until(lambda t: nodes(t, package=APP))[1], "  and monkey opens the app on the phone")


out = open(B / "phone.log", "w")
phone = subprocess.Popen([sys.executable, "-B", str(ROOT / "capdroid"), "home", "--headless"], env=env, stdin=subprocess.DEVNULL, stdout=out, stderr=out)
try:
    subprocess.run([ADB, "start-server"], env=env, capture_output=True, timeout=30)
    end = time.monotonic() + 60
    while time.monotonic() < end and not (found := re.search(r"adb device: (\S+)", (B / "phone.log").read_text())):
        time.sleep(0.2)
    serial = found[1]
    while time.monotonic() < end and adb("get-state")[1].strip() != "device":
        time.sleep(0.2)
    checks()
finally:
    phone.terminate()
    try:
        phone.wait(timeout=40)
    except subprocess.TimeoutExpired:
        phone.kill()
    subprocess.run([ADB, "kill-server"], env=env, capture_output=True, timeout=30)
    print(f"{failed} failed" if failed else "all passed")
sys.exit(bool(failed))
