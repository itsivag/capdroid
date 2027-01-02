"""A phone without a window for test/sides: starts the app, and processes for its isolated services.   phone.py FOLDER INSTANCE"""
import os
import re
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent.parent))
from sides import Sides  # noqa: E402
from switchboard import Switchboard  # noqa: E402

folder, instance = Path(sys.argv[1]), sys.argv[2]
bus, log, failures = folder / "b", folder / "app.log", 0
installed = Path(os.environ["DROIDSIM_ROOT"]) / "run" / instance / "data/app"
apk = next(installed.glob("*/base.apk"))
app = {"instance": instance, "package": "dev.apkbox.sides", "apk": apk}
library = {"APKBOX_BUS": str(bus), "DYLD_INSERT_LIBRARIES": str(HERE.parent.parent / "bridge.dylib"), "APKBOX_CAMERA": "off"}


def launch(args, log, settings):
    with open(log, "ab") as out:
        return subprocess.Popen([os.environ["CAPDROID_ENGINE"], *args], env={**os.environ, **settings}, stdin=subprocess.DEVNULL, stdout=out, stderr=subprocess.STDOUT)


def check(what, good, seen=""):
    global failures
    failures += not good
    print(("pass " if good else "FAIL ") + what + ("" if good else f": {seen}"), flush=True)


def until(test, seconds):
    end = time.monotonic() + seconds
    while time.monotonic() < end and not test():
        time.sleep(0.05)
    return test()


sides = Sides(folder / "s", bus, launch, lambda instance: library)
board = Switchboard(bus, lambda: {f"{instance}/{app['package']}": app}, lambda id: None, lambda i: None, lambda url: None, lambda: instance)
board.side = lambda asking, name: sides.start(asking, app["package"], installed, name)
board.start()
own = lambda: {str(p.relative_to(installed)): p.stat().st_size for p in apk.parent.rglob("*")}   # the engine adds its WebView beside it
before = own()
process = launch(["run", app["package"], "--instance", instance, "--headless", "--timeout", "55"], log, library)
measured = []


def text():
    said = log.read_text(errors="replace") if log.exists() else ""
    if not measured and (pid := re.search(r"SIDES *: side (\d+)", said)):
        time.sleep(0.5)
        measured.append(subprocess.run(["ps", "-o", "rss=", "-p", pid[1]], capture_output=True, text=True).stdout.strip())
    return said


until(lambda: "SIDES" in text() and re.search(r"SIDES *: done", text()) or process.poll() is not None, 50)
for line in re.findall(r"SIDES *: (.*)", text()):
    failures += line.startswith("FAIL")
    print(line)
print("memory of a side process:", int(measured[0]) // 1024 if measured and measured[0] else "?", "MB")
check("the test ended", re.search(r"SIDES *: done", text()))
check("a side process runs", len(sides.running) == 1, sides.running)
process.kill() if "kill" in sys.argv else subprocess.run([os.environ["CAPDROID_ENGINE"], "ctl", instance, "quit"], capture_output=True)
check("it ends with its app", until(lambda: not sides.running, 10), sides.running)
check("nothing of it is left", not list((folder / "s/run").iterdir()) and not list(bus.glob("99*")), list(bus.iterdir()))
check("the app's files are as before", before == own(), (before, own()))
process.wait(10)
sides.end()
board.stop()
sys.exit(bool(failures))
