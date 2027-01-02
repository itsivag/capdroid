"""Checks the bars and the volume keys: check.py BUS INSTANCE LOG SDK NAVIGATION. See src/dev/apkbox/bridge/Bars.java."""
import array
import mmap
import os
from pathlib import Path
import re
import socket
import struct
import sys
import threading
import time

bus, instance, log, sdk, navigation = sys.argv[1:]
KNOWN, NO_STATUS, NO_NAVIGATION, DARK_STATUS, DARK_BUTTONS, BY_SWIPE = 4, 8, 16, 32, 64, 128
NAV = 42 if navigation == "gestures" else 84
failures = 0


def check(what, good, seen=""):
    global failures
    failures += not good
    print(f"{'pass' if good else 'FAIL'} {sdk} {navigation}: {what}" + f"  ({seen})" * (not good), flush=True)


class Line(threading.Thread):
    """Plays the window."""
    def __init__(self):
        super().__init__(daemon=True)
        self.socket = socket.socket(socket.AF_UNIX)
        self.socket.connect(f"{bus}/{instance}.screen")
        self.volume, self.flags, self.pixels = [], 0, b""
        self.start()

    def tell(self, kind, x=0):
        self.socket.send(struct.pack("<iffffi", kind, x, 0, 0, 0, 0))

    def run(self):
        while note := self.socket.recv(16, socket.MSG_WAITALL):
            a, b, c, flags = struct.unpack("<iiii", note)
            if a == 0:
                self.volume.append((b >> 16, b & 0xffff, c))
                continue
            size = a * b * 4
            if flags & 1:
                file = array.array("i", self.socket.recvmsg(1, socket.CMSG_SPACE(4))[1][0][2])[0]
                memory = mmap.mmap(file, size * 2, prot=mmap.PROT_READ)
                os.close(file)
            self.pixels, self.width, self.height, self.flags = memory[c:c + size], a, b, flags
            self.tell(100)

    def pixel(self, y):
        p = self.pixels[(y * self.width + self.width // 2) * 4:][:3]
        return tuple(p if self.flags & 2 else reversed(p))


def control(command):
    with socket.socket(socket.AF_UNIX) as s:
        s.settimeout(8)
        s.connect(str(Path(os.environ["DROIDSIM_ROOT"]) / "run" / instance / "control.sock"))
        s.sendall((command + "\n").encode())
        s.recv(100)


def last(start, after):
    with open(log, "rb") as f:
        f.seek(after)
        text = f.read().decode(errors="replace")
    line = [l for l in text.splitlines() if start in l and "BARS" in l][-1]
    return dict(re.findall(r"(\w+)=(\S+)", line))


def step(letter):
    before = os.path.getsize(log)
    control(f"input key {letter}")
    for _ in range(40):
        time.sleep(.1)
        try:
            return last(f"after {letter} ", before)
        except IndexError:
            pass
    return {}


line = Line()
time.sleep(1)
top, bottom = "0,63,0,0", f"0,0,0,{NAV}"
on, off = f"{top} {bottom}", "0,0,0,0 0,0,0,0"
bars = lambda at: f"{at.get('status')} {at.get('navigation')}"
has = lambda *flags: line.flags & (NO_STATUS | NO_NAVIGATION | DARK_STATUS | DARK_BUTTONS | BY_SWIPE) == sum(flags)
GREEN, RED, BLUE, BLACK = (0, 200, 0), (255, 0, 0), (0, 0, 255), (0, 0, 0)
near = lambda a, b: all(abs(x - y) < 12 for x, y in zip(a, b))

at = step("Z")
check("insets of the bars", bars(at) == on, at)
check("insets for gestures", at["tappable"] == ("0,63,0,0" if NAV == 42 else "0,63,0,84") and at["gestures"] == ("53,63,53,56" if NAV == 42 else "0,63,0,84")
      and at["mandatory"] == ("0,63,0,56" if NAV == 42 else "0,63,0,84"), at)
if sdk == "36":
    check("the app draws behind the bars", at["content"] == f"0,{line.height}" and near(line.pixel(20), GREEN) and near(line.pixel(line.height - 6), GREEN) == (NAV == 42),
          (at, line.pixel(20), line.pixel(line.height - 6)))
else:
    check("the app stays between the bars", at["content"] == f"63,{line.height - NAV}", at)
at = step("A")
check("dark icons on light bars", has(DARK_STATUS, DARK_BUTTONS), line.flags)
step("B")
check("light icons again", has(DARK_BUTTONS), line.flags)
at = step("C")
check("the app hides the status bar", bars(at) == f"0,0,0,0 {bottom}" and at["visible"] == "false,true" and at["always"] == f"0,63,0,{NAV}" and has(DARK_BUTTONS, NO_STATUS), (at, line.flags))
if sdk != "36":
    check("and has its place", at["content"] == f"0,{line.height - NAV}" and near(line.pixel(20), GREEN), (at, line.pixel(20)))
line.tell(101, 1)
time.sleep(1)
check("a swipe brings it back", bars(step("Z")) == on and has(DARK_BUTTONS), line.flags)
step("C")
at = step("D")
check("the app brings it back", bars(at) == on and has(DARK_BUTTONS), (at, line.flags))
at = step("I")
check("full screen the old way", bars(at) == off and has(DARK_BUTTONS, NO_STATUS, NO_NAVIGATION, BY_SWIPE), (at, line.flags))
at = step("J")
check("and back", bars(at) == on and not line.flags & (NO_STATUS | NO_NAVIGATION), (at, line.flags))
at = step("E")
check("the app hides both", bars(at) == off and has(DARK_BUTTONS, NO_STATUS, NO_NAVIGATION, BY_SWIPE), (at, line.flags))
step("F")
step("D")
line.tell(101, 2)
time.sleep(1)
check("a swipe brings the navigation bar back", bars(step("Z")) == on, line.flags)
step("C")
step("G")
check("a dialog brings the bars back, dimmed with light icons", has(), line.flags)
at = step("H")
check("without the dialog, all is as before", bars(at) == f"0,0,0,0 {bottom}" and has(DARK_STATUS, DARK_BUTTONS, NO_STATUS), (at, line.flags))
step("D")
at = step("K")
check("the flag for full screen", bars(at) == f"0,0,0,0 {bottom}" and line.flags & NO_STATUS, (at, line.flags))
at = step("L")
check("and back", bars(at) == on and not line.flags & NO_STATUS, (at, line.flags))
step("M")
seen = line.pixel(20), line.pixel(line.height - 6)
if sdk == "36":
    check("colours for the bars are ignored", near(seen[0], GREEN) and not near(seen[1], BLUE), seen)
else:
    check("the bars have the app's colours", near(seen[0], RED) and near(seen[1], BLUE), seen)
    at = step("P")
    # Android puts a light or dark film behind buttons that would be hard to see otherwise.
    seen = line.pixel(20), line.pixel(line.height - 6)
    check("edge to edge in an older app", at["content"] == f"0,{line.height}" and near(seen[0], GREEN) and near(seen[1], GREEN) == (NAV == 42), (at, seen))

control("rotate 90")
time.sleep(1.5)
at = step("Z")
# Three buttons stay at the end of the phone where they are when it stands.
check("turned", bars(at) == (on if NAV == 42 else f"{top} 0,0,{NAV},0") and line.width > line.height, at)
control("rotate 0")
time.sleep(1.5)

line.volume.clear()
control("input key VOLUME_DOWN")
time.sleep(.4)
first = line.volume[:]
control("input key VOLUME_DOWN")
time.sleep(.4)
check("volume keys", len(first) == 1 and len(line.volume) == 2 and first[0][0] == 3 and line.volume[1][1] == first[0][1] - 1 and first[0][2] == 15, line.volume)
line.volume.clear()
step("N")
control("input key VOLUME_UP")
time.sleep(.4)
check("an app that takes the volume key", not line.volume and "the app has the volume key" in open(log, errors="replace").read(), line.volume)
step("O")
step("Q")
check("an app that shows the volume", len(line.volume) == 1 and line.volume[0][2] == 15, line.volume)
text = open(log, errors="replace").read()
check("nothing went wrong", not re.search(r"FATAL EXCEPTION|apkbox-bridge.*(do not follow|was not told|shows? nothing|is not shown|line to the window ended)", text))
sys.exit(bool(failures))
