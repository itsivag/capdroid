"""Android Studio's Layout Inspector, through the phone's adb device: see docs/guide.md.

Studio puts a helper program on the device and starts it. That one is made for Android's own system and cannot run here. So the
relay takes the command that starts it, and is the helper itself: it speaks gRPC on the same socket name, and passes what Studio
asks on to the library in the app (Studio.java), which loads the parts that Studio put there for the app. Nothing of Studio's
comes with CapDroid. The numbers of messages and fields are those of Studio's transport and app_inspection protocols.
"""
import hashlib
import queue
import re
import shlex
import socket
import struct
import threading
import time

FOLDER = "/data/local/tmp/perfd"
SOCKET = "localabstract:AndroidStudioTransport"

# Kinds of commands and events.
ATTACH_AGENT, BEGIN_SESSION, END_SESSION, APP_INSPECTION = 10, 101, 102, 1200
START_FOREGROUND, STOP_FOREGROUND, IS_FOREGROUND_SUPPORTED = 1101, 1102, 1103
AGENT, SESSION, FOREGROUND, FOREGROUND_SUPPORTED, INSPECTION_EVENT, INSPECTION_RESPONSE, INSPECTION_PAYLOAD = 3, 101, 1101, 1102, 1201, 1202, 1203
OF_EVENT = {AGENT: 12, SESSION: 101, FOREGROUND: 1101, FOREGROUND_SUPPORTED: 1102, INSPECTION_EVENT: 1201, INSPECTION_RESPONSE: 1202, INSPECTION_PAYLOAD: 1203}


# Protocol buffers: just what these messages need.

def number(value):
    value &= (1 << 64) - 1
    out = bytearray()
    while value > 127:
        out.append(value & 127 | 128)
        value >>= 7
    out.append(value)
    return bytes(out)


def message(*fields):
    """Pairs of a field's number and its value: an int, a bool, text or bytes. None leaves it out."""
    out = []
    for field, value in fields:
        if value is None:
            continue
        if isinstance(value, int):
            out.append(number(field << 3) + number(value))
        else:
            value = value.encode() if isinstance(value, str) else value
            out += [number(field << 3 | 2) + number(len(value)), value]
    return b"".join(out)


def fields(data):
    """Field number -> the values it has."""
    found, at = {}, 0

    def varint():
        nonlocal at
        value = shift = 0
        while True:
            byte = data[at]
            at += 1
            value |= (byte & 127) << shift
            shift += 7
            if byte < 128:
                return value
    while at < len(data):
        key = varint()
        kind = key & 7
        if kind == 0:
            value = varint()
        else:
            size = varint() if kind == 2 else {1: 8, 5: 4}[kind]
            value = data[at:at + size]
            at += size
        found.setdefault(key >> 3, []).append(value)
    return found


def one(found, field, otherwise=0):
    return found.get(field, [otherwise])[-1]


def text(found, field):
    return one(found, field, b"").decode(errors="replace")


# gRPC is HTTP/2 without encryption here.

PREFACE = b"PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n"
DATA, HEADERS, RST_STREAM, SETTINGS, PING, GOAWAY, WINDOW_UPDATE, CONTINUATION = 0, 1, 3, 4, 6, 7, 8, 9
FRAME = 16384   # what every peer takes
OK_HEADERS = b"\x88\x0f\x10\x10application/grpc"                # :status 200, content-type
STATUS = b"\x00\x0bgrpc-status"


class Headers:
    """Reads compressed headers (HPACK), of which only :path matters."""

    def __init__(self):
        self.table, self.most = [], 4096    # the newest first

    def at(self, index):
        if index <= 61:
            return (b":path" if index in (4, 5) else b"", b"/")
        return self.table[index - 62] if index - 62 < len(self.table) else (b"", b"")

    def path(self, data):
        at, path = 0, None

        def integer(bits):
            nonlocal at
            most = (1 << bits) - 1
            value = data[at] & most
            at += 1
            shift = 0
            while value >= most:
                byte = data[at]
                at += 1
                value += (byte & 127) << shift
                shift += 7
                if byte < 128:
                    break
            return value

        def string():
            nonlocal at
            packed = data[at] & 128     # Studio only packs strings of 512 bytes and more, and none of ours is that long
            size = integer(7)
            at += size
            return b"" if packed else data[at - size:at]
        while at < len(data):
            first = data[at]
            if first & 0xE0 == 0x20:
                self.most = integer(5)
                self.fit()
                continue
            if first & 0x80:
                name, value = self.at(integer(7))
            else:
                keep = first & 0x40
                index = integer(6 if keep else 4)
                name = self.at(index)[0] if index else string()
                value = string()
                if keep:
                    self.table.insert(0, (name, value))
                    self.fit()
            if name == b":path":
                path = value.decode(errors="replace")
        return path

    def fit(self):
        while sum(len(n) + len(v) + 32 for n, v in self.table) > self.most:
            self.table.pop()


