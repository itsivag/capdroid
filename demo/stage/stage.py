"""What the takes share: phones, windows, the terminal and the hand. See take1.py to take4.py."""
import atexit, fcntl, json, os, re, signal, subprocess, sys, time
from pathlib import Path

HERE = Path(__file__).resolve().parent; DEMO = HERE.parent; APKS = DEMO / "apks"
TOOL = "/Applications/CapDroid.app/Contents/Resources/capdroid"
ADB = str(Path.home() / "Library/Android/sdk/platform-tools/adb")
PIPE, SERIAL = Path("/tmp/capdroid-demo.pipe"), Path("/tmp/capdroid-demo.serial")
NAMES = {"org.fossify.notes_13.apk": "notes.apk", "org.fossify.math_10.apk": "calculator.apk", "org.fossify.calendar_25.apk": "calendar.apk",
         "org.isoron.uhabits_20302.apk": "habits.apk", "de.danoeh.antennapod_3130095.apk": "antennapod.apk"}
MAIN = {p: p + "/.activities.SplashActivity.Green" for p in ("org.fossify.notes", "org.fossify.math", "org.fossify.calendar", "org.fossify.gallery")}
MAIN |= {"org.isoron.uhabits": "org.isoron.uhabits/.MainActivity", "dev.capdroid.postcard": "dev.capdroid.postcard/.Main",
         "de.danoeh.antennapod": "de.danoeh.antennapod/.activity.SplashActivity"}
for real, short in NAMES.items():
    if not (APKS / short).exists(): os.link(APKS / real, APKS / short)


class Fault(Exception): pass
def run(*a, check=True, timeout=40):
    r = subprocess.run([str(x) for x in a], capture_output=True, text=True, timeout=timeout)
    if check and r.returncode: raise Fault(f"{' '.join(map(str, a))}: {(r.stderr or r.stdout).strip()[-300:]}")
    return r.stdout
def until(what, test, seconds=15):
    end = time.time() + seconds
    while time.time() < end:
        got = test()
        if got: return got
        time.sleep(0.15)
    if os.environ.get("LOOK"): subprocess.run(["screencapture", "-x", "-C", "-R0,60,1512,850", os.environ["LOOK"] + "/fault.png"])
    raise Fault("waited in vain for " + what)


