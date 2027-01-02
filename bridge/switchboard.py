"""The phone's side of what apps do with each other: it starts apps, shows one of them, and opens web links.

Apps ask at the Unix socket apkbox.sock in the bus folder. Every connection carries one line of JSON and gets one back,
{"ok": true} or {"error": "why"}. Intents and results never come here; apps pass those on between themselves.

    {"open": ID, "for": INSTANCE}       start an app without a screen, unless it runs; answers once other apps can reach it
    {"show": INSTANCE, "for": INSTANCE} show an app that was just asked to open an activity
    {"side": PROCESS, "for": INSTANCE} start a process for an isolated service of this app
    {"process": NAME, "for": INSTANCE} start another process of this app, for a service whose android:process is NAME
    {"back": INSTANCE, "for": INSTANCE} the app in "for" finished what this one had asked it: show this one again
    {"home": true, "for": INSTANCE}     show the home screen
    {"browse": URL, "for": INSTANCE}    open an http or https link in the Mac's browser
    {"install": [FILE…], "for": INSTANCE}       ask the user whether to install these APKs. The answer comes once that is done:
    {"uninstall": PACKAGE, "for": INSTANCE}     {"status": PackageInstaller's, "code": PackageManager's, "message", "package"}
                                                With "closed": true it waits until the sheet has closed as well
    {"tapped": PACKAGE, "for": INSTANCE}    from the home screen: the user touched a widget of this app, which may open an activity now
    {"shortcut": SHORTCUT, "of": ID, "for": INSTANCE}   from the home screen: open an app with one of its shortcuts
    {"add": [FILE…]}                    from outside (`capdroid add`): install without asking -> {"added": [[PACKAGE, PROBLEM]…]}
    {"offer": [FILE…]}                  from outside (Finder): ask on the screen, and do not wait for the answer
    {"remove": ID}                      from outside (`capdroid remove`): uninstall without asking
    {"view": URL, "package": PACKAGE}   from outside (`capdroid open-link`, adb): open a link in the app that takes it
    {"set": {NAME: VALUE}}              from outside (`capdroid language`, `textsize`, `location`): change this for the whole phone
    {"permit": ID, "action": "grant" or "revoke", "permission": NAME}   from outside (`capdroid permissions`)

"show", "back", "home", "browse", "install" and "uninstall" do something only for the app in front, or for one that was in front seconds ago: as
on Android, an app in the background cannot put anything on the screen.

The phone asks a running app at INSTANCE.phone in the same way:

    {"view": URL, "package": PACKAGE}   open a link; the app's side of this (see Phone.java) knows which app takes it
    {"am": "start", "words": [WORD…]}   what follows adb's `am start` or `am broadcast`; the answer has "intent", and for a
                                        broadcast "result", "data" and "extras"
    {"permissions": true}               the user changed what this app may do: read that again
    {"shortcut": SHORTCUT}              start the intents of one of its shortcuts
    {"main": true}                      start its main activity, if it runs without a screen
    {"news": WHAT, "package": PACKAGE}  an app was "added", "replaced" or "removed", or is "removing" now; "myself": this app was replaced
    {"receives": ACTION, "package": PACKAGE}    whether the manifest of an app has a receiver for a broadcast to it -> "receives"

See events.py for "system" and "takers".

apps.json lists the installed apps: [{"id", "instance", "package", "apk"}], and "stopped": true for those in Android's stopped state.
"""
import json
import os
import socket
import struct
import threading
import time
from pathlib import Path
from urllib.parse import urlsplit


class Refused(Exception):
    pass


