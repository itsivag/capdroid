"""`capdroid inspect`: the app on screen, its views and their properties, as a page in the Mac's browser.

A snapshot is apksim's view tree (dump-views) and screenshot, and, for an app on the phone, what the library in the app knows
besides (see Inspect.java). The page is inspector.html. It comes from a server on this Mac only, or is saved as one file
that works without one. Everything in a snapshot comes from the app, so the page shows it as text, never as HTML.
"""
import base64
import contextlib
import json
import secrets
import socket
import struct
import tempfile
import threading
import time
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

PAGE = Path(__file__).resolve().with_name("inspector.html")


# --- one snapshot -------------------------------------------------------------------

def control(capdroid, instance, command):
    """apksim's answer to `ctl INSTANCE command`, asked at its control socket: a tenth of the time that the command takes, which
    "Live" needs. It is "OK LENGTH" and so many bytes. Should apksim ever say it differently, None, and the command is used."""
    try:
        with socket.socket(socket.AF_UNIX) as s:
            s.settimeout(10)
            s.connect(str(capdroid.RUNS / instance / "control.sock"))
            s.sendall(command.encode() + b"\n")
            with s.makefile("rb") as answer:
                word, length = answer.readline().split()
                body = answer.read(int(length))
        return body if word == b"OK" and len(body) == int(length) else None
    except (OSError, ValueError):
        return None


def view_tree(capdroid, instance):
    answer = control(capdroid, instance, "dump-views")
    return json.loads(answer) if answer else capdroid.view_tree(instance)


def screenshot(capdroid, instance):
    answer = control(capdroid, instance, "screenshot")
    if answer and answer.startswith(b"\x89PNG"):
        return answer
    with tempfile.TemporaryDirectory(prefix="apkbox-inspect-") as folder:
        file = Path(folder) / "screen.png"
        capdroid.call("screenshot", instance, file)
        return file.read_bytes()


def alive(capdroid, instance):
    return control(capdroid, instance, "ping") is not None or capdroid.alive(instance)


def library(bus, instance):
    """What the library in the app says about its views, by the name of each window; {} if it cannot be asked."""
    try:
        with socket.socket(socket.AF_UNIX) as s:
            s.settimeout(8)
            s.connect(str(bus / f"{instance}.phone"))
            s.sendall(b'{"inspect": true}\n')
            with s.makefile("rb") as lines:
                reply = json.loads(lines.readline())
        return {window["name"]: window["root"] for window in reply["windows"]}    # "…ViewRootImpl@1a2b"
    except (OSError, ValueError, KeyError):
        return {}


def shape(tree):
    """What has to stay the same between the tree before the picture and the one after it."""
    return [(w.get("name"), w.get("frame"), w.get("root")) for w in tree.get("windows", [])]


def meet(a, b):
    """The part that two rectangles share."""
    left, top, right, bottom = max(a[0], b[0]), max(a[1], b[1]), min(a[2], b[2]), min(a[3], b[3])
    return [left, top, right, bottom] if left < right and top < bottom else [0, 0, 0, 0]