class Connection:
    """One connection from Studio. serve(name, request, send) answers one call: send(message) returns False once nobody listens."""

    def __init__(self, stream, serve):
        self.stream, self.serve = stream, serve
        self.buffer = b""
        self.writing, self.room = threading.Lock(), threading.Condition()
        self.window, self.first = 65535, 65535
        self.windows = {}   # stream number -> how much Studio takes on it
        self.bodies = {}    # stream number -> [path, what came]
        self.headers = Headers()

    def read(self, size):
        while len(self.buffer) < size:
            data = self.stream.incoming.get()
            if data is None:
                raise EOFError
            self.stream.okay()
            self.buffer += data
        data, self.buffer = self.buffer[:size], self.buffer[size:]
        return data

    def frame(self, kind, flags, number, data=b""):
        with self.writing:
            return self.stream.write(struct.pack(">I", len(data))[1:] + struct.pack(">BBI", kind, flags, number) + data)

    def run(self):
        self.stream.okay()
        try:
            if self.read(len(PREFACE)) != PREFACE:
                return
            self.frame(SETTINGS, 0, 0, struct.pack(">HI", 4, 1 << 24))     # so that a large request comes in one go
            self.frame(WINDOW_UPDATE, 0, 0, struct.pack(">I", 1 << 24))
            while True:
                head = self.read(9)
                size, kind, flags, number = int.from_bytes(head[:3], "big"), head[3], head[4], int.from_bytes(head[5:], "big") & 0x7FFFFFFF
                self.take(kind, flags, number, self.read(size))
        except EOFError:
            pass
        finally:
            with self.room:
                self.windows.clear()
                self.window = -1
                self.room.notify_all()
            self.stream.close()

    def take(self, kind, flags, number, data):
        if kind == SETTINGS and not flags & 1:
            with self.room:
                for id, value in struct.iter_unpack(">HI", data):
                    if id == 4:
                        for each in self.windows:
                            self.windows[each] += value - self.first
                        self.first = value
                self.room.notify_all()
            self.frame(SETTINGS, 1, 0)
        elif kind == PING and not flags & 1:
            self.frame(PING, 1, 0, data)
        elif kind == WINDOW_UPDATE:
            with self.room:
                more = struct.unpack(">I", data)[0]
                if not number:
                    self.window += more
                elif number in self.windows:
                    self.windows[number] += more
                self.room.notify_all()
        elif kind == RST_STREAM:
            with self.room:
                self.windows.pop(number, None)
                self.room.notify_all()
            self.bodies.pop(number, None)
        elif kind in (HEADERS, DATA):
            if flags & 8:   # padded
                data = data[1:len(data) - data[0]]
            if kind == HEADERS:
                data = data[5:] if flags & 0x20 else data   # priority
                while not flags & 4:
                    head = self.read(9)
                    data += self.read(int.from_bytes(head[:3], "big"))
                    flags |= head[4] & 4
                path = self.headers.path(data)
                if number not in self.bodies:
                    self.bodies[number] = [path or "", b""]
                    with self.room:
                        self.windows[number] = self.first
            elif number in self.bodies:
                self.bodies[number][1] += data
                if data:
                    self.frame(WINDOW_UPDATE, 0, 0, struct.pack(">I", len(data)))
            if flags & 1 and number in self.bodies:
                path, body = self.bodies.pop(number)
                threading.Thread(target=self.call, args=(number, path, body[5:]), daemon=True).start()

    def call(self, number, path, request):
        self.frame(HEADERS, 4, number, OK_HEADERS)
        try:
            status = self.serve(path.rsplit("/", 1)[-1], request, lambda m: self.send(number, b"\0" + struct.pack(">I", len(m)) + m))
        except Exception as e:
            print(f"Android Studio's {path}: {e!r}", flush=True)
            status = 13     # an internal error
        with self.room:
            open = self.windows.pop(number, None) is not None
        if open:
            code = str(status or 0).encode()
            self.frame(HEADERS, 5, number, STATUS + bytes([len(code)]) + code)

    def send(self, number, data):
        at = 0
        while at < len(data):
            with self.room:
                while number in self.windows and min(self.window, self.windows[number]) <= 0:
                    self.room.wait()
                if number not in self.windows:
                    return False
                size = min(FRAME, len(data) - at, self.window, self.windows[number])
                self.window -= size
                self.windows[number] -= size
            self.frame(DATA, 0, number, data[at:at + size])
            at += size
        return True


