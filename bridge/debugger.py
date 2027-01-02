"""Debuggers for apps in the phone, through its adb device: see docs/guide.md.

apksim's own adb endpoint has no jdwp services and refuses "am start -D". So the relay in front of it answers those, and the few
shell commands that debuggers use. An app whose manifest says android:debuggable="true" gets the debug agent once a debugger
connects to it, and not before, because it slows the app's Java code down. The library in the app loads it: see Debugger.java.
"""
import ctypes
import json
import os
import queue
import re
import socket
import struct
import threading
import time
import zipfile


class Stream:
    """One adb stream that the relay answers itself. Each side sends one write and waits for the other's OKAY."""

    def __init__(self, connection, theirs):
        self.connection, self.theirs = connection, theirs
        with connection.to_adb:
            connection.next += 1
            self.mine = connection.next
        self.ready, self.closed = threading.Semaphore(0), threading.Event()
        self.incoming = queue.SimpleQueue()
        connection.streams[self.mine] = self

    def send(self, command, data=b""):
        try:
            self.connection.send(self.connection.to_adb, self.connection.adb, command, self.mine, self.theirs, data)
        except OSError:
            self.gone()

    def okay(self):
        self.send(b"OKAY")

    def opened(self, seconds):
        """For one that this side opens, with 0 for the other's number: whether adb has taken it."""
        return self.ready.acquire(timeout=seconds) and not self.closed.is_set()

    def refuse(self):
        """The service cannot be opened: CLSE, with 0 for this side's number."""
        try:
            self.connection.send(self.connection.to_adb, self.connection.adb, b"CLSE", 0, self.theirs)
        except OSError:
            pass
        self.gone()

    def write(self, data):
        """Returns False once the stream is closed."""
        size = min(self.connection.most, 1 << 18)
        for at in range(0, len(data), size):
            if self.closed.is_set():
                break
            self.send(b"WRTE", data[at:at + size])
            self.ready.acquire()
        return not self.closed.is_set()

    def close(self):
        if not self.closed.is_set():
            self.send(b"CLSE")
            self.gone()

    def gone(self):
        self.closed.set()
        self.ready.release()
        self.incoming.put(None)

    def take(self, command, data, theirs=0):
        """A packet from adb for this stream."""
        if command == b"OKAY":
            self.theirs = self.theirs or theirs
            self.ready.release()
        elif command == b"WRTE":
            self.incoming.put(data)
        elif command == b"CLSE":
            self.gone()


HANDSHAKE = b"JDWP-Handshake"
DDM = 199   # the set of commands that Android added


def read(agent, size):
    data = b""
    while len(data) < size:
        if not (part := agent.recv(size - len(data))):
            raise OSError("the agent closed the connection")
        data += part
    return data


def resumes(packet):
    """VirtualMachine.Resume: jdb sends one for every thread that starts, for as long as it is there."""
    return packet[8:11] == b"\0\x01\x09"


def shake(agent):
    agent.sendall(HANDSHAKE)
    if read(agent, len(HANDSHAKE)) != HANDSHAKE:
        raise OSError("no handshake")


def entry(pid):
    """An app in adb's AppProcesses message: process number, debuggable, profileable and processor."""
    number = bytearray()
    while pid > 127:
        number.append(pid & 127 | 128)
        pid >>= 7
    number.append(pid)
    app = b"\x08" + number + b"\x10\x01\x18\x01\x22\x05arm64"
    return b"\x0a" + bytes([len(app)]) + app


class Source:
    """What adb sends on a stream, in pieces of any size."""

    def __init__(self, stream):
        self.stream, self.buffer = stream, b""

    def read(self, size):
        while len(self.buffer) < size:
            data = self.stream.incoming.get()
            if data is None:
                raise EOFError
            self.stream.okay()
            self.buffer += data
        data, self.buffer = self.buffer[:size], self.buffer[size:]
        return data

    def packet(self):
        head = self.read(11)
        return head + self.read(struct.unpack_from(">I", head)[0] - 11)


