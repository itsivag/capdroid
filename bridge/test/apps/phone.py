"""A phone without a window for test/apps: Switchboard with apksim behind it, and a user who follows a script.

    phone.py FOLDER NUMBER PARTS     apps one, two and three from FOLDER, in instances apps-NAME-NUMBER
"""
import json
import os
import re
import socket
import subprocess
import sys
import threading
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent.parent))
from switchboard import Refused, Switchboard  # noqa: E402

folder, number, parts = Path(sys.argv[1]), sys.argv[2], sys.argv[3]
APPS = {f"apps-{name}-{number}/dev.apkbox.apps.{name}": {"instance": f"apps-{name}-{number}", "package": f"dev.apkbox.apps.{name}", "apk": folder / f"{name}.apk"}
        for name in ("one", "two", "three")}
ONE, TWO, THREE = APPS
bus = folder / f"b{number}"
opened, failures, processes = [], 0, {}
front = None
sys.path.insert(0, str(HERE.parent))
from engine import engine as engine_bin  # noqa: E402
ENGINE = [engine_bin()]


def sim(*args, **more):
    return subprocess.run([*ENGINE, *map(str, args)], capture_output=True, text=True, timeout=30, **more)


def start(id, *args, **env):
    app = APPS[id]
    log = open(folder / f"{app['instance']}.log", "a")
    settings = dict(os.environ, APKBOX_BUS=str(bus), DYLD_INSERT_LIBRARIES=str(HERE.parent.parent / "bridge.dylib"),
                    APKBOX_REST="2", APKBOX_DOWNLOADS=str(folder / "saved"), DROIDSIM_URL_OPENER="/usr/bin/false", **env)
    settings.pop("ANDROID_CLI_APKSIM", None)
    processes[id] = subprocess.Popen([*ENGINE, "run", app["package"], "--instance", app["instance"], "--headless", "--timeout", "55", *args],
                                     stdout=log, stderr=subprocess.STDOUT, env=settings)


def running(id):
    return id in processes and processes[id].poll() is None


def bring_up(id):
    if running(id):
        processes[id].wait(5)  # on its way out: Switchboard has just found that it cannot be reached
    start(id, "--no-activity", APKBOX_ON_DEMAND="1")


def show(instance):
    global front
    front = instance


def check(what, good, seen=""):
    global failures
    failures += not good
    print(("pass " if good else "FAIL ") + what + ("" if good else f": {seen}"), flush=True)


def until(test, seconds=12):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if test():
            return True
        time.sleep(0.05)
    return False


def ask(wish):
    """As any process could, without the bridge."""
    with socket.socket(socket.AF_UNIX) as s:
        s.connect(str(bus / "apkbox.sock"))
        s.sendall(json.dumps(wish).encode() + b"\n")
        return json.loads(s.makefile().readline())


def views():
    """What app one shows: names of views and where they are."""
    rows = []

    def walk(node):
        if isinstance(node, list):
            for each in node:
                walk(each)
        elif isinstance(node, dict):
            rows.append(node)
            for each in node.values():
                walk(each)
    try:
        walk(json.loads(sim("ctl", APPS[ONE]["instance"], "dump-views").stdout))
    except ValueError:
        pass
    return rows


def view(name):
    for row in views():
        if name in (row.get("text"), row.get("desc")):
            return row.get("bounds")


