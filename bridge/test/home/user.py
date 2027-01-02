"""The user of a phone without a window: long presses, drags and taps on the home screen, and looks at what the app says."""
import importlib.machinery
import importlib.util
import os
import re
import subprocess
import sys
import time
import traceback
from pathlib import Path

HERE, B = Path(__file__).resolve().parent, Path(sys.argv[1])
APP, PART = sys.argv[2:4]
NAME = "Guest" + APP[-1]     # other phones of this test show their apps here too
COUNTER, LINES, BAD = (name + APP[-1] for name in ("Counter", "Lines", "Bad one"))
TOOL = HERE.parents[2] / "capdroid"
loader = importlib.machinery.SourceFileLoader("capdroid", str(TOOL))
box = importlib.util.module_from_spec(importlib.util.spec_from_loader("capdroid", loader))
loader.exec_module(box)
HOME = os.environ["APKBOX_HOME_INSTANCE"]
BOX = Path(os.environ["DROIDSIM_ROOT"]) / "run" / APP
START = time.monotonic()
failures, at = 0, 0


def check(what, good, seen=""):
    global failures
    failures += not good
    print(("pass " if good else "FAIL ") + what + ("" if good else f" | {seen}") + (f"   [{time.monotonic() - START:.1f} s]" if os.environ.get("KEEP") else ""), flush=True)


def until(test, seconds=12):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        found = test()
        if found:
            return found
        time.sleep(0.05)


def tool(*args):
    return subprocess.run([sys.executable, "-B", str(TOOL), *map(str, args)], capture_output=True, text=True, timeout=60, stdin=subprocess.DEVNULL)


def all_lines():
    file = B / "home/home" / f"{APP}.log"
    return re.findall(r"GUESTTEST *: (.*)", file.read_text(errors="replace")) if file.exists() else []


def lines():
    return all_lines()[at:]


def mark(fresh=False):
    """Look only at what it says from here on; a new process begins a new log."""
    global at
    at = 0 if fresh or not box.alive(APP) else len(all_lines())


def said(what, *words, seconds=15):
    """The app has written lines that match all of these, since mark()."""
    good = until(lambda: all(any(re.fullmatch(word, line) for line in lines()) for word in words), seconds)
    check(what, good, (words, lines()))


def open_app():
    if not box.alive(APP):
        mark(True)
    before = len(all_lines()) if box.alive(APP) else 0
    tap(NAME)
    until(lambda: box.alive(APP) and any("resumed main" in line for line in all_lines()[before:]), 20)


def do(what, *words, note=None, **more):
    """The app does something in front of the user."""
    mark()
    extras = [x for key, value in {"do": what, **more}.items() for x in ("--es", key, value)]
    if not box.alive(APP):
        open_app()
    mark()
    box.call("ctl", APP, "am", "start", "-n", f"{APP}/guest.Main", *extras)
    said(note or what, *words, f"did {what}")


def nodes(instance=HOME):
    try:
        return [(node.get("text") or node.get("desc"), box.center(node)) for _, node in box.visible_nodes(box.view_tree(instance)) if node.get("text") or node.get("desc")]
    except Exception:
        return []


def texts(instance=HOME):
    return [text for text, _ in nodes(instance)]


def where(target, instance=HOME, last=False):
    """Where something is, once it has stopped moving. The last one is what is on top."""
    was, last = last, [None]

    def still():
        last.append(next((at for text, at in (reversed(nodes(instance)) if was else nodes(instance)) if text == target), None))
        return last[-1] and last[-1] == last[-2]
    if until(still, 8):
        return last[-1]
    check(f"there is {target}", False, texts(instance))


def tap(target, instance=HOME, last=False):
    spot = where(target, instance, last)
    if spot:
        box.call("input", "--instance", instance, "tap", *spot)


def press(target):
    """Long, without moving."""
    x, y = where(target) or (1, 1)
    box.call("input", "--instance", HOME, "swipe", x, y, x, y, 700)


