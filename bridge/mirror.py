"""The phone in Android Studio's Running Devices window, where its embedded Layout Inspector is: see docs/guide.md.

Studio puts a helper program on the device that films the screen and takes touches and keys. That one is made for Android's own
system and cannot run here. So the relay takes the command that starts it, and is the helper itself: it opens the three connections
that Studio waits for, passes on the video from capdroid-mirror (screen/mirror/main.swift), and does what Studio asks. Nothing of
Studio's comes with CapDroid. The messages are those of Studio's screen-sharing-agent.
"""
import json
import re
import shlex
import socket
import struct
import subprocess
import threading
import time

NAME = r"localabstract:(screen-sharing-agent-\d+)"
FOLDER = "/data/local/tmp/.studio"
MAIN = "com.android.tools.screensharing.Main"
START_VIDEO = 1     # in --flags
CODEC = b"avc"      # H.264, which every Mac makes in hardware and Studio can read

# Kinds of messages.
MOTION, KEY, TEXT, ORIENTATION, MOST, START, STOP = 1, 2, 3, 4, 5, 6, 7
CLIPBOARD, STATE, DISPLAYS, SETTINGS, CHANGE_SETTING, RESET_SETTINGS = 10, 12, 20, 31, 33, 35
ERROR, DISPLAYS_ARE = 21, 22
FLOATS = {13: 2, 14: 3, 15: 2, 16: 3, 18: 1}    # for headsets
BARE = {8, 9, 11, 17}                           # sound, the end of the clipboard's, and one for headsets: nothing follows

# Android's numbers of what happens to a pointer, and those of Touch.Kind in screen/direct.swift.
DOWN, UP, MOVE, CANCEL, SCROLL, SECONDARY, HOVER, LEAVE = 0, 2, 1, 3, 4, 5, 6, 7
TOUCHES = {0: DOWN, 1: UP, 2: MOVE, 3: CANCEL, 7: HOVER, 10: LEAVE}
SCROLLS, VERTICAL, HORIZONTAL, RIGHT_BUTTON = 8, 9, 10, 2
KEY_UP, SHIFT, CONTROL = 1, 1, 0x1000
HOME, BACK, WAKE = 3, 4, 224


class Reader:
    """Numbers as Studio writes them: seven bits in each byte."""

    def __init__(self, stream):
        self.stream, self.buffer = stream, b""

    def bytes(self, size):
        while len(self.buffer) < size:
            data = self.stream.incoming.get()
            if data is None:
                raise EOFError
            self.stream.okay()
            self.buffer += data
        data, self.buffer = self.buffer[:size], self.buffer[size:]
        return data

    def number(self):
        value = shift = 0
        while True:
            byte = self.bytes(1)[0]
            value |= (byte & 127) << shift
            shift += 7
            if byte < 128:
                value &= 0xFFFFFFFF
                return value - (1 << 32) if value >> 31 else value
            if shift > 63:
                raise ValueError("not a number")

    def numbers(self, count):
        return [self.number() for _ in range(count)]

    def float(self):
        return struct.unpack("<f", self.bytes(4))[0]

    def text(self):
        """Null, or the length and one more, and then UTF-16."""
        units = self.numbers(max(0, self.number() - 1))
        return b"".join(struct.pack("<H", unit & 0xFFFF) for unit in units).decode("utf-16-le", errors="replace")


def number(value):
    value &= 0xFFFFFFFF
    out = bytearray()
    while value > 127:
        out.append(value & 127 | 128)
        value >>= 7
    out.append(value)
    return bytes(out)


