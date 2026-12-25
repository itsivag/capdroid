"""Uses the Settings app as a user would. The test app says in its log what changed for it."""
from phone import *

APP, SETTINGS, S = "dev.apkbox.changer", "dev.apkbox.settings", "android.settings."
PACKAGE = f"package:{APP}"
number = 0


def do(what, *more):
    global number
    number += 1
    start(APP, "--es", "number", str(number), "--es", "do", what, *more)
    return number


def answer(n, seconds=15): return said(APP, "CHANGER", f"{n} (.*)", seconds)
def config(): return json.loads((HOME / ".apkbox/config.json").read_text())


def state(what):
    """One word of what the app says about itself."""
    line = answer(do("state")) or ""
    return dict(w.split("=") for w in line.rstrip(".").split()).get(what)


def page(action, data=None, *more, shows):
    """The test app opens a page of the settings: whether it shows this."""
    n = do("open", "--es", "action", action, *(("--es", "data", data) if data else ()), *more)
    if not until(lambda: all(each in views(SETTINGS) for each in shows)):
        print("       the page has", list(views(SETTINGS)))
        return n, False
    return n, True


def ask_board(wish):
    with socket.socket(socket.AF_UNIX) as s:
        s.connect(str(BUS / "apkbox.sock"))
        s.sendall(json.dumps(wish).encode() + b"\n")
        return json.loads(s.makefile().readline())


def back(): capdroid("key", "-i", SETTINGS, "BACK")
def press(*words): tap(*words, app=SETTINGS)


