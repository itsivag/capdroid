"""Mirrors a phone the way Android Studio's Running Devices window does: check.py FOLDER ROOT"""
import json, os, re, shutil, signal, socket, struct, subprocess, sys, threading, time
from pathlib import Path

B, ROOT = Path(sys.argv[1]), Path(sys.argv[2]).resolve()
APP, SECOND, MAIN = "dev.apkbox.mirrored", "dev.apkbox.second", "mirrored.Main"
RED, GREEN, BLUE, YELLOW, CYAN, MAGENTA, WHITE, GREY = ((255, 0, 0), (0, 255, 0), (0, 0, 255), (255, 255, 0), (0, 255, 255), (255, 0, 255),
                                                        (255, 255, 255), (64, 64, 64))
ADB = Path(os.environ.get("ANDROID_HOME") or Path.home() / "Library/Android/sdk") / "platform-tools/adb"
THERE = "/data/local/tmp/.studio"
failed = 0


def check(what, good, seen=""):
    global failed
    failed += not good
    print(("ok    " if good else "FAIL  ") + what + ("" if good else f": {str(seen)[-600:]}"), flush=True)


def until(what, seconds=15):
    end = time.monotonic() + seconds
    while not (found := what()) and time.monotonic() < end:
        time.sleep(0.05)
    return found


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def adb(*args, timeout=60):
    done = subprocess.run([ADB, "-s", serial, *map(str, args)], env=env, capture_output=True, text=True, timeout=timeout)
    return (done.stdout + done.stderr).strip()


def noted(package=APP):
    text = "".join(f.read_text(errors="replace") for f in (home / ".apkbox").rglob("*.log") if package in f.name)
    return re.findall(r"mirrored *: (.*)", text)


def start(package):
    adb("shell", "am", "start", "-n", f"{package}/{MAIN}")


def filming():
    return subprocess.run(["pgrep", "-f", f"capdroid-mirror {home}"], capture_output=True, text=True).stdout.split()


def number(value):
    value &= 0xFFFFFFFF
    out = b""
    while value > 127:
        out += bytes([value & 127 | 128])
        value >>= 7
    return out + bytes([value])


