"""installer.py on its own, with a stand-in for apksim: python3 alone.py V1.apk V2.apk (the same app twice)"""
import importlib.util
import os
import shutil
import sys
import tempfile
import threading
import time
import types
import zipfile
from pathlib import Path

sys.dont_write_bytecode = True
spec = importlib.util.spec_from_file_location("installer", Path(__file__).resolve().parents[2] / "installer.py")
it = importlib.util.module_from_spec(spec)
spec.loader.exec_module(it)
V1, V2 = map(Path, sys.argv[1:3])
NAME = it.manifest(V1)["package"]
wrong = 0


def check(what, good):
    global wrong
    wrong += not good
    print("ok  " if good else "FAIL", what)


def until(true):
    for _ in range(300):
        if true():
            return True
        time.sleep(0.01)
    return False


class Phone:
    def __init__(self, installed=None, slow=0):
        self.root = Path(tempfile.mkdtemp(prefix="apkbox-queue-"))
        self.apps, self.log, self.slow, self.front, self.at_once, self.most = {}, [], slow, "asker", 0, 0
        if installed:
            self.put(NAME, NAME, installed)
        self.it = it.Installer(self.root / "install", lambda: dict(self.apps), self.apksim, lambda id, good: self.log.append(("stop", id, good)),
                               lambda job: self.log.append(("shown", job and job.id, job and job.state)), lambda who: who == self.front,
                               lambda what, package: self.log.append((what, package)), lambda: ("dev.apkbox.home",))

    def put(self, instance, package, apk):
        to = self.root / "run" / instance
        to.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(apk, to / "base.apk")
        self.apps[f"{instance}/{package}"] = {"instance": instance, "package": package, "apk": str(to / "base.apk")}

    def apksim(self, *args):
        self.at_once += 1
        self.most = max(self.most, self.at_once)
        time.sleep(self.slow)
        out = "Success: it"
        if args[0] == "install":
            files = sorted(p.name for p in Path(args[3]).iterdir())
            self.log.append(("install", args[2], files))
            self.put(args[2], NAME, Path(args[3]) / "base.apk")
        elif args[0] == "uninstall":
            os.unlink(self.apps.pop(f"{args[2]}/{args[3]}")["apk"])
        else:
            self.log.append(args)
        self.at_once -= 1
        return types.SimpleNamespace(stdout=out, stderr="")

    def did(self, what):
        return [entry for entry in self.log if entry[0] == what]

    def state(self):
        view = self.it.view()
        return view and view["state"]


p = Phone()
job = p.it.offer([V1], "asker")
check("an app's request asks", until(lambda: p.state() == "asked") and not p.did("install"))
check("the sheet knows the app", p.it.view()["apps"][0]["package"] == NAME)
p.it.answer(job.id, "open")
check("only OK installs", p.state() == "asked")
p.it.answer(job.id, "ok")
check("OK installs", until(lambda: p.state() == "done") and job.result()["status"] == 0)
check("a new app is news", p.did("added") == [("added", NAME)] and not p.did("stop"))
check("Open names the app", p.it.answer(job.id, "open") == f"{NAME}/{NAME}" and p.state() is None)
check("its files are gone", until(lambda: not list((p.root / "install").iterdir())))

p = Phone(V1)
job = p.it.offer([V2], ask=False)
check("a dropped file installs at once", until(lambda: p.state() == "done"))
check("the app is stopped first, but not for good", p.log.index(("stop", f"{NAME}/{NAME}", False)) < p.log.index(("install", NAME, ["base.apk"])))
check("an update is news", p.did("replaced") == [("replaced", NAME)])
p.it.answer(job.id, "close")
job = p.it.offer([V1], "asker")
check("an older version is refused before asking", until(lambda: p.state() == "failed") and job.result()["code"] == -25 and "newer version" in p.it.view()["apps"][0]["problem"])
p.it.answer(job.id, "close")
job = p.it.offer([V2], "asker")
until(lambda: p.state() == "asked")
p.it.answer(job.id, "cancel")
check("Cancel is an answer", job.over.is_set() and job.result()["status"] == 3 and p.state() is None)