try:
    (HOME / ".apkbox").mkdir()
    (HOME / ".apkbox/config.json").write_text(json.dumps({"microg": False, "browser": False, "gallery": False, "camera": "off", "dark": False}))
    open_phone()
    capdroid("add", B / "changer.apk")
    check("the phone brings its Settings app", bool(until(lambda: "dev.apkbox.settings" in (BUS / "apps.json").read_text())), True)
    check("which cannot be uninstalled", ("belongs to the phone" in capdroid("remove", "-y", SETTINGS), SETTINGS in (BUS / "apps.json").read_text()), (True, True))
    out = answer(do("find")) or ""
    # A phone without the hardware or the service has none for these either.
    check("all public names for settings lead somewhere, but for a few", [a for a in (B / "public.txt").read_text().split() if a in re.split(r"[\[\], ]+", out) and not re.search(
        "WIFI_ADD|EASY_CONNECT|VOICE_CONTROL|AUTOFILL|WORK_POLICY|DEEP_LINK|SUPERVISOR", a)] if out.startswith("found true") else out, [])

    # Pages for the intents, and their results
    for action, data, shows in (
            ("SETTINGS", None, ["Apps", "Display", "About phone"]), ("APPLICATION_DETAILS_SETTINGS", PACKAGE, ["App info", "Changer", "Force stop"]),
            ("MANAGE_APPLICATIONS_SETTINGS", None, ["Apps", "Changer"]), ("LOCATION_SOURCE_SETTINGS", None, ["Use location"]), ("LOCALE_SETTINGS", None, ["Deutsch (Deutschland)"]),
            ("DISPLAY_SETTINGS", None, ["Dark theme", "Text size"]), ("WIFI_SETTINGS", None, ["Settings", "Apps"]), ("BLUETOOTH_SETTINGS", None, ["This phone has no Bluetooth."]),
            ("DEVICE_INFO_SETTINGS", None, ["Android version"]), ("action.MANAGE_OVERLAY_PERMISSION", PACKAGE, ["Allow display over other apps", "Changer"]),
            ("MANAGE_ALL_FILES_ACCESS_PERMISSION", None, ["All files access", "Changer"]), ("IGNORE_BATTERY_OPTIMIZATION_SETTINGS", None, ["Changer"])):
        n, there = page(S + action, data, shows=shows)
        back()
        check(action, (there, answer(n)), (True, "result 0"))
    n, there = page(S + "APP_NOTIFICATION_SETTINGS", None, "--ez", "notes", "true", shows=["All Changer notifications"])
    back()
    check("APP_NOTIFICATION_SETTINGS", (there, answer(n)), (True, "result 0"))

    # What an app may do beyond its permissions
    for action, title, word in (("action.MANAGE_OVERLAY_PERMISSION", "Allow display over other apps", "overlay"), ("action.MANAGE_WRITE_SETTINGS", "Allow modifying system settings", "write"),
                                ("MANAGE_APP_ALL_FILES_ACCESS_PERMISSION", "Allow access to manage all files", "files"), ("REQUEST_MANAGE_MEDIA", "Allow app to manage media", "media"),
                                ("REQUEST_SCHEDULE_EXACT_ALARM", "Allow setting alarms and reminders", "alarms"), ("MANAGE_UNKNOWN_APP_SOURCES", "Allow from this source", "install")):
        got = [state(word)]
        for _ in range(2):
            n, _ = page(S + action, PACKAGE, shows=[title])
            press(title)
            time.sleep(0.5)
            back()
            got += [answer(n), state(word)]
        ends = ("result 0", "result -1") if word == "install" else ("result 0", "result 0")
        check(f"{word}: on, off, on again", got, ["true", ends[0], "false", ends[1], "true"])

    # The battery question
    got = [state("battery")]
    for word in ("Don\u2019t allow", "Allow"):
        n, _ = page(S + "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", PACKAGE, shows=["Let app always run in background?"])
        press(word)
        got += [answer(n), state("battery")]
    check("battery: asked, refused, allowed", got, ["false", "result 0", "false", "result -1", "true"])
    check("and not asked again", answer(do("open", "--es", "action", S + "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", "--es", "data", PACKAGE)), "result 0")

    # Permissions and notifications
    page(S + "APPLICATION_DETAILS_SETTINGS", PACKAGE, shows=["Permissions"])
    press("Permissions", "Camera", "Allow only while using the app")
    check("a permission is allowed", state("camera"), "true")
    page(S + "APPLICATION_DETAILS_SETTINGS", PACKAGE, shows=["Permissions"])
    press("Permissions", "Camera", "Don\u2019t allow")
    check("taking it away ends the app", bool(until(lambda: not runs(APP), 8)), True)
    check("and it is gone", state("camera"), "false")
    got = [state("notes")]
    page(S + "APP_NOTIFICATION_SETTINGS", None, "--ez", "notes", "true", shows=["All Changer notifications"])
    press("All Changer notifications")
    until(lambda: (now := state("notes")) == "true", 5)
    check("notifications are turned on", [*got, state("notes")], ["false", "true"])

    # Storage, force stop, uninstall
    answer(do("write"))
    page(S + "APPLICATION_DETAILS_SETTINGS", PACKAGE, shows=["Storage"])
    press("Storage", "Clear cache")
    until(lambda: not runs(APP), 8)
    check("clearing the cache keeps the data", (state("cached"), state("kept")), ("false", "true"))
    page(S + "APPLICATION_DETAILS_SETTINGS", PACKAGE, shows=["Storage"])
    press("Storage", "Clear storage", "Cancel")
    check("clearing the data asks first", state("kept"), "true")
    page(S + "APPLICATION_DETAILS_SETTINGS", PACKAGE, shows=["Storage"])
    press("Storage", "Clear storage", "Delete")
    until(lambda: not runs(APP), 8)
    check("then it is gone, and what was allowed", (state("kept"), state("notes"), state("battery")), ("false", "false", "false"))
    page(S + "APPLICATION_DETAILS_SETTINGS", PACKAGE, shows=["Force stop"])
    press("Force stop", "OK")
    check("force stop", bool(until(lambda: not runs(APP), 8)), True)

    # The phone
    page(S + "DISPLAY_SETTINGS", None, shows=["Dark theme"])
    press("Dark theme")
    check("dark theme", bool(until(lambda: config().get("dark") is True)), True)
    check("other apps may not use its way to capdroid", "error" in ask_board({"for": APP, "settings": True}), True)
    page(S + "APPLICATION_DETAILS_SETTINGS", PACKAGE, shows=["Uninstall"])
    press("Uninstall")
    tap("Uninstall", app=PHONE)
    check("uninstall", bool(until(lambda: APP not in (BUS / "apps.json").read_text())), True)
    close_phone()
    open_phone()
    check("after a restart the choices are kept", (config().get("dark"), SETTINGS in (BUS / "apps.json").read_text()), (True, True))
finally:
    wrong = end()
sys.exit(wrong)
