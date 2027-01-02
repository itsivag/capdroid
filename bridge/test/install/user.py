"""The user of a phone without a window: opens the test apps, answers the sheets, and uses the commands on the Mac."""
import importlib.machinery
import importlib.util
import os
import re
import shutil
import subprocess
import sys
import time
import traceback
from pathlib import Path

HERE, B = Path(__file__).resolve().parent, Path(sys.argv[1])
ROOT, N, PART = sys.argv[2:5]
TOOL = HERE.parents[2] / "capdroid"
loader = importlib.machinery.SourceFileLoader("capdroid", str(TOOL))
box = importlib.util.module_from_spec(importlib.util.spec_from_loader("capdroid", loader))
loader.exec_module(box)
HOME = os.environ["APKBOX_HOME_INSTANCE"]
STORE, PLAIN, TARGET = (f"{ROOT}.{name}" for name in ("asker", "plain", "target"))
RUN = Path(os.environ["DROIDSIM_ROOT"]) / "run"
START = time.monotonic()
failures, at = 0, {}


def check(what, good, seen=""):
    global failures
    failures += not good
    print(("pass " if good else "FAIL ") + what + ("" if good else f" | {seen}") + (f"   [{time.monotonic() - START:.1f} s]" if os.environ.get("KEEP") else ""), flush=True)


def until(test, seconds=12):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        found = test()
        if found:
            return found
        time.sleep(0.05)


def tool(*args):
    return subprocess.run([sys.executable, "-B", str(TOOL), *map(str, args)], capture_output=True, text=True, timeout=60, stdin=subprocess.DEVNULL)


def log(package):
    file = B / "home/home" / f"{package}.log"
    return file.read_text(errors="replace") if file.exists() else ""


def lines(package):
    return re.findall(r"INSTALLTEST *: (.*)", log(package))[at.get(package, 0):]


def mark(package=STORE):
    """Look only at what it says from here on, or at all that its next run says: that begins a new log."""
    at[package] = 0
    at[package] = len(lines(package)) if is_open(package) else 0


def said(what, *words, package=STORE, seconds=12):
    """The app has written lines that match all of these, since mark()."""
    good = until(lambda: all(any(re.fullmatch(word, line) for line in lines(package)) for word in words), seconds)
    check(what, good, (words, lines(package)))


def texts():
    try:
        return [box.label(node) for _, node in box.visible_nodes(box.view_tree(HOME)) if box.label(node)]
    except Exception:
        return []


def sheet(what, *words, seconds=12):
    """The sheet says this."""
    good = until(lambda: all(any(word in text for text in texts()) for word in words), seconds)
    check(what, good, (words, texts()))


def picture(name):
    if os.environ.get("SHOTS"):
        time.sleep(0.6)
        box.call("screenshot", HOME, Path(os.environ["SHOTS"]) / f"{name}.png")


def tap(target):
    def center():
        try:
            return box.center(box.find_target(box.view_tree(HOME), target))
        except Exception:
            return None
    last = [None]

    def still():    # it has stopped moving
        last.append(center())
        return last[-1] and last[-1] == last[-2]
    if until(still):
        box.call("input", "--instance", HOME, "tap", *last[-1])
    else:
        check(f"there is a button {target}", False, texts())


def gone():
    check("  the sheet closes", until(lambda: not {"Cancel", "Close", "Done"} & set(texts())), texts())


def do(what, with_=None, package=STORE):
    mark(package)
    box.call("ctl", package, "am", "start", "-n", f"{package}/installs.Main", "--es", "do", what, *(["--es", "with", with_] if with_ else []))


def give(package, *names):
    folder = RUN / package / "data/data" / package / "files"
    folder.mkdir(parents=True, exist_ok=True)
    for name in names:
        shutil.copy(B / f"{name}.apk", folder)
    (folder / "broken.apk").write_text("this is a page that says 404")


def installed():
    return next((box.load_module("installer").manifest(a["apk"])["version"] for a in box.installed_apps().values() if a["package"] == TARGET), None)


def is_open(package):
    return box.alive(package)


def show(package):
    """Open an app, or bring it to the front."""
    mark(package)
    tool("open-link", f"{package}://x")
    said(f"  {package.split('.')[-1]} is in front", "resumed .*|target .*", package=package, seconds=20)


