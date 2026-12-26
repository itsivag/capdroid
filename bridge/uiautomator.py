"""`uiautomator dump` and `screencap` for the adb device: apksim's adbd has neither, so capdroid's relay answers them here.

The views come from the library in the app on screen (INSTANCE.phone, see Nodes.java), as accessibility tells of them, which
is what Android's uiautomator reads. Files go where apksim's adbd looks for them, so that `adb pull` and `adb shell cat` find them.
"""
import json
import posixpath
import re
import shlex
import socket
import struct
import tempfile
import zlib
from pathlib import Path

DUMPED = "UI hierchary dumped to: "    # spelled as Android does, and as scripts expect it
DEFAULT = "/sdcard/window_dump.xml"
TERMINAL = ("/dev/tty", "/dev/stdout", "/proc/self/fd/1")
SDCARD = ("/storage/emulated/0", "/storage/self/primary", "/mnt/sdcard")
NAMES = ("index", "text", "resource-id", "class", "package", "content-desc")
STATES = ("checkable", "checked", "clickable", "enabled", "focusable", "focused", "scrollable", "long-clickable", "password", "selected")
UNUSABLE = re.compile("[^\t\n\r\u0020-\u007e\u00a0-\ud7ff\ue000-\ufffd\U00010000-\U0010ffff]")    # control characters, and what XML cannot hold
HEAD = "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>"


class Failed(Exception):
    pass


def words(command):
    """The words of a shell command that is answered here, or None. Of shell syntax only `dump FILE && cat FILE` is understood."""
    both = re.fullmatch(r"\s*((?:/system/bin/)?uiautomator\s+dump(?:\s+[\w./-]+)*)\s*(?:&&|;)\s*cat\s+([\w./-]+)\s*", command)
    if both:
        dump = both[1].split()
        files = [w for w in dump[2:] if not w.startswith("-")]
        return [*dump, "&&cat"] if (files[-1:] or [DEFAULT]) == [both[2]] else None
    if re.search(r"[;&|<>`\n]|\$\(", command):
        return None
    try:
        found = shlex.split(command)
    except ValueError:
        return None
    if not found:
        return None
    name = found[0].removeprefix("/system/bin/")
    if name in ("uiautomator", "screencap"):
        return [name, *found[1:]]
    # A server for test tools that drive the screen through UiAutomation, which apps here do not have.
    if found[:2] == ["am", "instrument"] and "uiautomator" in found[-1]:
        return found
    return None


