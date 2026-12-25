"""A phone with its window, which stays off the Mac's screen, for a test to use as a user would. See hook.swift."""
import json, os, socket, subprocess, sys, zlib, struct
from phone import *

HOOK = B / "hook"
os.environ.update(APKBOX_HOOK=str(HOOK), CFFIXED_USER_HOME=str(HOME))  # the second is where macOS programs look


def png(width, height):
    part = lambda kind, data: struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    return (b"\x89PNG\r\n\x1a\n" + part(b"IHDR", struct.pack(">2I5B", width, height, 8, 2, 0, 0, 0))
            + part(b"IDAT", zlib.compress((b"\0" + b"\x22\x22\x22" * width) * height)) + part(b"IEND", b""))


def make_skin(name, width, height):
    folder = HOME / ".apkbox/skins" / name
    folder.mkdir(parents=True)
    (folder / "back.png").write_bytes(png(width + 80, height + 80))
    (folder / "layout").write_text(f"""parts {{ device {{ display {{ width {width} height {height} x 0 y 0 }} }}
  portrait {{ background {{ image back.png }} }} }}
layouts {{ portrait {{ width {width + 80} height {height + 80}
  part1 {{ name portrait x 0 y 0 }}
  part2 {{ name device x 40 y 40 }} }} }}
""".replace("{ ", "{\n").replace(" }", "\n}").replace(" height", "\nheight").replace(" x ", "\nx ").replace(" y ", "\ny "))
    return str(folder)


def open_desk():
    log = open(B / "phone.log", "a")
    (HOME / ".apkbox/home/launcher.log").unlink(missing_ok=True)
    code = "import os, signal, sys; signal.signal(signal.SIGINT, signal.default_int_handler); os.execvp(sys.argv[1], sys.argv[1:])"
    import phone as shared
    shared.phone = subprocess.Popen([sys.executable, "-c", code, sys.executable, str(ROOT / "capdroid"), "home", "--no-adb"], stdout=log, stderr=log, stdin=subprocess.DEVNULL)
    if not until(lambda: HOOK.exists() and up() and state()["home"][0], 40):
        raise SystemExit("the phone did not open: " + (B / "phone.log").read_text())


line = None


def close_desk():
    global line
    line = None
    import phone as shared
    if shared.phone and shared.phone.poll() is None:
        shared.close_phone()


def window(*words):
    global line
    if not line:
        line = socket.socket(socket.AF_UNIX)
        line.settimeout(20)
        line.connect(str(HOOK))
        line = line.makefile("rw")
    line.write(" ".join(map(str, words)) + "\n")
    line.flush()
    return line.readline().strip()


def state(): return json.loads(window("state"))
def windows(): return {w["app"]: w for w in state()["windows"]}
def frame(app): return tuple(int(windows()[app][k]) for k in ("x", "y", "width", "height"))


def drag(x, y, to_x, to_y, steps=12, drop=True):
    hit = window("down", x, y)
    for i in range(1, steps + 1):
        window("drag", x + (to_x - x) * i / steps, y + (to_y - y) * i / steps)
        time.sleep(0.012)
    if drop:
        window("up", to_x, to_y)
    return hit


def click(x, y):
    hit = window("down", x, y)
    if not hit.startswith("button"):
        time.sleep(0.04)
        window("up", x, y)
    return hit


def still(app):
    """Wait until this window shows the app in the window's size."""
    return bool(until(lambda: (w := windows().get(app)) and not w["covered"] and w["picture"] == [int(w["width"]), int(w["height"])], 12))


def lines(app): return re.findall(r"DESK *: (.*)", apksim("logcat", "--instance", app, "-d"))
def last(app, how):
    found = [l for l in lines(app) if re.match(how, l)]
    return found[-1] if found else None


def every(app):
    """The words of all views and their middles. The same words can be there twice."""
    try:
        waiting = [w["root"] for w in json.loads(capdroid("tree", "-i", app, "--json"))["windows"] if w.get("root")]
    except ValueError:
        return []
    found = []
    while waiting:
        view = waiting.pop()
        if view.get("shown", True):
            waiting += view.get("children") or []
            left, top, right, bottom = view["bounds"]
            found += [(name, ((left + right) // 2, (top + bottom) // 2)) for name in (view.get("text"), view.get("desc")) if name]
    return found


def process(app):
    """Which process has the log's newest line of this app."""
    return re.findall(r"^\S+ \S+ +(\d+)", apksim("logcat", "--instance", app, "-d"), re.M)[-1:]
