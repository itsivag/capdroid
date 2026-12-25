"""One phone for test/system: phone.py PART FOLDER, with HOME in a folder of its own. Says pass or FAIL for each check."""
import importlib.machinery
import importlib.util
import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path

part, B = sys.argv[1], Path(sys.argv[2])
TOOL = Path(__file__).resolve().parents[3] / "capdroid"
DATA, MAC = Path.home() / ".apkbox", Path.home() / "mac"
HOME = f"apkbox-sys-{part[0]}{os.getpid()}"
os.environ.update(APKBOX_HOME_INSTANCE=HOME, APKBOX_HOME=str(DATA), APKBOX_MAC=str(MAC), APKBOX_LOCALTIME=str(MAC / "localtime"), APKBOX_BOOT_AFTER="1")
loader = importlib.machinery.SourceFileLoader("box", str(TOOL))
box = importlib.util.module_from_spec(importlib.util.spec_from_loader("box", loader))
loader.exec_module(box)
P = "dev.apkbox.sys."
failures, marks, phone = 0, {}, None


def check(what, good, seen=""):
    global failures
    failures += not good
    print(("pass " if good else "FAIL ") + what + ("" if good else f": {seen}"), flush=True)
    return good


def until(test, seconds=12):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if test():
            return True
        time.sleep(0.1)
    return bool(test())


def everything(app):
    file = DATA / "home" / f"{P}{app}.log"
    return re.findall(r"I SYSTEST *: (.*)", file.read_text(errors="replace")) if file.exists() else []


def lines(app):
    return everything(app)[marks.get(app, 0):]


def mark(*apps):
    for app in apps or ("one", "two", "old", "never"):
        if not running(app):    # each start begins a new log
            (DATA / "home" / f"{P}{app}.log").unlink(missing_ok=True)
        marks[app] = len(everything(app))


def said(what, app, *words, seconds=12):
    """The app has written a line for each of these, since mark()."""
    return check(what, until(lambda: all(any(re.fullmatch(w, line) for line in lines(app)) for w in words), seconds), (words, lines(app)))


def silent(what, app, word):
    check(what, not any(re.fullmatch(word, line) for line in lines(app)), lines(app))


def tool(*args):
    return subprocess.run([sys.executable, "-B", str(TOOL), *map(str, args)], capture_output=True, text=True, timeout=60)


def texts():
    try:
        return [box.label(node) for _, node in box.visible_nodes(box.view_tree(HOME)) if box.label(node)]
    except Exception:
        return []


def running(app):
    return box.alive(P + app)


def open_(app, activity="Main", **extras):
    """As the user does it, on the home screen; or an activity by its name in an app that runs."""
    if not running(app):
        def center():
            icons = [node for _, node in box.visible_nodes(box.view_tree(HOME)) if "AppIcon" in str(node.get("class")) and box.label(node) == f"Sys{app}"]
            return box.center(icons[0]) if len(icons) == 1 else None
        last = [None]

        def still():
            last.append(center())
            return last[-1] and last[-1] == last[-2]
        if not until(still):
            sys.exit(f"FAIL there is no icon of {app}")
        box.call("input", "--instance", HOME, "tap", *last[-1])
        until(lambda: box.has_drawn(P + app), 20)
    if extras or activity != "Main":
        words = [w for k, v in extras.items() for w in (("--ei" if isinstance(v, int) else "--es"), k, str(v))]
        box.call("ctl", P + app, "am", "start", "-n", f"{P}{app}/{P}{activity}", *words)


def close(app):
    tool("stop", "-i", P + app)
    check(f"  {app} has ended", until(lambda: not running(app)))


def mac(name, text):
    """Something on the Mac changes, and it says so."""
    file = MAC / name
    if name == "localtime":
        new = MAC / "new"
        new.symlink_to(f"/var/db/timezone/zoneinfo/{text}")
        os.replace(new, file)
    else:
        file.write_text(text if isinstance(text, str) else json.dumps(text))
    subprocess.run(["notifyutil", "-p", f"dev.apkbox.{MAC.name}.{ {'localtime': 'timezone', 'clock': 'clock_set', 'battery.json': 'source'}[name] }"], capture_output=True)


