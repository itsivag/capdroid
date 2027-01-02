"""See run.sh."""
import os, re, subprocess, sys, time
from pathlib import Path

B, ENGINE, NAME = Path(sys.argv[1]), os.environ["CAPDROID_ENGINE"], "dev.capdroid.prepare"
RUN = Path(os.environ["DROIDSIM_ROOT"]) / "run/prepare"
failed = []


def check(what, good, more=""):
    print("pass" if good else "FAIL", what, "" if good else more, flush=True)
    failed.extend([] if good else [what])


def until(what, seconds=40):
    end = time.monotonic() + seconds
    while not what() and time.monotonic() < end:
        time.sleep(0.1)
    return what()


def engine(*args):
    return subprocess.run([ENGINE, *map(str, args)], capture_output=True, text=True, timeout=120)


def folder():
    return next(iter((RUN / "data/app").glob(f"{NAME}-*")), None)


def mb(text):
    n, unit = re.fullmatch(r"([\d.]+)([KMG])", text).groups()
    return float(n) * {"K": 1 / 1024, "M": 1, "G": 1024}[unit]


def start():
    """What the app says, and the files in its memory with how much of each it has written to."""
    log = B / "log"
    app = subprocess.Popen([ENGINE, "run", NAME, "--instance", "prepare", "--headless", "--audio", "null", "--timeout", "60"], stdout=log.open("w"), stderr=subprocess.STDOUT)
    until(lambda: "PREPARE" in log.read_text(errors="replace") or app.poll() is not None)
    pid = re.search(r"^\S+ \S+ +(\d+) .*process identity", log.read_text(errors="replace"), re.M)
    maps = subprocess.run(["vmmap", pid[1]], capture_output=True, text=True).stdout if pid else ""
    files = {}
    for dirty, file in re.findall(r"^mapped file .*?\[ *\S+ +\S+ +(\S+) +\S+\].*?(/\S+)$", maps, re.M):
        files[file] = files.get(file, 0) + mb(dirty)
    engine("ctl", "prepare", "quit")
    app.wait(20)
    return re.findall(r"PREPARE *: (.*)", log.read_text(errors="replace")), files


done = engine("install", "--instance", "prepare", B / "apks")
check("the app is installed", done.stdout.startswith("Success: ") and not done.stderr, done.stdout + done.stderr)
here = folder()
check("  and its code is prepared", {f.name for f in here.glob("oat/arm64/*")} == {"base.odex", "base.vdex", "split_more.odex", "split_more.vdex"}, [*here.rglob("*")])
said, files = start()
check("it runs", said == ["said base and more"], said)
for part in ("base", "split_more"):
    check(f"  with the prepared code of {part}", any(f.endswith(f"/{here.name}/oat/arm64/{part}.odex") for f in files), [f for f in files if "oat" in f])
image = sum(size for file, size in files.items() if "/boot/arm64/" in file and file.endswith(".art"))
check("  and most of the boot image is shared", 0 < image < 35, f"{image:.0f} MB are its own")

apps = RUN / "data/app"
check("the other apps are prepared meanwhile", until(lambda: all((f / "prepared").is_file() for f in apps.glob("[!.]*"))), [*apps.glob("*/*")])
check("  which leaves nothing behind", until(lambda: not [*apps.glob(".oat-*")]), [*apps.iterdir()])
stamp = (here / "prepared").read_text()
(here / "prepared").write_text("another engine")
before = (here / "oat/arm64/base.odex").stat().st_ino
start()
check("after a change of the engine it is prepared again", until(lambda: (here / "prepared").read_text() == stamp) and (here / "oat/arm64/base.odex").stat().st_ino != before)
(here / "oat/arm64/base.odex").write_bytes(b"damaged")
check("it also runs if that is damaged", start()[0] == ["said base and more"])
done = engine("install", "--instance", "prepare", B / "apks")
check("an update is prepared, too", folder() != here and (folder() / "oat/arm64/base.odex").is_file() and not here.exists(), done.stdout + done.stderr)
engine("uninstall", "--instance", "prepare", NAME)
check("nothing is left of an app that is removed", not [*apps.glob(f"*{NAME}*")], [*apps.iterdir()])
sys.exit(f"{len(failed)} failed" if failed else 0)
