"""Checks what an app is told of the edges of the screen: check.py BUS INSTANCE LOG SDK NAVIGATION. See src/dev/apkbox/bridge/{Cutout,Exclusion,Bars}.java."""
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
        self.kept, self.flags, self.pixels, self.width = None, 0, b"", 0
        self.start()

    def run(self):
        while note := self.socket.recv(16, socket.MSG_WAITALL):
            a, b, c, flags = struct.unpack("<iiii", note)
            if a == -1:
                self.kept = [struct.unpack("<iiii", self.socket.recv(16, socket.MSG_WAITALL)) for _ in range(b)]
            elif a > 0:
                self.flags = flags
                if flags & 1:
                    file = array.array("i", self.socket.recvmsg(1, socket.CMSG_SPACE(4))[1][0][2])[0]
                    memory = mmap.mmap(file, a * b * 8, prot=mmap.PROT_READ)
                    os.close(file)
                self.pixels, self.width = memory[c:c + a * b * 4], a
                self.socket.send(struct.pack("<iffffi", 100, 0, 0, 0, 0, 0))


    def pixel(self, x, y):
        return tuple(self.pixels[(y * self.width + x) * 4:][:3])


def ask(path, message, size=100):
    with socket.socket(socket.AF_UNIX) as s:
        s.settimeout(8)
        s.connect(path)
        s.sendall(message)
        return s.recv(size)


def control(command):
    ask(str(Path(os.environ["DROIDSIM_ROOT"]) / "run" / instance / "control.sock"), (command + "\n").encode())


def step(letter):
    before = os.path.getsize(log)
    control(f"input key {letter}")
    for _ in range(40):
        time.sleep(.1)
        with open(log, "rb") as f:
            f.seek(before)
            lines = [l for l in f.read().decode(errors="replace").splitlines() if "EDGES" in l and f"after {letter} " in l]
        if lines:
            return dict(re.findall(r"(\w+)=(\S+)", lines[-1]))
    return {}


def turn(degrees):
    control(f"rotate {degrees}")
    time.sleep(1.2)


def holes(text):
    with open(f"{bus}/holes", "w") as f:
        f.write(text)
    word = b"holes"
    ask(f"{bus}/{instance}.tray", struct.pack(">I", len(word)) + word)
    time.sleep(1)


NO = "0,0,0,0"
gestures = navigation == "gestures"
new = sdk == "36"   # draws from edge to edge, whatever it says about the hole
up = f"0,56,0,0/{NO}/340,0,380,56/{NO}/{NO}"        # the phone stands: the hole is at the top
side = f"56,0,0,0/0,340,56,380/{NO}/{NO}/{NO}"      # and lies: it is on the left
line = Line()

