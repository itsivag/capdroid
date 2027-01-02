"""Installs and removes apps on the phone, one at a time, and keeps what the sheet on its screen shows about it.

A job is what somebody asked for: an app on the phone, or the user on the Mac. It goes through these states:

    reading -> asked -> working -> done, failed or cancelled

Its files are copied first, so that what is installed is what the user agreed to. The launcher shows the job that
Installer.view() describes, and answers with answer(). apksim does the installing itself.
"""
import contextlib
import os
import re
import shutil
import sqlite3
import struct
import subprocess
import sys
import threading
import zipfile
from pathlib import Path

ENDS = (".apk", ".apks", ".xapk", ".apkm")
NEWEST = 37         # the Android version that apksim is


class Problem(Exception):
    """Why something cannot be installed or removed, in words for the user. `code` is Android's name for it."""

    def __init__(self, text, code="INSTALL_FAILED_INTERNAL_ERROR"):
        super().__init__(text)
        self.code = code


# Android's name -> the number that apps get, the kind of failure (PackageInstaller.STATUS_…), and what the user reads
FAILURES = {
    "INSTALL_FAILED_VERSION_DOWNGRADE": (-25, 4, "A newer version of this app is installed. To go back to this one, uninstall that first."),
    "INSTALL_FAILED_UPDATE_INCOMPATIBLE": (-7, 5, "The installed app has another signature, so this one cannot replace it. "
                                                  "To install it anyway, uninstall the other one first. That also deletes its data."),
    "INSTALL_FAILED_MISSING_SPLIT": (-28, 7, "Parts of this app are missing. Install all of its APK files together."),
    "INSTALL_FAILED_NO_MATCHING_ABIS": (-113, 7, "This app is made for another kind of processor. The phone needs arm64."),
    "INSTALL_FAILED_CPU_ABI_INCOMPATIBLE": (-16, 7, "This app is made for another kind of processor. The phone needs arm64."),
    "INSTALL_FAILED_OLDER_SDK": (-12, 7, "This app needs a newer version of Android."),
    "INSTALL_FAILED_DUPLICATE_PACKAGE": (-5, 5, "These files do not belong together."),
    "INSTALL_FAILED_INVALID_APK": (-2, 4, "These files do not make up one app."),
    "INSTALL_FAILED_INSUFFICIENT_STORAGE": (-4, 6, "There is not enough free space on the Mac."),
    "INSTALL_PARSE_FAILED_NO_CERTIFICATES": (-103, 4, "This app is not signed, so Android does not install it."),
    "INSTALL_PARSE_FAILED_INCONSISTENT_CERTIFICATES": (-104, 5, "The parts of this app are signed by different people."),
    "INSTALL_PARSE_FAILED_NOT_APK": (-100, 4, "This is not an Android app, or the file is damaged."),
    "INSTALL_FAILED_ABORTED": (-115, 3, "Cancelled."),
}


def explain(code):
    """-> number, status, text"""
    if code in FAILURES:
        return FAILURES[code]
    if code.startswith("INSTALL_PARSE_FAILED"):
        return (-108, 4, "This is not an Android app, or the file is damaged.")
    return (-110, 1, "The phone could not install this app.")


# --- files --------------------------------------------------------------------

def manifest(apk):
    """What an APK says about itself: package, code and version (its number and name), split (None for the main one) and minSdk."""
    try:
        with zipfile.ZipFile(apk) as z:
            data = z.read("AndroidManifest.xml")
    except (OSError, KeyError, zipfile.BadZipFile, NotImplementedError, RuntimeError, ValueError) as e:
        raise Problem(explain("INSTALL_PARSE_FAILED_NOT_APK")[2], "INSTALL_PARSE_FAILED_NOT_APK") from e
    try:
        found = attributes(data)
        first, sdk = found["manifest"], found.get("uses-sdk", {})
        code = (first.get(0x01010576) or 0) << 32 | (first.get(0x0101021B) or 0)    # versionCodeMajor, versionCode
        least = sdk.get(0x0101020C)
        return {"package": first["package"], "code": code, "split": first.get("split") or None, "version": first.get(0x0101021C) or "",
                "minSdk": least if isinstance(least, int) else 1}
    except (KeyError, IndexError, TypeError, struct.error, UnicodeDecodeError) as e:
        raise Problem(explain("INSTALL_PARSE_FAILED_NOT_APK")[2], "INSTALL_PARSE_FAILED_NOT_APK") from e