def shows(what, *words, instance=HOME, seconds=8):
    good = until(lambda: all(any(word == text for text in texts(instance)) for word in words), seconds)
    check(what, good, (words, texts(instance)))


def picture(name, instance=HOME):
    if os.environ.get("SHOTS"):
        time.sleep(0.6)
        box.call("screenshot", instance, Path(os.environ["SHOTS"]) / f"{name}.png")


def pixel(x, y):
    """The colour of one point of the home screen."""
    box.call("screenshot", HOME, B / "look.png")
    subprocess.run(["sips", "-s", "format", "bmp", str(B / "look.png"), "--out", str(B / "look.bmp")], capture_output=True)
    data = (B / "look.bmp").read_bytes()
    start, wide, high, bits = int.from_bytes(data[10:14], "little"), int.from_bytes(data[18:22], "little"), int.from_bytes(data[22:26], "little", signed=True), data[28]
    row = y if high < 0 else high - 1 - y
    at = start + row * ((wide * bits + 31) // 32 * 4) + x * (bits // 8)
    return tuple(data[at:at + 3])


def back():
    box.call("input", "--instance", HOME, "key", "back")
    time.sleep(0.4)


def go_home():
    """Without a window nobody else brings the home screen back."""
    do("home", note="  back on the home screen")


def close_app():
    go_home()
    tool("stop", "-i", APP)
    until(lambda: not box.alive(APP))
    mark(True)


def app_is_there():
    shows("the app is on the home page", NAME, seconds=20)


def shortcuts():
    app_is_there()
    press(NAME)
    shows("an app that never ran shows the shortcut of its manifest", "Compose a letter", "Uninstall")
    check("  but not the disabled one", len([t for t in texts() if t.startswith("Compose")]) == 1, texts())
    picture("menu-closed")
    mark(True)
    tap("Compose a letter")
    said("  a tap starts the last intent of the closed app", "Page compose to you 0", "resumed Page", seconds=25)
    check("  and not its main activity", "main created" not in lines(), lines())
    box.call("input", "--instance", APP, "key", "back")
    said("  Back shows the one below it", "Under under to null 0", "resumed Under")
    do("set", "set true", r"dynamic \[bob 0 Short bob é\] \[ann 1 Short ann é\]", r"manifest \[compose 0 Compose\]", "pinned", note="dynamic shortcuts are kept, by rank")
    do("add", r"dynamic \[bob 0 .*\] \[cat 1 .*\] \[ann 2 .*\]", note="an added one goes before others of its rank")
    do("push", r"dynamic \[dan 0 .*\] \[bob 1 .*\] \[cat 2 .*\] \[ann 3 .*\]", note="a pushed one is first")
    do("update", "update true", r"dynamic .* \[ann 3 Anna é\]", note="an update changes only what it has")
    do("bad", "bad Manifest shortcut ID=compose may not be manipulated via APIs", "bad .*Intent must be provided", r"dynamic .* \[ann 3 Anna é\]", note="wrong ones are refused")
    close_app()
    press(NAME)
    shows("the menu has them after the app ended", "Compose a letter", "Chat with dan", "Chat with bob", "Chat with cat")
    picture("menu-dynamic")
    tap("Chat with bob")
    said("  and a tap opens one of them", "Page chat to bob 7", seconds=25)
    do("remove", r"dynamic \[dan 0 .*\] \[ann 1 .*\]", note="removed")
    do("disable", r"dynamic \[dan 0 .*\]", note="a disabled one that nobody pinned is gone")
    do("full", "too many Max number of dynamic shortcuts exceeded", "dynamic", note="no more than 15 for an activity")
    do("set", "set true")
    close_app()
    tool("add", B / "two.apk")
    do("list", r"dynamic \[bob 0 .*\] \[ann 1 .*\]", r"manifest \[write 0 Search\]", note="after an update the manifest counts anew, and dynamic ones stay")
    close_app()
    stop_phone()
    start_phone()
    app_is_there()
    press(NAME)
    shows("they outlive the phone", "Compose a letter", "Chat with bob", "Chat with ann")
    back()
    book = BOX / f"data/user_de/0/{APP}/.shortcuts/book.json"
    check("their file is with the app's data", book.exists())
    tool("remove", "--yes", APP)
    check("  and goes with the app", until(lambda: not book.exists()))


def drag(target, x, y, last=False):
    """A long press that goes on to another place."""
    a, b = where(target, last=last) or (1, 1)
    touch = lambda *what: box.call("input", "--instance", HOME, *what)
    touch("down", a, b)
    time.sleep(0.8)
    for i in range(1, 7):
        touch("move", round(a + (x - a) * i / 6), round(b + (y - b) * i / 6))
        time.sleep(0.05)
    picture(f"drag-{target}")
    touch("up", x, y)
    time.sleep(0.6)


def pins():
    app_is_there()
    before = where(NAME)
    do("pin", "supported true", "pin true", id="eve", note="an app may ask to pin a shortcut")
    shows("  and the user is asked", "Add to home screen", "Cancel", "Short eve", instance=APP)
    picture("pin-sheet", APP)
    tap("Cancel", APP)
    time.sleep(1)
    do("list", "pinned", note="  Cancel pins nothing")
    check("  and nobody says that it was", not any(line.startswith("heard") for line in lines()), lines())
    do("pin", "pin true", id="eve")
    adds = [at for text, at in nodes(APP) if text == "Add to home screen"]
    where("Cancel", APP)
    adds = [at for text, at in nodes(APP) if text == "Add to home screen"]
    box.call("input", "--instance", APP, "tap", *max(adds, key=lambda at: at[1]))
    said("Add pins it, and the app hears it", "heard PINNED -1")
    do("list", "dynamic", r"pinned \[eve 0 Short eve é\]", note="  the app sees that it is pinned")
    do("set", "set true")
    close_app()
    shows("it is on the home page", "Short eve", NAME)
    check("  and nothing else moved", where(NAME) == before, where(NAME))
    picture("pinned")
    x, y = where("Short eve")
    bright = pixel(x, y - 40)
    tap("Short eve")
    said("a tap opens it", "Page chat to eve 7", seconds=25)
    go_home()
    press(NAME)
    x, y = where("Chat with bob")
    time.sleep(0.5)
    drag("Chat with bob", 360, 500)
    shows("a shortcut can be dragged out of the menu", "Short bob", "Short eve")
    at = where("Short bob")
    check("  to where the finger was", at and abs(at[0] - 360) < 130 and abs(at[1] - 500) < 130, at)
    drag("Short bob", 100, 800)
    moved = where("Short bob")
    check("it can be moved", moved and moved != at, moved)
    open_app()
    do("clear", "dynamic", r"pinned \[bob 0 .*\] \[eve 0 .*\]", note="pinned ones stay when the app takes them back")
    do("off", r"pinned \[bob 0 .*\] \[eve 0 .* off: Eve has left.*\]", note="one can be disabled")
    close_app()
    x, y = where("Short eve")
    dim = until(lambda: max(pixel(x, y - 40)) - min(pixel(x, y - 40)) < 60)
    check("  and is dimmed", dim and max(bright) - min(bright) > 100, (bright, pixel(x, y - 40)))
    picture("dimmed")
    mark(True)
    tap("Short eve")
    time.sleep(1.5)
    check("  and does not open", not box.alive(APP))
    stop_phone()
    start_phone()
    shows("they outlive the phone", "Short eve", "Short bob", NAME, seconds=20)
    check("  at their place", where("Short bob") == moved, (where("Short bob"), moved))
    drag("Short bob", 360, 60)
    check("one can be dragged away", "Short bob" not in texts(), texts())
    press("Short eve")
    tap("Remove from home screen")
    check("  or removed in its menu", until(lambda: "Short eve" not in texts()), texts())
    open_app()
    do("list", "pinned", note="  and the app knows")


def open_widgets():
    box.call("input", "--instance", HOME, "swipe", 600, 420, 600, 420, 700)
    tap("Widgets")


def add_widget(name):
    """Taps it in the list, then the button that appears."""
    scroll_to(name)
    tap(name, last=True)
    tap("Add")


def scroll_to(name):
    until(lambda: any(text.startswith(name + ",") for text in texts()))
    for _ in range(6):
        spot = next((at for text, at in reversed(nodes()) if text == name), None)
        if spot and spot[1] < 1450:
            break
        box.call("input", "--instance", HOME, "swipe", 360, 1300, 360, 800, 300)
        time.sleep(0.6)


def widgets():
    app_is_there()
    before = where(NAME)
    open_widgets()
    shows("the list has the widgets of the app", COUNTER, LINES, BAD, "2 × 2", "Counts what it is told")
    picture("widgets-list")
    add_widget(COUNTER)
    said("a widget is added, and its closed app hears of it", "enabled", r"update \[1\]", r"options 1 \d+x\d+", seconds=25)
    shows("  it shows what the app sent", "Count 0", "More")
    if failures:
        return      # the rest needs this
    tap("More")
    said("a tap on its button reaches the app", "counted 1")
    shows("  and a partial update comes back", "Count 1", "More")
    open_widgets()
    add_widget(BAD)
    said("a widget that cannot be shown", "bad update")
    time.sleep(1)
    check("  does not harm the home screen", box.alive(HOME) and "Count 1" in texts(), texts())
    open_widgets()
    add_widget(LINES)
    said("one with settings opens them first, though they are not exported", r"setup 3", seconds=20)
    picture("widget-setup", APP)
    tap("Done", APP)
    shows("  and comes with its list", "Line 0", "Line 1", seconds=15)
    picture("widgets")
    x, y = where("Line 1")
    box.call("input", "--instance", HOME, "swipe", x, y, x, y - 90, 400)
    time.sleep(0.6)
    check("  which scrolls", "Line 0" not in texts() and "Search apps" in texts(), texts())
    mark()
    tap("Line 3")
    said("  and a tap on a line opens it", "Page line to Line3 0", seconds=20)
    go_home()
    open_widgets()
    add_widget(LINES)
    said("settings", r"setup 4", seconds=20)
    box.call("input", "--instance", APP, "key", "back")
    time.sleep(1.5)
    tool("stop", "-i", APP)
    until(lambda: not box.alive(APP))
    mark(True)
    check("  left with Back add nothing", len([t for t in texts() if t == LINES]) == 1, texts())
    check("the user's icon has not moved", where(NAME) == before, (before, where(NAME)))
    tap("More")
    said("a tap reaches an app that has ended", "counted 2", seconds=25)
    shows("  and it answers", "Count 2")
    tool("stop", "-i", APP)
    until(lambda: not box.alive(APP))
    mark(True)
    tap("Count 2")
    said("  or opens its activity", "Page widget to counter 0", "resumed Page", seconds=25)


def arrange():
    app_is_there()
    open_widgets()
    scroll_to(BAD)
    drag(BAD, 440, 330, last=True)
    area = widget_area(BAD)
    check("a widget can be dragged out of the list", area and area[0] < 440 < area[2] and area[1] < 330 < area[3], area)
    for name in (COUNTER, LINES):
        open_widgets()
        add_widget(name)
    until(lambda: box.alive(APP))
    tap("Done", APP)
    shows("three widgets are there", "Count 0", "Line 0", seconds=20)
    mark()
    at = where("Count 0")
    drag("Count 0", 540, 900)
    now = where("Count 0")
    check("it can be dragged to another place", now and at and abs(now[0] - at[0]) + abs(now[1] - at[1]) > 100, (at, now))
    mark()
    press("Count 0")
    shows("its menu", "Resize", "Remove")
    picture("widget-menu")
    tap("Resize")
    picture("widget-frame")
    left, top, right, bottom = widget_area(COUNTER)
    slide((left + right) // 2, bottom, (left + right) // 2, bottom - 230)
    slide(360, 1250, 360, 1250)
    area = widget_area(COUNTER)
    check("it can be made smaller", area and area[3] - area[1] < bottom - top - 100, (area, (left, top, right, bottom)))
    said("  and the app hears the new size", r"options 2 \d+x\d+")
    open_app()      # until now it ran only for its widgets, and would end in a moment
    do("list", r"update \[2.*", note="it is updated from time to time")
    do("offers", r"offer .*Counter \d\d\d " + COUNTER, r"offer .*Lines \d+ " + LINES, note="the app sees its own widgets")
    do("pinwidget", "supported true", "pin true", note="an app may ask to pin a widget")
    shows("  and the user is asked", "Cancel", COUNTER, instance=APP)
    where("Cancel", APP)
    picture("pin-widget-sheet", APP)
    box.call("input", "--instance", APP, "tap", *max((at for text, at in nodes(APP) if text == "Add to home screen"), key=lambda at: at[1]))
    said("  Add adds it, and the app hears its ID", "heard PINNED 4", r"update \[4\]")
    close_app()
    shows("  it is there", "Count 0")
    areas = widget_areas()
    check("  as the fourth", len(areas) == 4, areas)
    stop_phone()
    start_phone()
    shows("they outlive the phone", "Count 0", "Line 0", seconds=30)
    check("  at their places and in their sizes", widget_areas() == areas, (areas, widget_areas()))
    tool("add", B / "two.apk")
    said("after an update of the app they are updated", r"update \[2.*", seconds=20)
    shows("  and shown", "Count 0", "Line 0")
    mark()
    x, y = widget_middle(BAD)
    box.call("input", "--instance", HOME, "swipe", x, y, x, y, 700)
    tap("Remove")
    check("one can be removed in its menu", until(lambda: len(widget_areas()) == 3), widget_areas())
    drag("Line 0", 360, 60)
    check("  or dragged away", until(lambda: len(widget_areas()) == 2), widget_areas())
    tool("remove", "--yes", APP)
    check("they go with the app", until(lambda: not widget_areas()), widget_areas())
    kept = (B / "home/home/widgets.json").read_text()
    check("  for good", '"widgets":[]' in kept, kept)
    check("nothing has crashed the home screen", "FATAL" not in (B / "home/home/launcher.log").read_text(errors="replace"))


def slide(x, y, x2, y2):
    box.call("input", "--instance", HOME, "swipe", x, y, x2, y2, 400)
    time.sleep(0.5)


def widget_areas():
    """Name and bounds of all widgets on the home page."""
    try:
        return sorted((node.get("desc"), tuple(node["bounds"])) for _, node in box.visible_nodes(box.view_tree(HOME)) if node["class"].endswith("WidgetView"))
    except Exception:
        return []


def widget_area(name):
    return next((area for label, area in widget_areas() if label == name), None)


def widget_middle(name):
    left, top, right, bottom = widget_area(name) or (0, 0, 2, 2)
    return (left + right) // 2, (top + bottom) // 2


phone = None


def start_phone():
    global phone
    phone = subprocess.Popen([sys.executable, "-B", str(TOOL), "home", "--headless", "--no-adb"], stdout=open(B / "phone.log", "a"), stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL)
    check("the phone opens", until(lambda: (B / "home/home/bus/apkbox.sock").exists() and texts(), 40))


def stop_phone():
    tool("stop", "-i", HOME)
    try:
        phone.wait(40)
    except subprocess.TimeoutExpired:
        phone.terminate()


def main():
    try:
        start_phone()
        done = tool("add", B / "one.apk")
        check("the app is installed", done.returncode == 0, done.stdout + done.stderr)
        {"shortcuts": shortcuts, "pins": pins, "widgets": widgets, "arrange": arrange}[PART]()
    except Exception:
        check("the script went on", False, traceback.format_exc())
    finally:
        stop_phone()
    sys.exit(1 if failures else 0)


main()
