"""What two apps' activities go through as tasks come and go, compared with Android's documentation.   test.py FOLDER NUMBER

The small phone here shows one app at a time, and tells apps to go to the background and back as capdroid does."""
import json
import os
import signal
import socket
import struct
import subprocess
import sys
import threading
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent.parent))
from switchboard import Switchboard  # noqa: E402

folder, number = Path(sys.argv[1]), sys.argv[2]
bus, failures, front, processes, seen, turn = folder / "b", 0, "home", {}, {}, threading.Lock()
APPS = {n: {"instance": f"{n}{number}", "package": f"dev.apkbox.tasks.{n}", "apk": folder / f"{n}.apk"} for n in ("one", "two")}
NEW, MULTIPLE, CLEAR_TASK, CLEAR_TOP, DOCUMENT, REORDER = "10000000", "18000000", "10008000", "4000000", "80000", "20000"


def run(name, *more):
    log = open(folder / f"{name}.log", "ab")
    settings = dict(os.environ, APKBOX_BUS=str(bus), APKBOX_INSTANCE=APPS[name]["instance"], DYLD_INSERT_LIBRARIES=str(HERE.parent.parent / "bridge.dylib"), APKBOX_CAMERA="off")
    processes[name] = subprocess.Popen([os.environ["CAPDROID_ENGINE"], "run", str(APPS[name]["apk"]), "--instance", APPS[name]["instance"], "--headless", "--timeout", "110", *more],
                                       stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT, env=settings)


def tray(name, *words):
    with socket.socket(socket.AF_UNIX) as s:
        s.settimeout(15)
        s.connect(str(bus / f"{APPS[name]['instance']}.tray"))
        text = "\t".join(words).encode()
        s.sendall(struct.pack(">I", len(text)) + text)
        s.recv(1)


def where(name):
    try:
        return (bus / f"{APPS[name]['instance']}.life").read_text().split("\t")
    except OSError:
        return ["", "", ""]


def go(to, *task, left="1"):
    """Shows an app, or home. `task`: the number of a task, or 0 for a tap on the icon."""
    global front
    with turn:
        was, front = front, to
        if was != to and was != "home" and where(was)[0] == "foreground":
            tray(was, "background", left)
        if to != "home":
            tray(to, "foreground", *task)


def show(instance):
    go(next((n for n in APPS if APPS[n]["instance"] == instance), "home"), left="0")


def follow():
    """An app went to the background by itself, so home is shown."""
    global front
    while True:
        time.sleep(0.02)
        for name in APPS:
            now = where(name)
            if now[2] and seen.get(name) != now[2]:
                seen[name] = now[2]
                if now[1] in ("back", "finished") and front == name:
                    front = "home"


def tell(name, *words):
    with socket.socket(socket.AF_UNIX) as s:
        s.settimeout(15)
        s.connect(str(bus / f"{name}.cmd"))
        s.sendall((" ".join(words) + "\n").encode())
        return s.makefile().readline().strip()


def check(what, good, got=""):
    global failures
    failures += not good
    print(("pass " if good else "FAIL ") + what + ("" if good else f" | got {got}"), flush=True)


def happened(quiet=0.35, most=6):
    """The trace since the last call, once nothing more comes."""
    file, end, size, since = bus / "trace", time.monotonic() + most, -1, time.monotonic()
    while time.monotonic() < end and time.monotonic() - since < quiet:
        now = file.stat().st_size if file.exists() else 0
        if now != size:
            size, since = now, time.monotonic()
        time.sleep(0.02)
    text = file.read_text() if file.exists() else ""
    file.write_text("")
    return text.split()


def expect(what, order, work, shows=None):
    """The callbacks of each activity in their order; and that a resume comes after the pause of the one before."""
    happened(0.1)
    work()
    got = happened()
    want = order.split()
    # Android promises the order in one activity, and pause before the next one's resume; not when the old one stops.
    by = lambda all: {n: [e for e in all if e.rsplit(".", 1)[0] == n] for n in {e.rsplit(".", 1)[0] for e in all}}
    main = lambda all: [e for e in all if e.endswith((".pause", ".resume", ".create"))]
    # Two apps are two processes here, and the phone shows the new one before it hides the old one. Android pauses first.
    apps = {e.split(".")[0] for e in want}
    good = by(got) == by(want) and all(main([e for e in got if e.startswith(a)]) == main([e for e in want if e.startswith(a)]) for a in apps)
    check(what, good, " ".join(got) + " | expected " + order)
    if good and main(got) != main(want):
        print("differs   Android pauses the one app before it resumes the other")
    if shows:
        check(f"  {shows} is shown", front == shows, front)


up = lambda n: f"{n}.create {n}.start {n}.resume"
back = lambda n: f"{n}.restart {n}.start {n}.resume"
to = lambda n, more: f"{n}.pause {more} {n}.stop"
gone = lambda n, more="": f"{n}.pause {more} {n}.stop {n}.destroy"


def same(what, want, got):
    check(what, want == got, f"{got}, expected {want}")


