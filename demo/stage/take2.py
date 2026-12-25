#!/usr/bin/env python3
"""Video 2: Four phones, one Mac. What is between CUT and the next beat is cut out."""
from stage import *
held = keep_first_phone_out()
C, K, H, G = "org.fossify.math", "org.fossify.calendar", "org.isoron.uhabits", "org.fossify.gallery"
APPS = {2: (G, "Gallery"), 3: (C, "Calculator"), 4: (K, "Calendar"), 5: (H, "Habits")}
def slot(n): return 312 + (n - 2) * 299, 215, 292, 512
for n in APPS: light(n)
STAGE.backdrop()
phones = {n: Phone(n) for n in APPS}
for n, p in phones.items(): p.place(*slot(n)); p.stop_apps()
term = Terminal(18, 215, 284, 300, 19); term("@python3 ../stage/meter.py 2 3 4 5")
for n, p in phones.items(): p.adb("shell", "am", "start", "-n", MAIN[APPS[n][0]])
time.sleep(5); phones[2].do("tap", "-i", G, "180,374"); HAND.move((460, 800)); time.sleep(1); print("READY", flush=True)
time.sleep(float(os.environ.get("LEAD", 1)))

STAGE.beat("Four phones. One Mac.")
for key in ("btn_7", "btn_multiply", "btn_6", "btn_equals"): phones[3].tap(C, key)
time.sleep(1.5); STAGE.look("2a")
STAGE.beat("CUT")
for n in (3, 4, 5): phones[n].close()
for n in (3, 4, 5): phones[n].closed()
phones[2].stop_apps(); HAND.move((460, 800)); time.sleep(6)
STAGE.beat("One phone, at rest"); time.sleep(4); STAGE.look("2b"); print(run(HERE / "meter.py", "--once", 2))
HAND.click(phones[2].at(360, 420)); time.sleep(0.5); phones[2].front()
STAGE.beat("Cmd+N opens another")
for n in (3, 4, 5):
    HAND("key CMD+N"); time.sleep(0.3); new = phones[n] = Phone(n, show=False); STAGE.phones.append(new); new.ready(); new.place(*slot(n)); new.front(); time.sleep(0.6); STAGE.beat(f"phone {n} is there")
time.sleep(1.2); STAGE.look("2c")
STAGE.beat("Own apps, own data")
for n in (3, 4, 5, 2): phones[n].tap("apkbox-home", APPS[n][1]); time.sleep(0.5)
phones[3].shows(C, "result"); phones[2].shows(G, "Pictures")
phones[2].tap(G, "dir_holder")
for key in ("btn_9", "btn_multiply", "btn_9", "btn_equals"): phones[3].tap(C, key)
phones[3].shows(C, "81"); phones[4].shows(K, "December"); time.sleep(1); STAGE.look("2d")
STAGE.beat("The total, live"); HAND.move((160, 600), 1); time.sleep(5); STAGE.look("2e"); STAGE.beat("end")
print(run(HERE / "meter.py", "--once", 2, 3, 4, 5))
