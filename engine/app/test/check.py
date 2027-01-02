"""The checks of run.sh: check.py ENGINE FOLDER"""
import json, os, re, struct, subprocess, sys, time, zlib
from pathlib import Path

ENGINE, B = sys.argv[1], Path(sys.argv[2])
NAME = "first"
failed = 0


def engine(*args, ok=True, binary=False):
    done = subprocess.run([ENGINE, *map(str, args)], stdin=subprocess.DEVNULL, capture_output=True, text=not binary, timeout=40)
    if ok and done.returncode:
        raise RuntimeError(f"{args}: {done.stderr}")
    return done


def check(what, fine):
    global failed
    failed += not fine
    print("ok    " if fine else "FAILED", what, flush=True)


def nodes(root):
    yield root
    for child in root.get("children", ()):
        yield from nodes(child)


def views():
    """The views of the window with the focus, by their number"""
    for w in json.loads(engine("ctl", NAME, "dump-views").stdout)["windows"]:
        if w["focused"] and "root" in w:
            return {int(n["id"], 16): n for n in nodes(w["root"]) if re.fullmatch(r"0x\w+", n.get("id", ""))}
    return {}


def until(what, seconds=10):
    end = time.time() + seconds
    while time.time() < end and app.poll() is None:
        try:
            if found := what():
                return found
        except (RuntimeError, KeyError):
            pass
        time.sleep(0.05)
    return None


def tap(view):
    left, top, right, bottom = view["bounds"]
    engine("input", "--instance", NAME, "tap", (left + right) // 2, (top + bottom) // 2)


def pixels(file):
    """Width, height and the rows of a PNG that the engine wrote"""
    data = Path(file).read_bytes()
    width, height = struct.unpack(">II", data[16:24])
    at, packed = 8, b""
    while at < len(data):
        size, kind = struct.unpack(">I4s", data[at:at + 8])
        packed += data[at + 8:at + 8 + size] if kind == b"IDAT" else b""
        at += 12 + size
    raw = zlib.decompress(packed)
    return width, height, [raw[y * (width * 3 + 1) + 1:(y + 1) * (width * 3 + 1)] for y in range(height)]


def pictures(seconds):
    """How many pictures the display gets in this time"""
    def shown():
        return int(engine("ctl", NAME, "vsync").stdout.split("=")[1])
    before = shown()
    time.sleep(seconds)
    return shown() - before


def turns(when):
    """The spinner gets its pictures from hwui's RenderThread: the main thread draws nothing by now."""
    time.sleep(1)
    many = pictures(2)
    seen = set()
    for n in range(3):
        engine("screenshot", NAME, B / "spinner.png")
        left, top, right, bottom = views()[7]["bounds"]
        seen.add(b"".join(row[left * 3:right * 3] for row in pixels(B / "spinner.png")[2][top:bottom]))
        time.sleep(0.15)
    check(f"turns a spinner {when}: {many} pictures in 2 s, {len(seen)} of 3 differ", many > 60 and len(seen) == 3)


done = engine("install", "--instance", NAME, B / "first.apk")
check("installs", done.stdout.startswith("Success: org.capdroid.test.first"))
check("refuses a file that is no app", "INSTALL_PARSE_FAILED_NOT_APK" in engine("install", "--instance", NAME, __file__, ok=False).stderr)
begin = time.time()
log = open(B / "log", "wb")
app = subprocess.Popen([ENGINE, "run", "org.capdroid.test.first", "--instance", NAME, "--headless", "--timeout", "60"], stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT)
try:
    check("answers", until(lambda: engine("ctl", NAME, "ping").stdout.strip() == "pong", 30))
    check("draws its first window", until(lambda: any(w["shown"] and w["drawsFinished"] for w in json.loads(engine("ctl", NAME, "windows").stdout)["windows"])))
    print(f"       {time.time() - begin:.2f} s after the start")
    check("is listed as running", re.search(rf"(?m)^{NAME} running", engine("instances").stdout))
    check("is not started twice", "running already" in engine("run", "org.capdroid.test.first", "--instance", NAME, ok=False).stderr)
    check("shows its text", (until(views) or {}).get(1, {}).get("text") == "Hello from CapDroid")
    engine("screenshot", NAME, B / "first.png")
    width, height, rows = pixels(B / "first.png")
    middle = rows[height * 3 // 4][width // 2 * 3:][:3]
    check(f"is drawn in its colours: {tuple(middle)}", (width, height) == (1080, 2400) and tuple(middle) == (0, 96, 192))
    top = views()[1]["bounds"]
    check("has white letters", any(rows[y][x * 3:x * 3 + 3] == b"\xff\xff\xff" for y in range(top[1], top[3]) for x in range(top[0], top[2])))
    check("saves a setting and finds no sensors, away from the main thread", until(lambda: views()[6]["text"] == "heard n, 0 sensors, null", 5))
    for n in (1, 2):
        tap(views()[2])
        check(f"counts tap {n}", until(lambda: views()[1]["text"] == f"Counted {n}", 3))
    tap(views()[3])
    until(lambda: views()[3]["focused"], 3)
    engine("input", "--instance", NAME, "text", 'say "hi"')
    check("takes text", until(lambda: views()[3]["text"] == 'say "hi"', 3))
    tap(views()[4])
    check("opens its second screen", until(lambda: views()[5]["text"] == 'Heard say "hi"', 5))
    tap(views()[5])
    check("comes back with an answer", until(lambda: views()[1]["text"] == "Back with 7 -1 yes", 5))
    engine("ctl", NAME, "am", "start", "-n", "org.capdroid.test.first/.Spinner")
    check("opens its spinner", until(lambda: views()[7] and views()[8], 5))
    turns("that is there from the start")
    tap(views()[8])
    time.sleep(1)
    many = pictures(2)
    check(f"draws nothing for a hidden spinner: {many} pictures in 2 s", many == 0)
    tap(views()[8])
    turns("that was hidden")
    engine("ctl", NAME, "quit")
    check("ends when asked", app.wait(10) == 0)
    check("is listed as stopped", re.search(rf"(?m)^{NAME} stopped", engine("instances").stdout))
finally:
    if app.poll() is None:
        app.kill()
media = engine("run", "org.capdroid.test.first", "--instance", NAME, "--activity", "org.capdroid.test.first.Media", "--headless", "--timeout", "15", ok=False)
said = [line for line in (media.stdout + media.stderr).splitlines() if "MEDIATEST" in line or "AssertionError" in line]
check(f"has media sessions and controllers of them ({sum(': pass ' in line for line in said)} checks)", any(line.endswith(": done") for line in said))
if failed:
    print(*said[-3:], sep="\n")
check("uninstalls", not engine("uninstall", "--instance", NAME, "org.capdroid.test.first").returncode and not list((B / "phone/run/first/data/app").glob("org.capdroid.test.first*")))
check("keeps its WebView", "belongs to the phone itself" in engine("uninstall", "--instance", NAME, "com.android.webview", ok=False).stderr
      and list((B / "phone/run/first/data/app").glob("com.android.webview-*/base.apk")))
sys.exit(bool(failed))