def up():
    global phone
    mark()
    phone = subprocess.Popen([sys.executable, "-B", str(TOOL), "home", "--headless", "--no-adb"], stdout=open(DATA.parent / "phone.log", "a"), stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL)
    check("the phone opens", until(lambda: "Search apps" in texts(), 40), texts())


def down():
    tool("stop", "-i", HOME)
    try:
        phone.wait(40)
    except subprocess.TimeoutExpired:
        phone.kill()
        check("the phone closes", False)


def choices():
    up()
    open_("one", "Main", do="location")
    open_("one", "Keep")
    said("an app starts in English", "one", "Main created en-US 1.0 Hello setting 1.0", "Keep created en-US 1.0 Hello setting 1.0")
    said("location at the usual place", "one", "location gps 37.422,-122.0841")
    mark()
    check("capdroid language", tool("language", "de-de").stdout == "language: de-DE\n")
    said("LOCALE_CHANGED and a new configuration", "one", "heard LOCALE_CHANGED de-DE", "heard CONFIGURATION_CHANGED", "app configured de-DE 1.0 Hallo")
    said("an activity that says so hears of it, and is not made again", "one", "Keep configured de-DE 1.0 Hallo")
    silent("  not made again", "one", "Keep created.*")
    mark()
    check("capdroid textsize", tool("textsize", "1.3").stdout == "textsize: 1.3\n")
    said("a larger text", "one", "app configured de-DE 1.3 Hallo", "Keep configured de-DE 1.3 Hallo", "heard CONFIGURATION_CHANGED")
    mark()
    box.call("input", "--instance", P + "one", "key", "BACK")
    said("an activity that does not say so is made again, in the new language and size", "one", "Main created de-DE 1.3 Hallo again setting 1.3")
    mark()
    check("the text size survives another change", "yes" in box.call("ctl", P + "one", "night", "yes").stdout)
    said("  in the dark", "one", "Main created de-DE 1.3 Hallo again setting 1.3")
    mark()
    check("capdroid location", tool("location", "-33.86,151.2").stdout == "location: on, -33.86,151.2\n")
    said("the place moves", "one", "location gps -33.86,151.2")
    tool("location", "off")
    said("location off", "one", "provider off gps", "heard PROVIDERS_CHANGED gps false")
    open_("one", do="where")
    said("no place then", "one", "where false false nowhere")
    mark()
    tool("location", "on")
    said("location on", "one", "provider on gps", "location gps -33.86,151.2")
    catalog = json.loads((DATA / "home/catalog.json").read_text())
    want = {"language": "de-DE", "fontScale": 1.3, "location": {"on": True, "latitude": -33.86, "longitude": 151.2}}
    config = json.loads((DATA / "config.json").read_text())
    check("in the settings and the catalog", all(it.get(k) == v for it in (catalog, config) for k, v in want.items()), (catalog, config))
    for bad in (("language", "x y"), ("textsize", "9"), ("location", "100,0")):
        wrong = tool(*bad)
        check(f"refuses {bad[0]} {bad[1]}", wrong.returncode == 1 and "not a" in wrong.stderr, wrong)
    check("the launcher is still there", until(lambda: "Search apps" in texts()), texts())
    mark()
    open_("two", do="where")
    said("an app that opens later has all of it", "two", "Main created de-DE 1.3 Hallo setting 1.3", "where true true -33.86,151.2")
    close("one")
    mark()
    class Asked:    # by the launcher, with a line in its log
        choices, notes, said = box.choices({}), {}, []
        def choose(self, new): self.said.append(new)
    for action, value in (("SET_LANGUAGE", "fr-FR"), ("SET_TEXT_SIZE", "1.15"), ("SET_LOCATION", "48.85,-2.35"), ("SET_LOCATION", "off")):
        box.Home.from_tray(Asked(), action, value)
    check("the launcher's messages", Asked.said == [{"language": "fr-FR"}, {"fontScale": 1.15}, {"location": {"on": True, "latitude": 48.85, "longitude": -2.35}},
                                                    {"location": {"on": False, "latitude": 37.422, "longitude": -122.0841}}], Asked.said)
    down()
    mark()
    up()
    open_("one", do="where")
    said("and after the phone was closed", "one", "Main created de-DE 1.3 Hallo( again)? setting 1.3", "where true true -33.86,151.2")
    down()


