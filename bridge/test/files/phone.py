"""A phone without a window for test/files: Switchboard with apksim behind it, and a user who does what app one says.

    phone.py FOLDER NUMBER     apps one, two and three from FOLDER, in instances files-NAME-NUMBER
"""
import atexit
import http.server
import json
import os
import re
import struct
import subprocess
import sys
import threading
import time
import zlib
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent.parent))
from switchboard import Switchboard  # noqa: E402

folder, number = Path(sys.argv[1]), sys.argv[2]
APPS = {f"files-{name}-{number}/dev.apkbox.files.{name}": {"instance": f"files-{name}-{number}", "package": f"dev.apkbox.files.{name}", "apk": folder / f"{name}.apk"}
        for name in ("one", "two", "three")}
ONE, TWO, THREE = APPS
files, bus = folder / "files", folder / "b"
failures, processes, front = 0, {}, None


def sim(*args):
    return subprocess.run([os.environ["CAPDROID_ENGINE"], *map(str, args)], capture_output=True, text=True, timeout=30)


def start(id, *args, **env):
    app = APPS[id]
    settings = dict(os.environ, APKBOX_BUS=str(bus), DYLD_INSERT_LIBRARIES=str(HERE.parent.parent / "bridge.dylib"), APKBOX_FILES=str(files),
                    APKBOX_PHOTOS=str(folder / "photos"), DROIDSIM_URL_OPENER="/usr/bin/false", **env)
    with open(folder / f"{app['instance']}.log", "a") as log:
        processes[id] = subprocess.Popen([os.environ["CAPDROID_ENGINE"], "run", app["package"], "--instance", app["instance"], "--headless", "--timeout", "150", *args],
                                         stdout=log, stderr=subprocess.STDOUT, env=settings)


def running(id):
    return id in processes and processes[id].poll() is None


def bring_up(id):
    if running(id):
        processes[id].wait(5)
    start(id, "--no-activity", APKBOX_ON_DEMAND="1")


def show(instance):
    global front
    front = instance


def check(what, good, seen=""):
    global failures
    failures += not good
    print(("pass  " if good else "FAIL  ") + what + ("" if good else f": {seen}"), flush=True)


def until(test, seconds=10):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if test():
            return True
        time.sleep(0.05)
    return False


def views():
    rows = []

    def walk(node):
        for each in node if isinstance(node, list) else node.values() if isinstance(node, dict) else ():
            walk(each)
        if isinstance(node, dict):
            rows.append(node)
    try:
        walk(json.loads(sim("ctl", APPS[ONE]["instance"], "dump-views").stdout))
    except ValueError:
        pass
    return rows


def view(name):
    for row in views():
        if name in (row.get("text"), row.get("desc")):
            return row.get("bounds")


def text(path):
    try:
        return (files / path).read_text().strip()
    except (OSError, UnicodeDecodeError) as e:
        return repr(e)


def script(does, rest):
    """What app one asks of its user."""
    instance = APPS[ONE]["instance"]
    if does in ("tap", "sees"):
        found = []
        if not until(lambda: found.append(view(rest)) or found[-1] and found[-1] == view(rest)):  # it has stopped moving
            check(f"there is {rest}", False, [row["text"] for row in views() if row.get("text")])
        elif does == "tap":
            width = min(right for left, top, right, bottom in (row["bounds"] for row in views() if row.get("bounds")) if left == top == 0 and bottom > 800)
            if found[-1][2] > width:    # one of the places that are out of sight
                y = (found[-1][1] + found[-1][3]) // 2
                sim("input", "--instance", instance, "swipe", width * 9 // 10, y, width // 10, y, 300)
                until(lambda: found.append(view(rest)) or found[-1] == found[-2] and found[-1][2] <= width)
            left, top, right, bottom = found[-1]
            sim("input", "--instance", instance, "tap", (left + right) // 2, (top + bottom) // 2)
    elif does == "size":  # the picker is laid out again, and keeps what is chosen
        sim("ctl", instance, "resize", *rest.split())
    elif does == "key":
        sim("input", "--instance", instance, "key", rest)
    elif does == "type":
        sim("input", "--instance", instance, "text", rest)
    elif does == "has":
        path, _, wanted = rest.partition(" ")
        check(f"{path} on the Mac", until(lambda: text(path) == wanted, 5), text(path))
    elif does == "lacks":
        check(f"no {rest} on the Mac", not (files / rest).exists())
    elif does == "drop":
        (files / rest).write_text("dropped")
    elif does == "saw":
        log = folder / f"{APPS[TWO]['instance']}.log"
        check("app two saw " + rest, until(lambda: re.search("FILESTEST2 *: saw " + re.escape(rest) + "$", log.read_text(errors="replace"), re.M)),
              re.findall("FILESTEST2.*", log.read_text(errors="replace")))
    elif does == "shot" and os.environ.get("SHOTS"):  # a folder for pictures of the picker
        time.sleep(1)
        for look in ("dark", "light"):
            sim("ctl", instance, "night", "yes" if look == "dark" else "no")
            time.sleep(1)
            sim("screenshot", "--instance", instance, Path(os.environ["SHOTS"]) / f"{rest}-{look}.png")


def follow(id):
    """Prints what a test app says, and does what it asks for, until it is done."""
    log = folder / f"{APPS[id]['instance']}.log"
    at = log.stat().st_size if log.exists() else 0

    def rest():
        global failures
        done, seen = False, 0
        while not done and running(id):
            time.sleep(0.05)
            lines = log.read_bytes()[at:].decode(errors="replace").split("\n")
            for line in lines[seen:-1]:
                said = re.search(r"FILESTEST *: (.*)", line)
                if not said:
                    continue
                if said[1].startswith("phone "):
                    script(*said[1].split(" ", 2)[1:])
                elif said[1] == "done":
                    done = True
                else:
                    failures += said[1].startswith("FAIL")
                    print(said[1], flush=True)
            seen = max(seen, len(lines) - 1)
        check(f"{APPS[id]['package']} got to the end", done)
    return rest


def close():
    for id in APPS:
        if running(id):
            sim("ctl", APPS[id]["instance"], "quit")
    for id in list(processes):
        try:
            processes[id].wait(8)
        except subprocess.TimeoutExpired:
            processes[id].kill()


class Web(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        body = b"from the web"
        self.send_response(200)
        self.send_header("Content-Type", "text/plain")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):
        pass


def picture(file):
    chunk = lambda kind, data: struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))  # noqa: E731
    rows = b"".join(b"\0" + b"\x20\x80\xf0" * 640 for _ in range(480))
    file.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 640, 480, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