class Hand:
    """The real mouse and keyboard. Each call returns when it is done."""
    def __init__(self):
        self.p = subprocess.Popen([HERE / "hand", "play"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, bufsize=1)
        self.log = []
    def __call__(self, line):
        self.p.stdin.write(line + "\nsync\n")
        while True:
            said = self.p.stdout.readline().strip()
            if said == "synced": return
            if not said: raise Fault("the hand stopped")
            self.log.append(json.loads(said))
    def move(self, at, s=0.6): self(f"move {at[0]:.0f} {at[1]:.0f} {s}")
    def click(self, at): self(f"click {at[0]:.0f} {at[1]:.0f}")
    def drag(self, a, b, s=0.5, hold=0): self(f"drag {a[0]:.0f} {a[1]:.0f} {b[0]:.0f} {b[1]:.0f} {s} {hold}")


class Phone:
    """A phone in a window. at() turns pixels of its screen into points on the Mac's."""
    def __init__(self, n, show=True):
        self.n, self.folder, self.log = n, Path.home() / f".apkbox/{n}", Path(f"/tmp/capdroid-demo-{n}.log")
        self.p = None
        if show: self.open()
    def open(self):
        file = self.folder / "home/window.json"      # a take that hid the skin, or stopped at another size, leaves that behind
        if file.exists():
            place = json.loads(file.read_text()); place["skin"].update(hidden=False, turned=False, device="Pixel_10_Pro_XL"); file.write_text(json.dumps(place))
        self.p = subprocess.Popen([TOOL, "--phone", str(self.n), "home"], stdout=open(self.log, "w"), stderr=subprocess.STDOUT)
        STAGE.phones.append(self); self.ready()
    def ready(self):
        """Also for one that Cmd+N opened."""
        def port():
            try: return json.loads(json.dumps(re.search(r"capdroid\.localhost:\d+", self.log.read_text())[0]))
            except (OSError, TypeError): return None
        if self.p: self.serial = until("adb", port)
        until("the window", lambda: self.pid and any(w[0] == self.pid for w in windows()), 45)
        until("the home screen", lambda: "Search apps" in self.tree("apkbox-home"), 25)
    @property
    def pid(self):
        try: return int((self.folder / "home/window.pid").read_text())
        except (OSError, ValueError): return None
    def do(self, *a, **k): return run(TOOL, "--phone", self.n, *a, **k)
    def adb(self, *a): return run(ADB, "-s", self.serial, *a)
    def tree(self, app): return self.do("tree", "-i", app, check=False)
    def place(self, x, y, w, h):
        run(HERE / "hand", "place", self.pid, 0, x, y, w, h); time.sleep(0.5)
    @property
    def box(self): return next(w[2:6] for w in windows() if w[0] == self.pid)
    def at(self, x, y):
        X, Y, W, H = self.box; s = (W - 68) / 1472      # the Pixel 10 Pro XL's skin; the strip of buttons is on its right
        return X + 10 + (60 + x * 1344 / 720) * s, Y + 38 + (55 + y * 1344 / 720) * s
    def desk(self, x, y):
        """The same for the desktop, 2240 x 1400, which has only a thin frame."""
        X, Y, W, H = self.box; s = (W - 52) / 2240
        return X + 2 + x * s, Y + 40 + y * s
    def side(self, name):
        X, Y, W, H = self.box
        return X + W - 30, Y + H - {"back": 162, "home": 130, "recents": 97, "shot": 52, "record": 21}[name]
    def find(self, app, what, seconds=10, to=None):
        """Where a view is: by its text or description, as a whole."""
        def look():
            for line in self.tree(app).splitlines():
                m = re.search(r"\[tap (\d+),(\d+)\]", line)
                if m and (f'"{what}"' in line or f"#{what} " in line): return int(m[1]), int(m[2])
        return (to or self.at)(*until(f"{what!r} in {app}", look, seconds))
    def find_desk(self, app, what): return self.find(app, what, to=self.desk)
    def tap(self, app, what, seconds=10): HAND.click(self.find(app, what, seconds))
    def shows(self, app, text, seconds=12): until(f"{text!r} in {app}", lambda: text in self.tree(app), seconds)
    def home(self): HAND.drag(self.at(360, 1592), self.at(360, 900), 0.28)
    def recents(self): HAND.drag(self.at(360, 1592), self.at(360, 1050), 0.5, 0.7)
    def stop_apps(self):
        for i in self.do("ps", check=False).split():
            if not i.startswith("apkbox-home"): self.adb("shell", "am", "force-stop", i)
    def front(self):
        """Makes sure that keys go to this phone."""
        got = run(HERE / "hand", "front").strip()
        if got != str(self.pid): print(f"        phone {self.n} was not active after the click"); got = run(HERE / "hand", "front", self.pid).strip()
        if got != str(self.pid): raise Fault(f"phone {self.n} does not come to the front")
    def close(self):
        """As its window's close button: the phone switches itself off."""
        if self.pid:
            try: os.kill(self.pid, signal.SIGTERM)
            except OSError: pass


    def closed(self):
        """Waits until the phone is off, so that it can be opened again."""
        import contextlib
        with contextlib.suppress(subprocess.TimeoutExpired):
            if self.p: self.p.wait(30)
        until(f"phone {self.n} to close", lambda: not self.do("ps", check=False).strip(), 30)


def keep_first_phone_out():
    """Cmd+N opens the lowest phone that is not open. This makes the first phone, the user's own, look open for as long as the take runs."""
    path = Path.home() / ".apkbox/open.lock"; file = open(path, "a+")
    try: fcntl.flock(file, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError: return file     # it is open, which does as well
    file.seek(0); said = file.read(); file.truncate(0)     # "closing" in it would make CapDroid wait
    atexit.register(lambda: (file.write(said), file.close()))
    return file


def windows():
    out = []
    for line in run(HERE / "hand", "windows").splitlines():
        f = line.split("\t"); out.append((int(f[0]), int(f[1]), *map(int, f[2:6]), f[6], f[-1]))
    return out


class Terminal:
    def __init__(self, x, y, w, h, size=17, serial=""):
        SERIAL.write_text(serial); PIPE.unlink(missing_ok=True)
        file = Path("/tmp/CapDroid Demo.terminal")
        link = Path("/tmp/capdroid-demo-shell"); link.unlink(missing_ok=True); link.symlink_to(HERE / "shell.sh")   # Terminal splits a command at spaces
        run(HERE / "profile", file, link, size, 80, 24)
        if any(w[6] == "Terminal" for w in windows()): raise Fault("Terminal is open: close it first, because the take ends it")
        before = {w[1] for w in windows()}
        run("open", "-F", "-a", "Terminal", file); until("the terminal", PIPE.exists)
        mine = until("its window", lambda: [w for w in windows() if w[6] == "Terminal" and w[1] not in before])[0]
        self.pid = mine[0]; run(HERE / "hand", "place", self.pid, 0, x, y, w, h); time.sleep(0.3); self("@clear"); STAGE.terminal = self
    def __call__(self, line):
        with open(PIPE, "w") as p: p.write(line + "\n")
    def close(self): self("@quit"); time.sleep(0.5); os.kill(self.pid, signal.SIGTERM)


class Stage:
    def __init__(self): self.phones, self.terminal, self.back, self.start, self.marks = [], None, None, 0, []
    def backdrop(self, *a): self.back = subprocess.Popen([HERE / "backdrop", *map(str, a)]); time.sleep(0.6)
    def beat(self, name):
        now = time.time(); self.start = self.start or now
        self.marks.append((round(now - self.start, 2), name)); print(f"{now - self.start:6.2f}  {name}", flush=True)
    def look(self, name):
        """A picture of the stage, only for rehearsals."""
        if os.environ.get("LOOK"): subprocess.run(["screencapture", "-x", "-R0,60,1512,850", f"{os.environ['LOOK']}/{name}.png"])
    def end(self):
        for p in self.phones: p.close()
        for p in self.phones: p.closed()
        if self.terminal and PIPE.exists(): self.terminal.close()
        if self.back: self.back.terminate()
        Path("/tmp/capdroid-demo.json").write_text(json.dumps({"beats": self.marks, "hand": HAND.log}))


def light(n):
    f = Path.home() / f".apkbox/{n}/config.json"; c = json.loads(f.read_text()); c["dark"] = False; f.write_text(json.dumps(c, indent=2) + "\n")

STAGE, HAND = Stage(), Hand()
atexit.register(STAGE.end)