class App:
    """The library in one app, which runs Studio's inspectors there. See Studio.java for what goes back and forth."""

    def __init__(self, helper, pid, path):
        self.helper, self.pid = helper, pid
        self.socket = socket.socket(socket.AF_UNIX)
        self.socket.connect(path)
        self.writing = threading.Lock()

    def tell(self, kind, *parts):
        """Whole numbers, texts, and lists of those with their number in front."""
        out = [bytes([kind])]

        def add(part):
            if isinstance(part, int):
                out.append(struct.pack(">i", part))
            elif isinstance(part, (list, tuple)):
                out.append(struct.pack(">i", len(part)))
                for each in part:
                    add(each)
            else:
                part = part.encode() if isinstance(part, str) else part
                out.extend((struct.pack(">i", len(part)), part))
        for part in parts:
            add(part)
        data = b"".join(out)
        with self.writing:
            self.socket.sendall(struct.pack(">I", len(data)) + data)

    def listen(self):
        source = self.socket.makefile("rb")
        try:
            while len(size := source.read(4)) == 4:
                data = source.read(struct.unpack(">I", size)[0])
                self.heard(data[0], data[1:])
        except (OSError, ValueError, struct.error, IndexError):
            pass
        self.helper.gone(self)

    def heard(self, kind, data):
        at = 0

        def integer():
            nonlocal at
            at += 4
            return struct.unpack_from(">i", data, at - 4)[0]

        def blob():
            nonlocal at
            size = integer()
            at += size
            return data[at - size:at]

        def event(*parts):
            self.helper.event(INSPECTION_EVENT, message(*parts), self.pid)

        def response(id, *parts):
            self.helper.event(INSPECTION_RESPONSE, message((1, id), *parts), self.pid, command=id)
        if kind == 1:       # the parts are loaded, or not
            problem = blob()
            if problem:
                print(f"Android Studio's parts did not load in process {self.pid}: {problem.decode(errors='replace')}", flush=True)
            self.helper.event(AGENT, message((1, 2 if problem else 1)), self.pid)
        elif kind == 2:     # an inspector was made: 0, or why not
            id, status, error = integer(), integer(), blob()
            response(id, (2, 1 if status else 0), (3, error), (4, message((1, status))))
        elif kind == 3:     # an inspector was closed
            id, error = integer(), blob()
            response(id, (2, 1 if error else 0), (3, error), (5, b""))
        elif kind == 4:     # its answer
            response(integer(), (6, message((1, blob()))))
        elif kind == 5:
            response(integer(), (2, 1), (3, blob()), (6, b""))
        elif kind == 6:     # an answer that was sent before as a payload
            response(integer(), (6, message((2, integer()))))
        elif kind == 7:     # something an inspector tells of its own accord
            event((1, blob()), (2, message((1, blob()))))
        elif kind == 8:
            event((1, blob()), (2, message((2, integer()))))
        elif kind == 9:     # an inspector ended
            name, error = blob(), blob()
            event((1, name), (3, message((1, error or None))))
        elif kind == 10:    # a payload: Studio takes a message of a few megabytes at most
            id, most, content = integer(), integer(), blob()
            count = max(1, -(-len(content) // most))
            for i in range(count):
                self.helper.event(INSPECTION_PAYLOAD, message((1, content[i * most:(i + 1) * most]), (2, count), (3, i)), self.pid,
                                  group=id, ended=i == count - 1)
        elif kind == 11:    # which versions of libraries the app has
            id = integer()
            found = [message((1, integer()), (2, message((1, blob()), (2, blob()), (3, blob()))), (3, blob()), (4, blob())) for _ in range(integer())]
            response(id, (7, message(*((1, each) for each in found))))


class Helper:
    """What Studio's helper would be: one while its shell command runs."""

    def __init__(self, studio):
        self.studio = studio
        self.events = queue.SimpleQueue()
        self.apps = {}          # process number -> App
        self.lock = threading.Lock()
        self.over = threading.Event()
        self.watching = None    # set to end the watching of what is in front

    def event(self, kind, content, pid=0, group=0, command=0, ended=True):
        self.events.put(message((1, pid), (2, group), (3, kind), (4, time.monotonic_ns()), (5, ended), (6, command), (OF_EVENT[kind], content)))

    def close(self):
        self.over.set()
        if self.watching:
            self.watching.set()
        with self.lock:
            apps = list(self.apps.values())
        for app in apps:
            try:
                app.socket.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
        self.events.put(None)

    def gone(self, app):
        with self.lock:
            if self.apps.get(app.pid) is app:
                del self.apps[app.pid]
        app.socket.close()

    def serve(self, name, request, send):
        asked = fields(request)
        if name == "GetCurrentTime":
            send(message((1, time.monotonic_ns()), (2, time.time_ns() // 1000)))
        elif name == "GetEvents":
            while (event := self.events.get()) is not None:
                if not send(event):
                    self.events.put(event)
                    break
        elif name == "Execute":
            command = fields(one(asked, 1, b""))
            self.execute(command)
            send(message((1, one(command, 4))))
        elif name == "GetAgentStatus":
            send(message((1, 1 if one(asked, 2) in self.apps else 0)))
        elif name == "GetVersion":
            send(message((1, "CapDroid")))
        elif name == "GetBytesInChunks":
            send(b"")
        else:
            return 12   # not there
        return 0

    def execute(self, command):
        kind, pid, id = one(command, 2), one(command, 3), one(command, 4)
        if kind == ATTACH_AGENT:
            self.attach(pid)
        elif kind == BEGIN_SESSION:
            now = time.time_ns()
            self.event(SESSION, message((1, message((1, now), (2, one(command, 1)), (3, pid), (4, now // 1000000), (6, True), (9, 1)))), pid, group=now, ended=False)
            if one(fields(one(fields(one(command, 101, b"")), 1, b"")), 1):
                self.attach(pid)
        elif kind == APP_INSPECTION:
            self.inspection(pid, fields(one(command, 1200, b"")))
        elif kind == IS_FOREGROUND_SUPPORTED:
            self.event(FOREGROUND_SUPPORTED, message((1, 1)), command=id)
        elif kind == START_FOREGROUND:
            if self.watching:
                self.watching.set()
            self.watching = threading.Event()
            threading.Thread(target=self.watch, args=(self.watching,), daemon=True).start()
        elif kind == STOP_FOREGROUND and self.watching:
            self.watching.set()

    def watch(self, over):
        """Tells which app the phone shows, whenever that changes."""
        told = None
        while not over.is_set():
            now = self.studio.front()
            if now and now != told:
                told = now
                self.event(FOREGROUND, message((1, str(now[0])), (2, now[1])))
            over.wait(0.25)

    def attach(self, pid):
        with self.lock:
            app = self.apps.get(pid)
            if not app:
                path = self.studio.door(pid)
                try:
                    app = App(self, pid, path) if path else None
                except OSError:
                    app = None
                if not app:
                    self.event(AGENT, message((1, 2)), pid)     # Studio says that it cannot be inspected
                    return
                self.apps[pid] = app
                threading.Thread(target=app.listen, daemon=True).start()
        app.tell(1, self.studio.place(f"{FOLDER}/perfa.jar"))

    def inspection(self, pid, asked):
        app, inspector, id = self.apps.get(pid), text(asked, 1), one(asked, 2)
        if not app:
            self.event(INSPECTION_RESPONSE, message((1, id), (2, 1), (3, "the app has ended")), pid, command=id)
            return

        def library(data):
            found = fields(data)
            coordinate = fields(one(found, 1, b""))
            return [text(coordinate, 1), text(coordinate, 2), text(coordinate, 3), [c for c in found.get(2, [])]]
        try:
            if 3 in asked:
                create = fields(one(asked, 3))
                launch = fields(one(create, 2, b""))
                app.tell(2, id, inspector, self.studio.place(text(create, 1)), text(launch, 1), int(one(launch, 2)),
                         [part for each in launch.get(3, [])[-1:] for part in [library(each)]])
            elif 4 in asked:
                app.tell(3, id, inspector)
            elif 5 in asked:
                app.tell(4, id, inspector, one(fields(one(asked, 5)), 1, b""))
            elif 6 in asked:
                app.tell(5, inspector, one(fields(one(asked, 6)), 1))
            elif 7 in asked:
                app.tell(6, id, [library(each) for each in fields(one(asked, 7)).get(1, [])])
        except OSError:
            self.event(INSPECTION_RESPONSE, message((1, id), (2, 1), (3, "the app has ended")), pid, command=id)


class Studio:
    """The adb services and the shell command that make Android Studio's Layout Inspector work."""

    def __init__(self, home, debugger, stream, files):
        self.home, self.debugger, self.stream, self.files = home, debugger, stream, files
        self.helper = None

    def serves(self, service):
        return service == SOCKET or self.starts(service) is not None

    def starts(self, service):
        """The match, if this service is the shell command that starts Studio's helper."""
        match = re.fullmatch(r"(shell(?:,[^:]*)?|exec):(.*)", service, re.S)
        try:
            return match if match and shlex.split(match[2])[:1] == [f"{FOLDER}/transport"] else None
        except ValueError:
            return None

    def open(self, connection, theirs, service):
        stream = self.stream(connection, theirs)
        if service == SOCKET:
            helper = self.helper
            if helper:
                threading.Thread(target=Connection(stream, helper.serve).run, daemon=True).start()
            else:
                stream.refuse()
        else:
            threading.Thread(target=self.run, args=(stream, "v2" in self.starts(service)[1]), daemon=True).start()

    def run(self, stream, v2):
        """Studio's helper, for as long as its shell command is there."""
        old, self.helper = self.helper, Helper(self)
        helper = self.helper
        if old:
            old.close()
        said = b"Server listening on @AndroidStudioTransport\n"
        stream.okay()
        stream.write((struct.pack("<BI", 1, len(said)) if v2 else b"") + said)
        while stream.incoming.get() is not None and not helper.over.is_set():
            stream.okay()
        if self.helper is helper:
            self.helper = None
        helper.close()
        stream.close()

    def holds(self, instance):
        """Studio inspects this app: the phone must not end it to save memory."""
        helper = self.helper
        return bool(helper) and any(self.debugger.ready.get(pid) == instance for pid in list(helper.apps))

    def door(self, pid):
        """The socket of the library in this app, if the app is debuggable."""
        instance = self.debugger.ready.get(pid) if pid in self.debugger.jdwp() else None
        return instance and str(self.home.bus / f"{instance}.studio")

    def place(self, path):
        """Where an app finds a file that Studio put on the phone: a copy that cannot be written to, as Android asks of code.

        Apps cannot see apksim's /data/local/tmp. A changed file gets another name, as Android keeps in mind what it has loaded.
        """
        here = self.files / path.lstrip("/")
        folder = self.home.folder / "studio"
        try:
            content = here.read_bytes()
            copy = folder / f"{hashlib.sha256(content).hexdigest()[:16]}-{here.name}"
            if not copy.is_file():
                folder.mkdir(exist_ok=True)
                part = copy.with_suffix(".part")
                part.unlink(missing_ok=True)
                part.write_bytes(content)
                part.chmod(0o444)
                part.replace(copy)
            return str(copy.resolve())
        except OSError:
            return path     # the app says that it is not there

    def front(self):
        """The app that the phone shows: its process number and its package."""
        instance = self.home.in_sight()
        return next(((pid, package) for pid, i, package in self.debugger.processes() if i == instance), None)