def attributes(data, tags=("manifest", "uses-sdk")):
    """The attributes of the first element of each tag in a compiled manifest, by name or by number."""
    strings, numbers, found = [], [], {}
    at = struct.unpack_from("<H", data, 2)[0]
    while at + 8 <= len(data) and len(found) < len(tags):
        kind, header, size = struct.unpack_from("<HHI", data, at)
        if size < 8:
            break
        if kind == 0x0001 and not strings:
            strings = pool(data, at, header)
        elif kind == 0x0180:
            numbers = struct.unpack_from(f"<{(size - header) // 4}I", data, at + header)
        elif kind == 0x0102:
            name, start, each, count = struct.unpack_from("<4xIHHH", data, at + header)
            tag = strings[name]
            if tag in tags and tag not in found:
                found[tag] = {}
                for i in range(count):
                    key, raw, type, value = struct.unpack_from("<4xIi3xBI", data, at + header + start + i * each)
                    known = numbers[key] if key < len(numbers) and numbers[key] else strings[key]
                    found[tag][known] = strings[value] if type == 3 else value if type in (0x10, 0x11, 0x12) else None
        at += size
    return found


def pool(data, at, header):
    count, _, flags, start = struct.unpack_from("<4I", data, at + 8)
    out = []
    for offset in struct.unpack_from(f"<{count}I", data, at + header):
        p = at + start + offset
        if flags & 0x100:   # UTF-8: its length in characters, then in bytes, each in one byte or two
            p += 2 if data[p] & 0x80 else 1
            size = data[p]
            p += 1
            if size & 0x80:
                size = (size & 0x7F) << 8 | data[p]
                p += 1
            out.append(data[p:p + size].decode("utf-8", "replace"))
        else:
            size = struct.unpack_from("<H", data, p)[0]
            p += 2
            if size & 0x8000:
                size = (size & 0x7FFF) << 16 | struct.unpack_from("<H", data, p)[0]
                p += 2
            out.append(data[p:p + size * 2].decode("utf-16-le", "replace"))
    return out


def copy(source, to):
    if sys.platform == "darwin":    # -c shares the blocks of a file on the same disk, so that this takes no time
        done = subprocess.run(["/bin/cp", "-c", str(source), str(to)], capture_output=True, text=True)
        if done.returncode == 0:
            return
    shutil.copyfile(source, to)


def unpack(source, folder):
    """Copies the APKs in a file, which is one itself or a zip of them, to the folder. Returns their paths."""
    folder.mkdir(parents=True)
    try:
        with zipfile.ZipFile(source) as z:
            names = z.namelist()
            if "AndroidManifest.xml" in names:
                copy(source, folder / "0.apk")
                return [folder / "0.apk"]
            if "base/manifest/AndroidManifest.xml" in names:
                raise Problem("This is an app bundle for the Play Store. Build APKs from it first, for example with bundletool.", "INSTALL_PARSE_FAILED_NOT_APK")
            apks = [n for n in names if n.lower().endswith(".apk") and not n.startswith("__MACOSX/")]
            # bundletool also adds whole APKs for old phones, or one for all of them.
            apks = [n for n in apks if not n.startswith("standalones/")] or apks
            out = []
            for i, name in enumerate(apks):
                with z.open(name) as inside, open(folder / f"{i}.apk", "wb") as file:
                    shutil.copyfileobj(inside, file, 1 << 20)
                out.append(folder / f"{i}.apk")
            if out:
                return out
    except (zipfile.BadZipFile, NotImplementedError, RuntimeError, ValueError):
        pass
    except OSError as e:
        raise Problem(f"The file cannot be read: {e.strerror or e}") from e
    raise Problem(explain("INSTALL_PARSE_FAILED_NOT_APK")[2], "INSTALL_PARSE_FAILED_NOT_APK")


OTHER_PROCESSOR = re.compile(r"config\.(armeabi|armeabi_v7a|x86|x86_64|mips|mips64)$")


def sort_out(sources, folder):
    """Copies files and finds out which apps they are. Returns [{"package", "code", "files": folder, "apk"} or {"file", "problem"}]."""
    apps, parts = [], {}
    for n, source in enumerate(map(Path, sources)):
        try:
            for apk in unpack(source, folder / f"in{n}"):
                about = manifest(apk)
                parts.setdefault(about["package"], []).append((about, apk))
        except Problem as e:
            apps.append({"file": source.name, "problem": e})
    for package, all in parts.items():
        chosen = {}     # by split: a bundle can bring the same part for several versions of Android
        for about, apk in all:
            split = about["split"]
            if split and OTHER_PROCESSOR.search(split) and len(all) > 2:
                continue
            fits = about["minSdk"] <= NEWEST
            if split not in chosen or (fits, about["code"], about["minSdk"]) > chosen[split][0]:
                chosen[split] = ((fits, about["code"], about["minSdk"]), about, apk)
        app = {"package": package}
        apps.append(app)
        if None not in chosen:
            app["file"] = package
            app["problem"] = Problem("The main APK of this app is missing. Install all of its APK files together.", "INSTALL_FAILED_MISSING_SPLIT")
            continue
        code = chosen[None][1]["code"]
        app["files"] = folder / slug(package)
        app["files"].mkdir(parents=True)
        for split, (_, about, apk) in chosen.items():
            if about["code"] == code:
                os.replace(apk, app["files"] / (f"split_{slug(split)}.apk" if split else "base.apk"))
        app.update(code=code, apk=app["files"] / "base.apk")
    return apps


