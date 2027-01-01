"""check.py on|keys|off INSTANCE LOG TRAY: presses the test app's buttons and the prompt's, and reads what the app says."""
import json, os, re, socket, struct, subprocess, sys, time
from pathlib import Path

which, instance, log, tray = sys.argv[1:]
said, failed = 0, 0


def lines(): return re.findall(r"FINGER *: : (.*)", Path(log).read_text(errors="replace"))
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from engine import engine as engine_bin
def sim(*args): return subprocess.run([engine_bin(), *args], capture_output=True, text=True)


def views():
    def walk(node):
        yield node
        for child in node.get("children") or []:
            yield from walk(child)
    try:
        windows = json.loads(sim("ctl", instance, "dump-views").stdout)["windows"]
    except ValueError:      # it is just starting or ending
        return []
    return [each for window in windows if window.get("root") for each in walk(window["root"])]


buttons = {}    # the app's own stay where they are


def tap(name, field="text"):
    for _ in range(40):     # until it is there
        for each in views() if name not in buttons else ():
            buttons.update({each["text"]: each["bounds"]} if (each.get("text") or "").startswith("t-") else {})
            if each.get(field) == name:
                at = each["bounds"]
                break
        else:
            at = buttons.get(name)
        if at:
            return press((at[0] + at[2]) // 2, (at[1] + at[3]) // 2)
        time.sleep(.15)
    print(f"FAIL there is no {name}")


def press(x, y): sim("input", "--instance", instance, "tap", str(x), str(y))
def key(name): sim("input", "--instance", instance, "key", name)


def hear(what, *expected):
    global said, failed
    end = time.time() + 10
    while len(lines()) < said + len(expected) and time.time() < end:
        time.sleep(.05)
    time.sleep(.25)         # and nothing else
    got = lines()[said:]
    said += len(got)
    good = len(got) == len(expected) and all(re.fullmatch(e, g) for e, g in zip(expected, got))
    failed += not good
    print(f"pass {which}: {what}" if good else f"FAIL {which}: {what} | expected {expected} | got {got}")


def ask(line):
    s = socket.socket(socket.AF_UNIX)
    s.settimeout(15)
    s.connect(tray)
    s.sendall(struct.pack(">I", len(line)) + line.encode())
    s.recv(1)


FINGER, sensor = "Touch the fingerprint sensor", which != "off"
hear("the app starts", "ready")
tap("t-state")
hear("what the phone has", ("can 0 0 0 0, old true true, secure true true, locked false false, feature true true" if sensor
                            else "can 12 12 0 0, old false false, secure true true, locked false false, feature false true") + ", intent true, pauses 0", "invalid SecurityException")
tap("t-free")
hear("keys that do not need the user", "free 45 45 32 7")
if which == "on":
    tap("t-strong"); time.sleep(.5); hear("nothing without a press")
    tap("android.widget.ImageView", "class"); hear("the finger", "passed 2 true")
    tap("t-strong"); tap("Use password"); hear("the app's own button", "negative")
    tap("t-strong"); time.sleep(.5); key("BACK"); hear("Back", "error 10 .+")
    tap("t-strong"); time.sleep(.5); press(300, 200); hear("a tap outside", "error 10 .+")
    tap("t-signal"); hear("the app cancels", "error 5 .+")
    tap("t-at-once"); hear("the app cancels at once", "error 5 .+")
    tap("t-twice"); hear("a second prompt ends the first", "error 5 .+")
    tap(FINGER); hear("and goes on", "passed 2 true")
    tap("t-either"); tap("Use PIN"); tap("Continue"); hear("the screen lock instead", "passed 1 true")
    tap("t-old"); time.sleep(.5); tap("android.widget.ImageView", "class"); hear("FingerprintManager", "old passed")
    if os.environ["WITH_X"] != "0":
        tap("t-x"); hear("androidx.biometric", "x can 0")
        tap(FINGER); hear("androidx.biometric, the finger", "x passed 2")
        press(540, 1200); time.sleep(.5); tap("Use password"); hear("androidx.biometric, its button", "x error 13 Use password")
        press(540, 1200); time.sleep(.5); key("BACK"); hear("androidx.biometric, Back", "x error 10 .+")
    sys.exit(failed > 0)
if sensor:
    tap("t-cipher"); tap(FINGER)
    hear("a cipher's key", "cipher before: IllegalBlockSizeException by KeyStoreException", "passed 2 true", "cipher other: IllegalBlockSizeException by KeyStoreException", "cipher after: 22", "cipher again: IllegalBlockSizeException by KeyStoreException", "cipher opened: true")
    tap("t-sign"); tap(FINGER)
    hear("a signature's key", "sign before: SignatureException by KeyStoreException", "passed 2 true", "sign after: true")
    time.sleep(3)
else:
    tap("t-strong"); hear("no sensor", "error 12 .+")
    tap("t-old"); hear("FingerprintManager without a sensor", "old error 12 .+")
    tap("t-either"); tap("Continue"); hear("the screen lock instead", "passed 1 true")
    time.sleep(3)
tap("t-time"); hear("a key for some seconds, before", "time: UserNotAuthenticatedException")
tap("t-lock"); tap("Continue"); hear("the screen lock", "passed 1 true")
tap("t-time"); hear("a key for some seconds, after", "time: 20")
tap("t-confirm"); tap(FINGER if sensor else "Continue"); hear("an app asks for the screen lock", "result 7 -1")
tap("t-confirm"); time.sleep(.5); key("BACK"); hear("and the user goes back", "result 7 0")
time.sleep(3.5); tap("t-time"); hear("a key for some seconds, too late", "time: UserNotAuthenticatedException")
tap("t-lock"); time.sleep(.5); ask("background\t1"); hear("the app goes to the background", "error 10 .+")
sys.exit(failed > 0)
