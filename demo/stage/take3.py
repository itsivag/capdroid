#!/usr/bin/env python3
"""Video 3: One phone, every size. On phone 3, whose gallery has enough pictures for large screens."""
from stage import *
G, C = "org.fossify.gallery", "org.fossify.math"
PLACES = {"phone": (541, 75, 430, 815), "fold": (346, 75, 820, 815), "tablet": (126, 85, 1260, 800), "upright": (456, 75, 600, 815), "desktop": (126, 85, 1260, 800)}
light(3)
STAGE.backdrop(); phone = Phone(3); phone.place(*PLACES["phone"]); phone.stop_apps(); phone.front()
phone.adb("shell", "am", "start", "-n", MAIN[G]); phone.shows(G, "Pictures"); time.sleep(1); phone.do("tap", "-i", G, "180,374"); HAND.move((1250, 700)); time.sleep(1.5)
def size(key, name, wait): HAND("key " + key); time.sleep(0.4); phone.place(*PLACES[name]); time.sleep(wait)
print("READY", flush=True); time.sleep(float(os.environ.get("LEAD", 1)))

STAGE.beat("One window. Every screen size."); size("CMD+2", "fold", 0.7); size("CMD+3", "tablet", 0.7); size("CMD+1", "phone", 0.7)
STAGE.beat("Phone: Cmd+1"); time.sleep(0.8); HAND.drag(phone.at(360, 1250), phone.at(360, 650), 0.4); time.sleep(1.6); STAGE.look("3a")
HAND.drag(phone.at(360, 650), phone.at(360, 1300), 0.4); time.sleep(0.8)
STAGE.beat("Foldable: Cmd+2"); size("CMD+2", "fold", 3.2); STAGE.look("3b")
STAGE.beat("Tablet: Cmd+3"); size("CMD+3", "tablet", 2.2); STAGE.look("3c"); size("CMD+R", "upright", 2); STAGE.look("3d"); size("CMD+R", "tablet", 0.5)
STAGE.beat("Desktop, with windows"); size("CMD+4", "desktop", 1.5); STAGE.look("3e")
HAND.click(phone.find_desk("apkbox-home", "Calculator")); phone.shows(C, "="); time.sleep(1.2); STAGE.look("3f")
HAND.drag(phone.desk(600, 82), phone.desk(6, 600), 0.9, 0.3); time.sleep(1.8); STAGE.look("3g")
STAGE.beat("Resize it. Lose the frame."); size("CMD+1", "phone", 1.2)
x, y, w, h = phone.box; HAND.drag((x + 1, y + h - 1), (x + 90, y + h - 170), 0.9); time.sleep(0.8); STAGE.look("3h"); print(phone.box)
HAND("key ALT+CMD+S"); time.sleep(2.5); STAGE.look("3i")
STAGE.beat("end")
HAND("key ALT+CMD+S"); time.sleep(0.8)
