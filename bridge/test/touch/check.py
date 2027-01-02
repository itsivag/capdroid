"""Checks the direct line between an app and the window: check.py BUS INSTANCE LOG. See src/dev/apkbox/bridge/Screen.java."""
import array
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
DOWN, MOVE, UP, CANCEL, SCROLL, NEXT = 0, 1, 2, 3, 4, 100


def check(what, good, seen=""):
    global failures
    failures += not good
    print(("pass " if good else "FAIL ") + what + f"  ({seen})" * (seen != ""), flush=True)


class Line:
    def __init__(self):
        self.socket = socket.socket(socket.AF_UNIX)
        self.socket.connect(f"{bus}/{instance}.screen")
        self.files = 0

    def touch(self, kind, x=0, y=0, v=0, h=0, age=0):
        self.socket.send(struct.pack("<iffffi", kind, x, y, v, h, age))

    def picture(self, wait=2, ready=True):
        self.socket.settimeout(wait)
        try:
            note = self.socket.recv(16, socket.MSG_WAITALL)
        except (socket.timeout, TimeoutError):
            return None
        self.width, self.height, start, flags = struct.unpack("<iiii", note)
        size = self.width * self.height * 4
        if flags & 1:
            file = array.array("i", self.socket.recvmsg(1, socket.CMSG_SPACE(4))[1][0][2])[0]
            self.memory = mmap.mmap(file, size * 2, prot=mmap.PROT_READ)
            os.close(file)
            self.files += 1
        self.pixels = self.memory[start:start + size]
        if ready:
            self.touch(NEXT)
        return time.perf_counter()

    def rest(self, wait=0.15):
        n = 0
        while self.picture(wait):
            n += 1
        return n

    def dark(self, y):
        """The middle of what is not white in this row."""
        row = self.pixels[y * self.width * 4 + 1:(y + 1) * self.width * 4:4]
        found = [x for x in range(30, self.width - 30) if row[x] < 100]
        return (found[0] + found[-1]) / 2 if found else -1


def ctl(command):
    s = socket.socket(socket.AF_UNIX)
    s.connect(str(Path(os.environ["DROIDSIM_ROOT"]) / "run" / instance / "control.sock"))
    s.sendall((command + "\n").encode())
    reply = s.makefile("rb")
    words = reply.readline().split()
    text = reply.read(int(words[1])).decode() if words[0] == b"OK" else ""
    s.close()
    return text


def drawn(key, how):
    """How many pictures the app draws in the two seconds after this key, and how many of them come to the display."""
    def shown(): return int(re.search(r"latches=(\d+)", ctl("gpu"))[1])
    before = shown()
    ctl("input key " + key)
    for _ in range(80):
        time.sleep(0.05)
        done = [re.search(how + r" drew (\d+)", each) for each in logged()]
        if any(done):
            return int(next(filter(None, done))[1]), shown() - before
    return 0, 0


def logged():
    return re.findall(r"TOUCH +: (.*)", open(log, errors="replace").read())


line = Line()
check("a picture comes by itself", line.picture() and (line.width, line.height) == (720, 1560), f"{line.width}x{line.height}")
line.rest()
check("none comes while nothing changes", line.rest(1.2) == 0)

times = []
for i in range(10):
    x, start = 200 + 300 * (i % 2), time.perf_counter()
    line.touch(DOWN, x, 800)
    while (at := line.picture()) and abs(line.dark(800) - x) > 4:
        pass
    times.append((at or start + 9) - start)
    line.touch(CANCEL, x, 800)
    line.rest(0.05)
check("a press shows soon", sorted(times)[5] < 0.06, f"{sorted(times)[5] * 1000:.0f} ms")

line.touch(DOWN, 100, 800)
start, sent, pictures = time.perf_counter(), 0, 0
while (now := time.perf_counter() - start) < 1:
    if now * 120 > sent:
        line.touch(MOVE, 100 + now * 400, 800)
        sent += 1
    pictures += bool(line.picture(0.002))
line.rest(0.1)
behind = abs(line.dark(800) - 500)
line.touch(UP, 500, 800)
line.rest()
check("a drag is smooth", pictures > 40, f"{pictures} pictures a second")
check("and ends under the finger", behind < 12, f"{behind:.0f} px off")

before = len(logged())
line.touch(DOWN, 300, 900)
time.sleep(0.7)
line.touch(UP, 300, 900)
time.sleep(0.2)
new = logged()[before:]
check("a long press is one", "held" in new, new)
before = len(logged())
line.touch(DOWN, 300, 900, age=80000)
line.touch(UP, 300, 900)
time.sleep(0.2)
since = re.search(r"since=(\d+)", " ".join(logged()[before + 1:]))
check("touches keep the time they had", since and 70 <= int(since[1]) <= 110, since and since[0])
line.touch(SCROLL, 300, 900, -1.5, 0.5)
time.sleep(0.2)
check("the wheel turns", "scroll -1.5 0.5" in logged()[-1], logged()[-1])
line.rest()

files = line.files
ctl("rotate 90")
time.sleep(0.5)
line.rest()
check("it turns", (line.width, line.height, line.files) == (1560, 720, files + 1), f"{line.width}x{line.height}, {line.files} files")
ctl("resize 800 1280")
time.sleep(0.5)
line.rest()
check("it changes size", {line.width, line.height} == {800, 1280}, f"{line.width}x{line.height}")
ctl("rotate 0")
ctl("resize 720 1560")
time.sleep(0.5)

for _ in range(6):  # the main thread and the one that turns the display once waited for each other here
    for command in ("rotate 90", "resize 800 1280", "rotate 0", "resize 720 1560"):
        ctl(command)
        time.sleep(0.1)
start = time.perf_counter()
ctl("dump-views")
check("turning quickly does not hang it", time.perf_counter() - start < 1, f"{time.perf_counter() - start:.1f} s")
time.sleep(0.3)
line.rest()

other = Line()
check("two can look at once", other.picture() and line.rest() >= 0 and other.width == 720)
other.touch(DOWN, 250, 700)
other.socket.close()
line.touch(DOWN, 400, 700)
line.touch(UP, 400, 700)
line.rest()
check("one that leaves in the middle does no harm", abs(line.dark(700) - 400) < 4, line.dark(700))
n, shown = drawn("W", "work")
check("no picture gets lost when the app needs a while for each", n > 160 and shown > 0.93 * n, f"{shown} of {n} in 2 seconds, at 120 Hz")
n, shown = drawn("F", "fast")
check("an app that draws without a pause gets no more on the display than it shows", 200 < shown < 280, f"{shown} of {n} in 2 seconds, at 120 Hz")
line.socket.close()
time.sleep(0.3)
line = Line()
check("and it can come back", line.picture() and line.width == 720)
check("no trouble in the app's log", not re.search(r"apkbox-bridge: .*(ended|failed)|FATAL|JNI DETECTED", open(log, errors="replace").read()))
sys.exit(failures > 0)