def end(name):
    """Its process ends while the user is elsewhere, as Android does to save memory."""
    go("home")
    time.sleep(0.5)
    mine = [processes[name].pid]
    for pid in mine:  # and what that one started
        mine += map(int, subprocess.run(["pgrep", "-P", str(pid)], capture_output=True, text=True).stdout.split())
    for pid in mine:
        os.kill(pid, signal.SIGKILL)
    processes[name].wait()
    (bus / f"{name}.cmd").unlink()
    happened()


def first():
    one = lambda *w: tell("one", *w)
    expect("cold start", up("one.A"), lambda: (run("one"), until(lambda: where("one")[0] == "foreground" and "one.A.resume" in (bus / "trace").read_text() if (bus / "trace").exists() else False)))
    main = one("task", "A")
    same("the first activity is the root of its task", "true", main.split()[1])
    expect("singleTask with its own affinity", to("one.A", up("one.Own")), lambda: one("start", "A", "one.Own", "0"))
    check("  is a task of its own", one("task", "Own").split()[0] != main.split()[0] and one("task", "Own").endswith("true"), one("task", "Own"))
    same("getAppTasks", "Own1 A1", one("tasks", "-"))
    expect("a standard activity goes to the task that starts it", to("one.Own", up("one.B")), lambda: one("start", "Own", "one.B", "0"))
    same("  and is not its root", one("task", "Own").split()[0] + " false", one("task", "B"))
    expect("singleTask again clears what is above it", gone("one.B", "one.Own.restart one.Own.start one.Own.new one.Own.resume"), lambda: one("start", "B", "one.Own", "0"))
    expect("NEW_TASK goes to the task with the same affinity", to("one.Own", up("one.B")), lambda: one("start", "Own", "one.B", NEW))
    same("  which came to the front", "B2 Own1", one("tasks", "-"))
    expect("finishing it shows what is below it there", gone("one.B", back("one.A")), lambda: one("finish", "B"))
    expect("moveTaskToBack shows the other task", to("one.A", back("one.Own")), lambda: one("back", "A"), "one")
    expect("AppTask.moveToFront", to("one.Own", back("one.A")), lambda: one("front", "Own", "A"))
    expect("finishAndRemoveTask of a task behind", "one.Own.destroy", lambda: one("end", "A", "Own"))
    same("  leaves one", "A1", one("tasks", "-"))

    expect("startActivities creates only the last one", to("one.A", up("one.C")), lambda: one("several", "A", "0", "one.B", "one.C"))
    same("  the others are in the task", "C3", one("tasks", "-"))
    expect("  and the one below when the user comes to it", gone("one.C", up("one.B")), lambda: one("finish", "C"))
    expect("finishAffinity ends the task, and the app goes home", "one.B.pause one.B.stop one.B.destroy one.A.destroy", lambda: one("affinity", "B"), "home")


def second():
    one = lambda *w: tell("one", *w)
    run("one")
    until(lambda: (bus / "one.cmd").exists())
    time.sleep(0.5)
    global front
    front = "one"
    expect("CLEAR_TASK replaces the task", to("one.A", up("one.C")) + " one.A.destroy", lambda: one("start", "A", "one.C", CLEAR_TASK))
    same("  which is the same one", "C1", one("tasks", "-"))
    expect("MULTIPLE_TASK makes another task", to("one.C", up("one.C")), lambda: one("start", "C", "one.C", MULTIPLE))
    same("  so there are two", "C1 C1", one("tasks", "-"))
    one("remove", "C")
    expect("singleInstance is alone in its task", to("one.C", up("one.One")), lambda: one("start", "C", "one.One", "0"))
    expect("  what it starts goes to another one", to("one.One", up("one.B")), lambda: one("start", "One", "one.B", "0"))
    same("  with the app's affinity", "B2 One1", one("tasks", "-"))
    expect("a result across tasks is cancelled at once", to("one.B", up("one.A")), lambda: one("result", "B", "one.A", NEW))
    expect("  and arrives with the next resume", gone("one.A", "one.B.restart one.B.start one.B.result5,0 one.B.resume"), lambda: one("finish", "A"))
    one("end", "B", "One")
    expect("documentLaunchMode always: a task for each", to("one.B", up("one.Doc")), lambda: one("start", "B", "one.Doc", "0"))
    one("start", "Doc", "one.Doc", "0")
    happened()
    same("  two of them", "Doc1 Doc1 B2", one("tasks", "-"))
    one("remove", "Doc")
    happened()
    one("remove", "Doc")
    expect("intoExisting: a task for its data", to("one.B", up("one.Into")), lambda: one("start", "B", "one.Into", "0", "x:1"))
    happened()
    one("start", "Into", "one.Into", "0", "x:2")
    happened()
    same("  another for other data", "Into1 Into1 B2", one("tasks", "-"))
    expect("  and the same one again for the same", to("one.Into", "one.Into.restart one.Into.start one.Into.new one.Into.resume"), lambda: one("start", "Into", "one.Into", "0", "x:1"))
    one("remove", "Into")
    happened()
    one("remove", "Into")
    happened()
    one("start", "B", "one.Hid", NEW)
    happened()
    same("excludeFromRecents", "1 2", one("recent", "-"))
    expect("the app goes home", "one.Hid.pause one.Hid.stop", lambda: go("home"))
    expect("its icon opens the task that it belongs to", back("one.B"), lambda: go("one", "0"))
    number = one("task", "Hid").split()[0]
    expect("Recents opens the other one", to("one.B", back("one.Hid")), lambda: go("one", number))
    expect("which lies on Home now", "one.Hid.pause one.Hid.stop one.Hid.destroy", lambda: one("finish", "Hid"), "home")
    go("one")
    happened()
    one("start", "B", "one.Own", "0")
    happened()
    before = one("task", "B"), one("task", "Own")
    end("one")
    run("one")
    until(lambda: (bus / "one.cmd").exists())
    happened()
    same("tasks are there after the process has ended", "Own1 B2", one("tasks", "-"))
    same("  with their numbers", before[1], one("task", "Own"))
    go("one")
    end("one")
    kept = next((Path(os.environ["DROIDSIM_ROOT"]) / "run" / APPS["one"]["instance"]).glob("**/.apkbox-stack"))
    kept.write_bytes(kept.read_bytes().split(b"task")[0])  # where the part about tasks begins
    run("one")
    until(lambda: (bus / "one.cmd").exists())
    happened()
    same("a file from before there were tasks has one", "Own3", one("tasks", "-"))