def pulse(agent):
    """Suspends and resumes the app for the next debugger, and returns what the agent said meanwhile.

    In apksim's Android runtime, only the first debugger of a process gets breakpoints and other events, unless the app was
    suspended once since it connected. So the relay does that, before the debugger says a word.
    """
    shake(agent)
    said = b""
    for number, command in ((0x7FFFFFF1, 8), (0x7FFFFFF2, 9)):     # VirtualMachine.Suspend and Resume, with numbers of our own
        agent.sendall(struct.pack(">IIBBB", 11, number, 0, 1, command))
        while True:
            header = read(agent, 9)
            length, id, flags = struct.unpack(">IIB", header)
            packet = header + read(agent, length - 9)
            if flags & 0x80 and id == number:
                break
            said += packet
    return said


class Debugger:
    def __init__(self, home, folder, installer, installed_apps):
        self.home, self.installer, self.installed_apps = home, installer, installed_apps
        self.kept = folder / "debug-app.json"   # what am set-debug-app --persistent asked for
        self.debug_app = self.read()
        self.manifests = {}     # apk -> (its time, debuggable)
        self.ready = {}         # process number -> instance, for apps that a debugger can attach to
        self.ports = {}         # process number -> the port its agent listens on
        self.attached = {}      # process number -> instance, while a debugger is connected
        self.talking = set()    # process numbers that something on the Mac has a jdwp stream to
        self.had = set()        # process numbers that have had a debugger
        self.waiting = set()    # ids of apps that were started to wait for a debugger
        self.once = set()       # ids of apps that the next start of is to wait
        self.lock = threading.Lock()

    def read(self):
        try:
            return {**json.loads(self.kept.read_text()), "persistent": True}
        except (OSError, ValueError, TypeError):
            return None

    # Which apps.

    def debuggable(self, app):
        """As on a phone: only apps whose manifest says so. No port is ever opened for another one."""
        if not self.home.library:
            return False
        try:
            changed = os.stat(app["apk"]).st_mtime
            if self.manifests.get(app["apk"], (None,))[0] != changed:
                with zipfile.ZipFile(app["apk"]) as apk:
                    found = self.installer.attributes(apk.read("AndroidManifest.xml"), ("application",))
                self.manifests[app["apk"]] = changed, bool(found.get("application", {}).get(0x0101000F))    # android:debuggable
        except (OSError, KeyError, ValueError, IndexError, struct.error, zipfile.BadZipFile):
            return False
        return self.manifests[app["apk"]][1]

    def settings(self, key, app, screen=True):
        """The environment for an app that starts. `screen`: it starts with a screen, and can be made to wait for a debugger."""
        if not self.debuggable(app):
            return {}
        # Android's not-responding timer would end an app that is paused at a breakpoint.
        settings = {"APKBOX_DEBUG": "1", "DROIDSIM_ANR_TIMEOUT": "0"}
        if screen:
            named = self.debug_app and self.debug_app["package"] == app["package"]
            if key in self.once or (named and self.debug_app["wait"]):
                settings["APKBOX_DEBUG_WAIT"] = "1"
                self.waiting.add(key)
            self.once.discard(key)
            if named and not self.debug_app["persistent"]:
                self.debug_app = None   # it was for one start
        return settings

    def holds(self, instance):
        """A debugger has this app, or it waits for one. The phone must not take it for one that hangs."""
        if instance in self.attached.values():
            return True
        for key in [k for k in list(self.waiting) if k.split("/")[0] == instance]:
            process = self.home.children.get(key)
            if not process or process.poll() is None:
                return True
            self.waiting.discard(key)
        return False

    # Processes.

    def processes(self):
        """Every app that runs in the phone: (process number, instance, package)."""
        running = [*self.home.children.items(), *self.home.quiet.items()]
        running += [(key, self.home.microg.get(app["instance"])) for key, app in self.home.microg_apps().items()]
        return [(p.child, *key.split("/")) for key, p in running if p and p.child and p.poll() is None]

    def jdwp(self):
        """The process numbers of the apps that a debugger can attach to."""
        with self.lock:
            now = {pid: instance for pid, instance, _ in self.processes()}
            for pid in [p for p in self.ready if p not in now]:
                del self.ready[pid]
                self.ports.pop(pid, None)
                self.had.discard(pid)
            for pid, instance in now.items():
                if pid not in self.ready:   # asked once: a paused app does not answer
                    with socket.socket(socket.AF_UNIX) as s:
                        if s.connect_ex(str(self.home.bus / f"{instance}.debug")) == 0:
                            self.ready[pid] = instance
            return sorted(self.ready)

    def port(self, pid):
        """The port of this app's debug agent, which is loaded now if it is not there yet."""
        if pid not in self.jdwp():
            return None
        if pid not in self.ports:
            agent = self.agent(pid)
            if not agent:
                return None
            with socket.socket() as probe:
                probe.bind(("127.0.0.1", 0))
                free = probe.getsockname()[1]
            try:
                with self.ask(self.ready[pid], f"{agent}\t{free}") as s:
                    answer = s.recv(4, socket.MSG_WAITALL)
                port = struct.unpack(">I", answer)[0] if len(answer) == 4 else 0
            except (OSError, KeyError):
                return None
            if not port:
                return None
            self.ports[pid] = port
        return self.ports[pid]

    def ask(self, instance, words):
        s = socket.socket(socket.AF_UNIX)
        s.settimeout(20)
        try:
            s.connect(str(self.home.bus / f"{instance}.debug"))
            s.sendall(struct.pack(">I", len(words.encode())) + words.encode())
        except OSError:
            s.close()
            raise
        return s

    def release(self, instance, stream, last):
        """Lets an app that waits go on, once its debugger has been quiet for a moment: it has set its breakpoints by then."""
        end = time.monotonic() + 10     # for a debugger that is never quiet
        while not stream.closed.wait(0.1):
            if time.monotonic() - last[0] < 1.3 and time.monotonic() < end:     # as long as Android waits
                continue
            self.waiting -= {k for k in self.waiting if k.split("/")[0] == instance}
            try:
                with self.ask(instance, "go") as s:
                    # Until the app has taken it: a caller that has left is turned away. The debugger may have paused the
                    # app by now, so this can take as long as it likes.
                    s.settimeout(None)
                    s.recv(1)
            except OSError:
                pass
            return

    def agent(self, pid):
        """libjdwp.dylib, which comes with the engine that runs this process. CapDroid's own engine has it next to the program."""
        path = ctypes.create_string_buffer(4096)
        if ctypes.CDLL(None).proc_pidpath(pid, path, len(path)) <= 0:
            return None
        folder = os.path.dirname(path.value.decode())
        ours = os.path.join(folder, "libjdwp.dylib")
        return ours if os.path.isfile(ours) else os.path.join(os.path.dirname(folder), "lib64", "libjdwp.dylib")

    # The adb services.

    def serves(self, service):
        return service in ("jdwp", "track-jdwp", "track-app") or re.fullmatch(r"jdwp:\d+", service) is not None

    def open(self, connection, theirs, service):
        stream = Stream(connection, theirs)
        work = self.pipe if ":" in service else self.listing
        threading.Thread(target=work, args=(stream, service), daemon=True).start()

    def listing(self, stream, service):
        """The apps that a debugger can attach to. track-app gives the same ones as adb's AppProcesses message: Android Studio
        asks for both lists, and forgets an app that was open before it unless the second has it too."""
        stream.okay()
        told = None
        while not stream.closed.is_set():
            pids = self.jdwp()
            now = (b"".join(map(entry, pids)) if service == "track-app" else
                   "".join(f"{pid}\n" for pid in pids).encode())
            if service == "jdwp":
                stream.write(now)
                break
            if now != told:
                told = now
                stream.write(b"%04x" % len(now) + now)
            stream.closed.wait(0.3)
        stream.close()

    def pipe(self, stream, service):
        """jdwp:PID: a two-way stream between adb and the app's agent.

        Android Studio connects to every app that can be debugged, to ask for its name. The relay answers such questions itself, and
        the agent is loaded only when the first command of a debugger comes.
        """
        pid = int(service.split(":")[1])
        listed = pid in self.jdwp()
        with self.lock:
            free = listed and pid not in self.talking
            if free:
                self.talking.add(pid)
        if not free:
            stream.refuse()
            return
        agent, last = None, [0]     # when the debugger last said something that is not "resume"
        try:
            stream.okay()
            source = Source(stream)
            if source.read(len(HANDSHAKE)) != HANDSHAKE or not stream.write(HANDSHAKE):
                return
            while (packet := source.packet()):
                if packet[8] & 0x80 and not agent:
                    continue    # the answer to something that the relay said
                if packet[9] == DDM and not packet[8] & 0x80:
                    if not stream.write(self.about(pid, packet)):
                        break
                    continue
                if not (agent and resumes(packet)):
                    last[0] = time.monotonic()
                if not agent:
                    agent, said = self.enter(pid)
                    if not agent:
                        break
                    if said:
                        stream.write(said)
                    last[0] = time.monotonic()  # that took a while
                    reader = threading.Thread(target=self.back, args=(agent, stream), daemon=True)
                    reader.start()
                    instance = self.attached[pid]
                    if any(k.split("/")[0] == instance for k in self.waiting):
                        threading.Thread(target=self.release, args=(instance, stream, last), daemon=True).start()
                agent.sendall(packet)
        except (OSError, EOFError):
            pass
        finally:
            stream.close()
            if agent:
                # The agent lets the app go on, with no breakpoints left. Only this half is shut: what the agent still sends is read
                # until it closes, as a write to a closed socket would end the app.
                try:
                    agent.shutdown(socket.SHUT_WR)
                except OSError:
                    pass
                reader.join()
                agent.close()
            self.attached.pop(pid, None)
            self.talking.discard(pid)

    def enter(self, pid):
        """A connection to the app's agent, and what that said already."""
        port = self.port(pid)
        for _ in range(50 if port else 0):  # the agent opens its port a moment after it has loaded, or after its last debugger
            agent = None
            try:
                agent = socket.create_connection(("127.0.0.1", port), timeout=5)
                if pid in self.had:
                    said = pulse(agent)
                else:
                    said = b""
                    shake(agent)
                agent.settimeout(None)
                self.attached[pid] = self.ready.get(pid)
                self.had.add(pid)
                return agent, said
            except OSError:
                if agent:
                    agent.close()
                time.sleep(0.1)
        return None, b""

    def back(self, agent, stream):
        try:
            while data := agent.recv(65536):
                stream.write(data)      # nothing, once the stream is closed
        except OSError:
            pass
        stream.close()

    def about(self, pid, packet):
        """The answer to one of the questions that Android Studio asks an app, not its debug agent: who it is, and what it can do."""
        number, kind = packet[4:8], packet[11:15]
        package = next((package for p, _, package in self.processes() if p == pid), "")

        def words(text):
            return struct.pack(">I", len(text)) + text.encode("utf-16-be")
        content, more = None, b""
        if kind == b"HELO":
            machine = "Dalvik v2.1.0"
            content = (struct.pack(">IIII", 1, pid, len(machine), len(package)) + machine.encode("utf-16-be") + package.encode("utf-16-be")
                       + struct.pack(">I", 0) + words("64-bit (arm64)") + words("CheckJNI=false") + b"\0" + words(package))
            if any(k.split("/")[0] == self.ready.get(pid) for k in self.waiting):
                more = struct.pack(">IIBBB", 20, 0x7FFFFFF3, 0, DDM, 1) + b"WAIT" + struct.pack(">IB", 1, 0)
        elif kind == b"FEAT":
            content = struct.pack(">I", 0)
        data = kind + struct.pack(">I", len(content)) + content if content is not None else b""
        return struct.pack(">I", 11 + len(data)) + number + b"\x80\0\0" + data + more

    # Shell commands. Each returns (output, exit code). None lets apksim answer.

    def command(self, tokens):
        if tokens[0] == "pidof":
            return self.pidof
        if tokens[0] == "ps":
            return self.ps
        if tokens[0] == "run-as":
            return self.run_as
        if tokens[:3] == ["cmd", "package", "resolve-activity"] and "--brief" in tokens:
            return self.resolve_activity
        if tokens[:2] in (["am", "set-debug-app"], ["am", "clear-debug-app"]):
            return self.set_debug_app
        if tokens[:2] in (["am", "start"], ["am", "start-activity"]) and "-D" in tokens:
            return self.am_start
        return None

    def pidof(self, tokens):
        names = [w for w in tokens[1:] if not w.startswith("-")]
        found = [str(pid) for pid, _, package in self.processes() if package in names]
        if "-s" in tokens:
            found = found[:1]
        return (" ".join(found) + "\n", 0) if found else ("", 1)

    def ps(self, tokens):
        columns = ["USER", "PID", "PPID", "VSZ", "RSS", "WCHAN", "ADDR", "S", "NAME"]
        if "-o" in tokens[:-1]:
            columns = tokens[tokens.index("-o") + 1].upper().split(",")
        rows = [columns]
        for pid, _, package in sorted(self.processes()):
            known = {"USER": "u0_a0", "UID": "u0_a0", "PID": str(pid), "PPID": "1", "NAME": package, "CMDLINE": package,
                     "CMD": package, "ARGS": package, "COMM": package[-15:], "S": "S"}
            rows.append([known.get(c, "0") for c in columns])
        return "".join(" ".join(row) + "\n" for row in rows), 0

    def app(self, package):
        key = self.home.key_for(package)
        return (key, self.installed_apps().get(key)) if key else (None, None)

    def resolve_activity(self, tokens):
        """An app's own screen, which debuggers ask for before they start it. apksim finds none."""
        _, app = self.app(tokens[-1])
        if not app or any(w.startswith("android.intent.") and w.rsplit(".", 1)[1] not in ("MAIN", "LAUNCHER") for w in tokens):
            return None
        activity = self.launcher_activity(app["apk"])
        if not activity:
            return None
        return f"priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=false\n{app['package']}/{activity}\n", 0

    def launcher_activity(self, apk):
        """The class of the first screen with MAIN and LAUNCHER, from the compiled manifest, or None."""
        try:
            with zipfile.ZipFile(apk) as z:
                data = z.read("AndroidManifest.xml")
            strings, numbers, activity, found = [], [], None, set()
            at = struct.unpack_from("<H", data, 2)[0]
            while at + 8 <= len(data):
                kind, header, size = struct.unpack_from("<HHI", data, at)
                if size < 8:
                    break
                if kind == 0x0001 and not strings:
                    strings = self.installer.pool(data, at, header)
                elif kind == 0x0180:    # which attribute each of the first strings names
                    numbers = struct.unpack_from(f"<{(size - header) // 4}I", data, at + header)
                elif kind == 0x0102:    # the start of an element
                    tag, start, each, count = struct.unpack_from("<4xIHHH", data, at + header)
                    tag, name = strings[tag], None
                    for i in range(count):
                        key, _, type, value = struct.unpack_from("<4xIi3xBI", data, at + header + start + i * each)
                        if type == 3 and key < len(numbers) and numbers[key] == 0x01010003:    # android:name
                            name = strings[value]
                    if tag in ("activity", "activity-alias"):
                        activity = name
                    elif tag == "intent-filter":
                        found = set()
                    elif tag in ("action", "category"):
                        found.add(name)
                        if activity and {"android.intent.action.MAIN", "android.intent.category.LAUNCHER"} <= found:
                            return activity
                at += size
        except (OSError, KeyError, ValueError, IndexError, struct.error, zipfile.BadZipFile):
            pass
        return None

    def run_as(self, tokens):
        """Only as the question whether an app is debuggable: there are no other users in the phone to run something as."""
        words = tokens[1:]
        package = words[0] if words else ""
        _, app = self.app(package)
        if not app:
            return f"run-as: unknown package: {package}\n", 1
        if not self.debuggable(app):
            return f"run-as: package not debuggable: {package}\n", 1
        if words[1:] != ["true"]:
            return "run-as: CapDroid only answers 'run-as PACKAGE true'\n", 1
        return "", 0

    def set_debug_app(self, tokens):
        words = [w for w in tokens[2:] if not w.startswith("-")]
        if tokens[1] == "clear-debug-app":
            self.debug_app = None
            self.kept.unlink(missing_ok=True)
            return "", 0
        if len(words) != 1:
            return "Error: am set-debug-app [-w] [--persistent] PACKAGE\n", 1
        key, app = self.app(words[0])
        if app and not self.debuggable(app):
            return f"Error: {words[0]} is not debuggable: its manifest does not say android:debuggable=\"true\".\n", 1
        self.debug_app = {"package": words[0], "wait": "-w" in tokens, "persistent": "--persistent" in tokens}
        self.kept.unlink(missing_ok=True)
        if self.debug_app["persistent"]:
            self.kept.write_text(json.dumps({k: self.debug_app[k] for k in ("package", "wait")}))
        if key:
            self.home.force_stop(key, for_good=False)   # as Android does, so that its next start is the one
        return "", 0

    def am_start(self, tokens):
        """am start -D: the app starts and waits, before its own code, until a debugger is there."""
        component = package = None
        stop = False
        words = iter(tokens[2:])
        for word in words:
            if word in ("-D", "-W"):
                continue
            if word == "-S":
                stop = True
            elif word in ("-n", "-p", "-a", "-c", "--user"):
                value = next(words, "")
                if word == "-n":
                    component = value
                elif word == "-p":
                    package = value
                elif word != "--user" and value not in ("android.intent.action.MAIN", "android.intent.category.LAUNCHER"):
                    return f"Error: with -D, CapDroid only starts an app's screens: {word} {value}\n", 1
            elif re.fullmatch(r"[\w.]+/[\w.$]+", word):
                component = word
            else:
                return f"Error: with -D, CapDroid does not take {word}\n", 1
        activity = None
        if component:
            package, _, activity = component.partition("/")
            activity = package + activity if activity.startswith(".") else activity
        key, app = self.app(package)
        if not app:
            return f"Error: there is no app {package}\n", 1
        if not self.debuggable(app):
            return f"Error: {package} is not debuggable: its manifest does not say android:debuggable=\"true\".\n", 1
        if stop:
            self.home.force_stop(key, for_good=False)
        text = f"Starting: Intent {{ {f'cmp={component}' if component else f'pkg={package}'} }}\n"
        if self.home.is_running(key):
            failure = self.home.open(key)
            text += "Warning: Activity not started, its current task has been brought to the front\n"
            return (f"Error: {failure}\n", 1) if failure else (text, 0)
        if self.home.is_running(key, self.home.quiet):
            self.home.force_stop(key, for_good=False)
        self.once.add(key)
        failed = []
        opening = threading.Thread(target=lambda: failed.append(self.home.open(key, activity=activity)), daemon=True)
        opening.start()
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline and not failed:   # until pidof and jdwp know it
            process = self.home.children.get(key)
            if process and process.child in self.jdwp():
                return text, 0
            time.sleep(0.1)
        return f"Error: {failed[0] if failed and failed[0] else 'the app did not start'}\n", 1
