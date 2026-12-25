"""Ends phones in several ways and looks at what stays: check.py FOLDER ROOT"""
import json, os, signal, subprocess, sys, time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

B, ROOT = Path(sys.argv[1]), Path(sys.argv[2]).resolve()
TERM, HUP, INT = signal.SIGTERM, signal.SIGHUP, signal.SIGINT
WAYS = {    # name: whether it is up by then or how many seconds it had, the signals, and how it ends
    "kill": (True, [TERM], 143),
    "the terminal closes": (True, [HUP], 129),
    "Ctrl-C": (True, [INT], 130),
    "kill twice": (True, [TERM, TERM], 143),
    "kill while it starts": (0.7, [TERM], 143),
}


def until(what, seconds):
    end = time.monotonic() + seconds
    while not (found := what()) and time.monotonic() < end:
        time.sleep(0.1)
    return found


def left(home):
    """The processes that have to do with this phone: all of them have its folder in their command, or are in a group with one that has."""
    rows = [line.split(None, 2) for line in subprocess.run(["ps", "-axo", "pid=,pgid=,command="], capture_output=True, text=True).stdout.splitlines()]
    groups = {group for _, group, command in rows if str(home) in command} | seen.get(home, set())
    seen[home] = groups
    return [f"{pid} {command[:150]}" for pid, group, command in rows if group in groups]


seen = {}


def try_out(number, name):
    when, signals, code = WAYS[name]
    home = B / str(number)
    (home / ".apkbox").mkdir(parents=True)
    (home / ".android").symlink_to(Path.home() / ".android")
    (home / ".apkbox/config.json").write_text(json.dumps({"microg": False, "browser": False, "gallery": False, "camera": "off", "volume": 0}))
    env = {k: v for k, v in os.environ.items() if not k.startswith(("APKBOX_", "DROIDSIM_"))}
    env.update(HOME=str(home), CFFIXED_USER_HOME=str(home), ANDROID_ADB_SERVER_PORT="1")    # nobody is there: it must not come up in the Mac's adb
    env.setdefault("APKBOX_ANDROID", subprocess.run(["which", "android"], capture_output=True, text=True).stdout.strip())
    # A shell may have told what it starts in the background to ignore Ctrl-C
    set_anew = "import os, signal, sys; [signal.signal(n, signal.SIG_DFL) for n in (1, 2, 15)]; os.execv(sys.argv[1], sys.argv[1:])"
    out = open(home / "out", "w")
    phone = subprocess.Popen([sys.executable, "-c", set_anew, sys.executable, "-B", str(ROOT / "capdroid"), "home", "--headless"], env=env,
                             stdin=subprocess.DEVNULL, stdout=out, stderr=out, start_new_session=True)
    if when is True:
        ready = until(lambda: "adb device" in (home / "out").read_text(), 60)
        time.sleep(1)
    else:
        time.sleep(when)
        ready = True
    before = len(left(home))
    for each in signals:
        phone.send_signal(each)
        time.sleep(0.3)
    try:
        got = phone.wait(40)
    except subprocess.TimeoutExpired:
        got = "still there"
    clean = until(lambda: not left(home), 5)
    rest = left(home)
    for line in rest:       # do not leave them behind for the next test
        os.kill(int(line.split()[0]), signal.SIGKILL)
    return name, ready, before, got == code, bool(clean), f"it ended with {got}, left: {rest}\n{(home / 'out').read_text()[-800:]}"


failed = 0
with ThreadPoolExecutor(len(WAYS)) as pool:
    for name, ready, before, code, clean, note in pool.map(lambda each: try_out(*each), enumerate(WAYS)):
        good = ready and before and code and clean
        failed += not good
        print("ok   " if good else "FAIL ", f"{name}: nothing is left of {before} processes", "" if good else f"\n        {note}", flush=True)
sys.exit(bool(failed))