def events():
    # Which apps Android starts for having started: those that were opened before, one after the other
    up()
    for app in ("one", "two", "old"):
        open_(app)
        close(app)
    down()
    up()
    began = time.monotonic()
    said("the phone has started: the first app", "old", "InManifest LOCKED_BOOT_COMPLETED", "InManifest BOOT_COMPLETED", seconds=20)
    most = 0
    while time.monotonic() - began < 50 and not (len(everything("two")) and not any(map(running, ("one", "two", "old")))):
        most = max(most, sum(map(running, ("one", "two", "old", "never"))))
        time.sleep(0.2)
    print(f"     three closed apps heard it and ended within {time.monotonic() - began:.0f} s")
    for app in ("one", "two"):
        said(f"  {app} too, once", app, "InManifest BOOT_COMPLETED", seconds=1)
        check("  once", lines(app).count("InManifest BOOT_COMPLETED") == 1, lines(app))
    check("  only one ran at a time, and none does now", most == 1 and not any(map(running, ("one", "two", "old"))), most)
    check("  an app that was never opened does not start", not everything("never"), everything("never"))

    # Running apps, by the clock, the zone and the battery
    open_("one", do="enable")
    open_("one", do="battery")
    said("the battery of the Mac", "one", "heard BATTERY_CHANGED 60 plugged 0 status 3", "battery 60 status 3 charging false")
    mark()
    mac("localtime", "America/New_York")
    said("a new zone, in Java and ICU", "one", "heard TIMEZONE_CHANGED America/New_York java America/New_York icu America/New_York", "InManifest TIMEZONE_CHANGED America/New_York java America/New_York icu America/New_York")
    said("  a closed app hears it", "two", "InManifest TIMEZONE_CHANGED America/New_York java America/New_York icu America/New_York", seconds=25)
    until(lambda: not running("two") and not running("old"), 40)
    mark()
    mac("battery.json", {"level": 15, "status": 3, "plugged": False})
    said("battery low", "one", "heard BATTERY_CHANGED 15 plugged 0 status 3", "heard BATTERY_LOW")
    mac("battery.json", {"level": 16, "status": 2, "plugged": True})
    said("power connected", "one", "heard BATTERY_CHANGED 16 plugged 1 status 2", "heard ACTION_POWER_CONNECTED")
    silent("  not okay yet", "one", "heard BATTERY_OKAY")
    mac("battery.json", {"level": 20, "status": 3, "plugged": False})
    said("okay, and without power", "one", "heard BATTERY_OKAY", "heard ACTION_POWER_DISCONNECTED")
    said("  an old app is started for that", "old", "InManifest ACTION_POWER_CONNECTED", seconds=20)
    silent("  a manifest since Android 8 does not get it", "one", "InManifest ACTION_POWER_CONNECTED")
    check("  nor is a closed one started", not lines("two"), lines("two"))
    mark()
    mac("clock", str(600 + 55 - time.time() % 60))
    said("the clock is set", "one", "heard TIME_SET", "Later TIME_SET", "heard TIME_TICK")
    until(lambda: lines("one").count("heard TIME_TICK") > 1, 10)
    check("  each minute", lines("one").count("heard TIME_TICK") == 2, lines("one"))
    silent("  only for registered receivers", "one", "InManifest TIME_TICK")
    silent("  no new date", "one", "heard DATE_CHANGED")
    mark()
    from datetime import datetime, timedelta
    from zoneinfo import ZoneInfo
    now = datetime.now(ZoneInfo("America/New_York"))
    midnight = (now + timedelta(days=1)).replace(hour=0, minute=0, second=0, microsecond=0)
    mac("clock", str((midnight - now).total_seconds() - 4))
    said("midnight", "one", "heard TIME_SET", "heard DATE_CHANGED", seconds=12)
    open_("one", do="rtc")
    mark()
    mac("clock", str(float((MAC / "clock").read_text()) + 3700))
    said("an alarm for a time on the clock comes when the clock is set past it", "one", "receiver for rtc count 1")
    time.sleep(1)
    silent("  but not one that counts from when the phone started", "one", "receiver for elapsed.*")

    # What apps may not do
    until(lambda: not running("two") and not running("old"), 60)
    box.call("ctl", P + "one", "am", "start", "-n", f"{P}one/{P}Main", "--es", "do", "forbidden")
    said("apps cannot say what only Android says", "one", "refused android.intent.action.BOOT_COMPLETED", "refused android.intent.action.TIMEZONE_CHANGED")
    time.sleep(4)
    check("a broadcast does not start an app that was never opened", not everything("never"), everything("never"))
    said("  but one that was", "two", "receiver for stopped")
    down()