def session():
    """From the Mac, and with sessions."""
    done = tool("add", B / "asker1.apk")
    check("capdroid add", done.returncode == 0, done.stderr + done.stdout)
    give(STORE, "one", "two")
    tool("offer", B / "one.apk")
    sheet("a file from the Mac is offered", "Target", "Version 1.1", "Install this app?")
    picture("install")
    tap("Details")
    sheet("  with its permissions", "Take pictures", "1 other permission", TARGET)
    picture("details")
    tap("Cancel")
    gone()
    check("  Cancel installs nothing", installed() is None, installed())
    tool("offer", B / "asker1.apk")
    sheet("the same version again", "already installed")
    tap("Update")
    sheet("  is put there again", "Updated")
    mark()
    tap("Open")
    said("Open opens the app", "ready .* 1", "resumed 1", seconds=20)
    do("may")
    said("it may ask to install apps", "may true")
    do("resolve", "one.apk")
    said("something opens APKs", "resolves true")
    do("abandon")
    said("a session can be given up", "session created", "session finished false", "abandoned 1 0 null")
    do("session", "one.apk")
    sheet("an app installs with a session", "Target", f"Store{N} asks to install this app.")
    picture("asks")
    said("  after it was told to ask", "reads true", f"session {TARGET} Target one.apk", "status -1 .*")
    tap("Cancel")
    said("  No is an answer", "status 3 .*INSTALL_FAILED_ABORTED.*", "session finished false")
    gone()
    check("  and installs nothing", installed() is None, installed())
    said("  the app goes on", "resumed .*")
    do("small", "one.apk")
    tap("Install")
    sheet("  Yes installs it", "Installed")
    picture("done")
    said("  and the app hears it", f"status 0 {TARGET} .*", "session finished true", f"heard ADDED {TARGET} false true")
    mark(TARGET)
    tap("Open")
    said("  Open opens it", "target 1.1 opened 1 parts none", package=TARGET, seconds=20)
    check("  installed", installed() == "1.1", installed())

    show(STORE)
    check("the installed app is still open", is_open(TARGET))
    do("session", "two.apk")
    sheet("an update of an open app", "1.1 \u2192 1.2", "asks to update this app. Its data stays.")
    tap("Update")
    said("  the others hear it", f"status 0 {TARGET} .*", f"heard REMOVED {TARGET} true true", f"heard ADDED {TARGET} true true", f"heard REPLACED {TARGET} true true")
    check("  it was closed first", not is_open(TARGET))
    mark(TARGET)
    tap("Open")
    said("  and its data is there", "target 1.2 opened 2 parts none", package=TARGET, seconds=20)


def remove():
    """An app and the Mac remove apps, and what may not ask."""
    done = tool("add", B / "asker1.apk", B / "plain1.apk", B / "one.apk")
    check("three apps at once", done.returncode == 0, done.stderr + done.stdout)
    give(STORE, "one")
    give(PLAIN, "one")
    show(TARGET)
    show(PLAIN)
    do("may", package=PLAIN)
    said("without the permission an app may not ask", "may false", package=PLAIN)
    do("view", "one.apk", PLAIN)
    do("session", "one.apk", PLAIN)
    said("  its session ends", "status -1 .*", "status 3 .*", package=PLAIN)
    check("  and nothing is shown", "Cancel" not in texts(), texts())
    do("uninstall", STORE, PLAIN)
    said("  nor remove an app", "status 3 .*", package=PLAIN)

    show(STORE)
    do("uninstall", TARGET)
    sheet("an app removes another", f"Store{N} asks to remove this app.")
    picture("remove")
    tap("Cancel")
    said("  No is an answer", "status -1 .*", "status 3 .*")
    gone()
    do("uninstall", TARGET)
    tap("Uninstall")
    said("  Yes removes it, open as it is", f"status 0 {TARGET} .*", f"heard REMOVED {TARGET} false true", f"heard FULLY_REMOVED {TARGET} false true")
    tap("Done")
    gone()
    check("  with its files", installed() is None and not (RUN / TARGET / "data").exists(), list((RUN / TARGET).glob("*")))
    do("sees", TARGET)
    said("  the app no longer sees it", "sees false")
    do("remove", TARGET)
    sheet("what is not there cannot be removed", "not installed")
    tap("Close")
    said("  and says so", "result 8 1 .*")

    do("later", "one.apk")
    said("an app in the background", "status -1 .*")
    do("home")
    check("  cannot ask", until(lambda: "Background activity launch blocked" in log(STORE), 20), lines(STORE))
    time.sleep(1)
    check("  and nothing is shown", "Cancel" not in texts(), texts())
    done = tool("remove", STORE)
    check("capdroid remove asks", done.returncode != 0 and "nothing was removed" in done.stderr, done.stderr + done.stdout)
    done = tool("remove", "--yes", STORE)
    check("  and removes an open app", done.returncode == 0 and not is_open(STORE) and not (RUN / STORE / "data").exists(), done.stderr + done.stdout)


