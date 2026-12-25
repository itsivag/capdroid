"""What Android itself tells apps: that it has started, the time, the battery, and what the user chose for the phone.

Mac watches this Mac: macOS says when its zone, clock or battery changes, and one timer waits for the next full minute.
Events tells the apps. How things are is in system.json in the bus folder, which every app reads when it starts:

    {"zone": "Europe/Berlin", "battery": {"level", "status", "plugged", "low"}, "language", "fontScale", "location": {"on", "latitude", "longitude"}}

Running apps are asked at INSTANCE.phone (see switchboard.py and Events.java), with words for what has changed:

    {"system": [WORD…], "step": MS}     boot, tick, time (the clock was set, forward by "step"), zone, date, battery, low, okay,
                                        plugged, unplugged, language, textsize, location
    {"takers": [WORD…]}                 which closed apps Android would start for that -> "takers": [ID…]. The home screen answers.

Those start one after the other, without a screen, and each ends as soon as it has nothing more to do.
"""
import ctypes
import datetime
import json
import os
import queue
import re
import select
import subprocess
import sys
import threading
import time
from pathlib import Path

FOR_CLOSED = {"boot", "time", "zone", "date", "language", "low", "okay", "plugged", "unplugged"}  # what Android starts apps for


class Mac:
    """Calls hear(words, step) when something changes. APKBOX_MAC=FOLDER is for tests: "localtime", "clock" (seconds that
    the clock is wrong by) and "battery.json" there stand in for the real ones, and dev.apkbox.FOLDER's NAME for the notice."""
    NOTICES = {"com.apple.system.timezone": "zone", "com.apple.system.clock_set": "clock",
               "com.apple.system.powersources.source": "battery", "com.apple.system.powersources.percent": "battery"}

    def __init__(self, hear):
        self.hear = hear
        self.fake = Path(os.environ["APKBOX_MAC"]) if os.environ.get("APKBOX_MAC") else None
        self.zone = self.read_zone()
        self.battery = None
        self.offset = self.read_offset()

    def read_zone(self):
        try:
            return os.readlink(self.fake / "localtime" if self.fake else "/etc/localtime").split("/zoneinfo/")[1]
        except (OSError, IndexError):
            return None

    def read_offset(self):
        try:
            return float((self.fake / "clock").read_text()) if self.fake else 0.0
        except (OSError, ValueError):
            return 0.0

    def read_battery(self):
        """None if this Mac has no battery. "status" is as in Android's BatteryManager."""
        try:
            if self.fake:
                return json.loads((self.fake / "battery.json").read_text())
            text = subprocess.run(["pmset", "-g", "batt"], capture_output=True, text=True, timeout=10).stdout
        except (OSError, ValueError, subprocess.TimeoutExpired):
            return None
        return battery_in(text)

    def now(self):
        return time.time() + self.offset

    def today(self):
        try:
            from zoneinfo import ZoneInfo
            return datetime.datetime.fromtimestamp(self.now(), ZoneInfo(self.zone)).date()
        except Exception:  # an unknown zone: the Mac's own idea of today
            return datetime.date.fromtimestamp(self.now())

    def ahead(self):
        """How far the clock is from one that nobody sets, and that goes on while the Mac sleeps."""
        return self.now() - time.clock_gettime(time.CLOCK_MONOTONIC_RAW)

    def watch(self):
        """Never returns."""
        events, names = select.kqueue(), {}
        notify = ctypes.CDLL(None).notify_register_file_descriptor
        fd = ctypes.c_int(-1)
        for name, what in self.NOTICES.items():
            token = ctypes.c_int()
            name = f"dev.apkbox.{self.fake.name}.{name.rsplit('.', 1)[1]}" if self.fake else name
            if notify(name.encode(), ctypes.byref(fd), 1 if names else 0, ctypes.byref(token)) == 0:  # 1: use the same descriptor
                names[token.value] = what
        changes = [select.kevent(fd.value, select.KQ_FILTER_READ, select.KQ_EV_ADD)] if names else []
        self.look({"battery"})
        ahead, today = self.ahead(), self.today()
        while True:
            now = self.now()
            minute = (now // 60 + 1) * 60
            # NOTE_SECONDS and NOTE_ABSOLUTE: a time on the clock, so that it is right after the Mac has slept.
            changes.append(select.kevent(1, select.KQ_FILTER_TIMER, select.KQ_EV_ADD | select.KQ_EV_ONESHOT, 1 | 8, int(minute - self.offset + 0.999)))
            got = events.control(changes, 8)
            changes = []
            what = {names.get(int.from_bytes(os.read(fd.value, 4), "big")) for each in got if each.filter == select.KQ_FILTER_READ for _ in range(each.data // 4)}
            if "clock" in what:
                self.offset = self.read_offset()
            step, date = self.ahead() - ahead, today
            if abs(step) > 1:   # smaller ones are corrections, which happen all the time
                ahead += step
                today = self.today()
                self.hear(["time", "tick"], round(step * 1000))
            self.look(what)
            if "zone" in what:
                today = self.today()
            if self.now() >= minute and abs(step) <= 1:
                today = self.today()
                self.hear(["tick", "date"] if today != date else ["tick"])

    def look(self, what):
        words = []
        if "zone" in what:
            zone = self.read_zone()
            if zone and zone != self.zone:
                self.zone = zone
                words += ["zone"]
        if "battery" in what:
            old, new = self.battery, self.read_battery()
            if new:
                # As Android: low from 15 % on, and until it has 20 % again.
                was = bool(old and old["low"])
                new["low"] = not new["plugged"] and new["level"] <= 15 or was and new["level"] < 20
                if new != old:
                    self.battery = new
                    words += ["battery"]
                    if old and old["plugged"] != new["plugged"]:
                        words += ["plugged" if new["plugged"] else "unplugged"]
                    if old and was != new["low"]:
                        words += ["low" if new["low"] else "okay"]
        if words:
            self.hear(words)


def battery_in(text):
    """What `pmset -g batt` says."""
    found = re.search(r"InternalBattery.*?(\d+)%; ([^;]+);", text)
    if not found:
        return None
    plugged, how = "'AC Power'" in text, found.group(2)
    status = 5 if how == "charged" else 2 if how in ("charging", "finishing charge") else 4 if plugged else 3   # full, charging, not charging, discharging
    return {"level": int(found.group(1)), "status": status, "plugged": plugged}


class Events:
    """The phone's side. `home` is capdroid's Home."""
    LIMIT = 60  # seconds that a closed app may take before the next one starts

    def __init__(self, home, instance, others):
        self.home, self.instance, self.others = home, instance, others     # the home screen's, and what else runs all the time
        self.errands = queue.Queue()
        self.writing = threading.Lock()
        self.mac = Mac(self.hear)
        self.file = home.folder / "opened.json"     # ids of the apps that are not in Android's stopped state
        try:
            self.opened = set(json.loads(self.file.read_text()))
        except (OSError, ValueError):   # from before this list: each app that was opened has left a log
            self.opened = {key for key, app in home.installed.items() if home.log_for(app).exists()}
        self.write()

    def start(self, preparing):
        for work, *args in ((self.mac.watch,), (self.run_errands,), (self.boot, preparing)):
            threading.Thread(target=work, args=args, daemon=True).start()

    # How things are

    def write(self):
        with self.writing:
            text = json.dumps({"zone": self.mac.zone, "battery": self.mac.battery, **self.home.choices})
            part = self.home.bus / "system.part"
            part.write_text(text)
            os.replace(part, self.home.bus / "system.json")

    # The stopped state: until the user opens an app, or after they stopped it, Android starts it for no broadcast.

    def stopped(self, key):
        return key not in self.opened

    def runs(self, keys):
        """These run, so they are not stopped."""
        now = self.opened | set(keys)
        if now != self.opened:
            self.remember(now)

    def stop(self, key):
        if key in self.opened:
            self.remember(self.opened - {key})

    def remember(self, opened):
        self.opened = opened
        part = self.file.with_suffix(".part")
        part.write_text(json.dumps(sorted(opened)))
        os.replace(part, self.file)

    # Telling

    def hear(self, words, step=0):
        """Running apps hear at once, closed ones in turn."""
        self.write()
        news = {"system": words, **({"step": step} if step else {})}
        for instance in {self.instance, *self.others(), *self.home.open_instances()}:
            self.home.background(self.home.board.tell, instance, news)
        for_closed = [w for w in words if w in FOR_CLOSED]
        if for_closed:
            self.errands.put(for_closed)

    def boot(self, preparing):
        """Once, when the phone is up and quiet."""
        for each in preparing:  # microG, which apps may want then
            each.join(60)
        time.sleep(float(os.environ.get("APKBOX_BOOT_AFTER", 5)))
        self.errands.put(["boot"])

    def run_errands(self):
        while True:
            words = self.errands.get()
            try:
                keys = self.home.board.tell(self.instance, {"takers": words}).get("takers", [])
                for key in keys:
                    if self.home.stopping:
                        return
                    self.visit(key, words)
            except Exception as e:  # the next ones still count
                print(f"capdroid: closed apps did not hear of {', '.join(words)}: {e!r}", file=sys.stderr, flush=True)

    def visit(self, key, words):
        home, instance = self.home, key.split("/")[0]
        if key not in home.installed:
            return
        if home.is_running(key) or home.is_running(key, home.quiet):
            if words == ["boot"]:   # what else there is, it has heard already
                self.reach(instance, words)
            return
        if not home.wake(key):
            return
        self.reach(instance, words)
        end = time.time() + self.LIMIT
        while time.time() < end and home.is_running(key, home.quiet) and not home.stopping:
            time.sleep(0.5)
            try:
                plan = json.loads((home.bus / f"{instance}.wake").read_text())
            except (OSError, ValueError):
                continue
            if plan["busy"]:
                home.used[key] = time.time()
            elif 0 < plan["alarm"] < (time.time() + 30) * 1000:
                return  # it goes on until then, see watch_closed
            elif time.time() - home.used.get(key, 0) > 2:
                home.end_quiet(key, 2)
                return

    def reach(self, instance, words):
        """An app that has just started listens a moment later."""
        for _ in range(100):
            if (self.home.bus / f"{instance}.phone").exists():
                break
            time.sleep(0.1)
        self.home.board.tell(instance, {"system": words})

    # What the user chooses

    def choose(self, new):
        """The names of what Home.choices has new."""
        self.hear([{"language": "language", "fontScale": "textsize", "location": "location"}[name] for name in new])
