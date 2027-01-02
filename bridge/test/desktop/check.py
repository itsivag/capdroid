"""The desktop, used as with a mouse: check.py BUILD ROOT. See desk.py for the phone and hook.swift for its window."""
from desk import *

ONE, TWO, TALL = "dev.apkbox.one", "dev.apkbox.two", "dev.apkbox.tall"
WIDE, HIGH, BAR = 2240, 1400, 98
failures = 0


def check(what, good, seen=""):
    global failures
    failures += not good
    print(f"{'pass' if good else 'FAIL'} {what}" + f"  ({seen})" * (not good), flush=True)


def soon(good, seconds=6): return bool(until(good, seconds))
def used(): return next((w["app"] for w in state()["windows"] if w["used"]), None)
def panel(): return state()["panel"]
def taskbar(label): return next((x, y) for text, (x, y) in every(PHONE) if text == label and y > HIGH - BAR)
def logged(what): return re.findall(rf"ApkboxHome: {what} (.*)", (HOME / ".apkbox/home/launcher.log").read_text(errors="replace"))
def colours(*places): return [int(window("light", x, y)) for x, y in places]
def on_taskbar(label): return any(text == label and y > HIGH - BAR for text, (x, y) in every(PHONE))
def key(code, text=""): window("key", code, text)


def search(words):
    click(*taskbar("All apps"))
    soon(panel)
    time.sleep(0.3)
    for c in words: key(0, c)
    time.sleep(0.5)
    key(36)


(HOME / ".apkbox").mkdir(exist_ok=True)
(HOME / ".apkbox/config.json").write_text(json.dumps({"microg": False, "browser": False, "gallery": False, "camera": "off", "dark": False,
                                                      "skins": [make_skin("Phone", 1080, 2340)]}))