def script(words):
    """What app one asks of its user."""
    if words[0] == "browsed":
        check("the page opened in the browser", until(lambda: words[1] in opened), opened)
    elif words[0] == "quit":
        sim("ctl", APPS[TWO]["instance"], "quit")
    elif words[0] == "opened":
        board.main(APPS[TWO]["instance"])
        log = folder / f"{APPS[TWO]['instance']}.log"
        check("an app that runs without a screen opens", until(lambda: "resumed component=dev.apkbox.apps.two/.Main" in log.read_text()))
    elif words[0] == "stays":
        check("the caller is shown again", until(lambda: front == APPS[ONE]["instance"]), front)
        time.sleep(3)  # longer than an unused app may stay
        check("an app that was open stays open", running(TWO))
        script(["quit"])
    elif words[0] in ("night", "locale", "power"):
        sim("ctl", APPS[ONE]["instance"], *{"night": ["night", "yes"], "locale": ["config", "locale", "de-DE"], "power": ["power", "off"]}[words[0]])
        if words[0] == "power":
            sim("ctl", APPS[ONE]["instance"], "power", "on")
    elif words[0] == "rested":
        check("an app that nothing uses ends", until(lambda: not running(TWO)))
    elif words[0] == "tap":
        name = " ".join(words[1:])
        found = []
        if until(lambda: found.append(view(name)) or found[-1] and found[-1] == view(name)):  # it has stopped moving
            left, top, right, bottom = found[-1]
            sim("input", "--instance", APPS[ONE]["instance"], "tap", (left + right) // 2, (top + bottom) // 2)
        else:
            check(f"there is a button {name}", False, list(views()))
    elif words[0] == "shot" and os.environ.get("SHOTS"):  # a folder for pictures of the sheets
        until(lambda: view("Close"))
        for look in ("dark", "light"):
            sim("ctl", APPS[ONE]["instance"], "night", "yes" if look == "dark" else "no")
            time.sleep(1)
            sim("screenshot", "--instance", APPS[ONE]["instance"], Path(os.environ["SHOTS"]) / f"{words[1]}-{look}.png")
    elif words[0] == "saved":
        saved = list((folder / "saved").iterdir())
        check("the picture is in Downloads", [file.name for file in saved] == ["__sun.png"] and saved[0].read_bytes()[1:4] == b"PNG", saved)
    elif words[0] == "lacks":
        until(lambda: view("Copy"))
        check(f"{words[1]} is not on offer", view(words[1]) is None)
    elif words[0] == "link":
        try:
            board.view(words[1])
            log = folder / f"{APPS[TWO]['instance']}.log"
            check("a link from outside opens its app", until(lambda: re.search(r"APPSTEST2.*" + re.escape(words[1]), log.read_text())) and until(lambda: front == APPS[TWO]["instance"]), front)
        except Refused as e:
            check("a link from outside opens its app", False, e)
        sent = board.am("broadcast", ["-a", "dev.apkbox.NOBODY", "--es", "word", "a b", "--ei", "n", "3"])
        check("am broadcast", sent.get("result") == 0 and "has extras" in sent["intent"], sent)
        for what, words_, why in (("broadcast", ["-a", "android.intent.action.BOOT_COMPLETED"], "Permission Denial"), ("start", ["-a", "no.such"], "unable to resolve"),
                                  ("start", ["-n", APPS[TWO]["package"] + "/.Nope"], "does not exist"), ("start", ["--bad"], "Unknown option")):
            try:
                answer = board.am(what, words_)
            except Refused as e:
                answer = str(e)
            check(f"am {what} {words_[-1]} is refused", why in answer, answer)


sim_apps = [threading.Thread(target=sim, args=("install", "--instance", app["instance"], app["apk"])) for app in APPS.values()]
for each in sim_apps:
    each.start()
for each in sim_apps:
    each.join()
board = Switchboard(bus, lambda: APPS, bring_up, show, opened.append, lambda: front, lambda: APPS[ONE]["instance"])
board.start()
front = APPS[ONE]["instance"]
start(ONE, "--boot-broadcasts", "--es", "parts", parts)
bad = [{"browse": "file:///etc/passwd", "for": front}, {"browse": "https:nobody.example", "for": front}, {"browse": "https://nobody.example/two", "for": APPS[TWO]["instance"]},
       {"show": APPS[TWO]["instance"], "for": APPS[THREE]["instance"]}, {"show": "com.example", "for": front}, {"open": "../other/app", "for": front}, {"run": "ls", "for": front}, "x", []]
replies = [ask(each) for each in bad]
check("the phone does nothing else for apps", all("error" in each for each in replies) and not opened, replies)
done, at, log = False, 0, folder / f"{APPS[ONE]['instance']}.log"
while not done and running(ONE):
    time.sleep(0.05)
    lines = log.read_text(errors="replace").split("\n")
    for line in lines[at:-1]:
        said = re.search(r"APPSTEST *: (.*)", line)
        if not said:
            continue
        words = said[1].split(" ")
        if words[0] == "phone":
            script(words[1:])
            there = Path(os.environ.get("DROIDSIM_ROOT", Path.home() / ".apksim")) / "run" / APPS[ONE]["instance"] / "data/data/dev.apkbox.apps.one/files" / words[1]
            if words[1] in ("opened", "stays", "rested"):  # the app waits for this
                there.touch()
        elif words[0] == "done":
            done = True
        else:
            failures += words[0] == "FAIL"
            print(said[1], flush=True)
    at = max(at, len(lines) - 1)
check("app one got to the end", done)
for id in APPS:
    if running(id):
        sim("ctl", APPS[id]["instance"], "quit")
for id in list(processes):
    try:
        processes[id].wait(8)
    except subprocess.TimeoutExpired:
        processes[id].kill()
board.stop()
sys.exit(1 if failures else 0)