class Studio:
    """Its start of the helper, the three connections, and a decoder for the video."""

    def __init__(self, size="1000,1000", flags=1, slow=False):
        door = socket.create_server(("127.0.0.1", 0))
        door.settimeout(12)
        port = door.getsockname()[1]
        self.name = f"localabstract:screen-sharing-agent-{port}"
        adb("reverse", self.name, f"tcp:{port}")
        began = time.monotonic()
        self.command = subprocess.Popen([ADB, "-s", serial, "shell", f"CLASSPATH={THERE}/screen-sharing-agent.jar app_process {THERE} "
                                         f"com.android.tools.screensharing.Main --socket=screen-sharing-agent-{port} --max_size={size} --flags={flags}"],
                                        env=env, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        self.channels = {}
        for _ in range(3):
            s = door.accept()[0]
            self.channels[s.recv(1)] = s
        self.took = time.monotonic() - began
        adb("reverse", "--remove", self.name)
        door.close()
        self.control = self.channels[b"C"]
        self.control.settimeout(10)
        self.video = self.channels[b"V"].makefile("rb")
        self.codec = self.video.read(20)
        self.decoder = subprocess.Popen([B / "decode"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=False)
        self.heads, self.pictures, self.go = [], [], threading.Event()
        if not slow:
            self.go.set()
        for work in (self.watch, self.see):
            threading.Thread(target=work, daemon=True).start()

    def watch(self):
        config = b""
        while len(head := self.video.read(44)) == 44:
            self.go.wait()
            head = struct.unpack("<iiibbhiIqqi", head)
            data = self.video.read(head[-1])
            if head[-2] == 0:
                config = data
                continue
            self.heads.append(head)
            data, config = config + data, b""
            self.decoder.stdin.write(struct.pack("<I", len(data)) + data)
            self.decoder.stdin.flush()
        self.decoder.stdin.close()

    def see(self):
        for line in self.decoder.stdout:
            words = line.split()
            self.pictures.append((tuple(map(int, words[:2])), [tuple(map(int, words[i:i + 3])) for i in range(2, 14, 3)])
                                 if len(words) == 14 else line.decode().strip())

    def shows(self, *colours, size=None, seconds=15):
        def same():
            now = self.pictures[-1] if self.pictures else None
            return isinstance(now, tuple) and size in (None, now[0]) and all(abs(a - b) < 12 for x, y in zip(now[1], colours) for a, b in zip(x, y))
        return until(same, seconds)

    def send(self, *parts):
        self.control.sendall(b"".join(p if isinstance(p, bytes) else number(p) for p in parts))

    def touch(self, action, x, y, buttons=0, axes=b"\0"):
        self.send(1, 1, x, y, 0, axes, action, buttons, 0, 0, 0)

    def answer(self, count):
        source, found = self.control, []
        for _ in range(count):
            value = shift = 0
            while (byte := source.recv(1)[0]) > 127:
                value, shift = value | (byte & 127) << shift, shift + 7
            found.append(value | byte << shift)
        return found

    def close(self):
        for s in self.channels.values():
            s.close()
        self.video.close()
        self.command.terminate()
        self.command.wait(10)


home = B / "home"
(home / ".apkbox").mkdir(parents=True)
(home / ".android").symlink_to(Path.home() / ".android")
(home / ".apkbox/config.json").write_text(json.dumps({"microg": False, "browser": False, "gallery": False, "camera": "off", "volume": 0}))
env = {k: v for k, v in os.environ.items() if not k.startswith(("APKBOX_", "DROIDSIM_", "PYTHONPATH"))}
env.update(HOME=str(home), CFFIXED_USER_HOME=str(home), ANDROID_ADB_SERVER_PORT=str(free_port()))   # an adb server of its own
env["APKBOX_ANDROID"] = os.environ.get("APKBOX_ANDROID") or shutil.which("android")
subprocess.run([ADB, "start-server"], env=env, capture_output=True, timeout=30)
out = open(B / "phone.log", "w")
phone = subprocess.Popen([sys.executable, "-B", str(ROOT / "capdroid"), "home", "--headless"], env=env, stdin=subprocess.DEVNULL,
                         stdout=out, stderr=out, start_new_session=True)
began, studio = time.monotonic(), None
try:
    said = until(lambda: re.search(r"adb device: (\S+)", (B / "phone.log").read_text()), 60)
    if not said:
        raise SystemExit("the phone did not come up")
    serial = said[1]
    until(lambda: adb("get-state") == "device")
    for name in ("first", "second"):
        adb("install", B / f"{name}.apk", timeout=120)
    ready = adb("shell", f"mkdir -p {THERE}; chmod 755 {THERE}; chown shell:shell {THERE}")
    check("the folder for Studio's helper can be made", not ready, ready)
    (B / "helper").write_bytes(bytes(1_000_000))
    copies = [subprocess.Popen([ADB, "-s", serial, "push", B / "helper", f"{THERE}/{name}"], env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
              for name in ("one", "two")]
    said = [copy.communicate(timeout=30)[0].decode() for copy in copies]
    check("  and filled with two files at once", not any(copy.returncode for copy in copies), said)
    start(APP)
    width, height = map(int, re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size")).groups())

    studio = Studio()
    check("Studio's three connections come at once", set(studio.channels) == {b"V", b"A", b"C"} and studio.took < 3, (studio.channels, studio.took))
    check("the video says what it is", studio.codec == b"avc".ljust(20), studio.codec)
    check("it shows the app's colours", studio.shows(RED, GREEN, BLUE, YELLOW), studio.pictures[-1:])
    head, size = studio.heads[-1], studio.pictures[-1][0] if studio.pictures else 0
    check("  with the display's size", head[1:4] == (width, height, 0), head)
    check("  in the room that Studio has", size and size[0] % 8 == 0 and size[1] % 2 == 0 and size[1] <= 1020, size)
    check("  in a stream that says when each frame was made", [h[7] for h in studio.heads] == list(range(1, len(studio.heads) + 1))
          and studio.heads[0][9] > 0 and all(a[9] < b[9] for a, b in zip(studio.heads, studio.heads[1:])), studio.heads[:3])
    time.sleep(1)
    before = len(studio.heads)
    time.sleep(2)
    check("a screen that stands still costs nothing", len(studio.heads) - before <= 2, len(studio.heads) - before)

    x, y = width // 4, height // 4
    studio.touch(0, x, y); studio.touch(2, x + 60, y + 90); studio.touch(1, x + 60, y + 90)
    wanted = [f"touch 0 {x} {y}", f"touch 2 {x + 60} {y + 90}", f"touch 1 {x + 60} {y + 90}"]
    check("a touch arrives where it was", until(lambda: [n for n in noted() if n in wanted] == wanted, 5), noted())
    studio.touch(8, x, y, axes=number(1) + number(9) + struct.pack("<f", -1))
    check("the wheel turns", until(lambda: "scroll -1.0" in noted(), 5), noted()[-5:])
    studio.send(3, 3, ord("h"), ord("ü"))
    check("text is typed", until(lambda: "text hü" in noted(), 5), noted()[-5:])
    studio.send(2, 8, 67, 0)
    check("Delete deletes", until(lambda: "text h" in noted(), 5), noted()[-5:])
    studio.send(2, 8, 29, 0x1000)
    check("a key can come with Control", until(lambda: "key 29 c" in noted(), 5), noted()[-5:])
    studio.send(2, 8, 24, 0)
    check("so can the volume keys", until(lambda: "key 24 " in noted(), 5), noted()[-5:])

    studio.send(20, 7)
    check("Studio learns which display there is", studio.answer(8) == [22, 7, 1, 0, width, height, 0, 1])
    for message in ((31, 8), (33, 8, 1, 130), (33, 8, 7, 2, b"ab", 2, b"de"), (35, 8)):     # ask, change, the language of an app, reset
        studio.send(*message)
        head = studio.answer(3)
        check(f"Studio's settings message {message[0]} is refused, not left open", head[:2] == [21, 8] and b"CapDroid" in studio.control.recv(head[2]), head)
    studio.send(10, 100, 2, b"hi", 11, 8, 9, 12, 1)     # clipboard, sound, folding

    studio.send(4, 1)
    check("the phone can be turned", studio.shows(RED, GREEN, BLUE, YELLOW) and until(lambda: studio.heads[-1][1:4] == (width, height, 1), 8)
          and until(lambda: studio.pictures[-1][0][0] > studio.pictures[-1][0][1]), (studio.heads[-1], studio.pictures[-1]))
    studio.touch(0, 100, 300); studio.touch(1, 100, 300)    # as the phone is held normally, so this is x = 300 and y = width - 100
    check("  and a touch still arrives where it was", until(lambda: f"touch 0 300 {width - 100}" in noted(), 5), noted()[-3:])
    studio.send(4, 0)
    check("  and back", until(lambda: studio.heads[-1][3] == 0, 8), studio.heads[-1])
    studio.send(5, 0, 300, 300)
    check("Studio's window can become smaller", until(lambda: studio.pictures[-1][0][1] <= 610, 5), studio.pictures[-1][0])
    studio.send(5, 0, 1000, 1000)

    start(SECOND)
    check("the video follows to another app", studio.shows(CYAN, MAGENTA, WHITE, GREY), studio.pictures[-1:])
    start(APP)
    check("  and back", studio.shows(RED, GREEN, BLUE, YELLOW), studio.pictures[-1:])
    studio.send(2, 8, 3, 0)
    check("Home goes to the home screen", until(lambda: not studio.shows(RED, GREEN, BLUE, YELLOW, seconds=0), 8))
    start(APP)
    check("  and the app comes back", studio.shows(RED, GREEN, BLUE, YELLOW), studio.pictures[-1:])
    studio.send(7, 0)
    time.sleep(0.5)
    before = len(studio.heads)
    time.sleep(1)
    check("the video stops when Studio's window is hidden", len(studio.heads) == before, len(studio.heads) - before)
    studio.send(6, 0, 1000, 1000)
    check("  and goes on after that", until(lambda: len(studio.heads) > before, 5))
    studio.touch(0, width * 3 // 4, height * 3 // 4); studio.touch(1, width * 3 // 4, height * 3 // 4)
    time.sleep(1)
    before = len(studio.heads)
    time.sleep(3)
    rate = (len(studio.heads) - before) / 3
    check("something that moves is smooth", rate > 45, f"{rate:.0f} a second")
    print(f"      {rate:.0f} pictures a second")
    adb("shell", "am", "force-stop", APP)
    check("the video goes on when the app ends", until(lambda: not studio.shows(RED, GREEN, BLUE, seconds=0), 8) and studio.command.poll() is None)
    bad = [p for p in studio.pictures if not isinstance(p, tuple)]
    check("every part of the video became a picture at once", until(lambda: len(studio.pictures) == len(studio.heads), 3) and not bad, (len(studio.heads), len(studio.pictures), bad[:3]))
    studio.close()
    check("nothing goes on without Studio", until(lambda: not filming(), 5), filming())

    start(APP)
    studio = Studio("600,1200", slow=True)
    time.sleep(1)
    studio.touch(0, width * 3 // 4, height * 3 // 4); studio.touch(1, width * 3 // 4, height * 3 // 4)
    time.sleep(4)
    studio.go.set()
    check("a Studio that was busy gets a video it can read", studio.shows(RED, GREEN, BLUE, YELLOW) and all(isinstance(p, tuple) for p in studio.pictures), studio.pictures[-2:])
    until(lambda: len(studio.pictures) == len(studio.heads), 5)
    late = (time.time_ns() // 1000 - studio.heads[-1][8]) / 1e6
    check("  and soon the present", until(lambda: (time.time_ns() // 1000 - studio.heads[-1][8]) < 300_000, 4), late)
    studio.send(99)
    check("a message that is not known ends it", until(lambda: studio.command.poll() is not None and not filming(), 5), (studio.command.poll(), filming()))
    studio.close()
    studio = Studio()
    check("Studio can come back", studio.shows(RED, GREEN, BLUE, YELLOW), studio.pictures[-1:])
    alone = subprocess.run([ADB, "-s", serial, "shell", "app_process / com.android.tools.screensharing.Main --socket=screen-sharing-agent-1"],
                           env=env, capture_output=True, text=True, timeout=20)
    check("a port that nobody asked for is not opened", alone.returncode == 1 and "no connection" in alone.stdout and adb("get-state") == "device", alone)
finally:
    phone.send_signal(signal.SIGTERM)
    try:
        phone.wait(40)
    except subprocess.TimeoutExpired:
        phone.kill()
    check("nothing stays when the phone closes", until(lambda: not filming(), 5), filming())
    if studio:
        studio.command.kill()
    subprocess.run([ADB, "kill-server"], env=env, capture_output=True, timeout=30)
    if failed or sys.exc_info()[0]:
        print((B / "phone.log").read_text()[-4000:])
print(f"{failed} failed, {time.monotonic() - began:.0f} s")
sys.exit(bool(failed))
