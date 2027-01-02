"""Takes an app through picture-in-picture: check.py BUS INSTANCE LOG. See src/dev/apkbox/bridge/Pip.java."""
import array
import json
import mmap
import os
from pathlib import Path
import re
import socket
import struct
import sys
import time

bus, instance, log = sys.argv[1:]
failures = 0
seen = os.path.getsize(log)


def check(what, good, now=""):
    global failures
    failures += not good
    print(f"{'pass' if good else 'FAIL'} {what}" + f"  ({now})" * (not good), flush=True)


def control(command):
    with socket.socket(socket.AF_UNIX) as s:
        s.settimeout(8)
        s.connect(str(Path(os.environ["DROIDSIM_ROOT"]) / "run" / instance / "control.sock"))
        s.sendall((command + "\n").encode())
        return s.recv(4000).decode(errors="replace")


def frame():
    """The size and the middle of what the app draws, as the window gets it."""
    with socket.socket(socket.AF_UNIX) as s:
        s.settimeout(8)
        s.connect(f"{bus}/{instance}.screen")
        while True:
            width, height, start, flags = struct.unpack("<iiii", s.recv(16, socket.MSG_WAITALL))
            if width > 0:
                break
            s.recv(16 * height if width == -1 else 0, socket.MSG_WAITALL)
        file = array.array("i", s.recvmsg(1, socket.CMSG_SPACE(4))[1][0][2])[0]
        with mmap.mmap(file, os.fstat(file).st_size or width * height * 8, prot=mmap.PROT_READ) as memory:
            at = start + (height // 2 * width + width // 2) * 4
            middle = tuple(memory[at:at + 3])
        os.close(file)
        return width, height, middle


def ask(*words):
    """As capdroid does. Waits for the answer."""
    text = "\t".join(words).encode()
    with socket.socket(socket.AF_UNIX) as s:
        s.settimeout(15)
        s.connect(f"{bus}/{instance}.tray")
        s.sendall(struct.pack(">I", len(text)) + text)
        return s.recv(1)


def said(wait=.8):
    """What the app said since the last time."""
    global seen
    time.sleep(wait)
    with open(log, "rb") as f:
        f.seek(seen)
        text = f.read()
    seen += len(text)
    return re.findall(r"PIP *: (.*)", text.decode(errors="replace"))


def key(letter, wait=.8):
    control(f"input key {letter}")
    return said(wait)


def where():
    return open(f"{bus}/{instance}.life").read().split("\t")[:2]


def picture():
    try:
        return json.load(open(f"{bus}/{instance}.pip"))
    except FileNotFoundError:
        return None


def display():
    text = control("display")
    return tuple(int(re.search(rf'"{side}": *(\d+)', text)[1]) for side in ("width", "height"))


IN = ["Main pause", "Main moving true", "Main view 324x324", "Main mode true true 185x185 bars 0", "Main moving false"]
check("the feature is there from the start", re.search("PIP *: Early true", open(log).read()))
check("the feature is there", "Main feature true true" in key("A"))
now = key("B", 1.5)
check("enters when asked: paused, small, not stopped", sorted(now) == sorted(["Main entered true", *IN]) and now[0] == "Main entered true" and now.index("Main pause") < now.index(IN[3]), now)
check("capdroid hears of it", where() == ["pip", "itself"] and picture() == {"width": 324, "height": 324, "actions": []} and display() == (324, 324), (where(), picture(), display()))
check("and it draws at that size", frame() == (324, 324, (0, 200, 0)), frame())
ask("foreground")
now = said()
check("expands: the mode ends, then it resumes", [it for it in now if "view" not in it] == ["Main mode false false 411x891 bars 63", "Main resume 411x891"] and "Main view 720x1560" in now, now)
check("and has its display back", where() == ["foreground", "asked"] and picture() is None and display() == (720, 1560), (where(), display()))
check("a shape that is too extreme is refused", key("F") == ["Main refused"])

key("C")
ask("background", "0")
now = said()
check("does not enter by itself if the user did not leave", now == ["Main pause", "Main stop"] and where()[0] == "background", now)
ask("foreground")
said()
ask("background", "1")
now = said()
check("enters by itself when the user leaves", now[:2] == ["Main leave", "Main pause"] and any(it.startswith("Main mode true") for it in now) and "Main stop" not in now and where()[0] == "pip", now)
its = picture()
check("with its shape and its button", its and abs(its["width"] / its["height"] - 16 / 9) < .02 and [it["title"] for it in its["actions"]] == ["Play"] and len(its["actions"][0]["icon"]) > 100, its)
ask("press", "0")
now = said(1.2)
its = picture()
check("the button works, and the app changes its shape", "Main pressed" in now and not any("mode" in it for it in now) and its and abs(its["height"] / its["width"] - 2) < .02 and its["actions"] == [] and where() == ["pip", "changed"] and display() == (its["width"], its["height"]), (now, its, where()))
ask("background", "0")
now = said()
check("closed: it stops, then the mode ends", now[0] == "Main stop" and any(it.startswith("Main mode false") for it in now) and "Main resume" not in " ".join(now) and where() == ["background", "closed"] and picture() is None, (now, where()))
ask("pip")
now = said(1)
check("the screen was off: small again, without a resume that lasts", now[:2] == ["Main restart", "Main start"] and any(it.startswith("Main mode true") for it in now) and where()[0] == "pip" and now[-1] != "Main stop", (now, where()))
ask("foreground")
now = said()
check("and expands", "Main resume 411x891" in now and display() == (720, 1560), now)

ask("background", "1")
said()
control("resize 1260 2014")
ask("foreground")
now = said()
check("another phone's size meanwhile stays", display() == (1260, 2014) and "Main mode false false 720x1150 bars 63" in now, (display(), now))
control("resize 720 1560")
said()

key("D")
ask("background", "1")
now = said()
check("enters from onUserLeaveHint", now[:2] == ["Main leave", "Main entered true"] and any(it.startswith("Main mode true") for it in now) and "Main stop" not in now and where()[0] == "pip", now)
ask("foreground")
said()
key("E")

now = key("I", 4)
check("another activity of the app opens large", any(it == "Never resume 411x891" for it in now) and "Main stop" in now and where()[0] == "foreground" and display() == (720, 1560), (now, where(), display()))
now = key("K")
check("an activity that does not support it", now == ["Never unsupported"], now)
control("back")
said()
now = key("G")
check("another one", "Again resume 411x891" in now, now)
now = key("B", 1.5)
check("one that starts anew for a new size", "Again entered true" in now and "Again create true" in now and "Again view 324x324" in now and where()[0] == "pip" and now.count("Again destroy") == 1, now)
ask("foreground")
now = said(1.2)
check("and again", now and "Again create false" in now and now[-1] in ("Again resume 411x891", "Again view 720x1560"), now)
control("back")
said()
now = key("J", 4)
check("it may finish there", "Main destroy" in now and where() == ["background", "finished"] and picture() is None and display() == (720, 1560), (now, where(), display()))
text = open(log, errors="replace").read()
check("nothing went wrong", not re.search(r"FATAL EXCEPTION|apkbox-bridge.*(did not change|cannot|do not follow)", text))
sys.exit(bool(failures))