def slug(text):
    return re.sub(r"[^A-Za-z0-9._-]+", "-", text).strip("-.") or "app"


# --- installing ----------------------------------------------------------------

def install(apksim, instance, files):
    """apksim's own install. Raises Problem."""
    done = apksim("install", "--instance", instance, files)
    text = done.stdout + "\n" + done.stderr
    if re.search(r"(?m)^Success: ", text):
        return
    failure = re.search(r"(?m)^Failure \[([A-Z_]+)", text)
    code = failure.group(1) if failure else "INSTALL_FAILED_INTERNAL_ERROR"
    raise Problem(explain(code)[2], code)


def uninstall(apksim, app, installed):
    """Removes an app and, if nothing else is in it, empties its sandbox."""
    instance = app["instance"]
    done = apksim("uninstall", "--instance", instance, app["package"])
    if Path(app["apk"]).exists():
        lines = [line for line in (done.stderr + done.stdout).splitlines() if line.startswith(("Failure", "droidsim"))]
        raise Problem("The app could not be removed" + (f": {lines[-1]}" if lines else "."), "DELETE_FAILED_INTERNAL_ERROR")
    if not any(other["instance"] == instance for other in installed().values()):
        apksim("reset", instance)


def forget_documents(package):
    """What the user let an app keep (see Access.java) goes with the app."""
    file = Path(os.environ.get("APKBOX_HOME", Path.home() / ".apkbox")) / "files/.apkbox/grants.db"
    if file.exists():
        db = sqlite3.connect(file, timeout=10)
        with contextlib.suppress(sqlite3.Error), db:
            db.execute("DELETE FROM grants WHERE app=?", (package,))
        db.close()


class Job:
    def __init__(self, id, kind, asker=None, ask=True):
        self.id, self.kind, self.asker, self.ask = id, kind, asker, ask
        self.state, self.apps, self.now = "reading", [], 0
        self.file = ""
        self.over = threading.Event()   # it has ended, or the user has answered no
        self.closed = threading.Event() # and its sheet is gone
        self.code = None                # what went wrong first, as Android calls it

    def result(self):
        """For the app that asked."""
        package = self.apps[0].get("package") if self.apps else None
        if self.state == "done":
            return {"status": 0, "code": 1, "package": package, "message": "INSTALL_SUCCEEDED" if self.kind == "install" else "DELETE_SUCCEEDED"}
        if self.kind == "uninstall":
            cancelled = self.state == "cancelled"
            return {"status": 3 if cancelled else 1, "code": -5 if cancelled else -1, "package": package,
                    "message": "DELETE_FAILED_ABORTED" if cancelled else self.code or "DELETE_FAILED_INTERNAL_ERROR"}
        code = "INSTALL_FAILED_ABORTED" if self.state == "cancelled" else self.code or "INSTALL_FAILED_INTERNAL_ERROR"
        number, status, _ = explain(code)
        return {"status": status, "code": number, "package": package, "message": code}


