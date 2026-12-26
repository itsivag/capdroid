"""Attaches to apps in a phone the way a debugger does, through adb: check.py FOLDER ROOT"""
import json, os, re, shutil, signal, socket, subprocess, sys, time
from pathlib import Path

from jdwp import Debugger, Gone

B, ROOT = Path(sys.argv[1]), Path(sys.argv[2]).resolve()
APP, SECOND, RELEASE = "dev.apkbox.debugme", "dev.apkbox.second", "dev.apkbox.release"
MAIN, CLASS = "debugme.Main", "Ldebugme/Main;"
SDK = Path(os.environ.get("ANDROID_HOME") or Path.home() / "Library/Android/sdk")
failed = 0


def check(what, good, seen=""):
    global failed
    failed += not good
    print(("ok    " if good else "FAIL  ") + what + ("" if good else f": {str(seen)[-600:]}"), flush=True)


def until(what, seconds=20):
    end = time.monotonic() + seconds
    while not (found := what()) and time.monotonic() < end:
        time.sleep(0.1)
    return found


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


home = B / "home"
(home / ".apkbox").mkdir(parents=True)
(home / ".android").symlink_to(Path.home() / ".android")
(home / ".apkbox/config.json").write_text(json.dumps({"microg": False, "browser": False, "gallery": False, "camera": "off", "volume": 0}))
env = {k: v for k, v in os.environ.items() if not k.startswith(("APKBOX_", "DROIDSIM_"))}
server = str(free_port())     # not the adb server that the Mac's other programs use
env.update(HOME=str(home), CFFIXED_USER_HOME=str(home), ANDROID_ADB_SERVER_PORT=server)
env["APKBOX_ANDROID"] = os.environ.get("APKBOX_ANDROID") or shutil.which("android")


