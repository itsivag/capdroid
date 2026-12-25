"""What capdroid tells the apps of the hole in a skin: phone.py FOLDER. Uses the window's program, which shows no window for this."""
import importlib.machinery
import importlib.util
import json
import struct
import sys
import types
import zlib
from pathlib import Path

here, folder = Path(__file__).resolve().parents[3], Path(sys.argv[1]) / "phone"
loader = importlib.machinery.SourceFileLoader("capdroid", str(here / "capdroid"))
capdroid = importlib.util.module_from_spec(importlib.util.spec_from_loader("capdroid", loader))
loader.exec_module(capdroid)
failures = 0


def check(what, good, seen=""):
    global failures
    failures += not good
    print(f"{'pass' if good else 'FAIL'} capdroid: {what}" + f"  ({seen})" * (not good), flush=True)


def skin(name, width, height, hole):
    """A picture that covers nothing but the hole (left, top, right, bottom)."""
    (folder / name).mkdir(parents=True)
    rows = b"".join(b"\0" + b"".join(b"\0\0\0" + (b"\xff" if hole and hole[0] <= x < hole[2] and hole[1] <= y < hole[3] else b"\0")
                                     for x in range(width)) for y in range(height))
    chunk = lambda kind, data: struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    (folder / name / "front.png").write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0))
                                              + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))
    (folder / name / "layout").write_text(f"parts {{ portrait {{ foreground {{ mask front.png }} }} device {{ display {{ width {width} height {height} }} }} }} layouts {{ }}")
    return str(folder / name)


skins = [skin("Phone", 360, 780, (170, 8, 190, 60)), skin("Tablet", 630, 1007, (610, 480, 630, 530)), skin("Plain", 360, 800, None)]
capdroid.HOME, capdroid.CONFIG = folder, folder / "config.json"
capdroid.CONFIG.write_text(json.dumps({"skins": skins}))
home = capdroid.Home(types.SimpleNamespace(profile=None, headless=False))
home.bus.mkdir(parents=True)
home.library = home.library or "none"
home.find_holes(here / "CapDroid.app/Contents/MacOS/capdroid-screen")
home.write_holes()
home.write_profile()
holes = lambda: (home.bus / "holes").read_text().split("\n")[:-1]
check("one line for each skin with a hole, in the display's pixels", holes() == ["720 1560 340 16 380 120", "2014 1260 960 0 1060 40"], holes())
check("the status bar is as high as the hole", json.loads((home.folder / "phone.json").read_text())["statusBarHeight"] == 69, home.bars)
home.device = home.devices[1]
home.write_holes()
check("the skin in use comes first", holes()[0].startswith("2014 "), holes())
home.bare = True
home.write_holes()
check("no hole without the skin", holes() == [], holes())
(home.folder / "window.json").write_text(json.dumps({"skin": {"device": "Phone", "hidden": True}}))
check("which is remembered", capdroid.Home(types.SimpleNamespace(profile=None, headless=False)).bare)
sys.exit(bool(failures))
