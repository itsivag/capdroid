"""Records in front, in the background, with and without the permission. A microphone is never quite silent, so nothing but zeros means that the app hears nothing."""
import math, struct, sys, wave
from pathlib import Path

sys.path.insert(1, str(Path(__file__).resolve().parent.parent / "permissions"))
import phone as it
from phone import *

APP, WAYS, TONE = "dev.apkbox.mictest", "java,java16000,aaudio,callback,duplex", 1234
sounds, number = None, 0


def record(ways, *more):
    global number
    number += 1
    start(APP, "--es", "number", str(number), "--es", "ways", ways, "--ei", "tone", str(TONE), *more)
    return number


def heard(n, seconds=40):
    """What each of the recordings was: "sound", "silence", "both", or why there is none."""
    until(lambda: said(APP, "MICTEST", f"{n} (done)", 0.1), seconds)
    log, all = apksim("logcat", "--instance", APP, "-d"), []
    for way, result in re.findall(rf"MICTEST *: {n} (\S+) (.*)", log):
        zeros = re.search(r"zeros (\d+)%", result)
        all.append(result if not zeros else "silence" if zeros[1] == "100" else "sound" if int(zeros[1]) < 50 else "both")
        if sys.argv[3:] == ["tone"] and zeros:
            print("     ", way, result)
    return all


def home():
    with socket.socket(socket.AF_UNIX) as s:
        s.connect(str(BUS / "apkbox.sock"))
        s.sendall(json.dumps({"home": True, "for": APP}).encode() + b"\n")
        s.recv(100)
    until(lambda: (BUS / f"{APP}.life").read_text().startswith("background"))


try:
    (HOME / ".apkbox").mkdir()
    (HOME / ".apkbox/config.json").write_text(json.dumps({"microg": False, "browser": False, "gallery": False, "camera": "off"}))
    if sys.argv[3:] == ["tone"]:
        with wave.open(str(B / "tone.wav"), "wb") as out:
            out.setparams((1, 2, 48000, 0, "NONE", ""))
            out.writeframes(b"".join(struct.pack("<h", int(12000 * math.sin(2 * math.pi * TONE * i / 48000))) for i in range(48000 * 90)))
        sounds = subprocess.Popen(["afplay", str(B / "tone.wav")])
    open_phone()
    capdroid("add", B / "app.apk")
    check("without the permission", heard(record(WAYS)), ["refused"] * 2 + ["silence"] * 3)
    capdroid("permissions", APP, "grant", "RECORD_AUDIO")
    first = heard(record(WAYS))
    if first == ["silence"] * 5:
        raise SystemExit("FAIL  there is only silence. Does macOS allow your terminal to use the microphone (System Settings > Privacy & Security)? Is the Mac's lid open? macOS mutes its microphone otherwise.")
    check("in front", first, ["sound"] * 5)
    n = record("callback,java,callback,java,callback,java")
    time.sleep(1.5)
    home()
    got = heard(n)
    check("silent once it is in the background", (got[0], got[-3:]), ("sound", ["silence"] * 3))
    n = record("java,callback")
    check("and in front again", heard(n), ["sound"] * 2)
    for service, want in ("Other", "silence"), ("Recorder", "sound"):
        n = record("callback,java,callback,java,callback,java", "--es", "service", service)
        time.sleep(1.5)
        home()
        check(f"in the background, with a foreground service for {'the microphone' if want == 'sound' else 'something else'}", heard(n)[-3:], [want] * 3)
    close_phone()
finally:
    if sounds:
        sounds.kill()
    failed_any = end()
sys.exit(failed_any)