if sdk != "28":
    at = step("Z")
    check("the display's hole", at["display"] == up and at["path"] == "340,16,380,56", at)
    check("in WindowMetrics, with the bars", at["metrics"] == up and at["bars"] == f"0,63,0,{42 if gestures else 84}", at)
    check("the app is behind the status bar anyway", at["window"] == "0,0,720,1560" and at["root"] == up and at["given"] == (up if new else "none"), at)
    if new:
        check("insets for the hole", at["insets"] == "0,56,0,0", at)
    else:
        step("N")
        at = step("B")
        check("at the short edges", at["given"] == up and at["window"] == "0,0,720,1560", at)
        at = step("E")
        check("and without bars", at["given"] == up and at["view"] == "0,0,720,1560" and at["insets"] == "0,56,0,0", at)
        at = step("A")
        check("without bars, the default keeps off the hole", at["window"] == "0,56,720,1560" and at["root"] == "none", at)
        step("F")
        at = step("C")
        check("with bars, never keeps off as well", at["window"] == "0,56,720,1560" and at["root"] == "none", at)
        step("A")

    turn(90)
    at = step("Z")
    check("lying: the display's hole", at["display"] == side and at["metrics"] == side and at["path"] == "16,340,56,380", at)
    if new:
        check("lying: the whole screen", at["window"] == "0,0,1560,720" and at["given"] == side and at["insets"] == "56,0,0,0", at)
    else:
        check("lying: a black strip beside the app", at["window"] == "56,0,1560,720" and at["root"] == "none" and at["insets"] == NO
              and line.pixel(20, 360) == (0, 0, 0) and line.pixel(80, 360) != (0, 0, 0), (at, line.pixel(20, 360), line.pixel(80, 360)))
        at = step("B")
        check("lying: at the short edges", at["window"] == "0,0,1560,720" and at["given"] == side, at)
        at = step("C")
        check("lying: never", at["window"] == "56,0,1560,720" and at["given"] == "none", at)
        at = step("D")
        check("lying: always", at["window"] == "0,0,1560,720" and at["given"] == side, at)
        step("A")
    if not gestures:
        check("lying: the buttons are on the right", at["bars"] == "0,63,84,0", at)
    turn(270)
    at = step("Z")
    check("on its other side: where the window shows it", at["rotation"] == "3" and at["display"] == side, at)
    turn(180)
    at = step("Z")
    check("upside down: where the window shows it", at["rotation"] == "2" and at["display"] == up, at)
    turn(0)
    check("standing again", step("Z")["display"] == up)

    holes("1260 2014 0 0 100 100\n")
    at = step("Z")
    check("a hole for another size is not reported", at["display"] == at["root"] == at["metrics"] == "none", at)
    holes("720 1560 600 20 640 60\n")
    at = step("Z")
    check("the hole changes while the app runs", at["display"] == f"0,60,0,0/{NO}/600,0,640,60/{NO}/{NO}" and at["root"] == at["display"], at)
    holes("720 1560 690 700 720 800\n")
    at = step("Z")
    check("a notch at the side", at["display"] == f"0,0,30,0/{NO}/{NO}/690,700,720,800/{NO}" and at["path"] == "690,700,720,800", at)
    holes("")
    check("and goes", step("Z")["display"] == "none")

    at = step("G")
    check("a dialog between the bars", at["dialog"].split(",")[1] != "0" and int(at["dialog"].split(",")[1]) >= 63, at)
    before = int(at["dialog"].split(",")[1])
    at = step("E")
    check("moves up when the bars go", int(at["dialog"].split(",")[1]) == before - 63, (before, at))
    at = step("F")
    check("and down when they come", int(at["dialog"].split(",")[1]) == before, (before, at))
    step("H")

if gestures and sdk != "28":
    at = step("I")
    top = int(at["view"].split(",")[1])
    check("areas kept from the gesture for Back", line.kept is not None and sorted(line.kept) == sorted([(0, 400 + top, 53, 600 + top), (700, 300 + top, 720, 400 + top)]), line.kept)
    check("the insets for gestures stay", at["gestures"] == "53,63,53,56" and at["mandatory"] == "0,63,0,56", at)
    at = step("J")
    end = int(at["view"].split(",")[3])
    check("at most 200 dp of each side, the lowest", sorted(line.kept) == [(0, end - 350, 53, end), (667, end - 350, 720, end)], line.kept)
    step("L")
    check("all of it in immersive mode", sorted(line.kept) == [(0, 0, 53, 1560), (667, 0, 720, 1560)] and line.flags & 16, line.kept)
    step("M")
    check("the limit again", sorted(line.kept) == [(0, end - 350, 53, end), (667, end - 350, 720, end)], line.kept)
    step("G")
    check("nothing under a dialog that does not take touches beside it", len(line.kept) == 2, line.kept)
    step("H")
    step("K")
    check("nothing any more", line.kept == [], line.kept)
elif gestures:
    step("Z")
    check("an app of Android 9 keeps nothing", not line.kept, line.kept)
    step("L")
    check("but everything in immersive mode", line.kept and len(line.kept) == 2 and line.kept[0][3] - line.kept[0][1] == 1560, line.kept)
else:
    step("J")
    check("no gesture for Back with buttons", not line.kept, line.kept)
text = open(log, errors="replace").read()
check("nothing went wrong", not re.search(r"FATAL EXCEPTION|apkbox-bridge.*(do not follow|was not told|does not know|is not known|line to the window ended)", text))
sys.exit(bool(failures))
