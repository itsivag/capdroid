"""The buttons beside the phone and a second phone, used through the window: check.py BUILD ROOT. See desk.py and hook.swift."""
import desk, fcntl
from desk import *

os.environ["ANDROID_ADB_SERVER_PORT"] = "1"    # nobody is there: the second phone must not come up in the Mac's own adb
PICTURES = os.environ.get("PICTURES")   # a folder for pictures of the window in every size
SECOND, SANDBOXES = HOME / ".apkbox/2", HOME / ".apksim/2/run"
BUTTONS = ["Back", "Home", "Recent Apps", "Take Screenshot", "Record Screen"]
ONE = "dev.apkbox.one"


failures = 0


def check(what, ok, note=""):
    global failures
    failures += not ok
    print("ok   " if ok else "FAIL ", what, "" if ok else f"\n        {note}", flush=True)


def soon(what, seconds=15): return bool(until(what, seconds))
def place(): return json.loads(window("place"))
def pid(folder):
    try: return int((folder / "home/window.pid").read_text())
    except (OSError, ValueError): return 0
def lives(number): return bool(number) and subprocess.run(["ps", "-p", str(number)], capture_output=True).returncode == 0
def videos(): return set((HOME / "Desktop").glob("Recording*.mp4"))
def movie(file, at): return json.loads(window("movie", str(file).replace(" ", "%20"), at, f"{PICTURES or B}/movie-{at}.png"))
def shots(): return set((HOME / "Desktop").glob("*.png"))


def reach():
    """The window that opened last has the socket now."""
    desk.line = None
    try: return bool(state()["home"][0])
    except (OSError, ValueError): return False


def capdroid_new():
    """A new phone from the command line, which then has the socket."""
    old = pid(SECOND)
    log = open(B / "new.log", "w")
    subprocess.Popen([sys.executable, str(ROOT / "capdroid"), "new"], stdout=log, stderr=log, stdin=subprocess.DEVNULL, start_new_session=True)
    return soon(lambda: pid(SECOND) not in (0, old) and reach() and place()["subtitle"] == "Phone 2", 40)


def fits(at):
    (_, _, width, height), (x, y, w, h), (bx, by, bw, bh) = at["window"], at["phone"], at["bar"]
    # beside the phone and level with its lower edge, in the window, and the phone fills the rest
    return abs(bx - x - w - 8) < 1 and abs(by + bh - y - h) < 1 and by >= y and abs(bx + bw - width) < 1 and by + bh < height + 1 and abs(y + h - height) < 2 and x < 1


