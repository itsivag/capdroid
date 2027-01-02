"""See run.sh."""
import os, re, subprocess, sys, time
from pathlib import Path

B, ENGINE, NAME = Path(sys.argv[1]), os.environ["CAPDROID_ENGINE"], "dev.capdroid.parsed"
RUN = Path(os.environ["DROIDSIM_ROOT"]) / "run/parsed"
KEPT = RUN / "data/system/package_cache"
failed = []


def check(what, good, more=""):
    print("pass" if good else "FAIL", what, "" if good else more, flush=True)
    failed.extend([] if good else [what])


def engine(*args):
    return subprocess.run([ENGINE, *map(str, args)], capture_output=True, text=True, timeout=120)


def start():
    """What the app says, and the log."""
    log = B / "log"
    app = subprocess.Popen([ENGINE, "run", NAME, "--instance", "parsed", "--headless", "--audio", "null", "--timeout", "40"], stdout=log.open("w"), stderr=subprocess.STDOUT)
    end = time.monotonic() + 30
    while "PARSED  : end" not in log.read_text(errors="replace") and app.poll() is None and time.monotonic() < end:
        time.sleep(0.05)
    engine("ctl", "parsed", "quit")
    app.wait(20)
    text = log.read_text(errors="replace")
    return re.findall(r"PARSED *: (.*)", text), text


def files():
    return {f.name: (f.stat().st_ino, f.stat().st_mtime_ns) for f in KEPT.iterdir()}


def differ(a, b):
    return [(x, y) for x, y in zip(a, b) if x != y] or (len(a), len(b))


engine("install", "--instance", "parsed", B / "one.apk")
fresh, _ = start()
check("an app learns about all installed ones", len([l for l in fresh if l.startswith("app ")]) >= 3 and fresh[-1:] == ["end"] and not any("failed" in l for l in fresh), fresh)
check("  and what its manifest says", "meta äöü 42 true" in fresh and "provider 3" in fresh and any(l.startswith("view [parsed.Main 7 ") for l in fresh), fresh)
first = files()
check("what was read is kept", len(first) == len([l for l in fresh if l.startswith("app ")]), first)
kept, text = start()
check("the next start learns the same", kept == fresh, differ(fresh, kept))
check("  without reading again", files() == first and "PackageParsing" not in text, [l for l in text.splitlines() if "PackageParsing" in l][:3])
for name, damage in (("cut off", lambda d: d[:len(d) // 2]), ("damaged", lambda d: d[:-900] + bytes(900)), ("empty", lambda d: b"")):
    for file in KEPT.iterdir():
        file.write_bytes(damage(file.read_bytes()))
    again, _ = start()
    check(f"the same if that is {name}", again == fresh, differ(fresh, again))
before = files()
engine("install", "--instance", "parsed", B / "two.apk")
new, _ = start()
check("an update is read", any(l.startswith(f"app {NAME} two ") for l in new), new)
check("  and what was kept of the old one is gone", len(files()) == len(before) and len(set(files()) - set(before)) == 1, (before, files()))
subprocess.run(["rm", "-rf", str(KEPT)], check=True)
KEPT.write_text("no folder")
none, _ = start()
check("it also starts if nothing can be kept", none == new, differ(new, none))
sys.exit(f"{len(failed)} failed" if failed else 0)