def adb(*args, timeout=60):
    try:
        done = subprocess.run([SDK / "platform-tools/adb", "-s", serial, *args], env=env, capture_output=True, text=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        phone.send_signal(signal.SIGUSR1)   # every thread of the phone says where it is, see STACKS below
        time.sleep(1)
        raise
    return done.stdout.strip(), done.returncode, done.stderr.strip()


def shell(*args):
    return adb("shell", *args)[:2]


def pid(package):
    return shell("pidof", package)[0]


def listens(number):
    """The TCP ports of this Mac that a process listens on, and their addresses."""
    out = subprocess.run(["lsof", "-nP", "-a", "-p", str(number), "-iTCP", "-sTCP:LISTEN"], capture_output=True, text=True).stdout
    return re.findall(r"TCP (\S+) \(LISTEN\)", out)


def log(package):
    return "".join(f.read_text(errors="replace") for f in (home / ".apkbox").rglob("*.log") if package in f.name)


def steps(package):
    return max(map(int, re.findall(r"debugme *: step (\d+)", log(package))), default=0)


def goes_on(package):
    before = steps(package)
    return bool(until(lambda: steps(package) > before + 1, 8))


def jdwp():
    """What "adb jdwp" lists."""
    return adb("jdwp", timeout=20)[0].split()


def attach(number):
    port = free_port()
    adb("forward", f"tcp:{port}", f"jdwp:{number}")
    return Debugger(port), port


def stop_in(debugger, method):
    request = debugger.break_at(CLASS, method)
    kind, thread = debugger.event()
    debugger.clear(2, request)
    return thread


def left():
    """The processes that have to do with this phone."""
    rows = subprocess.run(["ps", "-axo", "pid=,command="], capture_output=True, text=True).stdout.splitlines()
    return [row.strip()[:150] for row in rows if str(home) in row and "check.py" not in row and "adb " not in row]


subprocess.run([SDK / "platform-tools/adb", "start-server"], env=env, capture_output=True, timeout=30)
out = open(B / "phone.log", "w")
# capdroid, which writes down where its threads are on SIGUSR1. A signal that ends Python would have macOS show the user a window.
STACKS = ("import faulthandler, runpy, signal, sys; faulthandler.register(signal.SIGUSR1); del sys.argv[0]; "
          "runpy.run_path(sys.argv[0], run_name='__main__')")
phone = subprocess.Popen([sys.executable, "-B", "-c", STACKS, str(ROOT / "capdroid"), "home", "--headless"], env=env, stdin=subprocess.DEVNULL,
                         stdout=out, stderr=out, start_new_session=True)
began, apps = time.monotonic(), []
try:
    said = until(lambda: re.search(r"adb device: (\S+)", (B / "phone.log").read_text()), 60)
    if not said:
        raise SystemExit(f"the phone did not come up (ended: {phone.poll()}):\n" + (B / "phone.log").read_text()[-2000:] + "\n".join(f.name + ": " + f.read_text(errors="replace")[-600:] for f in (home / ".apkbox").rglob("*.log")))
    serial = said[1]
    until(lambda: adb("get-state")[0] == "device")
    for name in ("debuggable", "second", "release"):
        answer = adb("install", str(B / "apps" / f"{name}.apk"), timeout=120)
        check(f"adb install {name}.apk", answer[1] == 0, answer)

    for package in (APP, RELEASE):
        shell("am", "start", "-n", f"{package}/{MAIN}")
    check("both apps run", until(lambda: steps(APP) and steps(RELEASE), 30), log(APP)[-500:])
    number, release = pid(APP), pid(RELEASE)
    check("pidof knows them", number.isdigit() and release.isdigit() and number != release, (number, release))
    rows = [line.split() for line in shell("ps", "-A")[0].splitlines()]
    check("ps -A lists them", {(number, APP), (release, RELEASE)} <= {(row[1], row[-1]) for row in rows[1:]}, rows)
    check("run-as answers for the debuggable app", shell("run-as", APP, "true") == ("", 0), shell("run-as", APP, "true"))
    answer = shell("run-as", RELEASE, "true")
    check("run-as refuses the other one", answer[1] == 1 and "not debuggable" in answer[0], answer)
    answer = shell("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", APP)
    check("cmd package resolve-activity says which screen is the app's own", answer[0].splitlines()[-1:] == [f"{APP}/{MAIN}"], answer)
    listed = jdwp()
    check("adb jdwp lists the debuggable app only", listed == [number], (listed, number, release))
    check("no app listens for a debugger before one connects", listens(number) == [] and listens(release) == [], (listens(number), listens(release)))
    port = free_port()
    adb("forward", f"tcp:{port}", f"jdwp:{release}")
    try:
        Debugger(port, timeout=4).close()
        refused = False
    except Gone:
        refused = True
    check("a debugger cannot attach to the other one", refused and listens(release) == [], listens(release))

    debugger, port = attach(number)
    check("jdb's protocol: handshake and version", "version" in debugger.version().lower(), debugger.version())
    thread = stop_in(debugger, "step")
    name, values = debugger.frame(thread)
    check("a breakpoint, and the values there", name == "step" and values.get("words") == f"number {values.get('number')}", (name, values))
    time.sleep(8)    # longer than Android's not-responding timer
    check("the paused app is still there", pid(APP) == number, pid(APP))
    check("the phone answers meanwhile", shell("input", "keyevent", "HOME")[1] == 0 and shell("am", "start", "-n", f"{RELEASE}/{MAIN}")[1] == 0 and goes_on(RELEASE))
    request = debugger.break_at(CLASS, "add")
    debugger.resume()
    _, thread = debugger.event()
    debugger.clear(2, request)
    out_of = debugger.step_out(thread)
    debugger.resume()
    kind, thread = debugger.event()
    debugger.clear(1, out_of)
    name, values = debugger.frame(thread)
    check("step out, into compiled code", name == "total" and values.get("limit") == 1000, (name, values))
    debugger.resume()
    check("it goes on", goes_on(APP))
    stop_in(debugger, "step")
    debugger.close()
    check("a debugger that leaves a paused app lets it go on", goes_on(APP))
    adb("forward", "--remove", f"tcp:{port}")
    ports = until(lambda: listens(number), 5)
    check("the agent listens, on this Mac only", len(ports) == 1 and ports[0].startswith("127.0.0.1:"), ports)

    debugger, port = attach(number)
    thread = stop_in(debugger, "step")
    check("a debugger can attach again", debugger.frame(thread)[0] == "step", debugger.frame(thread))
    debugger.resume()
    debugger.close()
    debugger, port = attach(number)
    thread = stop_in(debugger, "step")
    check("and a third time", debugger.frame(thread)[0] == "step", debugger.frame(thread))

    shell("am", "start", "-n", f"{SECOND}/{MAIN}")
    check("a second app runs", until(lambda: steps(SECOND), 30), log(SECOND)[-500:])
    other = pid(SECOND)
    check("adb jdwp lists both", sorted(jdwp()) == sorted([number, other]), (jdwp(), number, other))
    second, _ = attach(other)
    there = stop_in(second, "step")
    check("two apps, each with its debugger", second.frame(there)[0] == "step" and debugger.frame(thread)[0] == "step")
    second.resume()
    second.close()
    check("the second goes on while the first is paused", goes_on(SECOND))

    began_stop = time.monotonic()
    answer = shell("am", "force-stop", APP)
    check("am force-stop ends a paused app", answer[1] == 0 and pid(APP) == "" and time.monotonic() - began_stop < 8, (answer, pid(APP)))
    debugger.close()

    answer = shell("am", "set-debug-app", "-w", APP)
    check("am set-debug-app", answer[1] == 0, answer)
    answer = shell("am", "start", "-D", "-n", f"{APP}/{MAIN}")
    check("am start -D", answer[1] == 0 and "Starting:" in answer[0], answer)
    number = pid(APP)
    check("  the app is there for a debugger", number in jdwp(), (number, jdwp()))
    time.sleep(12)    # its log is new: it was started again. Longer than the bridge gives an app to start
    check("  and waits, before its own code", log(APP).count("debugme : created") == 0 and steps(APP) == 0, log(APP)[-600:])
    check("  however long that takes", "did not start" not in log(APP), log(APP)[-600:])
    debugger, _ = attach(number)
    debugger.when_loaded(MAIN)
    for _ in range(15):    # jdb sends "resume" again and again for as long as it is there, and that must not keep the app waiting
        try:
            kind, thread = debugger.event(0.6)
            break
        except TimeoutError:
            debugger.resume()
    else:
        raise SystemExit('an app whose debugger keeps sending "resume" did not start')
    request = debugger.break_at(CLASS, "onCreate")
    debugger.resume()
    kind, thread = debugger.event()
    check("  a breakpoint in onCreate is hit", debugger.frame(thread)[0] == "onCreate", debugger.frame(thread))
    debugger.clear(2, request)
    debugger.resume()
    check("  then it starts", until(lambda: steps(APP), 15), log(APP)[-600:])
    debugger.close()
    shell("am", "clear-debug-app")
    shell("am", "force-stop", APP)
    shell("am", "start", "-n", f"{APP}/{MAIN}")
    check("after am clear-debug-app it starts without waiting", goes_on(APP))
    answer = shell("am", "start", "-D", "-n", f"{RELEASE}/{MAIN}")
    check("am start -D refuses the other one", answer[1] == 1 and "not debuggable" in answer[0], answer)

    debugger, _ = attach(pid(APP))
    stop_in(debugger, "step")
    phone.send_signal(signal.SIGTERM)
    phone.wait(40)
    check("the phone closes with an app paused, and nothing stays", until(lambda: not left(), 8), left())
finally:
    if phone.poll() is None:
        phone.send_signal(signal.SIGTERM)
        try:
            phone.wait(40)
        except subprocess.TimeoutExpired:
            phone.kill()
    subprocess.run([SDK / "platform-tools/adb", "kill-server"], env=env, capture_output=True, timeout=30)
    for line in left():
        os.kill(int(line.split()[0]), signal.SIGKILL)
    if failed or sys.exc_info()[0]:
        print((B / "phone.log").read_text()[-6000:])
        for file in (home / ".apkbox").rglob("*.log"):
            if file.name.startswith("dev.apkbox."):
                lines = [l for l in file.read_text(errors="replace").splitlines() if "roadcast" not in l]
                print("\n==", file.name, *[l for l in lines if re.search(r"Fatal|FATAL|apkbox|jdwp|Exception|SIG", l)][-20:], "...", *lines[-15:], sep="\n")
print(f"{failed} failed, {time.monotonic() - began:.0f} s")
sys.exit(bool(failed))
