"""Inspects apps in a phone the way Android Studio's Layout Inspector does: check.py FOLDER ROOT STUDIO_PARTS"""
import json, os, queue, re, shutil, signal, socket, struct, subprocess, sys, threading, time
from pathlib import Path

from jdwp import Debugger
from studio import fields, message, one, text

B, ROOT, PARTS = Path(sys.argv[1]), Path(sys.argv[2]).resolve(), Path(sys.argv[3])
APP, SECOND, RELEASE = "dev.apkbox.debugme", "dev.apkbox.second", "dev.apkbox.release"
MAIN, THERE = "debugme.Main", "/data/local/tmp/perfd"
VIEW, JAR = "layoutinspector.view.inspection", "layoutinspector-view-inspection.jar"
ADB = Path(os.environ.get("ANDROID_HOME") or Path.home() / "Library/Android/sdk") / "platform-tools/adb"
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


def adb(*args, timeout=60):
    done = subprocess.run([ADB, "-s", serial, *map(str, args)], env=env, capture_output=True, text=True, timeout=timeout)
    return (done.stdout + done.stderr).strip()


def pid(package):
    return adb("shell", "pidof", package)


def log(package):
    return "".join(f.read_text(errors="replace") for f in (home / ".apkbox").rglob("*.log") if package in f.name)


def steps(package):
    return max(map(int, re.findall(r"debugme *: step (\d+)", log(package))), default=0)


def listens(number):
    out = subprocess.run(["lsof", "-nP", "-a", "-p", str(number), "-iTCP", "-sTCP:LISTEN"], capture_output=True, text=True).stdout
    return re.findall(r"TCP (\S+) \(LISTEN\)", out)


def forward(service):
    port = free_port()
    adb("forward", f"tcp:{port}", service)
    return port


def tracked(*services):
    """The process numbers in the first answer of each list that Studio follows, on one connection each."""
    found = []
    for service in services:
        with socket.create_connection(("127.0.0.1", int(env["ANDROID_ADB_SERVER_PORT"])), timeout=10) as s:
            source = s.makefile("rb")
            for ask in (f"host:transport:{serial}", service):
                s.sendall(f"{len(ask):04x}{ask}".encode())
                if source.read(4) != b"OKAY":
                    return None
            data = source.read(int(source.read(4), 16))
        found.append(sorted(one(fields(app), 1) for app in fields(data).get(1, [])) if service == "track-app" else sorted(map(int, data.split())))
    return found


def hello(number):
    """Who an app is, as Studio asks each one that can be debugged. The connection stays open, as Studio's does."""
    s = socket.create_connection(("127.0.0.1", forward(f"jdwp:{number}")), timeout=10)
    s.sendall(b"JDWP-Handshake")
    source = s.makefile("rb")
    source.read(14)
    s.sendall(struct.pack(">IIBBB", 23, 5, 0, 199, 1) + b"HELO" + struct.pack(">II", 4, 1))
    return s, source.read(struct.unpack(">I", source.read(4))[0] - 4).decode("utf-16-be", errors="replace") if source else ""