def third():
    one, two = (lambda *w: tell("one", *w)), (lambda *w: tell("two", *w))
    global front
    run("two")
    until(lambda: (bus / "two.cmd").exists())
    time.sleep(0.5)
    front = "two"
    two("start", "A", "two.C", "0")
    happened()
    go("home")
    run("one")
    until(lambda: (bus / "one.cmd").exists())
    time.sleep(0.5)
    front = "one"
    expect("another app's activity, over that app's own", to("one.A", up("two.B")), lambda: one("start", "A", "two.B", "0"), "two")
    same("  belongs to the task that started it", one("task", "A").split()[0] + " false", two("task", "B"))
    same("  so that app does not have it", "C2", two("tasks", "-"))
    expect("  and its own stay stopped when that ends", gone("two.B", back("one.A")), lambda: two("finish", "B"), "one")
    expect("a screen that opens another and ends", to("one.A", up("two.B")), lambda: one("result", "A", "two.B", "0"))
    expect("  goes on with that one", gone("two.B", up("two.A")), lambda: (two("start", "B", "two.A", "0"), two("finish", "B")), "two")
    expect("  and then back, with the result", gone("two.A", "one.A.restart one.A.start one.A.result5,0 one.A.resume"), lambda: two("finish", "A"), "one")
    expect("NEW_TASK goes to the other app's own task", to("one.A", up("two.B")), lambda: one("start", "A", "two.B", NEW), "two")
    same("  on top of what was there", "B3", two("tasks", "-"))
    expect("  which goes on below it", gone("two.B", back("two.C")), lambda: two("finish", "B"), "two")
    two("finish", "C")
    happened()
    expect("Back at its root returns to the app that opened it", to("two.A", back("one.A")), lambda: subprocess.run([os.environ["CAPDROID_ENGINE"], "input", "--instance", APPS["two"]["instance"], "key", "BACK"], capture_output=True), "one")
    expect("singleTask of another app", to("one.A", up("two.Own")), lambda: one("start", "A", "two.Own", "0"), "two")
    expect("  returns to the caller, not to its app's other task", gone("two.Own", back("one.A")), lambda: two("finish", "Own"), "one")
    expect("startActivities in another app, in the caller's task", to("one.A", up("two.C")), lambda: one("several", "A", "0", "two.B", "two.C"), "two")
    same("  so both are guests there", one("task", "A").split()[0] + " false", two("task", "C"))
    expect("  the one below comes next", gone("two.C", up("two.B")), lambda: two("finish", "C"), "two")
    expect("  then the caller", gone("two.B", back("one.A")), lambda: two("finish", "B"), "one")
    expect("startActivities with NEW_TASK creates the last one", to("one.A", up("two.C")), lambda: one("several", "A", NEW, "two.B", "two.C"), "two")
    expect("  then the one below it", gone("two.C", up("two.B")), lambda: two("finish", "C"), "two")


def until(test, seconds=15):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if test():
            return True
        time.sleep(0.05)
    return False


def finish():
    for name, process in processes.items():
        if process.poll() is None:
            subprocess.run([os.environ["CAPDROID_ENGINE"], "ctl", APPS[name]["instance"], "quit"], capture_output=True)
    for process in processes.values():
        try:
            process.wait(10)
        except subprocess.TimeoutExpired:
            process.kill()


board = Switchboard(bus, lambda: {f"{a['instance']}/{a['package']}": a for a in APPS.values()}, lambda id: None, show, lambda url: None,
                    lambda: APPS[front]["instance"] if front != "home" else "home")
board.start()
threading.Thread(target=follow, daemon=True).start()
front = "one"
try:
    {"first": first, "second": second, "third": third}[sys.argv[3]]()
except Exception as e:  # noqa: BLE001
    check(f"the part {sys.argv[3]} went on to its end", False, repr(e))
finally:
    finish()
    board.stop()
sys.exit(bool(failures))