class Screen:
    """What the phone shows. `call` runs an apksim command, `runs` holds apksim's instances."""

    def __init__(self, home, home_instance, call, runs):
        self.home, self.home_instance, self.call, self.runs = home, home_instance, call, runs

    def answer(self, tokens):
        """Returns (output, exit code, error output)."""
        try:
            if tokens[0] == "screencap":
                return self.screencap(tokens[1:]), 0, ""
            if tokens[0] == "uiautomator" and tokens[1:2] == ["dump"]:
                return self.dump(tokens[2:]), 0, ""
            if tokens[0] == "uiautomator":
                raise Failed("uiautomator: only `uiautomator dump` works on CapDroid, not events or runtest")
            raise Failed("am: test tools that install a UiAutomator server do not work on CapDroid; use uiautomator dump, screencap and input")
        except Exception as e:  # adb gets an answer in any case
            return b"", 1, f"{e}\n"

    # Asking the app on screen.

    def ask(self, instance, wish):
        with socket.socket(socket.AF_UNIX) as s:
            s.settimeout(20)
            s.connect(str(self.home.bus / f"{instance}.phone"))
            s.sendall(json.dumps(wish).encode() + b"\n")
            with s.makefile("rb") as lines:
                reply = json.loads(lines.readline())
        if "error" in reply:
            raise Failed(f"the app on screen did not answer: {reply['error']}")
        return reply

    def front(self, wish):
        """(instance, answer) of the app on screen, or of the home screen if that one has ended."""
        if not self.home.library:
            raise Failed("this needs CapDroid's library in the apps, which this CapDroid does not have")
        instance = self.home.front
        try:
            try:
                return instance, self.ask(instance, wish)
            except (FileNotFoundError, ConnectionRefusedError):
                return self.home_instance, self.ask(self.home_instance, wish)
        except (OSError, ValueError):
            raise Failed("the app on screen does not answer")

    # Files.

    def write(self, path, data):
        """A file as `adb pull` sees it: apksim's adbd keeps the shell's files in the instance named default."""
        at = posixpath.normpath("/" + path.lstrip("/"))
        for other in SDCARD:
            if at.startswith(other + "/"):
                at = "/sdcard" + at[len(other):]
        if not at.startswith(("/sdcard/", "/data/local/tmp/")):
            raise Failed(f"cannot write {path}: use a file in /sdcard or /data/local/tmp")
        file = self.runs / "default" / at[1:]
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_bytes(data)

    # uiautomator dump

    def dump(self, words):
        if both := words[-1:] == ["&&cat"]:
            words = words[:-1]
        flags = [w for w in words if w.startswith("--")]
        files = [w for w in words if not w.startswith("--")]
        if len(files) > 1 or set(flags) - {"--compressed", "--windows", "--verbose"}:
            raise Failed("usage: uiautomator dump [--compressed] [--windows] [FILE]")
        path = files[0] if files else DEFAULT
        _, reply = self.front({"nodes": True})
        text = xml(reply["nodes"], "--compressed" in flags, "--windows" in flags).encode()
        said = f"{DUMPED}{path}\n".encode()
        if path in TERMINAL:
            return text + said + (text if both else b"")
        self.write(path, text)
        return said + (text if both else b"")

    # screencap

    def screencap(self, words):
        png, file, words = False, None, iter(words)
        for word in words:
            if word == "-p":
                png = True
            elif word == "-d":
                next(words, None)    # there is one display
            elif word.startswith("-") or file:
                raise Failed("usage: screencap -p [FILE]")
            else:
                file = word
        if not png and not (file or "").endswith(".png"):
            raise Failed("screencap: only PNG pictures here: use screencap -p")
        picture = self.picture()
        if file and file not in TERMINAL:
            self.write(file, picture)
            return b""
        return picture

    def secure(self):
        """(instance on screen, whether a window in sight must not be captured). The tray and the install sheet of the
        home screen show a picture of the app behind them, so that app counts too."""
        instance, reply = self.front({"secure": True})
        behind = self.home.over if instance == self.home_instance else None
        try:
            return instance, reply["secure"] or bool(behind and self.ask(behind, {"secure": True})["secure"])
        except (OSError, ValueError):
            return instance, True

    def picture(self):
        """A PNG of the app on screen. Black if a window of it must not be captured, before or after the picture is taken."""
        instance, secure = self.secure() if self.home.library else (self.home.front, False)
        with tempfile.TemporaryDirectory() as folder:
            file = Path(folder) / "screen.png"
            self.call("screenshot", instance, file)
            picture = file.read_bytes()
        if self.home.library:
            again, now = self.secure()
            secure = secure or now or again != instance
        return black(*struct.unpack(">II", picture[16:24])) if secure else picture


def black(width, height):
    def part(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    rows = bytes(1 + width * 3) * height    # no filter, and nothing but zeros
    return b"\x89PNG\r\n\x1a\n" + part(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)) + part(b"IDAT", zlib.compress(rows)) + part(b"IEND", b"")


def escape(text):
    text = UNUSABLE.sub("", text)
    for sign, name in (("&", "&amp;"), ("<", "&lt;"), (">", "&gt;"), ('"', "&quot;"), ("\t", "&#9;"), ("\n", "&#10;"), ("\r", "&#13;")):
        text = text.replace(sign, name)
    return text


def node(it, index, compressed):
    """One view as Android writes it. --compressed leaves out those that are only there for the layout; what is in them stays."""
    inside = "".join(node(child, i, compressed) for i, child in enumerate(it["children"]) if child["shown"])
    if compressed and not it["important"]:
        return inside
    values = {**it, "index": str(index), "resource-id": it.get("id", "")}
    attributes = [f'{name}="{escape(values.get(name, ""))}"' for name in NAMES]
    attributes += [f'{name}="{"true" if it[name] else "false"}"' for name in STATES]
    attributes.append(f'bounds="{it["bounds"]}"')
    return f"<node {' '.join(attributes)}" + (f">{inside}</node>" if inside else " />")


def xml(tree, compressed=False, every_window=False):
    """Like Android's dump: of the window that has the focus, or of all of them with --windows, the front one first."""
    windows = tree["windows"]
    if not windows:
        raise Failed("ERROR: nothing is on screen yet")
    active = next((w for w in reversed(windows) if w["focused"]), windows[-1])

    def hierarchy(window):
        return f'<hierarchy rotation="{int(tree.get("rotation", 0))}">{node(window["root"], 0, compressed)}</hierarchy>'

    if not every_window:
        return HEAD + hierarchy(active)
    listed = "".join(
        f'<window index="{i}" title="{escape(w["title"])}" bounds="{w["bounds"]}" active="{str(w is active).lower()}" '
        f'focused="{str(w["focused"]).lower()}" type="{w["type"]}" layer="{len(windows) - 1 - i}">{hierarchy(w)}</window>'
        for i, w in enumerate(reversed(windows)))
    return f'{HEAD}<displays><display id="0">{listed}</display></displays>'