class Studio:
    """gRPC over HTTP/2, as little as it takes."""

    def __init__(self):
        self.command = subprocess.Popen([ADB, "-s", serial, "shell", f"{THERE}/transport -config_file={THERE}/daemon.config"], env=env,
                                        stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        self.said = self.command.stdout.readline().strip()
        self.socket = socket.create_connection(("127.0.0.1", forward("localabstract:AndroidStudioTransport")), timeout=30)
        self.socket.sendall(b"PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n" + self.frame(4, 0, 0, struct.pack(">HI", 4, 1 << 20)))
        self.last, self.id, self.writing = -1, 0, threading.Lock()
        self.answers, self.events, self.payloads, self.bodies = {}, queue.Queue(), {}, {}
        threading.Thread(target=self.listen, daemon=True).start()
        self.stream = self.call("GetEvents", b"")

    @staticmethod
    def frame(kind, flags, number, data=b""):
        return struct.pack(">I", len(data))[1:] + struct.pack(">BBI", kind, flags, number) + data

    def call(self, name, request):
        with self.writing:
            self.last += 2
            path = f"/profiler.proto.TransportService/{name}".encode()
            self.answers[self.last], self.bodies[self.last] = queue.Queue(), b""
            self.socket.sendall(self.frame(1, 4, self.last, b"\x83\x86\x04" + bytes([len(path)]) + path)
                                + self.frame(0, 1, self.last, b"\0" + struct.pack(">I", len(request)) + request))
            return self.last

    def ask(self, name, request=b""):
        return fields(self.answers[self.call(name, request)].get(timeout=20))

    def listen(self):
        source = self.socket.makefile("rb")
        try:
            while len(head := source.read(9)) == 9:
                size, kind, number = int.from_bytes(head[:3], "big"), head[3], int.from_bytes(head[5:], "big")
                data = source.read(size)
                if kind != 0:
                    continue
                with self.writing:
                    self.socket.sendall(b"".join(self.frame(8, 0, n, struct.pack(">I", size)) for n in (0, number) if size))
                body = self.bodies[number] + data
                while len(body) >= 5 and len(body) >= 5 + (length := struct.unpack(">I", body[1:5])[0]):
                    self.heard(number, body[5:5 + length])
                    body = body[5 + length:]
                self.bodies[number] = body
        except OSError:
            pass

    def heard(self, number, data):
        if number != getattr(self, "stream", 1):
            self.answers[number].put(data)
            return
        event = fields(data)
        if one(event, 3) == 1203:   # a piece of a payload
            group = one(event, 2)
            self.payloads[group] = self.payloads.get(group, b"") + one(fields(one(event, 1203)), 1, b"")
        else:
            self.events.put(event)

    def run(self, number, kind, *more):
        self.id += 1
        self.ask("Execute", message((1, message((1, 1), (2, kind), (3, int(number)), (4, self.id), *more))))
        return self.id

    def until(self, kind, good=lambda content: True, seconds=20):
        """The content of the next event of this kind."""
        end = time.monotonic() + seconds
        while True:
            event = self.events.get(timeout=max(0.01, end - time.monotonic()))
            if one(event, 3) == kind:
                content = fields(one(event, {3: 12}.get(kind, kind), b""))
                if good(content):
                    return content

    def attach(self, number):
        self.run(number, 10)
        return one(self.until(3), 1)

    def inspection(self, number, *what, inspector=VIEW):
        id = self.id + 1
        self.run(number, 1200, (1200, message((1, inspector), (2, id), *what)))
        return self.until(1202, lambda answer: one(answer, 1) == id)

    def create(self, number):
        return self.inspection(number, (3, message((1, f"{THERE}/{JAR}"), (2, message((1, "test"), (2, True))))))

    def raw(self, found):
        """What an inspector says comes with the message, or was sent before it."""
        return fields(self.payloads.pop(one(found, 2)) if one(found, 2) else one(found, 1, b""))

    def view(self, number, command, content=b""):
        answer = self.inspection(number, (5, message((1, message((command, content))))))
        return fields(one(self.raw(fields(one(answer, 6, b""))), command, b""))

    def layout(self, number, words, picture=False):
        """The next layout with a view that says this: (its strings, the layout, the root, that view)."""
        def there(content):
            nonlocal found
            event = self.raw(fields(one(content, 2, b"")))
            if 3 not in event:
                return False
            layout = fields(one(event, 3))
            strings = {one(s, 1): text(s, 2) for s in map(fields, layout.get(1, []))}
            root = fields(one(fields(one(layout, 4, b"")), 1, b""))
            view = next((v for v in views(root) if strings.get(one(v, 101), "").startswith(words)), None)
            found = strings, layout, root, view
            return view is not None and (not picture or one(fields(one(layout, 5, b"")), 2, b""))
        found = None
        self.until(1201, there)
        return found

    def close(self):
        self.command.terminate()
        self.command.wait(10)
        self.socket.close()


def views(node):
    yield node
    for child in node.get(2, []):
        yield from views(fields(child))


home = B / "home"
(home / ".apkbox").mkdir(parents=True)
(home / ".android").symlink_to(Path.home() / ".android")
(home / ".apkbox/config.json").write_text(json.dumps({"microg": False, "browser": False, "gallery": False, "camera": "off", "volume": 0}))
env = {k: v for k, v in os.environ.items() if not k.startswith(("APKBOX_", "DROIDSIM_", "PYTHONPATH"))}
env.update(HOME=str(home), CFFIXED_USER_HOME=str(home), ANDROID_ADB_SERVER_PORT=str(free_port()))   # an adb server of its own
env["APKBOX_ANDROID"] = os.environ.get("APKBOX_ANDROID") or shutil.which("android")
subprocess.run([ADB, "start-server"], env=env, capture_output=True, timeout=30)
out = open(B / "phone.log", "w")
phone = subprocess.Popen([sys.executable, "-B", str(ROOT / "capdroid"), "home", "--headless"], env=env, stdin=subprocess.DEVNULL,
                         stdout=out, stderr=out, start_new_session=True)
began, studio = time.monotonic(), None
try:
    said = until(lambda: re.search(r"adb device: (\S+)", (B / "phone.log").read_text()), 60)
    if not said:
        raise SystemExit("the phone did not come up")
    serial = said[1]
    until(lambda: adb("get-state") == "device")
    for name in ("debuggable", "second", "release"):
        adb("install", B / "apps" / f"{name}.apk", timeout=120)
    adb("shell", f"mkdir -p {THERE}")
    for part in ("perfa.jar", f"app-inspection/{JAR}"):
        adb("push", PARTS / part, f"{THERE}/{Path(part).name}")

    adb("shell", "am", "start", "-n", f"{RELEASE}/{MAIN}")
    release = until(lambda: steps(RELEASE) and pid(RELEASE))
    adb("shell", "am", "start", "-n", f"{APP}/{MAIN}")
    number = until(lambda: steps(APP) and pid(APP))
    asking, who = hello(number)
    check("the app tells its name, without a debug agent", APP in who and listens(number) == [], (who, listens(number)))

    lists = tracked("track-jdwp", "track-app")
    check("both of adb's lists have the open apps", lists and lists[0] == lists[1] and int(number) in lists[0], lists)
    check("  and adb says that it has the second", "track_app" in adb("features").split(), adb("features"))

    studio = Studio()
    check("the command that starts Studio's helper answers", studio.said == "Server listening on @AndroidStudioTransport", studio.said)
    check("it tells the time", one(studio.ask("GetCurrentTime"), 1) > 0)
    studio.run(0, 1103)
    check("it can tell which app is in front", one(studio.until(1102), 1) == 1)
    studio.run(0, 1101)
    found = studio.until(1101)
    check("  and does", (text(found, 1), text(found, 2)) == (number, APP), found)
    adb("shell", "am", "start", "-n", f"{SECOND}/{MAIN}")
    found = studio.until(1101)
    check("  also when that changes", text(found, 2) == SECOND, found)
    adb("shell", "am", "start", "-n", f"{APP}/{MAIN}")

    check("an app that is not debuggable cannot be inspected", studio.attach(release) == 2)
    check("Studio's library loads in the app", studio.attach(number) == 1, log(APP)[-1500:])
    answer = studio.create(number)
    check("the view inspector starts", one(answer, 2) == 0 and 4 in answer, answer)
    studio.view(number, 6, message((1, True)))
    studio.view(number, 4, message((1, 3)))
    answer = studio.view(number, 1, message((1, True)))
    check("it finds the app's windows", not text(answer, 1), answer)
    strings, layout, root, view = studio.layout(number, "Debug me", picture=True)
    bounds = fields(one(fields(one(view, 6)), 1))
    check("the tree has the app's view", strings[one(view, 5)] == "TextView" and one(bounds, 3) > 0, (strings, view))
    check("the picture comes with it", len(one(fields(one(layout, 5)), 2)) > 100)
    answer = studio.view(number, 3, message((1, one(root, 1)), (2, one(view, 1))))
    names = {one(s, 1): text(s, 2) for s in map(fields, answer.get(1, []))}
    seen = {names.get(one(p, 2)): names.get(one(p, 101)) for p in map(fields, fields(one(answer, 2, b"")).get(3, []))}
    check("the view's properties", len(seen) > 40 and seen.get("text") == "Debug me", seen)
    check("the app is still without a debug agent, and runs", listens(number) == [] and until(lambda n=steps(APP): steps(APP) > n + 1), listens(number))

    adb("push", B / "counter.jar", f"{THERE}/counter.jar")
    answer = studio.inspection(number, (3, message((1, f"{THERE}/counter.jar"), (2, message((1, "test"), (2, True))))), inspector="counter")
    check("a second inspector starts, one that watches methods", one(answer, 2) == 0 and 4 in answer, answer)
    answer = studio.inspection(number, (5, message((1, b"go"))), inspector="counter")
    data = fields(one(answer, 6, b""))
    seen = (studio.payloads.pop(one(data, 2)) if one(data, 2) else one(data, 1, b"")).decode()
    for what, line in (("each call is counted, also from code that was compiled before", "right 1000 counted 1000 1000"),
                       ("  the inspector is told before a method runs", "skip 1000 0"), ("  and the method then runs", "after 0"),
                       ("  every kind of argument arrives", "given [true, -2, c, -4, 5, 1099511627776, 7.5, 8.25, nine]"),
                       ("  and the inspector can change what is returned", "returned true -2 c -4 5 1099511627776 7.5 8.25 nine!"),
                       ("  an exception comes through", "threw as it should 0"),
                       ("  also on several threads, while memory is cleaned up", "threads 40200 40200")):
        check(what, line in seen.splitlines(), seen)
    check("  still without a debug agent", listens(number) == [], listens(number))

    asking.close()
    time.sleep(0.5)
    debugger = Debugger(forward(f"jdwp:{number}"))
    check("a debugger can attach meanwhile", "version" in debugger.version().lower())
    debugger.close()

    answer = studio.inspection(number, (4, b""))
    check("the inspector closes", one(answer, 2) == 0 and 5 in answer, answer)
    studio.close()
    check("the app goes on without Studio", until(lambda n=steps(APP): steps(APP) > n + 1) and pid(APP) == number)
    studio = Studio()
    good = studio.attach(number) == 1 and one(studio.create(number), 2) == 0
    studio.view(number, 1, message((1, True)))
    check("Studio can come back", good and studio.layout(number, "Debug me")[3])
    adb("shell", "am", "force-stop", APP)
    answer = studio.inspection(number, (4, b""))
    check("an app that has ended is an error, not a wait", one(answer, 2) == 1, answer)

    adb("shell", "am", "start", "-D", "-n", f"{APP}/{MAIN}")
    number = until(lambda: pid(APP))
    asking, who = hello(number)
    time.sleep(3)
    check("an app that waits for a debugger does not take Studio's question for one", APP in who and not steps(APP), log(APP)[-500:])
    asking.close()
    time.sleep(0.5)
    debugger = Debugger(forward(f"jdwp:{number}"))
    check("  but a debugger lets it go on", until(lambda: steps(APP)), log(APP)[-500:])
    debugger.close()
except queue.Empty:
    check("Studio gets its answer", False, "nothing came\n" + log(APP)[-3000:])
finally:
    if studio:
        studio.command.terminate()
    phone.send_signal(signal.SIGTERM)
    try:
        phone.wait(40)
    except subprocess.TimeoutExpired:
        phone.kill()
    subprocess.run([ADB, "kill-server"], env=env, capture_output=True, timeout=30)
    if failed or sys.exc_info()[0]:
        print((B / "phone.log").read_text()[-4000:])
print(f"{failed} failed, {time.monotonic() - began:.0f} s")
sys.exit(bool(failed))
