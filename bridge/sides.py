"""Processes for the isolated services of apps: see bridge/src/dev/apkbox/bridge/Side.java.

Each is a second apksim in a sandbox of its own, away from the installed apps, which has the app's code through a link and
an empty data folder. It ends by itself when its app does or no longer needs it, and then its sandbox goes.
"""
import os
import shutil
import socket
import threading
import time
from pathlib import Path

FIRST, LAST = 99000, 99999  # the uids of isolated processes on Android
TOO_LATE = 75               # the library was not there before the app's code was


class Sides:
    def __init__(self, folder, bus, launch, settings_for):
        """launch(args, log, settings) starts apksim."""
        self.folder, self.bus, self.launch, self.settings_for = Path(folder), Path(bus), launch, settings_for
        self.running = {}       # number -> (instance, process)
        self.next = FIRST
        self.lock = threading.Lock()
        shutil.rmtree(self.folder, ignore_errors=True)  # it does not follow links

    def start(self, instance, package, code, name, wait=20):
        """Start the process NAME for the app in INSTANCE, whose code is the folder CODE. Returns its number, or None."""
        for _ in range(3):
            with self.lock:
                for _ in range(LAST - FIRST + 1):
                    number, self.next = self.next, FIRST + (self.next + 1 - FIRST) % (LAST - FIRST + 1)
                    if number not in self.running:
                        break
                sandbox = self.folder / "run" / str(number)
                (sandbox / "data/system").mkdir(parents=True)
                (sandbox / "data/app").symlink_to(code)
                shutil.copy(Path(code).parent / "system/packages.json", sandbox / "data/system")
                (self.bus / str(number)).write_text(name)
                settings = {k: v for k, v in self.settings_for(instance).items() if k not in ("APKBOX_INSTANCE", "APKBOX_PHOTOS")}
                settings.update(APKBOX_SIDE=name, APKBOX_SIDE_NUMBER=str(number), APKBOX_SIDE_INSTANCE=instance, APKBOX_REST="1",
                                DROIDSIM_ROOT=str(self.folder), DROIDSIM_CACHE_DIR=os.environ.get("DROIDSIM_CACHE_DIR", str(Path.home() / ".apksim/cache")))
                process = self.launch(["run", package, "--instance", str(number), "--no-activity", "--headless"], self.folder / f"{instance}.log", settings)
                self.running[number] = (instance, process)
            threading.Thread(target=self.clean, args=(number, process, sandbox), daemon=True).start()
            end = time.monotonic() + wait
            while process.poll() is None and time.monotonic() < end:
                with socket.socket(socket.AF_UNIX) as s:
                    if s.connect_ex(str(self.bus / f"{number}.sock")) == 0:
                        return number
                time.sleep(0.02)
            if process.poll() is None:
                process.kill()
            if process.wait() != TOO_LATE:
                return None
        return None

    def clean(self, number, process, sandbox):
        process.wait()
        for file in (str(number), f"{number}.sock", f"{number}.app"):
            (self.bus / file).unlink(missing_ok=True)
        shutil.rmtree(sandbox, ignore_errors=True)
        with self.lock:
            self.running.pop(number, None)

    def end(self, instance=None):
        """End the processes of an app, or all."""
        with self.lock:
            mine = [process for of, process in self.running.values() if instance in (None, of)]
        for process in mine:
            if process.poll() is None:
                process.terminate()
        for process in mine:
            try:
                process.wait(5)
            except Exception:
                process.kill()
