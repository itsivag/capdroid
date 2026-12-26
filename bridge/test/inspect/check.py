"""`capdroid inspect` on a phone of its own: check.py FOLDER ROOT. See ../permissions/phone.py for the phone."""
import base64, http.client, struct, sys, zlib
from phone import *

APP = "dev.apkbox.inspected"
DP = 280 / 160  # the phone's density


def data_of(page):
    return json.loads(re.search(r'<script type="application/json" id="data">(.*?)</script>', page, re.S).group(1))


def saved(*words):
    said = capdroid("inspect", "-o", B / "page.html", *words)
    if not (B / "page.html").exists():
        raise SystemExit(f"capdroid inspect -o failed: {said}")
    page = (B / "page.html").read_text()
    (B / "page.html").rename(B / "last.html")
    return page, data_of(page)


def flat(node):
    yield node
    for child in node["children"]:
        yield from flat(child)


def views(data, window=None):
    return [n for w in data["windows"][window:] for n in flat(w["root"])]


def view(data, id=None, text=None):
    return next((n for n in views(data) if (id and n.get("id") == id) or (text and n.get("text") == text)), None) or {"groups": []}


def props(node):
    return {key: value for _, group in reversed(node["groups"]) for key, value in group.items()}     # "All attributes" comes last


def pixel(data, x, y):
    """The colour of the picture at a point, as #RRGGBB."""
    png = base64.b64decode(data["picture"].partition(",")[2])
    width, height = struct.unpack(">II", png[16:24])
    packed, at = b"", 8
    while at < len(png):
        length, kind = struct.unpack(">I4s", png[at:at + 8])
        if kind == b"IDAT":
            packed += png[at + 8:at + 8 + length]
        at += 12 + length
    raw, size, before = zlib.decompress(packed), {2: 3, 6: 4}[png[25]], bytearray(width * 4)
    for row in range(y + 1):    # each line says how it is told from the one above
        start = row * (width * size + 1)
        kind, line = raw[start], bytearray(raw[start + 1:start + 1 + width * size])
        for i in range(len(line)):
            left, up, corner = line[i - size] if i >= size else 0, before[i], before[i - size] if i >= size else 0
            guess = left + up - corner
            paeth = left if abs(guess - left) <= min(abs(guess - up), abs(guess - corner)) else up if abs(guess - up) <= abs(guess - corner) else corner
            line[i] = (line[i] + (0, left, up, (left + up) // 2, paeth)[kind]) & 255
        before = line
    return "#%02X%02X%02X" % tuple(before[x * size:x * size + 3])


def middle(node):
    left, top, right, bottom = node["seen"]
    return (left + right) // 2, (top + bottom) // 2


def ask(server, path, headers=None, method="GET"):
    connection = http.client.HTTPConnection("127.0.0.1", server["port"], timeout=30)
    connection.request(method, path, headers=headers or {})
    answer = connection.getresponse()
    body = answer.read()
    connection.close()
    return answer.status, body


def serve(*words):
    process = subprocess.Popen([sys.executable, "-B", str(ROOT / "capdroid"), "inspect", *words], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                               text=True, env={**os.environ, "BROWSER": "true"})     # no browser opens
    said = process.stdout.readline()
    found = re.search(r"http://127\.0\.0\.1:(\d+)(/[\w-]+/)", said)
    if not found:
        raise SystemExit("capdroid inspect said no address: " + said + process.stdout.read())
    return {"process": process, "port": int(found.group(1)), "path": found.group(2), "said": said}


def now(server):
    return json.loads(ask(server, server["path"] + "snapshot")[1])


def ended(server, seconds=20):
    try:
        server["process"].wait(seconds)
    except subprocess.TimeoutExpired:
        server["process"].kill()
        return False
    return True


open_phone()
try:
    capdroid("add", B / "inspected.apk")
    start(APP)
    until(lambda: "Row 6" in capdroid("tree", "-i", APP), 20)
    time.sleep(1)

    # The saved page, of the app in front
    page, data = saved()
    check("the app in front is inspected", (data["app"], data["details"], data["moving"]), (APP, True, False))
    title = view(data, "title")
    check("bounds", title.get("bounds"), [28, 70, 378, 140])
    check("id and class", (title.get("res"), title.get("class")), (f"{APP}:id/title", "android.widget.TextView"))
    got = props(title)
    check("padding and margin", (got.get("padding"), got.get("margin")), ({"px": [14, 14, 14, 14]}, {"px": [28, 28, 0, 0]}))
    check("layout size", (got.get("layout width"), got.get("layout height")), ({"px": 350}, {"px": 70}))
    check("text size and colour, background", (got.get("text size"), got.get("text colour"), got.get("background")), ({"px": 35}, "#FF336699", "#FFEEEEEE"))
    card = view(data, "card")
    got = props(card)
    check("alpha, elevation, translation", (got.get("alpha"), got.get("elevation"), got.get("translation x")), (0.5, {"px": 7}, {"px": 17.5}))
    check("a moved view's bounds", card.get("bounds"), [46, 210, 186, 280])
    check("Android's own list of attributes", all(name in dict(title["groups"]).get("All attributes", {}) for name in ("alpha", "textColor", "visibility")), True)
    check("invisible and gone views are marked", (view(data, "unseen").get("hidden"), view(data, "gone").get("hidden")), ("invisible", "gone"))
    check("a view partly outside", (view(data, "outside").get("bounds"), view(data, "outside").get("seen")), ([-70, 294, 105, 364], [0, 294, 105, 364]))
    check("a row scrolled out of sight", view(data, text="Row 1").get("seen"), [0, 0, 0, 0])
    scroll, half = view(data, "scroll"), view(data, text="Row 3")
    check("a row partly scrolled out", (half.get("seen", [0, 0])[1], half.get("bounds", [0, 0])[1] < scroll["bounds"][1]), (scroll["bounds"][1], True))
    drawn = view(data, "drawn")
    parts = drawn.get("children", [])
    check("virtual views, as Compose has them", [(p.get("text"), p.get("virtual"), p["bounds"]) for p in parts],
          [("Left part", True, [28, 742, 203, 847]), ("Right part", True, [203, 742, 378, 847])])
    check("with what each of them means", [props(p).get("focusable") is not None and dict(p["groups"]).get("Semantics", {}).get("scrollable") for p in parts], [False, False])
    check("outlines match the picture", [pixel(data, *middle(n)) for n in (view(data, "outside"), *parts)], ["#CC6633", "#2255CC", "#992299"])
    check("the picture's size", data["size"], [720, 1600])

    # An app's text stays text, and the page needs nothing else
    evil = view(data, "evil")
    check("the app's text is kept as it is", (evil.get("text"), evil.get("desc"), props(evil).get("tag")),
          ("<img src=x onerror=\"document.title='run'\">", *["</script><script>document.title='run'</script><!--"] * 2))
    check("and is not markup in the page", ("<img src=x" in page, "<script>document" in page, "<!--" in page.partition('id="data">')[2].partition("</script>")[0]),
          (False, False, False))
    check("the page puts no text in as HTML", re.findall(r"innerHTML|outerHTML|insertAdjacentHTML|document\.write|eval\(", page), [])
    outside = [a for a in re.findall(r"(?:src|href)\s*=\s*\"([^\"]*)\"|url\(([^)]*)\)", page.partition('id="data">')[0]) if not (a[0] or a[1]).startswith("data:")]
    check("the saved page has no outside references", (outside, re.findall(r"https?://(?!www\.w3\.org)", page.replace(data["picture"], ""))), ([], []))
    check("and a policy that allows none", 'http-equiv="Content-Security-Policy" content="default-src \'none\';' in page, True)

    # The server
    server = serve()
    path = server["path"]
    host = f"127.0.0.1:{server['port']}"
    check("the page is served", (ask(server, path)[0], ask(server, path + "snapshot")[0], now(server)["app"]), (200, 200, APP))
    check("no token or a wrong one", [ask(server, p)[0] for p in ("/", "/snapshot", "/x" + path[1:] + "snapshot")], [403, 403, 403])
    check("a foreign Host", [ask(server, path + "snapshot", {"Host": h})[0] for h in ("evil.example", f"localhost:{server['port']}")], [403, 403])
    check("a foreign Origin", [ask(server, path + "snapshot", {"Origin": o})[0] for o in ("http://evil.example", "null", "http://" + host)], [403, 403, 200])
    check("a request from another site's page", ask(server, path + "snapshot", {"Sec-Fetch-Site": "cross-site"})[0], 403)
    check("only GET", ask(server, path + "snapshot", method="POST")[0], 501)

    # A dialog and a popup are windows of their own
    tap("Dialog", app=APP)
    until(lambda: len(now(server)["windows"]) == 2)
    data = now(server)
    check("a dialog is a second window, on top", [w["focused"] for w in data["windows"]], [False, True])
    close = next((n for n in views(data, 1) if n.get("text") == "Close"), {"seen": [0, 0, 0, 0]})
    frame = data["windows"][-1]["root"]["bounds"]
    check("the dialog's views are inside it", frame[0] < close["seen"][0] < close["seen"][2] < frame[2] and frame[1] < close["seen"][1] < frame[3], True)
    capdroid("key", "-i", APP, "BACK")
    until(lambda: len(now(server)["windows"]) == 1)
    tap("Popup", app=APP)
    until(lambda: len(now(server)["windows"]) == 2)
    data = now(server)
    popup = next((n for n in views(data, 1) if n.get("text") == "In a popup"), {"seen": [0, 0, 0, 0]})
    button = view(data, "popup")
    check("a popup is where it is", (popup["seen"][1], popup["seen"][2] - popup["seen"][0], pixel(data, popup["seen"][0] + 4, popup["seen"][1] + 4)),
          (button["bounds"][3], 280, "#FFEE88"))
    capdroid("key", "-i", APP, "BACK")

    # A turned phone
    apksim("ctl", APP, "rotate", "90")
    until(lambda: (lambda d: d["size"] == [1600, 720] and not d["moving"])(now(server)), 20)
    time.sleep(1)
    data = now(server)
    parts = view(data, "drawn").get("children", [])
    check("turned: the picture is wide", data["size"], [1600, 720])
    check("turned: outlines match the picture", [pixel(data, *middle(n)) for n in (view(data, "outside"), *parts) if n.get("seen", [0, 0, 0, 0])[2]],
          ["#CC6633", "#2255CC", "#992299"][:1 + sum(1 for p in parts if p["seen"][2])])
    apksim("ctl", APP, "rotate", "0")

    # Ctrl-C ends it, and so does the app
    second = serve("-i", APP)
    second["process"].send_signal(signal.SIGINT)
    check("Ctrl-C ends it", ended(second), True)
    capdroid("stop", "-i", APP)
    check("it ends when the app closes", ended(server), True)

    page, data = saved()
    check("without an app in front it is the home screen", data["app"], PHONE)
    last = serve()
finally:
    close_phone()
check("it ends when the phone closes", ended(last), True)

# Without a phone there is no library in the app: what apksim says by itself
capdroid("start", B / "inspected.apk")
try:
    time.sleep(2)
    page, data = saved()
    drawn = view(data, "drawn")
    check("an app that was started alone", (data["app"], data["details"], view(data, "title").get("bounds"), [p.get("text") for p in drawn.get("children", [])]),
          ("apkbox-inspected", False, [42, 42, 567, 147], ["Left part", "Right part"]))
finally:
    capdroid("stop", "-i", "apkbox-inspected")
left = until(lambda: not [line for line in sh("ps", "-axo", "command=").splitlines() if str(HOME) in line or str(ROOT / "capdroid") + " inspect" in line], 10)
check("nothing is left running", left, True)
sys.exit(bool(failed))
