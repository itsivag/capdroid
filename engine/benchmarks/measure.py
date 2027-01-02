#!/usr/bin/env python3
"""Measures the engine with the app in src/, or with other APKs: see run.sh, which makes the folder that this works in.

measure.py FOLDER start [APK...]     seconds from starting the process to the first finished picture of its window
measure.py FOLDER scroll MODE        pictures that arrive over the phone's own line to its window, while a finger drags and flings
measure.py FOLDER touch              from a touch to the picture that shows it
measure.py FOLDER screenshot         how long the engine's screenshot command takes
measure.py FOLDER idle [APK...]      memory and CPU of an app that is left alone

Prints one JSON object. The pictures are counted where the window gets them: what macOS then shows is not measured."""
import array, json, mmap, os, re, socket, struct, subprocess, sys, time
from pathlib import Path

HERE = Path(__file__).resolve().parent
ENGINE = os.environ["CAPDROID_ENGINE"]
B = Path(sys.argv[1]).resolve()
HZ, SPIN = int(os.environ.get("HZ", 60)), "SPIN" in os.environ
TOUCHES = int(os.environ.get("TOUCHES", 120))     # a second; 120 is a trackpad
DRAGS = os.environ.get("DRAGS", "drag,drag,fling,fling back").split(",")
DOWN, MOVE, UP, NEXT = 0, 1, 2, 100
W, H = 720, 1600


def at(values, share):
    values = sorted(values)
    return values[min(len(values) - 1, int(len(values) * share))]


class App:
    """One app in a process of its own, started as the phone does it: with the bridge and without a window."""
    def __init__(self, apk, name="bench", mode=None, fresh=False):
        self.name, self.log = name, B / f"{name}.log"
        (B / "bus" / f"{name}.screen").unlink(missing_ok=True)
        (B / "phone.json").write_text(json.dumps({"name": "bench", "width": W, "height": H, "densityDpi": 280, "systemBars": True, "statusBarHeight": 36,
            "navigationBarHeight": 24, "apiLevel": 37, "locale": "en-US", "night": False, "fontScale": 1.0, "refreshRate": HZ}))
        environment = {**os.environ, "APKBOX_BUS": str(B / "bus"), "APKBOX_INSTANCE": name, "DYLD_INSERT_LIBRARIES": os.environ.get("BRIDGE", str(HERE.parent.parent / "bridge/bridge.dylib"))}
        command = [ENGINE, "run", str(apk), "--instance", name, "--headless", "--timeout", "170", "--profile", str(B / "phone.json")]
        command += ["--fresh"] * fresh + (["--", "--es", "mode", mode] if mode else [])
        self.started = time.perf_counter()
        self.process = subprocess.Popen(command, env=environment, stdout=self.log.open("w"), stderr=subprocess.STDOUT)

    def ctl(self, command):
        with socket.socket(socket.AF_UNIX) as s:
            s.settimeout(10)
            s.connect(str(Path(os.environ["DROIDSIM_ROOT"]) / "run" / self.name / "control.sock"))
            s.sendall((command + "\n").encode())
            reply = s.makefile("rb")
            words = reply.readline().split()
            return reply.read(int(words[1])).decode() if words and words[0] == b"OK" else ""

    def drawn(self, seconds=40):
        """Waits for the first finished picture of a window that is shown."""
        while time.perf_counter() - self.started < seconds:
            if self.process.poll() is not None:
                break
            try:
                if any(w.get("shown") and w.get("drawsFinished", 0) > 0 for w in json.loads(self.ctl("windows"))["windows"]):
                    return time.perf_counter() - self.started
            except (OSError, ValueError):
                pass
            time.sleep(0.01)
        raise SystemExit(f"{self.name} did not draw: {self.log}")

    def said(self, what, seconds=30):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            found = re.findall(r"BENCH *: (" + what + ".*)", self.log.read_text(errors="replace"))
            if found:
                return found
            time.sleep(0.05)
        raise SystemExit(f"the app did not say {what}: {self.log}")

    @property
    def pid(self):
        return int(re.search(r"^\S+ \S+ +(\d+) .*process identity", self.log.read_text(errors="replace"), re.M)[1])

    def shown(self):
        """How many pictures the engine has put on the app's display so far."""
        return int(re.search(r"latches=(\d+)", self.ctl("gpu"))[1])

    def cpu(self):
        """Seconds of CPU so far, of the app's process."""
        text = subprocess.run(["ps", "-o", "cputime=", "-p", str(self.pid)], capture_output=True, text=True, check=True).stdout.strip()
        return sum(float(n) * 60 ** i for i, n in enumerate(reversed(text.split(":"))))

    def memory(self):
        """What macOS counts for the process (Activity Monitor's "Memory"), in MB."""
        text = subprocess.run(["footprint", str(self.pid)], capture_output=True, text=True).stdout
        n, unit = re.search(r"Footprint: ([\d.]+) (KB|MB|GB)", text).groups()
        return round(float(n) * {"KB": 1 / 1024, "MB": 1, "GB": 1024}[unit])

    def end(self):
        try:
            self.ctl("quit")
        except OSError:
            pass
        try:
            self.process.wait(10)
        except subprocess.TimeoutExpired:
            self.process.kill()
            self.process.wait()