try:
    for folder in ("Desktop", ".apkbox"): (HOME / folder).mkdir(parents=True, exist_ok=True)
    skins = os.environ.get("SKINS", "").split() or [make_skin("Upright", 720, 1600), make_skin("Wide", 1600, 1000)]
    settings = {"microg": False, "browser": False, "gallery": False, "camera": "off", "dark": False, "volume": 0, "skins": skins, "desktop": True, "galleryVersion": 50}
    (HOME / ".apkbox/config.json").write_text(json.dumps(settings))
    open_desk()
    at = place()
    check("the buttons beside the phone", at["buttons"] == BUTTONS and at["inside"], at)
    check("the window has its place", fits(at), at)
    check("and fits on the screen", at["window"][2] <= at["room"][2] and at["window"][3] <= at["room"][3], at)
    check("the first phone has no number", at["subtitle"] == "", at)
    for name in [Path(s).name for s in skins] + ["Desktop"]:
        window("menu", name.replace("_", " "))
        check(f"{name}: the buttons have their place", soon(lambda: state()["size"] == name and fits(place())), place())
        for width in (380, 700):
            window("width", width)
            at = place()
            check(f"{name}, {width} points wide: too", fits(at) and abs(at["window"][2] - width) < 1, at)
        if PICTURES:
            time.sleep(2)
            window("all", f"{PICTURES}/{name}.png")
    window("menu", Path(skins[0]).name.replace("_", " "))
    check("back at the first size", soon(lambda: state()["size"] == Path(skins[0]).name))
    for how in ("Hide Skin", "Show Skin"):
        check(f"{how}: the buttons stay beside the screen", window("menu", how) == "ok" and soon(lambda: fits(place())), place())

    window("press", "Recent Apps")
    check("Recent Apps opens them", soon(lambda: state()["recents"]))
    window("press", "Home")
    check("Home closes them", soon(lambda: not state()["recents"]))
    before = shots()
    window("press", "Take Screenshot")
    check("the camera saves a picture", soon(lambda: shots() - before), shots())

    check("nothing records yet", not videos() and place()["subtitle"] == "")
    window("press", "Record Screen")
    began = time.monotonic()
    check("a recording starts, and the title bar says so", soon(lambda: place()["subtitle"].startswith("Recording 0:0")), place())
    check("its button stops it", place()["buttons"][-1] == "Stop Recording", place())
    time.sleep(1.5)
    window("press", "Recent Apps")
    time.sleep(1.5)
    window("press", "Home")
    time.sleep(1)
    window("press", "Stop Recording")
    took = time.monotonic() - began
    check("the title is as before", soon(lambda: place()["subtitle"] == "" and place()["buttons"] == BUTTONS), place())
    time.sleep(1)
    file = next(iter(videos()), None)
    it = movie(file, 1) if file else {}
    check("there is a video of all of it", it and abs(it["seconds"] - took) < 0.6 and it["picture"], (it, took))
    check("in the screen's size, without sound", it and [it["width"], it["height"]] == state()["home"] and not it["sound"], (it, state()["home"]))
    check("that shows the recent apps too", file and movie(file, 2.5)["picture"])
    print("     ", it)
    lengths = []
    for wanted in (7.3, 9.4, 14.3):     # hardly anything moves; the end after the first five seconds could get lost
        before, began = videos(), time.monotonic()
        window("press", "Record Screen")
        time.sleep(wanted)
        window("press", "Stop Recording")
        took = time.monotonic() - began
        time.sleep(1)
        file = next(iter(videos() - before), None)
        lengths.append((round(took, 1), round(movie(file, 1)["seconds"], 1) if file else 0))
    check("longer videos of a quiet screen are whole", all(abs(a - b) < 0.6 for a, b in lengths), lengths)
    before = videos()
    window("menu", "Desktop")
    soon(lambda: state()["size"] == "Desktop" and state()["home"] == [2240, 1400])
    window("press", "Record Screen")
    time.sleep(2)
    window("menu", Path(skins[1]).name.replace("_", " "))   # another size while it records
    soon(lambda: state()["size"] == Path(skins[1]).name)
    time.sleep(2)
    window("press", "Stop Recording")
    time.sleep(1.5)
    file = next(iter(videos() - before), None)
    it = movie(file, 1) if file else {}
    check("the desktop can be recorded, and keeps its size when that changes", it and [it["width"], it["height"]] == [2240, 1400] and it["picture"] and movie(file, 3.5)["picture"], it)
    print("     ", it)
    window("menu", Path(skins[0]).name.replace("_", " "))
    soon(lambda: state()["size"] == Path(skins[0]).name)

    first = pid(HOME / ".apkbox")
    check("File > New Window", window("menu", "New Window") == "ok" and soon(lambda: pid(SECOND) and reach(), 40), (HOME / ".apkbox/home/new.log").read_text())
    second = pid(SECOND)
    check("it is another phone, and the first goes on", lives(first) and lives(second) and first != second, (first, second))
    soon(lambda: reach() and place()["subtitle"], 40)    # until then the first one may still answer
    at = place()
    check("its title says so", at["subtitle"] == "Phone 2" and at["buttons"] == BUTTONS, at)
    config = json.loads((SECOND / "config.json").read_text())
    check("it has the first one's settings", config["skins"] == skins and config["volume"] == 0 and "galleryVersion" not in config, config)
    check("an app installed there", "added" in capdroid("--phone", "2", "add", str(B / "one.apk")), "")
    check("is only there", (SANDBOXES / ONE).exists() and not (HOME / ".apksim/run" / ONE).exists())
    check("each phone lists its own", PHONE in capdroid("--phone", "2", "ps") and PHONE in capdroid("ps"))
    check("another number is refused", "there is no phone 5" in capdroid("--phone", "5", "ps"), capdroid("--phone", "5", "ps"))

    before = videos()
    window("press", "Record Screen")
    time.sleep(1.5)
    window("quit")
    check("closing a phone saves its recording", soon(lambda: not lives(second)) and len(videos() - before) == 1)
    check("New Window opens it again", capdroid_new())
    second = pid(SECOND)
    file = next(iter(videos() - before))
    it = movie(file, 1)
    check("and that can be played", it.get("picture") and 1 < it["seconds"] < 3, it)
    close_desk()
    check("closing the first leaves the second", not lives(first) and lives(second) and reach())
    check("New Window then opens the first one again", window("menu", "New Window") == "ok" and soon(lambda: lives(pid(HOME / ".apkbox")), 40))
    check("and no third", not (HOME / ".apkbox/3").exists())
    soon(reach, 40)
    locks = []
    for n in range(3, 10):
        (HOME / f".apkbox/{n}").mkdir()
        locks.append(open(HOME / f".apkbox/{n}/open.lock", "w")); fcntl.flock(locks[-1], fcntl.LOCK_EX)
    said = capdroid("new", "--headless")
    check("a tenth is refused", "nine phones are open" in said, said)
    before, window_pid = videos(), pid(HOME / ".apkbox")
    window("press", "Record Screen")
    time.sleep(1.5)
    os.kill(int(subprocess.run(["ps", "-o", "ppid=", "-p", str(window_pid)], capture_output=True, text=True).stdout), 15)   # capdroid, not the window
    check("ending capdroid from outside saves a recording too", soon(lambda: not lives(window_pid), 25) and len(videos() - before) == 1, videos() - before)
    check("no phone crashed", "crashed" not in "".join(f.read_text() for f in B.glob("*.log")))
finally:
    close_desk()
    for folder in (SECOND, HOME / ".apkbox"):
        if lives(pid(folder)): os.kill(pid(folder), 15)
    gone = soon(lambda: str(HOME) not in subprocess.run(["ps", "-axo", "command"], capture_output=True, text=True).stdout.replace(str(B / "root"), ""), 25)
check("nothing is left running", gone)
print(f"{failures} failed" if failures else "all ok")
sys.exit(bool(failures))