class Installer:
    """Callbacks:
    installed() -> {id: {"instance", "package", "apk"}}: every installed app.
    apksim(*args) -> the finished process of one apksim command.
    stop(id, for_good): end an app. For good means that it is being removed; else its alarms and notifications stay.
    changed(job or None): what view() says has changed; the job is one that has just come up, or whose turn has ended.
    may_ask(instance): whether an app may still put its question on the screen.
    news(what, package): tell the other apps; what is "removing", "removed", "added" or "replaced".
    own: packages that belong to the phone itself, and so can be neither removed nor replaced.
    """
    Problem = Problem
    WAIT = 180  # seconds that opening an app waits for it to be replaced

    def __init__(self, folder, installed, apksim, stop, changed=lambda job: None, may_ask=lambda instance: True,
                 news=lambda what, package: None, own=lambda: ()):
        self.folder = Path(folder)
        self.installed, self.apksim, self.stop, self.changed, self.may_ask, self.news, self.own = installed, apksim, stop, changed, may_ask, news, own
        self.lock = threading.Condition()
        self.working = threading.Lock()     # apksim works on one app at a time
        self.current, self.waiting = None, []
        self.busy = set()                   # ids of apps that are being replaced or removed
        self.count = 0
        self.closed = False
        shutil.rmtree(self.folder, ignore_errors=True)  # left over from a phone that did not end properly
        self.folder.mkdir(parents=True, mode=0o700)

    # The queue

    def new(self, kind, asker=None, ask=True):
        with self.lock:
            self.count += 1
            return Job(self.count, kind, asker, ask)

    def offer(self, files, asker=None, ask=True):
        """Install files, after asking on the phone's screen or, if the user has chosen them on the Mac, at once."""
        job = self.new("install", asker, ask)
        job.file = Path(files[0]).name if len(files) == 1 else ""
        job.sources = list(files)
        return self.add(job)

    def offer_removal(self, id, asker=None):
        job = self.new("uninstall", asker)
        app = self.installed().get(id)
        package = app["package"] if app else id.split("/")[-1]
        job.apps = [{"id": id, "package": package, "apk": app["apk"]}] if app else [{"package": package, "problem": Problem("This app is not installed.")}]
        if package in self.own():
            job.apps[0]["problem"] = Problem("This app belongs to the phone itself.", "DELETE_FAILED_INTERNAL_ERROR")
        job.state = "failed" if "problem" in job.apps[0] else "asked"
        if job.state == "failed":
            job.over.set()
        return self.add(job)

    def add(self, job):
        if job.kind == "install":
            threading.Thread(target=self.read, args=(job,), daemon=True).start()
        with self.lock:
            if self.closed:
                self.end(job, "cancelled")
                return job
            self.waiting.append(job)
            if self.current and self.current.state == "done":   # nothing left to say, so it makes way
                self.end(self.current, "done")
                self.current = None
        self.next()
        return job

    def next(self):
        """Bring up the job whose turn it is, if there is none now."""
        with self.lock:
            while not self.current and self.waiting:
                job = self.waiting.pop(0)
                if job.asker and not self.may_ask(job.asker):   # the user has gone elsewhere since
                    self.end(job, "cancelled")
                    continue
                self.current = job
            job = self.current
        self.changed(job)
        self.go_on(job)

    def end(self, job, state):
        job.state = state
        job.over.set()
        job.closed.set()
        threading.Thread(target=self.tidy, args=(job,), daemon=True).start()

    def tidy(self, job):
        reading = getattr(job, "reader", None)
        if reading and reading is not threading.current_thread():
            reading.join()
        shutil.rmtree(self.folder / str(job.id), ignore_errors=True)

    def read(self, job):
        job.reader = threading.current_thread()
        try:
            apps = sort_out(job.sources, self.folder / str(job.id))
        except OSError as e:
            apps = [{"file": job.file, "problem": Problem(f"The files cannot be read: {e.strerror or e}")}]
        for app in apps:
            if "problem" not in app:
                self.compare(app)
        with self.lock:
            if job.state != "reading":
                return  # cancelled
            job.apps = apps
            good = [app for app in apps if "problem" not in app]
            job.code = next((app["problem"].code for app in apps if "problem" in app), None)
            job.state = "failed" if not good else "asked" if job.ask else "ready"
            if job.state == "failed":
                job.over.set()
            shown = job is self.current
        if shown:
            self.changed(job)
            self.go_on(job)

    def compare(self, app):
        """With what is installed: the sandbox it goes to, and whether it can replace what is there."""
        package = app["package"]
        if package in self.own():
            app["problem"] = Problem("This app belongs to the phone itself.", "INSTALL_FAILED_UPDATE_INCOMPATIBLE")
            return
        app["id"] = place(self.installed(), package)
        there = self.installed().get(app["id"])
        app["old"] = ""
        if there:
            try:
                before = manifest(there["apk"])
                app["old"], app["oldCode"] = before["version"] or str(before["code"]), before["code"]
                if app["code"] < before["code"]:
                    code = "INSTALL_FAILED_VERSION_DOWNGRADE"
                    app["problem"] = Problem(explain(code)[2], code)
            except Problem:
                pass    # the installed one is damaged, so anything is better

    def go_on(self, job):
        with self.lock:
            if not job or job.state != "ready":
                return
            job.state = "working"
        threading.Thread(target=self.work, args=(job,), daemon=True).start()

    # What the user does

    def answer(self, id, what):
        """ok, cancel, close or open, from the sheet. Returns the id of the app of a finished job, for opening it."""
        with self.lock:
            job = self.current
            if not job or str(job.id) != str(id):
                return None
            if what == "ok" and job.state == "asked":
                job.state = "ready"
            elif what in ("cancel", "close") and job.state in ("reading", "asked"):
                self.end(job, "cancelled")
                self.current = None
            elif what in ("cancel", "close", "open") and job.state in ("done", "failed"):
                self.end(job, job.state)
                self.current = None
            else:
                return None
            app = job.apps[0].get("id") if job.state == "done" else None
        self.next()
        return app

    def leave(self):
        """The user went elsewhere, which is a no. What is being installed goes on."""
        job = self.current
        if job:
            self.answer(job.id, "close")

    # The work

    def work(self, job):
        for n, app in enumerate(job.apps):
            job.now = n
            if "problem" in app:
                continue
            self.changed(job)
            try:
                if job.kind == "install":
                    self.replace(app)
                else:
                    self.remove(app["id"])
            except Problem as e:
                app["problem"] = e
                job.code = job.code or e.code
            except Exception as e:  # such as apksim not answering
                app["problem"] = Problem(str(e) or repr(e))
        with self.lock:
            job.state = "failed" if any("problem" in app for app in job.apps) else "done"
            job.over.set()
        self.changed(job)

    def replace(self, app):
        id, package = app["id"], app["package"]
        there = self.installed().get(id)
        with self.working, self.closed_for(id):
            if there:
                self.stop(id, False)
            install(self.apksim, id.split("/")[0], app["files"])
        self.news("replaced" if there else "added", package)

    def remove(self, id):
        app = self.installed().get(id)
        if not app:
            raise Problem("This app is not installed.")
        if app["package"] in self.own():
            raise Problem("This app belongs to the phone itself.")
        self.news("removing", app["package"])
        with self.working, self.closed_for(id):
            self.stop(id, True)
            uninstall(self.apksim, app, self.installed)
            forget_documents(app["package"])
        self.news("removed", app["package"])

    def now(self, files):
        """Without a word on the phone's screen, for a command on the Mac. Returns [(package or file, problem or None)]."""
        job = self.new("install", ask=False)
        folder = self.folder / str(job.id)
        out = []
        try:
            for app in sort_out(files, folder):
                try:
                    if "problem" not in app:
                        self.compare(app)
                    if "problem" in app:
                        raise app["problem"]
                    self.replace(app)
                    out.append((app["package"], None))
                except Exception as e:
                    out.append((app.get("package") or app["file"], str(e) or repr(e)))
        finally:
            shutil.rmtree(folder, ignore_errors=True)
        return out

    def closed_for(self, id):
        return Closed(self, id)

    def wait_for(self, id):
        """Until an app is not being replaced. Returns whether it is free."""
        with self.lock:
            return self.lock.wait_for(lambda: id not in self.busy, self.WAIT)

    def finish(self):
        """The phone closes. What apksim is doing is finished first, so that no app is left half installed."""
        with self.lock:
            self.closed = True
            jobs, self.waiting = [*self.waiting, *([self.current] if self.current else [])], []
            for job in jobs:
                if job.state in ("reading", "asked", "ready"):
                    job.state = "cancelled"
                job.over.set()
                job.closed.set()
        if self.working.acquire(timeout=60):
            self.working.release()
        shutil.rmtree(self.folder, ignore_errors=True)

    # For the launcher

    def view(self):
        """What the sheet shows, or None."""
        with self.lock:
            job = self.current
            if not job:
                return None
            return {"id": job.id, "kind": job.kind, "state": "working" if job.state == "ready" else job.state, "now": job.now, "file": job.file,
                    "asker": job.asker or "",
                    "apps": [{"id": app.get("id", ""), "package": app.get("package", ""), "file": app.get("file", ""), "apk": str(app.get("apk", "")),
                              "old": app.get("old", ""), "oldCode": app.get("oldCode", 0), "problem": str(app.get("problem", ""))} for app in job.apps]}


class Closed:
    """While an app is replaced or removed, nothing opens it."""

    def __init__(self, installer, id):
        self.installer, self.id = installer, id

    def __enter__(self):
        with self.installer.lock:
            self.installer.busy.add(self.id)

    def __exit__(self, *_):
        with self.installer.lock:
            self.installer.busy.discard(self.id)
            self.installer.lock.notify_all()


def place(installed, package):
    """The id of an app: where it is installed, preferring the sandbox that adb installs into, or a new one of its own."""
    ids = [id for id, app in installed.items() if app["package"] == package]
    return min(ids, key=lambda id: (id.split("/")[0] != package, id), default=f"{package}/{package}")