class Line:
    """The window's end of the line, see bridge/test/touch/check.py."""
    def __init__(self, app):
        self.socket = socket.socket(socket.AF_UNIX)
        self.socket.connect(str(B / "bus" / f"{app.name}.screen"))
        self.memory = None

    def touch(self, kind, x=0, y=0):
        self.socket.send(struct.pack("<iffffi", kind, x, y, 0, 0, 0))

    def picture(self, wait):
        """The time at which the next picture came, or None. Its memory is free again at once: copying it is the window's work."""
        if SPIN:    # without sleeping, to see whether waking this process up costs pictures
            self.socket.setblocking(False)
            end, first = time.perf_counter() + wait, None
            while first is None:
                try:
                    first = self.socket.recv(1)
                except BlockingIOError:
                    if time.perf_counter() > end:
                        return None
        else:
            self.socket.settimeout(max(wait, 0.0001))
            try:
                first = self.socket.recv(1)
            except (TimeoutError, BlockingIOError):
                return None
        now = time.perf_counter()
        self.socket.settimeout(5)
        width, height, start, flags = struct.unpack("<iiii", first + self.socket.recv(15, socket.MSG_WAITALL))
        if width == -1:
            self.socket.recv(16 * height, socket.MSG_WAITALL)
        if width <= 0:
            return self.picture(wait)
        if flags & 1:
            file = array.array("i", self.socket.recvmsg(1, socket.CMSG_SPACE(4))[1][0][2])[0]
            self.memory = mmap.mmap(file, width * height * 8, prot=mmap.PROT_READ)
            os.close(file)
        self.middle = self.memory[start + (height // 2 * width + width // 2) * 4]
        self.touch(NEXT)
        return now

    def rest(self, quiet=0.3, most=5):
        end = time.perf_counter() + most
        while time.perf_counter() < end and self.picture(quiet):
            pass


def finger(how, t):
    """Where a finger is after t seconds, as (how often it has touched down, y), or None while it is up."""
    if how == "drag":       # never lifted, 1500 px a second, up and down
        way = t * 1500 % 2000
        return 0, 1300 - (way if way < 1000 else 2000 - way)
    if how == "pull":       # the same the other way round: from its start, the page only stretches
        return 0, 1600 - finger("drag", t)[1]
    n, t = divmod(t, 0.9)   # a quick swipe, and what moves on by itself until the next one
    way = 900 * t / 0.18
    return (int(n), 1300 - way if how == "fling" else 400 + way) if t < 0.18 else None    # "fling back": or a page comes to its end


def scroll(app, line, how, seconds=float(os.environ.get("SECONDS_EACH", 10))):
    line.rest()
    app.ctl("input key R")
    line.rest()
    shown, cpu, start, times, last, sent, y = app.shown(), app.cpu(), time.perf_counter(), [], None, -1, 0
    while (t := time.perf_counter() - start) < seconds:
        if int(t * TOUCHES) > sent:
            sent = int(t * TOUCHES)
            now = finger(how, t)
            if last is not None and (now is None or now[0] != last):
                line.touch(UP, 360, y)
                last = None
            if now:
                y = now[1]
                line.touch(DOWN if last is None else MOVE, 360, y)
                last = now[0]
        if came := line.picture((sent + 1) / TOUCHES - (time.perf_counter() - start)):
            times.append(came)
    shown, cpu = app.shown() - shown, app.cpu() - cpu
    if last is not None:
        line.touch(UP, 360, y)
    line.rest()
    app.ctl("input key P")
    time.sleep(0.3)
    own = re.findall(r"BENCH *: frames (\d+)(?: p50 (\d+) p95 (\d+) p99 (\d+))?", app.log.read_text(errors="replace"))[-1]
    first = [t for t in times if t - start <= 0.6]
    first = round(max([(b - a) * 1000 for a, b in zip(first, first[1:])], default=0), 1)
    times = [t for t in times if t - start > 0.5]    # the first half second has the start of the movement
    gaps = [(b - a) * 1000 for a, b in zip(times, times[1:])]
    late = 1500 / HZ
    if len(gaps) < 20:
        return {"how": how, "stalled": True, "pictures": len(times), "engine_fps": round(shown / seconds, 1), "app_frames": int(own[0])}
    return {"how": how, "engine_fps": round(shown / seconds, 1), "first_ms": first, "fps": round((len(times) - 1) / (times[-1] - times[0]), 1), "gap_ms": {"p50": round(at(gaps, .5), 1), "p95": round(at(gaps, .95), 1),
            "p99": round(at(gaps, .99), 1), "max": round(max(gaps), 1)}, "late_percent": round(100 * sum(g > late for g in gaps) / len(gaps), 1),
            "app_frames": int(own[0]), "app_frame_ms": {k: round(int(v) / 1e6, 1) for k, v in zip(("p50", "p95", "p99"), own[1:]) if v},
            "cpu_percent": round(100 * cpu / seconds)}


def cmd_start(apks):
    result = {}
    for i, apk in enumerate(apks or [B / "bench.apk"]):
        name, times = f"start{i}", []
        for n in range(9):
            app = App(apk, name, fresh=n == 0)
            times.append(round(app.drawn(), 2))
            time.sleep(0.5)
            app.end()
            time.sleep(0.3)
        result[Path(apk).stem if apks else "bench"] = {"installing": times[0], "later": times[1:], "median": at(times[1:], .5)}
    return result


def cmd_scroll(modes):
    result = {}
    for mode in modes:
        app = App(B / "bench.apk", mode=mode)
        app.drawn()
        app.said("ready")
        time.sleep(2)
        line = Line(app)
        line.picture(3)
        if mode == "anim":
            shown, cpu, start, times = app.shown(), app.cpu(), time.perf_counter(), []
            while time.perf_counter() - start < 10:
                if came := line.picture(0.5):
                    times.append(came)
            gaps = [(b - a) * 1000 for a, b in zip(times, times[1:])]
            result[mode] = {"fps": round(len(gaps) / (times[-1] - times[0]), 1), "engine_fps": round((app.shown() - shown) / (time.perf_counter() - start), 1), "gap_p50_ms": round(at(gaps, .5), 1), "gap_p99_ms": round(at(gaps, .99), 1),
                            "late_percent": round(100 * sum(g > 1500 / HZ for g in gaps) / len(gaps), 1), "cpu_percent": round(10 * (app.cpu() - cpu))}
        else:
            result[mode] = {"runs": [scroll(app, line, how) for how in DRAGS], "memory_mb": app.memory()}
            time.sleep(4.5)     # the engine lets go of what it only needs to draw
            result[mode]["memory_still_mb"] = app.memory()
        app.end()
    return result


def stages(log, touches):
    """Where the time of a touch goes, in ms since it was sent, up to the picture that shows it. An app begins to draw at a multiple of the period."""
    marks = [(what, int(at)) for what, at in re.findall(r"TRACE (\w+) (\d+)", log)]
    period, found = 10 ** 12 // (HZ * 1000), {k: [] for k in ("vsync", "drawn", "posted", "taken", "here")}
    for start, came in touches:
        vsync = (start // period + 1) * period
        inside = [m for m in marks if vsync <= m[1] <= came]
        drawn = [t for what, t in inside if what == "drawn"]
        posted = [t for what, t in inside if what == "posted"]
        taken = [t for what, t in inside if what == "taken"]
        if drawn and posted and taken:
            for name, t in zip(found, (vsync, drawn[0], posted[0], taken[-1], came)):
                found[name].append((t - start) / 1e6)
    return {"touches": len(found["here"]), **{k: {"p50": round(at(v, .5), 1), "p95": round(at(v, .95), 1)} for k, v in found.items() if v}}


def cmd_touch(_):
    app = App(B / "bench.apk", mode="touch")
    app.drawn()
    time.sleep(1.5)
    line, times, touches = Line(app), [], []
    line.picture(3)
    line.rest()
    pause = float(os.environ.get("PAUSE", 0))     # seconds before each touch: from 3 on, the engine has let go of its spare frames
    for n in range(12 if pause else 120):
        time.sleep(pause + 0.05 + n * 7 % 60 / 60 / HZ)     # spread evenly over the display's period: the last picture came with a refresh
        start, clock = time.perf_counter(), time.clock_gettime_ns(time.CLOCK_UPTIME_RAW)
        line.touch(DOWN, 360, 800)
        while (came := line.picture(2)) and line.middle > 100:
            pass
        times.append((came - start) * 1000)
        touches.append((clock, clock + int((came - start) * 1e9)))
        line.touch(UP, 360, 800)
        line.rest(0.08)
    app.end()
    if "CAPDROID_TRACE" in os.environ:
        print(json.dumps(stages(app.log.read_text(errors="replace"), touches)), file=sys.stderr)
    return {"touch_ms": {"p50": round(at(times, .5), 1), "p95": round(at(times, .95), 1), "max": round(max(times), 1)}}


def cmd_screenshot(_):
    app = App(B / "bench.apk")
    app.drawn()
    time.sleep(1)
    times = []
    for _ in range(30):
        start = time.perf_counter()
        subprocess.run([ENGINE, "screenshot", "bench", str(B / "screen.png")], check=True, capture_output=True)
        times.append((time.perf_counter() - start) * 1000)
    app.end()
    return {"screenshot_ms": {"p50": round(at(times, .5), 1), "p95": round(at(times, .95), 1)}}


def cmd_idle(apks):
    result = {}
    for i, apk in enumerate(apks or [B / "bench.apk"]):
        app = App(apk, f"start{i}")
        app.drawn()
        time.sleep(12)
        cpu = app.cpu()
        time.sleep(10)
        result[Path(apk).stem if apks else "bench"] = {"cpu_percent": round(10 * (app.cpu() - cpu), 1), "memory_mb": app.memory()}
        app.end()
    return result


print(json.dumps({"start": cmd_start, "scroll": cmd_scroll, "touch": cmd_touch, "screenshot": cmd_screenshot, "idle": cmd_idle}[sys.argv[2]](sys.argv[3:])))