for each in ("Download/deep", "Documents/Work/sub", "Documents/Worker"):
    (files / each).mkdir(parents=True)
for path, what in {"Download/notes.txt": "hello", "Download/other.txt": "other", "Download/deep/in.txt": "in", "Documents/Private.txt": "private",
                   "Documents/Work/a.txt": "A", "Documents/Worker/x.txt": "x", "../secret.txt": "secret"}.items():
    (files / path).write_text(what)
picture(files / "Download/photo.png")
(files / "Documents/Work/link").symlink_to("/etc")
(files / "Documents/Work/file").symlink_to(folder / "secret.txt")
own = Path(os.environ["DROIDSIM_ROOT"]) / "run" / APPS[THREE]["instance"] / "sdcard/Download"
own.mkdir(parents=True)
(own / "mine.txt").write_text("mine")

for each in [threading.Thread(target=sim, args=("install", "--instance", app["instance"], app["apk"])) for app in APPS.values()]:
    each.start()
    each.join()
atexit.register(lambda: [each.kill() for each in processes.values() if each.poll() is None])
web = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Web)
threading.Thread(target=web.serve_forever, daemon=True).start()
for again in (False, True):
    board = Switchboard(bus, lambda: APPS, bring_up, show, print, lambda: front, lambda: APPS[ONE]["instance"])
    board.start()
    front = APPS[ONE]["instance"]
    one = follow(ONE)
    start(ONE, "--es", "web", f"http://127.0.0.1:{web.server_port}", *(["--es", "again", "yes"] if again else []))
    one()
    if again:
        three = follow(THREE)
        start(THREE)
        three()
    close()
    board.stop()
# On the Mac
home = dict(os.environ, APKBOX_HOME=str(folder))
tool = HERE.parent.parent.parent / "capdroid"
(folder / "up").mkdir()
(folder / "up/notes.txt").write_text("another")
added = subprocess.run([tool, "files", "add", folder / "up/notes.txt", folder / "up/notes.txt"], capture_output=True, text=True, env=home)
check("capdroid files add keeps what is there", text("Download/notes.txt") == "again" and text("Download/notes (1).txt") == text("Download/notes (2).txt") == "another", added)
said = subprocess.run([tool, "files"], capture_output=True, text=True, env=home)
check("capdroid files", said.stdout.strip() == str(files), said)
bad = [subprocess.run([tool, "files", "add", *what], capture_output=True, text=True, env=home).returncode for what in ([], [folder / "up"], [folder / "none"])]
check("only files can be added", all(bad) and not list(files.glob(".*.part")), bad)
os.environ["APKBOX_HOME"] = str(folder)
import installer  # noqa: E402
import sqlite3  # noqa: E402
rows = lambda: [app for (app,) in sqlite3.connect(files / ".apkbox/grants.db").execute("SELECT DISTINCT app FROM grants")]  # noqa: E731
before = rows()
installer.forget_documents(APPS[ONE]["package"])
check("what an app kept goes with the app", APPS[ONE]["package"] in before and APPS[ONE]["package"] not in rows(), (before, rows()))
check("app three's own file is still there", (own / "mine.txt").read_text() == "mine")
sys.exit(1 if failures else 0)