try:
    open_desk()
    for name in ("one", "two", "tall"): capdroid("add", B / f"{name}.apk")
    for app in (ONE, TWO): capdroid("permissions", app, "grant", "POST_NOTIFICATIONS")
    check("the phone opens at the size that was chosen before", state()["size"] == "Phone" and not state()["desk"], state())
    tap("One", app=PHONE)
    check("an app opens on the phone", soon(lambda: "resume" in lines(ONE), 15))
    pid = process(ONE)

    check("Desktop is in the menu", window("menu", "Desktop") == "ok")
    check("the home screen gets a desktop's size", soon(lambda: state()["home"] == [WIDE, HIGH]), state()["home"])
    check("the app of the phone gets a window", still(ONE), windows())
    check("and is still the same process", process(ONE) == pid)
    check("the taskbar shows it", soon(lambda: on_taskbar("One")))

    search("tw")
    check("an app is found by its name and opens", still(TWO), windows())
    check("the panel goes when an app opens", soon(lambda: not panel()), panel())
    check("the new window is the one in use", used() == TWO and state()["typing"] == TWO, state())
    for c in "hi": key(0, c)
    check("keys go to it", soon(lambda: last(TWO, "text") == "text hi"), last(TWO, "text"))
    time.sleep(2.2)
    rates = {a: int((last(a, "frames") or "x 0").split()[1]) for a in (ONE, TWO)}
    check("both apps draw at the same time", min(rates.values()) >= 30, rates)
    check("the app behind was not paused", (last(ONE, "pause|stop|resume") == "resume"), lines(ONE)[-6:])

    x, y, w, h = frame(TWO)
    drag(x + w / 2, y + 30, x + w / 2 + 180, y + 130)
    check("a window moves by its bar", soon(lambda: frame(TWO) == (x + 180, y + 100, w, h)), (frame(TWO), x, y))
    x, y, w, h = frame(TWO)
    drag(x + w - 3, y + h - 3, x + w - 303, y + h - 203)
    check("a corner changes its size", soon(lambda: abs(frame(TWO)[2] - w + 300) < 4 and abs(frame(TWO)[3] - h + 200) < 4), frame(TWO))
    check("and the app's", still(TWO) and last(TWO, "size") == "size %dx%d" % frame(TWO)[2:], last(TWO, "size"))
    x, y, w, h = frame(TWO)
    drag(x + 2, y + h / 2, x - 98, y + h / 2)
    check("the left edge moves alone", soon(lambda: abs(frame(TWO)[0] - x + 100) < 4 and abs(frame(TWO)[2] - w - 100) < 4), (frame(TWO), x, w))
    still(TWO)
    kept = frame(TWO)
    drag(kept[0] + kept[2] / 2, kept[1] + 30, 2, 500)
    check("at the left side it takes that half", soon(lambda: frame(TWO) == (0, 0, WIDE // 2, HIGH - BAR)) and still(TWO), frame(TWO))
    drag(500, 30, WIDE - 2, 500)
    check("at the right side the other", soon(lambda: frame(TWO) == (WIDE // 2, 0, WIDE // 2, HIGH - BAR)) and still(TWO), frame(TWO))
    drag(WIDE * 3 / 4, 30, 1100, 2)
    check("at the top all above the taskbar", soon(lambda: frame(TWO) == (0, 0, WIDE, HIGH - BAR)) and still(TWO), frame(TWO))
    window("double", 1100, 30); window("up", 1100, 30)
    check("a double click gives it its own size back", soon(lambda: frame(TWO)[2:] == kept[2:]) and still(TWO), (frame(TWO), kept))

    x, y, w, h = frame(TWO)
    drag(x + w / 2, y + 30, 1500, 400)
    x, y, w, h = frame(ONE)
    click(x + 30, y + h / 2)
    check("a click raises the window behind", soon(lambda: used() == ONE and state()["windows"][-1]["app"] == ONE), state()["windows"])
    check("and gets to the app", soon(lambda: last(ONE, "touch 0") is not None))
    window("right", x + 400, y + 300)
    check("the other button is a secondary click", soon(lambda: "context" in lines(ONE)) and "click" not in lines(ONE)[-3:], lines(ONE)[-6:])
    window("move", x + 500, y + 300); window("move", x + 510, y + 310)
    check("the pointer hovers", soon(lambda: last(ONE, "hover") is not None))

    window("wheel", x + 400, y + 300, -2)
    check("the wheel reaches the app", soon(lambda: last(ONE, "motion 8") is not None))
    window("wheel", 60, 60, -3); window("wheel", 60, 60, 3); time.sleep(0.5)
    check("and opens nothing on the wallpaper", not panel(), panel())
    window("menu", "Volume Down")
    check("the volume shows beside the windows", soon(lambda: state()["volume"]))
    window("menu", "Recent Apps")
    check("recent apps cover the desktop", soon(lambda: state()["recents"]))
    window("menu", "Recent Apps")
    check("and go again", soon(lambda: not state()["recents"]) and state()["typing"] == ONE, state())
    for c in "note": key(0, c)
    check("a notification shows on the taskbar", soon(lambda: on_taskbar("2")), every(PHONE))
    click(*taskbar("Notifications and quick settings")); soon(panel)
    check("and in the tray", soon(lambda: any(text.startswith("Note 1") for text, _ in every(PHONE))), every(PHONE))
    time.sleep(0.3); key(53, "\x1b"); soon(lambda: not panel()); time.sleep(0.3)
    for c in range(4): key(51)
    for c in "pip": key(0, c)
    check("an app can become a small picture", soon(lambda: state()["small"]) and windows()[ONE]["away"], state())
    time.sleep(1.5)
    r = state()["small"]
    check("which stays, above the taskbar", bool(r) and r[1] + r[3] <= HIGH - BAR and last(ONE, "small") == "small true", (r, last(ONE, "small")))
    if r:
        drag(r[0] + r[2] / 2, r[1] + r[3] / 2, 300, 500)
        check("and moves", soon(lambda: state()["small"] and state()["small"][0] < 100), state()["small"])
    click(*taskbar("One"))
    check("its icon makes it a window again", soon(lambda: not state()["small"]) and still(ONE) and soon(lambda: last(ONE, "small") == "small false"), windows())

    click(*taskbar("One"))
    check("its icon on the taskbar takes it away", soon(lambda: windows()[ONE]["away"]), windows())
    check("and the app stops", soon(lambda: last(ONE, "pause|stop|resume") == "stop"), lines(ONE)[-4:])
    click(*taskbar("One"))
    check("and brings it back", soon(lambda: used() == ONE and not windows()[ONE]["away"]) and soon(lambda: last(ONE, "pause|stop|resume") == "resume"), windows())

    click(*taskbar("Notifications and quick settings"))
    check("the clock opens the tray", soon(lambda: panel() and panel()[0] > WIDE / 2), panel())
    key(53, "\x1b")
    check("Esc closes it", soon(lambda: not panel()), panel())
    click(*taskbar("Notifications and quick settings"))
    soon(panel); time.sleep(0.5)
    opened, parts = panel(), len(logged("PANEL"))
    click(*dict(every(PHONE))["Dark theme"])
    check("in dark mode the tray comes again", soon(lambda: len(logged("PANEL")) >= parts + 2, 8) and soon(lambda: panel() == opened) and soon(lambda: "Dark theme" in dict(every(PHONE))),
          (logged("PANEL")[parts:], panel()))
    time.sleep(0.6)
    light = colours((60, 60), (opened[0] + 60, opened[1] + opened[3] - 60), (60, HIGH - 40))
    check("the wallpaper, the tray and the taskbar are dark", max(light) < 110, light)
    click(*dict(every(PHONE))["Dark theme"])
    soon(lambda: len(logged("PANEL")) >= parts + 4, 8); time.sleep(0.5)
    key(53, "\x1b")
    check("and Esc closes it then too", soon(lambda: not panel()), panel())
    click(*taskbar("All apps")); soon(panel); time.sleep(0.4)
    click(60, 60)
    check("a click beside a panel closes it", soon(lambda: not panel()), panel())
    window("right", *taskbar("Two"))
    check("an icon has a menu", soon(panel) and soon(lambda: "Close" in dict(every(PHONE))), panel())
    time.sleep(0.3)
    click(*dict(every(PHONE))["Pin to taskbar"])
    check("which pins it", soon(lambda: not panel()) and soon(lambda: taskbar("Two") < taskbar("One")), every(PHONE))

    search("tal")
    check("an app that is only upright gets an upright window", still(TALL) and frame(TALL)[3] > frame(TALL)[2], windows())
    x, y, w, h = frame(TALL)
    close = next((x + w - d for d in range(20, 90, 6) if window("down", x + w - d, y + 32) == "button Close"), None)
    check("the cross closes the app", close is not None and soon(lambda: TALL not in windows(), 10), windows())
    check("and its icon leaves the taskbar", soon(lambda: not on_taskbar("Tall")))

    window("menu", "Phone")
    check("back at the phone's size, the app in use is there", soon(lambda: not state()["desk"] and state()["home"] != [WIDE, HIGH]), state())
    check("and all go on", process(ONE) == pid and runs(TWO) and soon(lambda: last(ONE, "pause|stop|resume") == "resume"), lines(ONE)[-5:])
    window("menu", "Desktop")
    check("the desktop has the windows again", soon(lambda: state()["desk"] and still(ONE)), windows())
    check("the home screen never crashed", "crashed" not in (B / "phone.log").read_text(), (B / "phone.log").read_text()[-300:])
    close_desk()
    HOOK.unlink(missing_ok=True)
    (HOME / ".apkbox/home/window.json").unlink(missing_ok=True)
    (HOME / ".apkbox/config.json").write_text(json.dumps({"microg": False, "browser": False, "gallery": False, "camera": "off", "dark": False}))
    open_desk()
    check("without skins there is a plain phone", state()["size"] == "Phone" and state()["home"] == [720, 1600], state())
    check("and a desktop", window("menu", "Desktop") == "ok" and soon(lambda: state()["desk"] and state()["home"] == [WIDE, HIGH]), state())
    window("menu", "Phone")
    check("and one can go back", soon(lambda: not state()["desk"] and state()["home"] == [720, 1600]), state())
finally:
    close_desk()
print(f"{failures} failed" if failures else "all ok")
sys.exit(bool(failures))
