"""The checks of run.sh: check.py ENGINE FOLDER"""
import re, struct, subprocess, sys, time, zlib
from pathlib import Path

ENGINE, B = sys.argv[1], Path(sys.argv[2])
NAME = "gles"
failed = 0


def engine(*args):
    return subprocess.run([ENGINE, *map(str, args)], stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=40)


def check(what, fine):
    global failed
    failed += not fine
    print("ok    " if fine else "FAILED", what, flush=True)


def said():
    return "\n".join(re.findall(r"GLESTEST\s*: (.*)", (B / "log").read_text(errors="replace")))


def pixels(file):
    """Width, height and the rows of a PNG that the engine wrote"""
    data = Path(file).read_bytes()
    width, height = struct.unpack(">II", data[16:24])
    at, packed = 8, b""
    while at < len(data):
        size, kind = struct.unpack(">I4s", data[at:at + 8])
        packed += data[at + 8:at + 8 + size] if kind == b"IDAT" else b""
        at += 12 + size
    raw = zlib.decompress(packed)
    return width, height, [raw[y * (width * 3 + 1) + 1:(y + 1) * (width * 3 + 1)] for y in range(height)]


check("installs", engine("install", "--instance", NAME, B / "gles.apk").stdout.startswith("Success"))
log = open(B / "log", "wb")
app = subprocess.Popen([ENGINE, "run", "org.capdroid.test.gles", "--instance", NAME, "--headless", "--timeout", "60"], stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT)
try:
    end = time.time() + 30
    while time.time() < end and app.poll() is None and said().count("60 frames") < 2:
        time.sleep(0.1)
    text = said()
    print(text)
    check("native code: glTexSubImage3D and glBlitFramebuffer", "native: 40,50,60 10,20,30 error 0" in text)
    check("an ES 2 context", re.search(r"ES 2: OpenGL ES [23]", text))
    check("an ES 3 context", re.search(r"ES 3: OpenGL ES 3", text))
    check("no GL errors", "error " not in text.replace("error 0", "") and "shader:" not in text)
    took = [int(n) for n in re.findall(r"60 frames in (\d+) ms", text)]
    check(f"both draw frame after frame, no faster than the screen: {took} ms", len(took) == 2 and all(n >= 900 for n in took))
    time.sleep(0.5)
    engine("screenshot", NAME, B / "gles.png")
    width, height, rows = pixels(B / "gles.png")
    # each view is half the screen; its triangle: middle and near its corners, and blue beside its top and below it
    half = height // 2
    for n, (version, colour) in enumerate(((2, (0, 255, 0)), (3, (255, 255, 0)))):
        at = lambda x, y: tuple(rows[n * half + int(y * half)][int(x * width) * 3:][:3])
        inside = [at(0.5, 0.5), at(0.2, 0.85), at(0.8, 0.85), at(0.5, 0.15)]
        outside = [at(0.15, 0.2), at(0.85, 0.2), at(0.5, 0.95)]
        check(f"ES {version} draws its triangle, the right way up: {inside[0]}", all(p == colour for p in inside) and all(p == (0, 0, 255) for p in outside))
    engine("ctl", NAME, "quit")
    check("ends when asked", app.wait(10) == 0)

    log = open(B / "log", "wb")
    app = subprocess.Popen([ENGINE, "run", "org.capdroid.test.gles", "--instance", NAME, "--activity", "org.capdroid.test.gles.Frames", "--headless", "--timeout", "60"],
                           stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT)
    end = time.time() + 30
    while time.time() < end and app.poll() is None and "frames: end" not in said():
        time.sleep(0.1)
    lines = re.findall(r"frames: (.*)", said())
    for line in lines[:-1]:
        check(f"frames, {line}", line.endswith(": fine"))
    check("all kinds of frames were tried", len(lines) == 17 and lines[-1] == "end")
    engine("ctl", NAME, "quit")
    app.wait(10)
finally:
    if app.poll() is None:
        app.kill()
engine("uninstall", "--instance", NAME, "org.capdroid.test.gles")
sys.exit(bool(failed))