p = Phone(slow=0.2)
one, two = p.it.offer([V1], "asker"), p.it.offer([V2], "asker")
until(lambda: p.state() == "asked")
check("the second request waits", p.it.view()["id"] == one.id and until(lambda: two.state == "asked"))
p.it.answer(one.id, "ok")
until(lambda: p.state() == "done")
p.it.answer(one.id, "close")
check("and comes up after the first", p.it.view()["id"] == two.id)
three = p.it.offer([V1], "asker")
p.front = "another"
p.it.leave()
check("going elsewhere cancels what is asked, and what the app asked after that", two.over.is_set() and three.over.is_set() and p.state() is None)
threads = [threading.Thread(target=p.it.now, args=([V2],)) for _ in range(3)]
[t.start() for t in threads]
[t.join() for t in threads]
check("apksim works on one at a time", p.most == 1)

p = Phone(V1, slow=0.3)
threading.Thread(target=p.it.now, args=([V2],)).start()
until(lambda: p.it.busy)
start = time.time()
check("opening an app waits until it is replaced", p.it.wait_for(f"{NAME}/{NAME}") and time.time() - start > 0.1 and p.did("install"))

p = Phone(slow=0.3)
job = p.it.offer([V1], ask=False)
until(lambda: p.state() == "working")
asked = p.it.offer([V2], "asker")
p.it.finish()
check("closing the phone finishes the work and drops the rest", p.apps and asked.over.is_set() and not (p.root / "install").exists())
(p.root / "install/7").mkdir(parents=True)
again = it.Installer(p.root / "install", lambda: {}, p.apksim, None)
check("leftovers go at the next start", not list((p.root / "install").iterdir()))

p = Phone(V1)
job = p.it.offer_removal(f"{NAME}/{NAME}")
check("removing asks", p.state() == "asked" and p.apps)
p.it.answer(job.id, "ok")
check("then removes, for good, with its sandbox", until(lambda: p.state() == "done") and not p.apps and p.did("stop")[0][2] and p.did("reset") == [("reset", NAME)])
check("and says so before and after", [e[0] for e in p.log if e[0].startswith("remov")] == ["removing", "removed"])
p.put(NAME, NAME, V1)
p.apps[f"{NAME}/other"] = {"instance": NAME, "package": "other", "apk": str(V1)}
p.log.clear()
p.it.remove(f"{NAME}/{NAME}")
check("a sandbox with another app in it stays", not p.did("reset"))
p.it.leave()
job = p.it.offer_removal("not.there")
check("what is not installed cannot be removed", p.state() == "failed" and job.over.is_set())

w = Path(tempfile.mkdtemp(prefix="apkbox-queue-"))
(w / "text.apk").write_text("hello")
with zipfile.ZipFile(w / "bundle.aab", "w") as z:
    z.writestr("base/manifest/AndroidManifest.xml", "x")
with zipfile.ZipFile(w / "two.xapk", "w") as z:
    z.write(V1, "../../evil.apk")
    z.write(V2, "standalones/x.apk")
    z.writestr("manifest.json", "{}")
with zipfile.ZipFile(w / "photos.zip", "w") as z:
    z.writestr("a.jpg", "x")
with zipfile.ZipFile(w / "broken.apk", "w") as z:
    z.writestr("AndroidManifest.xml", os.urandom(300))
found = it.sort_out([w / "text.apk", w / "bundle.aab", w / "photos.zip", w / "broken.apk"], w / "a")
check("what is not an app says so", len(found) == 4 and all("problem" in a for a in found) and "bundletool" in str(found[1]["problem"]))
found = it.sort_out([w / "two.xapk"], w / "b")
check("a zip of APKs is one app, and stays in its folder", len(found) == 1 and found[0]["code"] == 1 and not (w.parent / "evil.apk").exists())
check("a missing file says so", "problem" in it.sort_out([w / "none.apk"], w / "c")[0])
p = Phone()
job = p.it.offer([V1, w / "text.apk"], ask=False)
check("one bad file does not stop the others", until(lambda: p.state() == "failed") and p.apps and [bool(a["problem"]) for a in p.it.view()["apps"]].count(True) == 1)
p.it.leave()
first = p.it.offer([V2], ask=False)
until(lambda: first.state in ("done", "failed"))
second = p.it.offer([V2])
check("a finished sheet makes way for the next", first.state != "done" or until(lambda: p.it.view()["id"] == second.id))
p.it.leave()
print("done" if not wrong else f"{wrong} failed")
sys.exit(bool(wrong))