def alarms():
    up()
    for app in ("two", "one"):
        open_(app)
    close("two")
    mark()
    open_("one", do="alarms", **{"in": 3})
    said("alarms of the app in front", "one", "receiver for alarm of one count 1", "service for alarm of one")
    said("  its own activity", "one", "activity for alarm of one")
    said("  to an app that is closed", "two", "receiver for alarm of one count 1", "service for alarm of one", seconds=20)
    said("  an activity of that", "two", "activity for alarm of one", seconds=20)
    close("two")
    mark()
    open_("one", do="lend")
    said("an app sets an alarm with the pending intent of another", "one", "receiver for lent count 1", seconds=20)
    until(lambda: not running("two"), 45)
    open_("one", do="repeat")
    time.sleep(1)
    mark()
    mac("clock", "200")
    said("a repeating alarm says how often it was due", "one", "receiver for repeat count 3")
    close("one")
    mark()
    open_("one", do="alarms", **{"in": 14})
    time.sleep(1)
    close("one")
    mark()
    said("the sender is closed, too", "one", "receiver for alarm of one count 1", "service for alarm of one", seconds=30)
    said("  the other app hears it", "two", "receiver for alarm of one count 1", "service for alarm of one", seconds=20)
    log = DATA / "home" / f"{P}one.log"
    check("  no activity comes from the background", until(lambda: log.read_text(errors="replace").count("Background activity launch blocked") >= 2, 10), lines("one"))
    silent("    none", "one", "activity for.*")
    silent("    in neither", "two", "activity for.*")
    down()


def processes(word):
    """This phone's processes with that in their command."""
    lines = subprocess.run(["ps", "-xo", "pid=,ppid=,command="], capture_output=True, text=True, errors="replace").stdout.splitlines()
    return [line for line in lines if word in line and str(Path.home()) + "/" in line]


def stack(app):
    return (Path.home() / f".apksim/run/{P}{app}/data/data/{P}{app}/.apkbox-stack").exists()