class Switchboard:
    """Callbacks:
    apps() -> {id: {"instance", "package", "apk"}}: every installed app.
    open(id): start this app without a screen (apksim's --no-activity) with APKBOX_ON_DEMAND=1, unless it runs. It then
        ends by itself when nothing uses it. Returns what went wrong, if anything.
    show(instance): put this app in the window once it has drawn; None is the home screen.
    browse(url): open a web link on the Mac.
    front() -> the instance in the window, or None for the home screen.
    helper() -> an instance that can look up links for {"view": …} when no app is in front, or None.
    installer: an Installer, see installer.py. key_for(package) -> the id of an installed app, or None.
    shortcut(id, shortcut): open an app with one of its shortcuts. Returns what went wrong, if anything.
    up: is set once the phone has started.
    settle(wish): does what the phone itself keeps, such as permissions. Raises an exception with the reason if it cannot.
    """
    GRACE = 10  # seconds after leaving the front in which an app may still open something, as on Android
    START = 20  # seconds an app may take to start

    def __init__(self, bus, apps, open, show, browse, front, helper=lambda: None, installer=None, key_for=lambda package: None, up=None, settle=None, shortcut=None):
        self.bus = Path(bus)
        self.apps, self.open, self.show, self.browse, self.front, self.helper = apps, open, show, browse, front, helper
        self.installer, self.key_for, self.up = installer, key_for, up
        self.change = None      # change({name: value}): choose something for the whole phone
        self.side = lambda instance, name: None     # starts a process for an isolated service: see sides.py
        self.process = lambda instance, name: None  # starts another process of this app: see sides.py
        self.settle, self.shortcut = settle, shortcut
        self.server = None
        self.written = None
        self.recent = {}        # instance -> when it was last seen in front
        self.starting = {}      # app id -> its lock, so that two apps asking for one start it once
        self.lock = threading.Lock()

    def start(self):
        self.bus.mkdir(parents=True, exist_ok=True)
        self.publish()
        door = self.bus / "apkbox.sock"
        door.unlink(missing_ok=True)
        self.server = socket.socket(socket.AF_UNIX)
        self.server.bind(str(door))
        os.chmod(door, 0o600)
        self.server.listen(16)
        threading.Thread(target=self.serve, args=(self.server,), daemon=True).start()

    def stop(self):
        if self.server:
            self.server.close()
            self.server = None
        (self.bus / "apkbox.sock").unlink(missing_ok=True)

    def publish(self):
        """Write apps.json if the installed apps changed, and remember who is in front. Call it now and then."""
        rows = [{"id": id, **{k: str(app[k]) for k in ("instance", "package", "apk")}, **({"stopped": True} if app.get("stopped") else {})} for id, app in sorted(self.apps().items())]
        text = json.dumps(rows)
        with self.lock:
            if text != self.written:
                part = self.bus / "apps.part"
                part.write_text(text)
                os.replace(part, self.bus / "apps.json")
                self.written = text
        self.look()

    def look(self):
        front = self.front()
        if front:
            self.recent[front] = time.monotonic()
        return front

    def touched(self, instance):
        """The user acted on something of this app outside its window, such as a notification: it may open an activity."""
        self.recent[instance] = time.monotonic()

    # Requests from apps

    def serve(self, server):
        while True:
            try:
                peer, _ = server.accept()
            except OSError:
                return  # stopped
            threading.Thread(target=self.answer, args=(peer,), daemon=True).start()

    def answer(self, peer):
        with peer:
            try:
                if not same_user(peer):
                    return
                peer.settimeout(5)
                with peer.makefile("rb") as lines:
                    wish = json.loads(lines.readline(1 << 16))
                reply = {"ok": True, **(self.do(wish) or {})}
            except Refused as e:
                reply = {"error": str(e)}
            except (OSError, ValueError, KeyError, TypeError, AttributeError) as e:
                reply = {"error": f"not understood: {e!r}"}
            try:
                peer.sendall(json.dumps(reply).encode() + b"\n")
            except OSError:
                pass  # it no longer waits

    def do(self, wish):
        if "view" in wish:
            return self.view(wish["view"], wish.get("package"))
        if "add" in wish:
            return {"added": self.installer.now(files(wish["add"]))}
        if isinstance(wish.get("set"), dict):
            if not self.change:
                raise Refused("this phone cannot change that")
            return self.change(wish["set"])
        if "offer" in wish:
            self.up.wait(60)
            self.installer.offer(files(wish["offer"]))
            return
        if "remove" in wish:
            try:
                return self.installer.remove(wish["remove"])
            except Exception as e:  # it was running elsewhere, for example
                raise Refused(str(e))
        if wish.keys() & {"permit", "settings", "set", "fingerprint", "gboard", "stop", "clear", "sizes"}:   # see settings.py
            try:
                return self.settle(wish)
            except Exception as e:
                raise Refused(str(e))
        asking = wish["for"]
        if "open" in wish:
            return self.bring_up(wish["open"])
        if "side" in wish:
            number = self.side(asking, wish["side"])
            if not number:
                raise Refused(f"{wish['side']} did not start")
            return {"number": number}
        if "process" in wish:
            number = self.process(asking, wish["process"])
            if not number:
                raise Refused(f"{wish['process']} did not start")
            return {"number": number}
        front = self.look()
        home = front is None and asking not in {app["instance"] for app in self.apps().values()}
        if "tapped" in wish:
            for app in self.apps().values():
                if home and app["package"] == wish["tapped"]:
                    self.touched(app["instance"])
            return
        if "shortcut" in wish:
            if not home:
                raise Refused("only the home screen opens shortcuts")
            wrong = self.shortcut(wish["of"], wish["shortcut"])
            if wrong:
                raise Refused(wrong)
            return
        if "back" in wish:
            if front != asking:
                raise Refused(f"{asking} is not in front")
            if self.installer and any(id.startswith(asking + "/") for id in self.installer.busy.copy()):
                raise Refused(f"{asking} did not go back: it is being replaced")
        elif front != asking and not (home and "show" in wish) and time.monotonic() - self.recent.get(asking, float("-inf")) > self.GRACE:
            raise Refused(f"{asking} is in the background")
        if "install" in wish or "uninstall" in wish:
            until = time.monotonic() + 1.5
            while self.look() != asking and time.monotonic() < until:   # it has just been opened, and is not in front yet
                time.sleep(0.05)
            job = self.installer.offer(files(wish["install"]), asking) if "install" in wish \
                else self.installer.offer_removal(self.key_for(wish["uninstall"]) or wish["uninstall"], asking)
            (job.closed if wish.get("closed") else job.over).wait()
            return job.result()
        if "browse" in wish:
            self.browse(web_link(wish["browse"]))
        elif "home" in wish:
            self.show(None)
        else:
            instance = wish["back"] if "back" in wish else wish["show"]
            if instance not in {app["instance"] for app in self.apps().values()}:
                raise Refused(f"no app in {instance}")
            self.show(instance)
        self.look()

    def bring_up(self, id):
        app = self.apps().get(id)
        if not app:
            raise Refused(f"{id} is not installed")
        with self.lock:
            starting = self.starting.setdefault(id, threading.Lock())
        with starting:
            if self.reachable(app["package"]):
                return
            wrong = self.open(id)
            if wrong:
                raise Refused(wrong)
            deadline = time.monotonic() + self.START
            while not self.reachable(app["package"]):
                if time.monotonic() > deadline:
                    raise Refused(f"{app['package']} did not start in time")
                time.sleep(0.02)

    def reachable(self, package):
        """Whether an app is on the bus: it has a file named after its uid, with a socket next to it. See Bus.java."""
        for file in self.bus.iterdir():
            if file.name.isdigit() and file.read_text() == package:
                with socket.socket(socket.AF_UNIX) as s:
                    return s.connect_ex(str(file) + ".sock") == 0
        return False

    # What the phone asks

    def ask(self, instance, wish, wait=30):
        with socket.socket(socket.AF_UNIX) as s:
            s.settimeout(wait)
            try:
                s.connect(str(self.bus / f"{instance}.phone"))
                s.sendall(json.dumps(wish).encode() + b"\n")
                with s.makefile("rb") as lines:
                    reply = json.loads(lines.readline())
            except (OSError, ValueError) as e:
                raise Refused(f"{instance} does not answer: {e}")
        if "error" in reply:
            raise Refused(reply["error"])
        return reply

    def view(self, url, package=None):
        """Open a link from outside. Raises Refused with the reason if nothing does."""
        if not urlsplit(url).scheme:
            raise Refused(f"not a link: {url}")
        instance = self.front()
        if not instance or not (self.bus / f"{instance}.phone").exists():  # none, or it has just ended
            instance = self.helper()
        if not instance:
            raise Refused("no app is running that could look up links")
        self.touched(instance)
        self.ask(instance, {"view": url, **({"package": package} if package else {})})

    def tell(self, instance, wish):
        """Something an app may want to know, if it runs."""
        try:
            return self.ask(instance, wish, wait=5)
        except Refused:
            return {}

    def receives(self, package, action):
        instance = self.helper()
        return bool(instance and self.tell(instance, {"receives": action, "package": package}).get("receives"))

    def am(self, what, words):
        """adb's `am start` or `am broadcast`. Returns the app's answer. Broadcasts come from the helper, not the app in front."""
        instance = self.front() if what == "start" else None
        if not instance or not (self.bus / f"{instance}.phone").exists():
            instance = self.helper()
        if not instance:
            raise Refused("no app is running that could look this up")
        self.touched(instance)
        return self.ask(instance, {"am": what, "words": words}, wait=60)

    def main(self, instance):
        """The user opens an app that runs without a screen: its main activity starts in the process that is there."""
        self.ask(instance, {"main": True})


def files(paths):
    if not isinstance(paths, list) or not paths or not all(isinstance(p, str) and os.path.isfile(p) for p in paths):
        raise Refused("no such file")
    return paths


def web_link(url):
    parts = urlsplit(url)
    if parts.scheme.lower() not in ("http", "https") or not parts.hostname or url != url.strip() or not url.isprintable():
        raise Refused(f"not a web link: {url}")
    return url


def same_user(peer):
    """Only this user's processes. The socket's permissions say so too."""
    if not hasattr(socket, "LOCAL_PEERCRED"):  # Linux
        return struct.unpack("3i", peer.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))[1] == os.getuid()
    return struct.unpack("2I", peer.getsockopt(0, socket.LOCAL_PEERCRED, 8))[1] == os.getuid()  # struct xucred
