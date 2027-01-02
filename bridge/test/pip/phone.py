"""What capdroid does with apps that make themselves small: phone.py BUS LOG INSTANCE INSTANCE. There is no window; what it would be told is kept."""
import importlib.machinery
import importlib.util
import json
import os
import re
import sys
import tempfile
import threading
import time
import types
from pathlib import Path

bus, logs, one, two = Path(sys.argv[1]), Path(sys.argv[2]), *sys.argv[3:]
here = Path(__file__).resolve().parents[3]
loader = importlib.machinery.SourceFileLoader("capdroid", str(here / "capdroid"))
capdroid = importlib.util.module_from_spec(importlib.util.spec_from_loader("capdroid", loader))
loader.exec_module(capdroid)
failures = 0


def check(what, good, seen=""):
    global failures
    failures += not good
    print(f"{'pass' if good else 'FAIL'} capdroid: {what}" + f"  ({seen})" * (not good), flush=True)


class Said:
    """The window's reports."""
    def __init__(self):
        read, write = os.pipe()
        self.stdout, self.to = os.fdopen(read), os.fdopen(write, "w", buffering=1)


with tempfile.TemporaryDirectory(dir="/tmp") as folder:
    capdroid.HOME, capdroid.CONFIG = Path(folder), Path(folder) / "config.json"
    home = capdroid.Home(types.SimpleNamespace(profile=None, headless=True))
    home.bus, home.screen, told = bus, Said(), []
    home.tell = lambda **message: told.append(message)
    home.children = {one: object(), two: object()}
    home.front = one
    threading.Thread(target=home.pace.watch, daemon=True).start()
    threading.Thread(target=home.follow_life, daemon=True).start()
    threading.Thread(target=home.listen_to_screen, daemon=True).start()

    where = lambda instance: (bus / f"{instance}.life").read_text().split("\t")[0]
    report = lambda line: print(line, file=home.screen.to, flush=True)

    def until(first, second, seconds=6):
        end = time.time() + seconds
        while (where(one), where(two)) != (first, second) and time.time() < end:
            time.sleep(.05)
        time.sleep(.4)
        return (where(one), where(two)) == (first, second)

    def key(instance, letter):
        os.system(f"{os.environ['CAPDROID_ENGINE']} ctl {instance} input key {letter} >/dev/null")

    for instance in (one, two):
        check("the feature is there from the start", re.search("PIP *: Early true", (logs / f"{instance}.log").read_text(errors="replace")))
    states = lambda: (where(one), where(two), home.small, home.front, told)
    check("one app is in front", until("foreground", "background"), states())
    key(one, "B")
    check("it makes itself small, and the home screen comes", until("pip", "background") and home.front == capdroid.HOME_INSTANCE and home.small == one
          and [it for it in told if "pip" in it][-1]["pip"]["width"] == 324 and {"home": capdroid.HOME_INSTANCE} in told, states())
    report(f"front {two}")
    check("it stays over another app", until("pip", "foreground") and home.small == one, states())
    key(two, "C")
    time.sleep(.5)
    report(f"front {capdroid.HOME_INSTANCE}")
    check("the other one takes its place when the user leaves it", until("background", "pip") and home.small == two and [it for it in told if "pip" in it][-1]["pip"]["instance"] == two, states())
    report("screen off")
    check("off with the screen", until("background", "background") and home.small == two, states())
    report("screen on")
    check("and on", until("background", "pip"), states())
    report(f"pip press {two} 0")
    end = time.time() + 5
    while [it for it in told if "pip" in it][-1]["pip"]["height"] != 458 and time.time() < end:
        time.sleep(.05)
    check("its button works", [it for it in told if "pip" in it][-1]["pip"]["height"] == 458, told)
    report(f"front {two}")
    check("a click opens it", until("background", "foreground") and home.small is None and told[-1] == {"pipGone": True}, states())
    report(f"front {capdroid.HOME_INSTANCE}")
    until("background", "pip")
    report(f"pip close {two}")
    check("and it can be closed", until("background", "background") and home.small is None, states())
    home.stopping = True
sys.exit(bool(failures))
