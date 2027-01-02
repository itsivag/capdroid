"""A phone without a window for test/elsewhere: starts the app and a process for its other android:process."""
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
engine = os.environ["CAPDROID_ENGINE"]
bus, log, failures = folder / "b", folder / "app.log", 0
installed = Path(os.environ["DROIDSIM_ROOT"]) / "run" / instance / "data/app"
apk = next(installed.glob("*/base.apk"))
app = {"instance": instance, "package": "dev.capdroid.elsewhere", "apk": apk}
library = {"APKBOX_BUS": str(bus), "DYLD_INSERT_LIBRARIES": str(HERE.parent.parent / "bridge.dylib"), "APKBOX_CAMERA": "off"}


def launch(args, log, settings):
    with open(log, "ab") as out:
        return subprocess.Popen([engine, *args], env={**os.environ, **settings}, stdin=subprocess.DEVNULL, stdout=out, stderr=subprocess.STDOUT)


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
board.process = lambda asking, name: sides.start_process(asking, app["package"], installed, name)
board.start()
process = launch(["run", app["package"], "--instance", instance, "--headless", "--timeout", "55"], log, library)


def text():
    return log.read_text(errors="replace") if log.exists() else ""


until(lambda: re.search(r"ELSEWHERE *: done", text()) or process.poll() is not None, 50)
for line in re.findall(r"ELSEWHERE *: (.*)", text()):
    failures += line.startswith("FAIL")
    print(line)
check("the test ended", re.search(r"ELSEWHERE *: done", text()))
check("a companion process runs", any((bus / f"{n}.process").is_file() for n in sides.running), sides.running)
subprocess.run([engine, "ctl", instance, "quit"], capture_output=True)
sides.end(instance)
check("it ends with its app", until(lambda: not sides.running, 10), sides.running)
check("nothing of it is left", not list((folder / "s/run").glob("*")) and not list(bus.glob("99*")), list(bus.glob("99*")))
process.wait(10)
sides.end()
board.stop()
sys.exit(bool(failures))