def memory():
    level = MAC / "level"
    level.write_text("1")
    os.environ["APKBOX_MEMORY_LEVEL"] = str(level)
    check("capdroid background", "up to 1" in tool("background", "1").stdout)
    up()
    def helpers():
        return [line for line in processes("android-cli ") if " ctl " not in line and " install " not in line]
    check("no helper goes on waiting", until(lambda: not helpers(), 20), helpers())
    open_("one")
    open_("two")
    time.sleep(6)
    check("one app may stay in the background", running("one") and running("two"))
    open_("old")
    check("with a second one, the one that was left first ends", until(lambda: not running("one")))
    check("  only that one", running("two") and running("old"))
    check("  its screens are kept", stack("one"))
    mark("one")
    open_("one")
    said("it comes back where it was", "one", "Main created .* again.*")
    check("  and the next one ends", until(lambda: not running("two")) and running("old"))
    open_("one", do="sound")
    open_("two")
    time.sleep(1)
    open_("never")
    time.sleep(8)
    check("an app that plays sound goes on", running("one"))
    check("  and the others end", not running("old") and not running("two"), [a for a in ("one", "two", "old", "never") if running(a)])
    box.call("ctl", P + "one", "am", "start", "-n", f"{P}one/{P}Main", "--es", "do", "silence")
    tool("background", "0")
    close("never")
    for app in ("one", "two", "old", "never"):
        open_(app)
    time.sleep(6)
    check("without a limit all stay", all(map(running, ("one", "two", "old", "never"))))
    level.write_text("2")
    time.sleep(6)
    check("  also when memory is short", all(map(running, ("one", "two", "old", "never"))))
    tool("background", "4")
    check("when memory is short, one after the other ends", until(lambda: not running("one") and not running("two"), 20))
    time.sleep(6)
    check("  but the last one that was left", running("old") and running("never"))
    level.write_text("1")
    shown = tool("memory").stdout
    check("capdroid memory", all(word in shown for word in ("Home screen", P + "old", "Together")), shown)
    down()
    check("nothing is left when the phone closes", until(lambda: not processes("apksim")), processes("apksim"))
    up()
    os.kill(phone.pid, 9)
    phone.wait()
    up()
    down()
    check("  also after a phone that was killed", until(lambda: not processes("apksim")), processes("apksim"))


def play():
    files = Path(os.environ.get("MICROG", "")) if os.environ.get("MICROG") else None
    if not files or not list(files.glob("com.google.android.gms-*.apk")):
        return print("     left out: microG has not been downloaded")
    subprocess.run(["cp", "-Rc", files, DATA / "microg"], check=True)
    (DATA / "config.json").write_text('{"browser": false, "camera": "off", "gallery": false, "volume": 0}')
    os.environ["APKBOX_PLAY_SECONDS"] = "8"
    microg = [HOME + "-gms", HOME + "-store"]
    up()
    open_("one")
    time.sleep(8)
    check("an app without Play services does not start microG", not any(map(box.alive, microg)))
    began = time.monotonic()
    open_("two")
    check("one that uses them does", until(lambda: all(map(box.alive, microg)), 30))
    print(f"     {time.monotonic() - began:.1f} s after the tap")
    time.sleep(15)
    check("  as long as it is open", all(map(box.alive, microg)))
    close("two")
    check("then microG ends", until(lambda: not any(map(box.alive, microg)), 30))
    open_("two")
    check("  and starts again", until(lambda: all(map(box.alive, microg)), 30))
    tool("microg", "--push", "on")
    close("two")
    time.sleep(15)
    check("with push messages it stays", all(map(box.alive, microg)))
    tool("microg", "--push", "off")
    down()


DATA.mkdir(parents=True)
MAC.mkdir()
(DATA / "config.json").write_text('{"microg": false, "browser": false, "camera": "off", "gallery": false, "volume": 0}')
(MAC / "localtime").symlink_to("/var/db/timezone/zoneinfo/Asia/Kolkata")
(MAC / "battery.json").write_text('{"level": 60, "status": 3, "plugged": false}')
for app in ("one", "two", "old", "never"):
    done = box.call("install", "--instance", P + app, B / f"{app}.apk", timeout=120)
try:
    globals()[part]()
finally:
    if phone and phone.poll() is None:
        down()
trouble = [line for file in (DATA / "home").glob("*.log") for line in file.read_text(errors="replace").splitlines() if re.search("FATAL|W apkbox-bridge: (cannot|could|the phone's)", line)]
check("no trouble in the logs", not trouble, trouble[:4])
print("ok" if not failures else f"{failures} failed")
sys.exit(bool(failures))