class Agent:
    """What Studio's helper would be: one while its shell command runs."""

    def __init__(self, mirror, stream, v2, connection, options):
        self.mirror, self.home, self.stream, self.v2 = mirror, mirror.home, stream, v2
        self.connection, self.options = connection, options
        self.over = threading.Event()
        self.film, self.channels = None, []
        self.telling = threading.Lock()
        self.app = None
        self.display = (*self.home.adb.size, 0)     # how it is held normally, and how it is turned, in quarters
        self.pressed = False

    def run(self):
        code = 1
        self.stream.okay()
        # adb's server ends itself if a device opens a port that nobody asked for, or no longer: so only this one, and at once.
        port = self.connection.asked.get(self.options.get("socket"))
        if not port:
            self.say("There is no connection to Android Studio\n")
        else:
            self.channels = [self.mirror.stream(self.connection, 0) for _ in range(3)]
            for channel in self.channels:
                channel.send(b"OPEN", f"{port}\0".encode())
            try:
                code = 0 if all(channel.opened(10) for channel in self.channels) and self.serve(*self.channels) else 1
            finally:
                self.close()
        if self.v2:
            self.stream.write(struct.pack("<BIB", 3, 1, code))
        self.stream.close()

    def say(self, text):
        data = text.encode()
        self.stream.write((struct.pack("<BI", 1, len(data)) if self.v2 else b"") + data)

    def serve(self, video, audio, control):
        self.film = subprocess.Popen([self.mirror.program, self.home.bus, *self.options.get("max_bit_rate", "").split()],
                                     stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        if not (video.write(b"V" + CODEC.ljust(20)) and audio.write(b"A") and control.write(b"C")):
            return False
        for work in ((self.send_video, video), (self.follow,), (self.wait,)):
            threading.Thread(target=self.whole, args=work, daemon=True).start()
        self.room(self.options.get("max_size", "0,0").split(","))
        if int(self.options.get("flags", 0)) & START_VIDEO:
            self.tell("start")
        self.whole(self.listen, control)
        return True

    def whole(self, work, *more):
        """When one part of it ends, all of it does."""
        try:
            work(*more)
        except (EOFError, OSError):
            pass
        except (ValueError, struct.error) as e:
            print(f"Android Studio's mirroring: {e!r}", flush=True)
        self.close()

    def close(self):
        self.over.set()
        self.stream.incoming.put(None)
        for channel in self.channels:
            channel.close()
        if self.film and self.film.poll() is None:
            self.film.kill()
            self.film.wait()

    def wait(self):
        """Studio ends the shell command when it needs no more."""
        while self.stream.incoming.get() is not None:
            self.stream.okay()

    def tell(self, *words):
        with self.telling:
            self.film.stdin.write(" ".join(map(str, words)).encode() + b"\n")
            self.film.stdin.flush()

    def room(self, size):
        width, height = map(int, size)
        self.tell("room", width, height)

    def send_video(self, video):
        source, frame, began = self.film.stdout, 1, time.monotonic_ns()
        while len(head := source.read(24)) == 24:
            kind, width, height, turned, rate, size = struct.unpack("<6i", head)
            data = source.read(size)
            self.display = width, height, turned
            at = (time.monotonic_ns() - began) // 1000 + 1 if kind else 0   # 0 for what comes before a frame
            if not video.write(struct.pack("<iiibbhiIqqi", 0, width, height, turned, 0, 0, rate, frame, time.time_ns() // 1000, at, size) + data):
                return
            frame += kind

    def follow(self):
        """The video shows what the phone shows. Without a window, the phone does not turn to the home screen when an app ends."""
        ran = 0
        while not self.over.is_set():
            now = self.home.in_sight()
            key = self.home.keys.get(now)
            if not key or self.home.is_running(key):
                ran = time.monotonic()
            elif time.monotonic() - ran > 1:    # it is not just starting again
                now = self.mirror.first
            if now and now != self.app:
                self.app = now
                self.tell("app", now)
            self.over.wait(0.1)

    # What Studio asks.

    def listen(self, control):
        reader = Reader(control)
        answer = lambda *parts: control.write(b"".join(part if isinstance(part, bytes) else number(part) for part in parts))
        while True:
            kind = reader.number()
            if kind == MOTION:
                self.motion(reader)
            elif kind == KEY:
                action, code, meta = reader.numbers(3)
                if action != KEY_UP:
                    self.key(code, meta)
            elif kind == TEXT:
                self.ask("input text " + json.dumps(reader.text(), ensure_ascii=False))
            elif kind == ORIENTATION:
                if 0 <= (quarters := reader.number()) < 4:
                    self.ask(f"rotate {quarters * 90}")
            elif kind in (MOST, START):
                which, *size = reader.numbers(3)
                if which == 0:
                    self.room(size)
                    if kind == START:
                        self.tell("start")
            elif kind == STOP:
                if reader.number() == 0:
                    self.tell("stop")
            elif kind == CLIPBOARD:
                reader.number()
                reader.bytes(reader.number())
            elif kind == DISPLAYS:
                width, height, turned = self.display
                answer(DISPLAYS_ARE, reader.number(), 1, 0, *((height, width) if turned % 2 else (width, height)), turned, 1)
            elif kind in (SETTINGS, CHANGE_SETTING, RESET_SETTINGS):
                id = reader.number()
                if kind == CHANGE_SETTING:
                    if reader.number() == 7:        # an app's language
                        reader.bytes(reader.number())
                        reader.bytes(reader.number())
                    else:
                        reader.number()
                said = b"CapDroid's settings are on the phone's home screen"
                answer(ERROR, id, len(said), said)
            elif kind in FLOATS:
                reader.bytes(4 * FLOATS[kind])
            elif kind in (STATE, 19):
                reader.number()
            elif kind not in BARE:
                raise ValueError(f"message {kind} is not known")

    def motion(self, reader):
        pointers = []
        for _ in range(reader.number()):
            x, y, _ = reader.numbers(3)
            pointers.append((x, y, {reader.number(): reader.float() for _ in range(reader.number())}))
        action, buttons, _, which, _ = reader.numbers(5)
        if which or len(pointers) != 1:     # one finger only
            return
        (x, y, axes), (width, height, turned) = pointers[0], self.display
        x, y = [(x, y), (y, width - x), (width - x, height - y), (height - y, x)][turned]
        if action == SCROLLS:
            self.tell("touch", SCROLL, x, y, axes.get(HORIZONTAL, 0), axes.get(VERTICAL, 0))
        elif action in TOUCHES:
            kind = TOUCHES[action]
            if kind == DOWN and buttons & RIGHT_BUTTON:
                kind = SECONDARY
            if kind in (DOWN, SECONDARY):
                self.pressed = kind == DOWN
            elif kind in (UP, MOVE, CANCEL) and not self.pressed:   # of a click with the other button
                return
            self.tell("touch", kind, x, y, 0, 0)

    def key(self, code, meta):
        if code == HOME:
            self.home.go_home()
        elif code == BACK:
            self.ask("back")
        elif code != WAKE:
            self.ask("input key " + "CTRL+" * bool(meta & CONTROL) + "SHIFT+" * bool(meta & SHIFT) + self.mirror.keys.get(code, str(code)))

    def ask(self, command):
        """At apksim's control socket of the app that is shown."""
        try:
            with socket.socket(socket.AF_UNIX) as s:
                s.settimeout(5)
                s.connect(str(self.mirror.runs / str(self.app) / "control.sock"))
                s.sendall(command.encode() + b"\n")
                s.recv(100)
        except OSError:
            pass    # it has just ended


class Mirror:
    """The adb services and the shell command that bring the phone into Android Studio's Running Devices window."""

    # Those that apksim knows by name.
    keys = {19: "DPAD_UP", 20: "DPAD_DOWN", 21: "DPAD_LEFT", 22: "DPAD_RIGHT", 24: "VOLUME_UP", 25: "VOLUME_DOWN", 29: "A", 54: "Z", 61: "TAB",
            66: "ENTER", 67: "DEL", 111: "ESCAPE", 112: "FORWARD_DEL", 122: "MOVE_HOME", 123: "MOVE_END"}

    def __init__(self, home, stream, program, runs, first):
        self.home, self.stream, self.program, self.runs, self.first = home, stream, program, runs, first     # the home screen's instance

    def serves(self, service):
        return self.reverse(service) is not None or self.prepares(service) or self.starts(service) is not None

    @staticmethod
    def reverse(service):
        return re.fullmatch(rf"reverse:(?:forward:(?:norebind:)?{NAME};(tcp:\d+)|killforward:{NAME})", service)

    @staticmethod
    def prepares(service):
        """Studio makes the folder for its helper with three commands at once, and then fills it with two files at once. apksim takes one
        command at a time, and one of the files fails if both make the folder."""
        return re.fullmatch(rf"(shell(?:,[^:]*)?|exec):mkdir -p {FOLDER}; chmod \d+ {FOLDER}; chown shell:shell {FOLDER}\s*", service)

    @staticmethod
    def starts(service):
        """Whether the shell is of the second kind, and the options, if this service is the command that starts Studio's helper."""
        match = re.fullmatch(r"(shell(?:,[^:]*)?|exec):(.*)", service, re.S)
        if not match or MAIN not in match[2]:
            return None
        try:
            words = shlex.split(match[2])
        except ValueError:
            return None
        if MAIN not in words or "app_process" not in words[:3]:
            return None
        options = dict(word[2:].split("=", 1) for word in words[words.index(MAIN) + 1:] if re.match(r"--\w+=", word))
        return "v2" in match[1].split(","), options

    def open(self, connection, theirs, service):
        stream = self.stream(connection, theirs)
        match = self.reverse(service)
        if match:
            name, port, gone = match.groups()
            if name:
                connection.asked[name] = port
            else:
                connection.asked.pop(gone, None)
            threading.Thread(target=self.done, args=(stream, b"OKAY"), daemon=True).start()
        elif match := self.prepares(service):
            (self.runs / "default" / FOLDER.lstrip("/")).mkdir(parents=True, exist_ok=True)
            threading.Thread(target=self.done, args=(stream, struct.pack("<BIB", 3, 1, 0) if "v2" in match[1] else b""), daemon=True).start()
        else:
            v2, options = self.starts(service)
            threading.Thread(target=Agent(self, stream, v2, connection, options).run, daemon=True).start()

    @staticmethod
    def done(stream, answer):
        stream.okay()
        stream.write(answer)
        stream.close()
