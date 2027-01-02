"""Processes for the isolated services of apps: see bridge/src/dev/apkbox/bridge/Side.java.

Each is a second apksim in a sandbox of its own, away from the installed apps, which has the app's code through a link and
an empty data folder. It ends by itself when its app does or no longer needs it, and then its sandbox goes.
"""
import contextlib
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
        self.starting = {}      # (instance, process name) -> Event, while that companion is starting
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
                for known in ("packages.json", "features"):
                    with contextlib.suppress(FileNotFoundError):
                        shutil.copy(Path(code).parent / "system" / known, sandbox / "data/system")
                if (kept := Path(code).parent / "system/package_cache").is_dir():
                    (sandbox / "data/system/package_cache").symlink_to(kept)    # what was read from the APKs before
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

    def start_process(self, instance, package, code, name, wait=20):
        """Start another process of the app, sharing its data. NAME is the android:process value. Returns its number, or None."""
        parent = Path(code).parent.parent
        uid = parent / "data/system/uids" / package
        key = (instance, name)
        with self.lock:
            waiting = self.starting.get(key)
            if waiting is None:
                for number, (of, process) in self.running.items():
                    mark = self.bus / f"{number}.process"
                    if of == instance and process.poll() is None and mark.is_file() and mark.read_text() == name:
                        return number
                waiting = self.starting[key] = threading.Event()
                starter = True
            else:
                starter = False
        if not starter:
            waiting.wait(wait + 5)
            with self.lock:
                for number, (of, process) in self.running.items():
                    mark = self.bus / f"{number}.process"
                    if of == instance and process.poll() is None and mark.is_file() and mark.read_text() == name:
                        return number
            return None
        try:
            return self.launch_process(instance, package, code, name, parent, uid, wait)
        finally:
            with self.lock:
                self.starting.pop(key, None)
            waiting.set()

    def launch_process(self, instance, package, code, name, parent, uid, wait):
        for _ in range(3):
            with self.lock:
                for _ in range(LAST - FIRST + 1):
                    number, self.next = self.next, FIRST + (self.next + 1 - FIRST) % (LAST - FIRST + 1)
                    if number not in self.running:
                        break
                sandbox = self.folder / "run" / str(number)
                (sandbox / "data/system").mkdir(parents=True)
                # A real folder, with each installed package linked. The engine writes WebView's support library
                # into data/app on every start; a link of the whole folder would write that into the app's own copy.
                apps = sandbox / "data/app"
                apps.mkdir(parents=True)
                if Path(code).is_dir():
                    for installed in Path(code).iterdir():
                        dest = apps / installed.name
                        if installed.name.startswith("com.android.webview-") or installed.name.startswith("com.google.android.inputmethod.latin-"):
                            shutil.copytree(installed, dest, symlinks=True)
                        else:
                            dest.symlink_to(installed)
                for known in ("packages.json", "features"):
                    with contextlib.suppress(FileNotFoundError):
                        shutil.copy(Path(code).parent / "system" / known, sandbox / "data/system")
                if (kept := Path(code).parent / "system/package_cache").is_dir():
                    (sandbox / "data/system/package_cache").symlink_to(kept)    # what was read from the APKs before
                with contextlib.suppress(FileNotFoundError):
                    shutil.copy(parent / "profile.json", sandbox / "profile.json")
                if (parent / "data/system/uids").is_dir():
                    shutil.copytree(parent / "data/system/uids", sandbox / "data/system/uids", dirs_exist_ok=True)
                for place in (f"data/data/{package}", f"data/user_de/0/{package}"):
                    source, dest = parent / place, sandbox / place
                    source.mkdir(parents=True, exist_ok=True)
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    if not dest.exists():
                        dest.symlink_to(source)
                # The bus tells callers apart by package. A companion is the same app, so a non-exported service accepts it.
                (self.bus / str(number)).write_text(package)
                (self.bus / f"{number}.process").write_text(name)
                settings = {k: v for k, v in self.settings_for(instance).items() if k not in ("APKBOX_INSTANCE", "APKBOX_PHOTOS")}
                settings.update(CAPDROID_PROCESS=name, APKBOX_PROCESS_NUMBER=str(number), APKBOX_PROCESS_INSTANCE=instance,
                                DROIDSIM_ROOT=str(self.folder), DROIDSIM_CACHE_DIR=os.environ.get("DROIDSIM_CACHE_DIR", str(Path.home() / ".apksim/cache")))
                # Same uid the app already has. The copied uid file makes ProcessIdentity agree; this keeps them equal if the copy is late.
                if uid.is_file():
                    settings["CAPDROID_UID"] = uid.read_text().strip()
                run = ["run", package, "--instance", str(number), "--no-activity", "--headless"]
                if (parent / "profile.json").is_file():
                    run += ["--profile", str(parent / "profile.json")]
                process = self.launch(run, self.folder / f"{instance}.log", settings)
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
        for file in (str(number), f"{number}.sock", f"{number}.app", f"{number}.process", f"{number}.screen"):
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