def node(plain, more, clip, semantics):
    """One view: what dump-views says (plain), joined with what the library says (more, or None). semantics: what the library
    says of the virtual views of the view that this one is part of, by their number."""
    if more and more.get("class") != plain.get("class"):
        more = None     # the app changed its views in between
    more = more or {}
    virtual = bool(plain.get("virtual"))
    bounds = plain.get("bounds") or [0, 0, 0, 0]
    seen = more.get("seen") or meet(bounds, clip)
    out = {"class": plain.get("class", ""), "bounds": bounds, "seen": seen}
    for key, name in (("id", "id"), ("resourceId", "res"), ("text", "text"), ("desc", "desc")):
        if plain.get(key):
            out[name] = plain[key]
    visibility = plain.get("visibility", "VISIBLE")
    if visibility != "VISIBLE":
        out["hidden"] = visibility.lower()
    state = {name: plain[key] for key, name in (("visibility", "visibility"), ("enabled", "enabled"), ("clickable", "clickable"),
                                                ("focusable", "focusable"), ("focused", "focused"), ("selection", "selection"))
             if plain.get(key) is not None}
    if "visibility" in state:
        state["visibility"] = state["visibility"].lower()
    out["groups"] = [["State", state]]
    if virtual:     # a part of one view, such as a Compose element
        out["virtual"] = True
        found = semantics.get(plain.get("virtualId"))
        if found:
            out["groups"].append(["Semantics", found])
    else:
        semantics = {}
        gather(more.get("virtual") or [], semantics)
    for key, name in (("layout", "Layout"), ("look", "Look"), ("text", "Text"), ("all", "All attributes")):
        if more.get(key):
            out["groups"].append([name, more[key]])
    if more.get("problem"):
        out["groups"].append(["Problem", {"reading this view": more["problem"]}])

    children = plain.get("children") or []
    real = [child for child in children if not child.get("virtual")]
    extra = more.get("children") or []
    if len(extra) != len(real):
        extra = []
    matched = iter(extra or [None] * len(real))
    inner = meet(bounds, clip)
    out["children"] = [node(child, None if child.get("virtual") else next(matched), inner, semantics) for child in children]
    look = more.get("look") or {}
    height = sum((look.get(key) or {}).get("px", 0) for key in ("elevation", "translation z"))
    if height:
        out["z"] = height    # Android draws the higher of two siblings last
    return out


def gather(parts, into):
    for part in parts:
        into[part.get("virtualId")] = part.get("semantics")
        gather(part.get("children") or [], into)


def snapshot(capdroid, instance, bus):
    tree = view_tree(capdroid, instance)
    for _ in range(3):
        picture = screenshot(capdroid, instance)
        more = library(bus, instance) if bus else {}
        after = view_tree(capdroid, instance)
        moving = shape(after) != shape(tree)
        tree = after
        if not moving:
            break
    size = list(struct.unpack(">II", picture[16:24]))   # from the PNG's header
    windows = []
    for window in tree.get("windows", []):
        if not window.get("root"):
            continue
        root = node(window["root"], more.get(window.get("name", "").rsplit("/", 1)[-1]), [0, 0, *size], {})
        windows.append({"title": window.get("title", ""), "focused": bool(window.get("focused")), "type": window.get("type"), "root": root})
    if not windows:
        raise capdroid.Error(f"{instance} has no window to inspect")
    windows.sort(key=lambda w: (w["type"] or 0, w["focused"]))    # dialogs and popups are over the app's window
    config = next((w["config"] for w in tree["windows"] if w.get("config")), {})
    return {"app": instance, "time": time.strftime("%Y-%m-%d %H:%M:%S"), "size": size, "density": config.get("densityDpi", 160) / 160,
            "moving": moving, "details": bool(more), "windows": windows, "picture": "data:image/png;base64," + base64.b64encode(picture).decode()}


# --- the page ------------------------------------------------------------------------

def page(data, nonce):
    """inspector.html, with a snapshot in it, or None for the page that asks the server."""
    text = json.dumps(data, ensure_ascii=False).replace("<", "\\u003c")   # so that nothing in it ends the script
    return PAGE.read_text(encoding="utf-8").replace("NONCE", nonce).replace("/*SNAPSHOT*/null", text, 1)


def policy(nonce):
    return (f"default-src 'none'; script-src 'nonce-{nonce}'; style-src 'nonce-{nonce}'; img-src data:; connect-src 'self'; "
            "base-uri 'none'; form-action 'none'")


class Server(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, take):
        self.take = take
        self.token = secrets.token_urlsafe(24)
        self.one = threading.Lock()     # one snapshot at a time
        super().__init__(("127.0.0.1", 0), Answer)
        self.host = f"127.0.0.1:{self.server_address[1]}"
        self.url = f"http://{self.host}/{self.token}/"


