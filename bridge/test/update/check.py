"""Updates with made-up releases: check.py FOLDER [github]"""
import hashlib, json, os, plistlib, shutil, subprocess, sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

B = Path(sys.argv[1]).resolve()
failed = 0


def check(good, what, note=""):
    global failed
    failed += not good
    print("ok   " if good else "FAIL ", what, "" if good else f"\n        {note}", flush=True)


def run(*words, **env):
    done = subprocess.run([str(w) for w in words], env={**os.environ, **env}, capture_output=True, text=True, timeout=120)
    return done.stdout.strip() + done.stderr.strip()


def make_app(folder, version, name="dev.apkbox.home", needs="14.0"):
    """A CapDroid that only prints its version."""
    app = folder / "CapDroid.app"
    (app / "Contents/MacOS").mkdir(parents=True)
    (app / "Contents/Resources").mkdir()
    (app / "Contents/Resources/capdroid").write_text(f"# {version}\n")
    (app / "Contents/Info.plist").write_bytes(plistlib.dumps({"CFBundleIdentifier": name, "CFBundleShortVersionString": version,
                                                             "CFBundleExecutable": "it", "LSMinimumSystemVersion": needs}))
    (app / "Contents/MacOS/it").write_text(f"#!/bin/sh\necho {version}\n")
    (app / "Contents/MacOS/it").chmod(0o755)
    subprocess.run(["codesign", "--force", "--sign", "-", app], check=True, capture_output=True)
    return app


def release(folder, version, change=lambda r: None, damage=lambda app: None, inside=None, **app):
    """A release like GitHub's answer, with its disk image. Returns its address."""
    damage(make_app(folder / "disk", inside or version, **app))
    image = folder / f"CapDroid-{version}.dmg"
    subprocess.run(["hdiutil", "create", "-quiet", "-volname", "CapDroid", "-srcfolder", folder / "disk", "-fs", "HFS+", image], check=True)
    data = image.read_bytes()
    answer = {"tag_name": f"v{version}", "assets": [{"name": image.name, "size": len(data), "browser_download_url": image.as_uri(),
                                                     "digest": "sha256:" + hashlib.sha256(data).hexdigest()}]}
    change(answer)
    (folder / "latest.json").write_text(json.dumps(answer))
    return (folder / "latest.json").as_uri()


def set_asset(**values):
    return lambda answer: answer["assets"][0].update(values)


def spoil(app):
    (app / "Contents/Resources/capdroid").write_text("something else\n")


CASES = {   # what is wrong with the release, and what CapDroid says. None: nothing is wrong
    "a newer release": ({}, None),
    "wrong checksum": ({"change": set_asset(digest="sha256:" + "0" * 64)}, "checksum"),
    "no checksum": ({"change": set_asset(digest=None)}, "(by hand)"),
    "larger than announced": ({"change": set_asset(size=1000)}, "too large"),
    "smaller than announced": ({"change": set_asset(size=199_000_000)}, "checksum"),
    "from another address": ({"change": set_asset(browser_download_url="https://example.com/CapDroid-1.22.91.dmg")}, "(by hand)"),
    "no disk image": ({"change": lambda answer: answer.update(assets=[])}, "(by hand)"),
    "a strange version": ({"change": lambda answer: answer.update(tag_name="v../../x")}, "does not understand"),
    "another app": ({"name": "com.example.other"}, "is not CapDroid"),
    "another version inside": ({"inside": "1.22.80"}, "is not CapDroid"),
    "a broken signature": ({"damage": spoil}, "signature"),
    "for a later macOS": ({"needs": "99.0"}, "needs macOS 99.0"),
}


def attempt(number, name):
    how, says = CASES[name]
    folder = B / str(number)
    old = make_app(folder / "Applications", "1.22.9")
    said = run(B / "try", "install", old, CAPDROID_TEST_RELEASE=release(folder / "release", "1.22.91", **how), TMPDIR=str(folder))
    now = run(old / "Contents/MacOS/it")
    whole = subprocess.run(["codesign", "--verify", "--deep", "--strict", old], capture_output=True).returncode == 0
    rest = [p.name for p in (folder / "Applications").iterdir() if p != old] + [p.name for p in folder.glob("capdroid-update*")]
    good = (said == "installed" and now == "1.22.91") if says is None else (said.startswith("refused") and says in said and now == "1.22.9")
    return good and whole and not rest, f"{name}: {'installed' if says is None else 'refused, and the old app stays'}", f"{said}; now {now}, whole {whole}, left {rest}"


for new, old, wanted in (("1.22.10", "1.22.9", True), ("1.23.0", "1.22.99", True), ("2.0.0", "1.99.99", True), ("1.22.9", "1.22.9", False),
                         ("1.22.9", "1.22.10", False), ("1.22.9", "1.22", False), ("1.22.9", "", False), ("1.22.x", "1.22.1", False), ("1.22.-1", "1.21.1", False)):
    check(run(B / "try", "newer", new, old, CAPDROID_TEST_RELEASE="file:///x") == str(wanted).lower(), f"{new} is {'' if wanted else 'not '}newer than {old or 'nothing'}")
with ThreadPoolExecutor(6) as pool:
    for result in pool.map(lambda each: attempt(*each), enumerate(CASES)):
        check(*result)

(B / "bad.json").write_text("<html>")
said = run(B / "try", "look", CAPDROID_TEST_RELEASE=(B / "bad.json").as_uri())
check("does not understand" in said, "an answer that is not GitHub's", said)
said = run(B / "try", "look", CAPDROID_TEST_RELEASE="http://127.0.0.1:9/latest.json")
check("cannot reach GitHub" in said, "no connection", said)
closed = B / "closed"
app, feed = make_app(closed / "Applications", "1.22.9"), release(closed / "release", "1.22.91")
(closed / "Applications").chmod(0o555)
said = run(B / "try", "install", app, CAPDROID_TEST_RELEASE=feed)
check("(by hand)" in said and run(app / "Contents/MacOS/it") == "1.22.9", "a folder that it may not change: the old app stays", said)
(closed / "Applications").chmod(0o755)
check("capdroid-update" not in run("mount"), "no disk image stays open")

if sys.argv[2:] == ["github"]:
    app = make_app(B / "github", "1.22.1")
    version, said = run(B / "real", "look"), run(B / "real", "install", app)
    marks = run("xattr", app)
    check(said == "installed" and plistlib.loads((app / "Contents/Info.plist").read_bytes())["CFBundleShortVersionString"] == version
          and "quarantine" not in marks, f"the latest real release, {version}", f"{said}; {marks}")
sys.exit(bool(failed))