def change():
    """Other ways to ask, and an app that replaces itself while another is open."""
    done = tool("add", B / "asker1.apk", B / "plain1.apk")
    check("two apps at once", done.returncode == 0, done.stderr + done.stdout)
    give(STORE, "one", "two", "asker2")
    show(STORE)
    do("ask", "one.apk")
    sheet("an app asks for a result", "Version 1.1", f"Store{N} asks to install this app.")
    tap("Cancel")
    said("  No", "result 7 0 none")
    gone()
    do("ask", "one.apk")
    tap("Install")
    sheet("  installed", "Installed")
    tap("Done")
    said("  Yes", "result 7 -1 1", "resumed .*")
    gone()
    do("view", "two.apk")
    sheet("an APK that an app opens", "1.1 \u2192 1.2")
    tap("Update")
    sheet("  is installed", "Updated")
    tap("Done")
    gone()
    check("  installed", installed() == "1.2", installed())
    do("delete", TARGET)
    sheet("an app asks to remove another", "Its data and saved files are deleted too.")
    tap("Uninstall")
    sheet("  removed", "Uninstalled")
    tap("Done")
    gone()

    show(PLAIN)
    show(STORE)
    do("session", "asker2.apk")
    sheet("an app updates itself", "Version 1 \u2192 2")
    at[STORE] = 0   # it begins a new log
    tap("Update")
    said("  the new one hears it", "replaced me 2", seconds=25)
    sheet("  the sheet stays", "Updated")
    mark()
    tap("Open")
    said("  and opens", "resumed 1", seconds=20)


def wrong():
    """What cannot be installed, and apps in parts."""
    done = tool("add", B / "asker1.apk", B / "two.apk")
    check("two apps at once", done.returncode == 0, done.stderr + done.stdout)
    give(STORE, "one", "other", "base", "part")
    show(STORE)
    do("ask", "one.apk")
    sheet("an older version", "A newer version of this app is installed.")
    picture("older")
    tap("Close")
    said("  the app hears why", "result 7 1 -25")
    gone()
    do("session", "one.apk")
    said("  a session too", "status 4 .*INSTALL_FAILED_VERSION_DOWNGRADE.*", "session finished false")
    tap("Close")
    gone()
    do("session", "other.apk")
    tap("Update")
    sheet("another signature", "has another signature", "uninstall the other one first")
    said("  the app hears it", "status 5 .*INSTALL_FAILED_UPDATE_INCOMPATIBLE.*")
    tap("Close")
    gone()
    do("session", "base.apk")
    tap("Update")
    sheet("a part is missing", "Parts of this app are missing")
    tap("Close")
    gone()
    check("  what was there stays", installed() == "1.2", installed())
    do("session", "base.apk,part.apk")
    tap("Update")
    sheet("all parts", "Updated")
    mark(TARGET)
    tap("Open")
    said("  are installed", "target 1.4 opened 1 parts extra", package=TARGET, seconds=20)
    show(STORE)
    do("part", "part.apk")
    tap("Update")
    said("a part for what is there", "status 0 .*")
    tap("Done")
    gone()
    do("view", "broken.apk")
    sheet("a file that is no APK", "not an Android app")
    tap("Close")
    gone()


def main():
    phone = open(B / "phone.log", "w")
    process = subprocess.Popen([sys.executable, "-B", str(TOOL), "home", "--headless", "--no-adb"], stdout=phone, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL)
    try:
        check("the phone opens", until(lambda: (B / "home/home/bus/apkbox.sock").exists() and texts(), 40))
        {"session": session, "remove": remove, "change": change, "wrong": wrong}[PART]()
    except Exception:
        check("the script went on", False, traceback.format_exc())
    finally:
        tool("stop", "-i", HOME)
        try:
            process.wait(40)
        except subprocess.TimeoutExpired:
            process.terminate()
    check("nothing is left over", not any((B / "home/home" / name).exists() for name in ("install", "sessions")), list((B / "home/home").iterdir()))
    sys.exit(1 if failures else 0)


main()
