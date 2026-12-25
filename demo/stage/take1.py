#!/usr/bin/env python3
"""Video 1: Meet CapDroid."""
from stage import *
N, C, G = "org.fossify.notes", "org.fossify.math", "org.fossify.gallery"
light(2)
STAGE.backdrop()
phone = Phone(2); phone.place(1010, 75, 430, 815)
for p in (N, C): phone.do("remove", "--yes", p, check=False)
phone.stop_apps()
term = Terminal(50, 130, 920, 620, 20, phone.serial)
HAND.move((960, 700)); time.sleep(1); print("READY", flush=True)
time.sleep(float(os.environ.get("LEAD", 1)))

STAGE.beat("An Android phone. No emulator."); phone.tap("apkbox-home", "Gallery"); phone.shows(G, "Pictures"); time.sleep(0.8); STAGE.look("1a")
phone.tap(G, "dir_holder"); time.sleep(1.8); STAGE.look("1b")
phone.home(); time.sleep(0.8)
STAGE.beat("It's an adb device"); term("adb devices"); time.sleep(3); STAGE.look("1c")
STAGE.beat("adb install just works"); term("adb install notes.apk"); phone.find("apkbox-home", "Notes", 20); time.sleep(2); STAGE.look("1d")
STAGE.beat("Launch from the terminal"); term(f"adb shell am start -n {MAIN[N]}"); at = phone.find(N, "text_note_view", 20); time.sleep(0.8)
HAND.click(at); HAND("wait 0.4"); HAND("type Lisbon: tram 28, custard tarts, sunset"); time.sleep(1); STAGE.look("1e"); phone.shows(N, "custard tarts")
phone.home(); time.sleep(0.9)
STAGE.beat("Or let the phone ask first"); term("capdroid --phone 2 offer calculator.apk"); time.sleep(2.2); STAGE.look("1f0")
phone.tap("apkbox-home", "Install"); phone.find("apkbox-home", "Calculator", 20); time.sleep(1.2)
phone.do("tap", "-i", "apkbox-home", "360,420"); time.sleep(0.5)   # CapDroid 1.20 loses the first touch after an install sheet
phone.tap("apkbox-home", "Calculator", 20)
phone.shows(C, "result", 15); time.sleep(0.6)
for key in ("btn_1", "btn_2", "btn_multiply", "btn_7", "btn_equals"): phone.tap(C, key)
time.sleep(1); STAGE.look("1f"); phone.shows(C, "84")
STAGE.beat("Real gestures, real recents"); phone.recents(); time.sleep(1.3); STAGE.look("1g")
HAND.drag(phone.at(250, 750), phone.at(560, 750), 0.35); time.sleep(0.9); HAND.click(phone.at(360, 750)); time.sleep(1.5); STAGE.look("1h")
phone.home(); time.sleep(2); STAGE.look("1i"); STAGE.beat("end")
