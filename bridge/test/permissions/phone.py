"""A phone for a test, which drives it: run.sh builds the apps. The home folder is a temporary one, so nothing else is on that phone. ../settings uses this too."""
import base64, json, os, re, shlex, signal, socket, struct, subprocess, sys, time
from pathlib import Path

B, ROOT = Path(sys.argv[1]), Path(sys.argv[2]).resolve()
HOME = B / "h"
HOME.mkdir()
(HOME / ".android").symlink_to(Path.home() / ".android")
PHONE = f"perm{os.getpid()}"
with socket.socket() as probe:  # nobody answers there, so the phone does not show up in the user's adb
    probe.bind(("127.0.0.1", 0))
    nobody = str(probe.getsockname()[1])
os.environ.update(HOME=str(HOME), APKBOX_HOME_INSTANCE=PHONE, APKBOX_ONCE_SECONDS="3", ANDROID_ADB_SERVER_PORT=nobody)
os.environ.pop("APKBOX_HOME", None)
BUS = HOME / ".apkbox/home/bus"
failed, phone = [], None


def check(what, got, want):
    ok = got == want
    print("ok   " if ok else "FAIL ", what, "" if ok else f"\n        is   {got}\n        not  {want}", flush=True)
    if not ok:
        failed.append(what)
        for log in (HOME / ".apkbox/home").glob("dev.apkbox.*.log"):
            crash = re.search(r"(FATAL|Fatal signal).*(\n.*){12}", log.read_text(errors="replace"))
            print(log.name, crash.group(0)[:1500] if crash else log.read_text(errors="replace")[-900:])


def sh(*words, code=None):
    done = subprocess.run([str(w) for w in words], capture_output=True, text=True, stdin=subprocess.DEVNULL)
    if code is not None and done.returncode != code:
        raise SystemExit(f"{words} ended with {done.returncode}: {done.stdout}{done.stderr}")
    return done.stdout + done.stderr


def capdroid(*words): return sh(sys.executable, ROOT / "capdroid", *words)
def engine(*words): return capdroid("raw", "--", *words)


def until(what, seconds=15):
    end = time.monotonic() + seconds
    while not (found := what()) and time.monotonic() < end:
        time.sleep(0.1)
    return found


def up():
    try:
        return "idle component" in (HOME / ".apkbox/home/launcher.log").read_text(errors="replace")
    except OSError:
        return False


def open_phone():
    global phone
    choices = HOME / ".apkbox/config.json"
    if not choices.exists():    # nothing here needs what a phone would download first
        choices.parent.mkdir(parents=True, exist_ok=True)
        choices.write_text('{"microg": false, "browser": false, "gallery": false}')
    log = open(B / "phone.log", "a")
    (HOME / ".apkbox/home/launcher.log").unlink(missing_ok=True)
    # Python ignores Ctrl+C in what a shell starts in the background, so set it anew.
    code = "import os, signal, sys; signal.signal(signal.SIGINT, signal.default_int_handler); os.execvp(sys.argv[1], sys.argv[1:])"
    phone = subprocess.Popen([sys.executable, "-c", code, sys.executable, str(ROOT / "capdroid"), "home", "--headless"], stdout=log, stderr=log, stdin=subprocess.DEVNULL)
    if not until(lambda: (BUS / f"{PHONE}.phone").exists() and up(), 40):
        raise SystemExit("the phone did not open: " + (B / "phone.log").read_text())


def close_phone():
    (B / "phone.log").unlink()  # the next phone may have another port
    phone.send_signal(signal.SIGINT)
    phone.wait(40)


def start(app, *words):
    reply = adb(shlex.join(["am", "start", "-n", f"{app}/.Main" if "/" not in app else app, *words]))
    if "Error" in reply:
        raise SystemExit(f"{app}: {reply}")


def said(app, tag, how, seconds=15):
    match = until(lambda: re.search(rf"{tag} *: {how}", engine("logcat", "--instance", app, "-d")), seconds)
    return match.group(1) if match else None


def views(app):
    """What can be read or tapped on the screen: {text or description: its middle}."""
    try:
        windows = json.loads(capdroid("tree", "-i", app, "--json"))["windows"]
    except ValueError:
        return {}
    found, waiting = {}, [w["root"] for w in windows if w.get("root")]
    while waiting:
        view = waiting.pop()
        if view.get("shown", True):
            waiting += view.get("children") or []
            left, top, right, bottom = view["bounds"]
            for name in (view.get("text"), view.get("desc")):
                if name:
                    found[name] = (left + right) // 2, (top + bottom) // 2
    return found


def tap(*words, app):
    for each in words:
        at = until(lambda: views(app).get(each))
        if not at:
            return check(f"the screen has {each!r}", list(views(app)), each)
        capdroid("tap", "-i", app, "%d,%d" % at)
        until(lambda: views(app).get(each) != at, 1)


def runs(app): return app in [line.split()[0] for line in engine("instances").splitlines() if "running" in line]


def adb(command):
    """One shell command, as adb sends it."""
    port = int(re.findall(r"adb device: \S+:(\d+)", until(lambda: "adb device" in (B / "phone.log").read_text() and (B / "phone.log").read_text()))[-1])
    pack = lambda what, a, b, data=b"": struct.pack("<4s5I", what, a, b, len(data), sum(data), struct.unpack("<I", what)[0] ^ 0xFFFFFFFF) + data
    with socket.create_connection(("127.0.0.1", port), 10) as s, s.makefile("rb") as f:
        def read():
            what, a, _, size, _, _ = struct.unpack("<4s5I", f.read(24))
            return what, a, f.read(size)
        s.sendall(pack(b"CNXN", 0x01000001, 1 << 18, b"host::\0"))
        while read()[0] != b"CNXN":
            pass
        s.sendall(pack(b"OPEN", 1, 0, f"shell:{command}".encode() + b"\0"))
        out = b""
        while (got := read())[0] != b"CLSE":
            if got[0] == b"WRTE":
                out += got[2]
                s.sendall(pack(b"OKAY", 1, got[1]))
        return out.decode()


def end():
    """The last thing a test does."""
    if phone and phone.poll() is None:
        close_phone()
    print(f"{len(failed)} failed" if failed else "all ok")
    return bool(failed)