class Answer(BaseHTTPRequestHandler):
    timeout = 20

    def do_GET(self):
        server = self.server
        _, _, rest = self.path.partition("/")
        token, _, what = rest.partition("/")
        # Another site's page must not read this: not through a name that points here, and not by asking for it
        if (self.headers.get_all("Host") != [server.host]
                or self.headers.get("Origin") not in (None, f"http://{server.host}")
                or self.headers.get("Sec-Fetch-Site") not in (None, "none", "same-origin")
                or not secrets.compare_digest(token.encode(), server.token.encode())):
            return self.send(403, "text/plain", b"Not allowed. Use the address that capdroid inspect printed.")
        nonce = secrets.token_urlsafe(16)
        if what == "":
            return self.send(200, "text/html", page(None, nonce).encode(), nonce)
        if what != "snapshot":
            return self.send(404, "text/plain", b"Not found")
        try:
            with server.one:
                data = server.take()
        except Exception as e:  # the app may be ending, or too busy: say so in the page
            return self.send(503, "application/json", json.dumps({"error": str(e)}).encode())
        self.send(200, "application/json", json.dumps(data, ensure_ascii=False).encode("utf-8", "replace"))

    def send(self, code, kind, body, nonce=""):
        self.send_response(code)
        for name, value in (("Content-Type", f"{kind}; charset=utf-8"), ("Content-Length", str(len(body))), ("Cache-Control", "no-store"),
                            ("X-Content-Type-Options", "nosniff"), ("Referrer-Policy", "no-referrer"),
                            ("Cross-Origin-Resource-Policy", "same-origin"), ("Content-Security-Policy", policy(nonce))):
            self.send_header(name, value)
        self.end_headers()
        with contextlib.suppress(OSError):
            self.wfile.write(body)

    def log_message(self, *args):
        pass


# --- the command ---------------------------------------------------------------------

def front(capdroid, bus):
    """The app on screen: on the open phone the one that is in the foreground, else the home screen; without a phone the only one."""
    running = capdroid.running()
    if capdroid.HOME_INSTANCE not in running:
        return capdroid.pick(None)
    hidden = (capdroid.HOME_INSTANCE, *capdroid.MICROG_INSTANCES)
    seen = []
    for instance in running:
        with contextlib.suppress(OSError):
            if instance not in hidden and (bus / f"{instance}.life").read_text().startswith("foreground\t"):
                seen.append(instance)
    if len(seen) > 1:    # several windows on the desktop: the one in use
        used = [i for i in seen if any(w.get("hasWindowFocus") for w in view_tree(capdroid, i).get("windows", []))]
        seen = used or seen
    return seen[0] if seen else capdroid.HOME_INSTANCE


def run(capdroid, instance, out):
    """`capdroid inspect`. `capdroid` is the module of the command, for what it can do."""
    bus = capdroid.HOME / "home/bus"
    instance = instance or front(capdroid, bus)
    if not alive(capdroid, instance):
        raise capdroid.Error(f"{instance} is not running")

    def take():
        return snapshot(capdroid, instance, bus)

    first = take()
    if not first["details"]:
        print("capdroid: only the basics of each view: padding, colours and more need the app to be on the phone (capdroid home)")
    if out:
        file = Path(out).expanduser()
        nonce = secrets.token_urlsafe(16)
        meta = f'<meta http-equiv="Content-Security-Policy" content="{policy(nonce)}">'
        try:    # an app's text can hold halves of characters, which a file cannot
            file.write_bytes(page(first, nonce).replace("<!--POLICY-->", meta, 1).encode("utf-8", "replace"))
        except OSError as e:
            raise capdroid.Error(f"cannot save {out}: {e.strerror}")
        print(out)
        return
    waiting = [first]
    server = Server(lambda: waiting.pop() if waiting else take())
    # The server ends with the app, which also ends when its phone does
    def watch():
        misses = 0
        while misses < 2:
            time.sleep(2)
            misses = 0 if alive(capdroid, instance) else misses + 1
        server.shutdown()
    threading.Thread(target=watch, daemon=True).start()
    print(f"Inspecting {instance}: {server.url}\nCtrl-C ends it.", flush=True)
    webbrowser.open(server.url)
    try:
        server.serve_forever()
    finally:
        server.server_close()
    print(f"{instance} has closed")
