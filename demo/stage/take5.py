#!/usr/bin/env python3
"""Video 5: Play services, minus the Play. An app with Google's own client library, answered by microG."""
from stage import *
W = "dev.capdroid.waypoint"
light(2)
STAGE.backdrop()
phone = Phone(2); phone.place(1010, 75, 430, 815)
phone.do("remove", "--yes", W, check=False)
phone.do("location", "37.422,-122.0841")
phone.stop_apps()
if "gms" in phone.do("ps"): raise Fault("microG runs already: it should start with the app")
term = Terminal(50, 130, 920, 620, 20, phone.serial)
HAND.move((960, 700)); time.sleep(1); print("READY", flush=True)
time.sleep(float(os.environ.get("LEAD", 1)))

STAGE.beat("Play services, minus the Play"); term("adb install waypoint.apk"); phone.find("apkbox-home", "Waypoint", 20); time.sleep(1.5); STAGE.look("5a")
term(f"adb shell am start -n {W}/.Main"); at = phone.find(W, "While using the app", 20); time.sleep(1.2); STAGE.look("5b")
STAGE.beat("isGooglePlayServicesAvailable: SUCCESS"); HAND.click(at); phone.shows(W, "SUCCESS"); phone.shows(W, "37.4220"); time.sleep(3); STAGE.look("5c")
STAGE.beat("Move the phone, the callback fires"); term("capdroid --phone 2 location 48.8584,2.2945"); phone.shows(W, "48.8584"); time.sleep(2.2); STAGE.look("5d")
term("capdroid --phone 2 location -33.8568,151.2153"); phone.shows(W, "151.2153"); time.sleep(2.2); STAGE.look("5e")
STAGE.beat("The advertising ID is all zeros"); phone.tap(W, "Get ad ID"); phone.shows(W, "00000000-0000-0000"); time.sleep(3); STAGE.look("5f")
STAGE.beat("The install referrer"); phone.tap(W, "Get referrer"); phone.shows(W, "utm_source=google-play"); time.sleep(3); STAGE.look("5g")
STAGE.beat("microG is two more processes"); term("capdroid --phone 2 memory"); time.sleep(4.5); STAGE.look("5h")
STAGE.beat("Push is off until you allow it"); term("capdroid --phone 2 microg"); time.sleep(4); STAGE.look("5i"); STAGE.beat("end")
if "microG" not in phone.do("memory"): raise Fault("microG does not run")
time.sleep(2)
