#!/usr/bin/env python3
"""Video 4: Apps that talk to each other."""
from stage import *
G, P, S = "org.fossify.gallery", "dev.capdroid.postcard", "dev.capdroid.stamps"
light(2)
STAGE.backdrop(); phone = Phone(2); phone.place(1010, 75, 430, 815); phone.stop_apps()
phone.do("remove", "--yes", P, check=False); phone.do("add", HERE.parent / "apks/postcard.apk"); phone.do("permissions", P, "grant", "POST_NOTIFICATIONS")
term = Terminal(50, 130, 920, 620, 18, phone.serial)
phone.front(); phone.tap("apkbox-home", "Gallery"); phone.shows(G, "Pictures"); until("the gallery in front", lambda: any(w[0] == phone.pid and "Gallery" in w[-1] for w in windows())); time.sleep(1); phone.do("tap", "-i", G, "180,374"); time.sleep(1.2)
phone.do("tap", "-i", G, "120,280"); share = phone.find(G, "Share"); HAND.move((960, 700)); time.sleep(1)
def running(app): return app in phone.do("ps", check=False).split()
def recordings(): return {f for f in FOLDER.iterdir() if f.name.startswith("Recording ") and f.suffix == ".mp4"}
where = run("defaults", "read", "com.apple.screencapture", "location", check=False).strip()
FOLDER = Path(where).expanduser() if where and Path(where).expanduser().is_dir() else Path.home() / "Desktop"
old = recordings()
print("READY", flush=True); time.sleep(float(os.environ.get("LEAD", 1)))

STAGE.beat("Apps here talk to each other"); HAND.click(share); to = phone.find(G, "Postcard"); time.sleep(1.8); STAGE.look("4a")
STAGE.beat("Share sheet, across apps"); HAND.click(to); phone.shows(P, "Picture shared"); time.sleep(2); STAGE.look("4b")
if running(S): raise Fault("Stamps is open already")
STAGE.beat("Binder call wakes closed app"); phone.tap(P, "Ask Stamps for a stamp"); phone.shows(P, "from the Stamps app"); HAND.move((985, 640), 0.4); time.sleep(3); STAGE.look("4c")
if not running(S): raise Fault("Stamps did not start")
STAGE.beat("Deep links"); term("capdroid --phone 2 open-link postcard://card/7"); phone.shows(P, "No. 7"); time.sleep(2.2); STAGE.look("4d")
STAGE.beat("Broadcasts, over adb"); term("""adb shell am broadcast -n dev.capdroid.postcard/.Mail --es text "'Hi from adb!'" """.strip()); phone.shows(P, "Hi from adb!"); time.sleep(2.5); STAGE.look("4e")
STAGE.beat("Notifications you can answer"); phone.tap(P, "Send to Maya"); HAND.move(phone.at(164, 217), 0.7); time.sleep(1.6); STAGE.look("4f")
HAND.click(phone.at(164, 217)); time.sleep(0.9); STAGE.look("4g"); HAND("type Sunday! Kettle on?"); time.sleep(0.4); STAGE.look("4h"); HAND("key ENTER"); phone.shows(P, "You replied to Maya"); time.sleep(1.8); STAGE.look("4i")
STAGE.beat("Even a fingerprint"); phone.tap(P, "Lock"); phone.shows(P, "Only you can read"); time.sleep(0.9); phone.tap(P, "Unlock with fingerprint"); time.sleep(1.4); STAGE.look("4j")
sensor = phone.find(P, "Fingerprint sensor", 4); HAND.click(sensor); phone.shows(P, "Unlocked with a fingerprint"); time.sleep(1.5); STAGE.look("4k")
# CapDroid 1.20 often loses a recording that is stopped after more than 5 s, so this one is shorter.
icon = phone.find("apkbox-home", "Gallery")
phone.home(); time.sleep(0.7)
STAGE.beat("Record the phone's screen"); HAND.click(phone.side("record")); began = time.time(); time.sleep(0.5); HAND.click(icon); time.sleep(1); STAGE.look("4l")
HAND.click(phone.side("record")); took = time.time() - began; time.sleep(2); STAGE.look("4m")
if len([w for w in windows() if w[0] == phone.pid]) != 1: raise Fault("a message is in front of the phone")
STAGE.beat("end")
film = until("the recording", lambda: recordings() - old, 15).pop()
said = run("ffprobe", "-v", "error", "-show_entries", "stream=codec_name,width,height:format=duration", "-of", "csv=p=0", film).split()
film.unlink()     # the one this take has just made
print("recording", *said, f"in {took:.1f} s")
if took > 4.8 or float(said[-1]) < took - 0.5: raise Fault("the recording is too long, or not whole")
