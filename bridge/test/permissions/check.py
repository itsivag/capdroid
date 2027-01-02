"""Asks for permissions, and answers as a user would. The apps say in their logs what they got."""
from functools import partial

import phone as it
from phone import *

ASKER, DEFINER, P = "dev.apkbox.asker", "dev.apkbox.definer", "android.permission."
number = 0
views = partial(it.views, ASKER)


def tap(*words, app=ASKER): it.tap(*words, app=app)
def runs(app=ASKER): return it.runs(app)
def ask(do, names="", *more):
    global number
    number += 1
    start(ASKER, "--es", "number", str(number), "--es", "do", do, "--es", "names", names or "-", *more)
    return number


def do(what, names="", *more): return said(ASKER, "ASKER", f"{ask(what, names, *more)} (.*)")
def answer(n, seconds=15): return said(ASKER, "ASKER", f"{n} result 7 ?(.*)", seconds)
def request(names, *taps):
    n = ask("request", names)
    tap(*taps)
    return answer(n)


def asks(names):
    """What it answers although nobody touches the screen, or None if there is a question."""
    n = ask("request", names)
    got = answer(n, 3)
    if got is None:
        capdroid("key", "-i", ASKER, "BACK")
        answer(n)
    return got


ALL = "CAMERA,RECORD_AUDIO,READ_CONTACTS,POST_NOTIFICATIONS,READ_MEDIA_IMAGES,ACCESS_FINE_LOCATION,ACCESS_BACKGROUND_LOCATION," + DEFINER + ".CONTROL," + DEFINER + ".PLAIN"
PIXEL = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")
try:
    (HOME / ".apkbox/photos/Pictures").mkdir(parents=True)
    for i in range(3):
        (HOME / f".apkbox/photos/Pictures/p{i}.png").write_bytes(PIXEL)
        os.utime(HOME / f".apkbox/photos/Pictures/p{i}.png", (1.7e9 + i, 1.7e9 + i))
    (HOME / "scene.png").write_bytes(PIXEL)
    (HOME / ".apkbox/config.json").write_text(json.dumps({"microg": False, "browser": False, "gallery": False, "camera": str(HOME / "scene.png"), "cameraVersion": 11}))

    # From the time before the phone asked: the apps are there, and there is no list of permissions.
    for app in ("asker", "definer", "old"):
        sh(sys.executable, "-B", ROOT / "capdroid", "raw", "--", "install", "--instance", f"dev.apkbox.{app}", B / f"{app}.apk", code=0)
    open_phone()
    everything = " ".join(f"{n.split('.')[-1]}=yes" for n in ALL.split(","))
    check("an app from before the update keeps everything", do("state", ALL), everything)
    check("and its request needs no answer", asks("CAMERA,ACCESS_FINE_LOCATION"), "CAMERA=yes ACCESS_FINE_LOCATION=yes")
    close_phone()
    open_phone()
    check("also the next time", do("state", ALL), everything)
    check("updating it changes nothing", (capdroid("add", B / "asker.apk"), do("state", ALL))[1], everything)
    capdroid("remove", "-y", ASKER)
    capdroid("add", B / "asker.apk")

    # A new one
    check("a new app has nothing", do("state", ALL), everything.replace("yes", "no").replace("PLAIN=no", "PLAIN=yes"))
    check("and can use nothing", do("use"), "location refused contacts refused camera refused microphone refused notifications refused")
    check("not even another app's camera", (do("capture") or "").split(":")[0], "SecurityException Permission Denial")
    check("two questions, one after the other", request("CAMERA,ACCESS_FINE_LOCATION,ACCESS_COARSE_LOCATION", "While using the app", "Approximate", "While using the app"),
          "CAMERA=yes ACCESS_FINE_LOCATION=no ACCESS_COARSE_LOCATION=yes")
    check("what was allowed is not asked again", asks("CAMERA,ACCESS_COARSE_LOCATION"), "CAMERA=yes ACCESS_COARSE_LOCATION=yes")
    check("more exact location", request("ACCESS_FINE_LOCATION,ACCESS_COARSE_LOCATION", "Change to precise location"), "ACCESS_FINE_LOCATION=yes ACCESS_COARSE_LOCATION=yes")
    check("location all the time", request("ACCESS_BACKGROUND_LOCATION", "Allow all the time"), "ACCESS_BACKGROUND_LOCATION=yes")
    for name, want in ((P + "CAMERA", "yes"), (P + "READ_CONTACTS", "no"), (P + "ACCESS_FINE_LOCATION", "yes")):
        check(f"all checks agree about {name}", do("agree", name), "agree " + " ".join([want] * 5))
    check("not declared, not asked", asks("READ_SMS"), "READ_SMS=no")
    n = ask("request", "READ_CONTACTS")
    until(lambda: "Don’t allow" in views())
    capdroid("key", "-i", ASKER, "BACK")
    check("going back is no answer", (answer(n), do("state", "READ_CONTACTS")), ("READ_CONTACTS=no", "READ_CONTACTS=no"))
    check("denied once", (request("READ_CONTACTS", "Don’t allow"), do("state", "READ_CONTACTS")), ("READ_CONTACTS=no", "READ_CONTACTS=no+why"))
    check("denied twice", (request("READ_CONTACTS", "Don’t allow"), do("state", "READ_CONTACTS")), ("READ_CONTACTS=no", "READ_CONTACTS=no"))
    check("then never again", asks("READ_CONTACTS"), "READ_CONTACTS=no")
    check("notifications", request("POST_NOTIFICATIONS", "Allow"), "POST_NOTIFICATIONS=yes")
    n = ask("request", DEFINER + ".CONTROL")
    check("another app's permission, in its words", bool(until(lambda: "Allow Asker to control the test lamp?" in views())), True)
    tap("Allow")
    check("and it is given", answer(n), "CONTROL=yes")
    start(DEFINER, "--es", "number", "a")
    check("the other app sees the same", said(DEFINER, "DEFINER", "a (.*)"), "asker yes no yes")
    check("using it", do("use"), "location ok contacts refused camera ok microphone refused notifications ok")

    # Photos
    images = "READ_MEDIA_IMAGES,READ_MEDIA_VIDEO,READ_MEDIA_VISUAL_USER_SELECTED"
    check("no photos yet", do("photos"), "photos 0")
    check("only some photos", request(images, "Allow limited access", "Photo 1", "Allow (1)"), "READ_MEDIA_IMAGES=no READ_MEDIA_VIDEO=no READ_MEDIA_VISUAL_USER_SELECTED=yes")
    check("one is seen", do("photos"), "photos 1")
    check("another choice", (request("READ_MEDIA_VISUAL_USER_SELECTED", "Photo 2", "Allow (2)"), do("photos")), ("READ_MEDIA_VISUAL_USER_SELECTED=yes", "photos 2"))

    # Only this time
    check("only this time", request("RECORD_AUDIO", "Only this time"), "RECORD_AUDIO=yes")
    with socket.socket(socket.AF_UNIX) as s:    # home
        s.connect(str(BUS / "apkbox.sock"))
        s.sendall(json.dumps({"home": True, "for": ASKER}).encode() + b"\n")
        s.recv(100)
    check("it ends with the app, a while after that left the screen", bool(until(lambda: not runs(), 15)), True)
    kept = "CAMERA=yes RECORD_AUDIO=no READ_CONTACTS=no POST_NOTIFICATIONS=yes READ_MEDIA_IMAGES=no ACCESS_FINE_LOCATION=yes ACCESS_BACKGROUND_LOCATION=yes CONTROL=yes PLAIN=yes"
    check("the rest is kept in the next process", do("state", ALL), kept)
    close_phone()
    open_phone()
    check("and when the phone opens again", (do("state", ALL), do("photos")), (kept, "photos 2"))

    # From outside
    before = said(ASKER, "ASKER", r"\S+ created (\d+)")
    listed = capdroid("permissions", ASKER)
    check("capdroid permissions lists them", [re.sub(" +", " ", line) for line in listed.splitlines() if line.startswith(("CAMERA", "RECORD", "READ_CONTACTS"))],
          ["CAMERA allowed", "RECORD_AUDIO asks", "READ_CONTACTS not allowed, does not ask again"])
    capdroid("permissions", ASKER, "grant", "RECORD_AUDIO")
    check("grant reaches the running app", (do("state", "RECORD_AUDIO"), said(ASKER, "ASKER", r"\S+ created (\d+)") == before), ("RECORD_AUDIO=yes", True))
    capdroid("permissions", ASKER, "revoke", "CAMERA")
    check("revoke ends it", runs(), False)
    check("and it may ask again", (do("state", "CAMERA"), asks("CAMERA")), ("CAMERA=no", None))
    check("not for what it does not declare", capdroid("permissions", ASKER, "grant", "READ_SMS").strip(), f"capdroid: Package {ASKER} has not requested permission {P}READ_SMS")
    check("adb shell pm grant", (adb(f"pm grant {ASKER} {P}CAMERA"), do("state", "CAMERA")), ("", "CAMERA=yes"))
    check("adb shell pm revoke", (adb(f"pm revoke {ASKER} {P}CAMERA"), runs(), do("state", "CAMERA")), ("", False, "CAMERA=no"))
    check("adb's errors", "is not a changeable permission type" in adb(f"pm grant {ASKER} {P}INTERNET"), True)
    capdroid("remove", "-y", ASKER)
    check("uninstalling forgets them", (list((HOME / ".apkbox/permissions").glob("*asker*")), bool(capdroid("add", B / "asker.apk")), do("state", "POST_NOTIFICATIONS,READ_CONTACTS")),
          ([], True, "POST_NOTIFICATIONS=no READ_CONTACTS=no"))

    # Older apps
    capdroid("remove", "-y", "dev.apkbox.old")
    capdroid("add", B / "old.apk", B / "middle.apk")
    start("dev.apkbox.old/dev.apkbox.older.Main", "--es", "number", "x")
    check("before Android 6: all from the start", said("dev.apkbox.old", "OLDER", "x (.*)"), "camera yes storage yes notes no")
    start("dev.apkbox.middle/dev.apkbox.older.Main", "--es", "number", "y")
    check("Android 11: not", said("dev.apkbox.middle", "OLDER", "y (.*)"), "camera no storage no notes no")
    tap("Allow", app="dev.apkbox.middle")
    check("the phone asks about notifications for it", said("dev.apkbox.middle", "OLDER", r"y (.* yes)"), "camera no storage no notes yes")
    close_phone()

    # Without the phone
    capdroid("start", B / "asker.apk", "-i", "alone", "--", "--es", "do", "state", "--es", "names", "CAMERA,RECORD_AUDIO,READ_CONTACTS", "--es", "number", "z")
    check("alone, everything is granted", said("alone", "ASKER", "z (CAM.*)"), "CAMERA=yes RECORD_AUDIO=yes READ_CONTACTS=yes")
    capdroid("stop", "-i", "alone")
finally:
    engine("ctl", "alone", "quit")
    wrong = end()
sys.exit(wrong)
