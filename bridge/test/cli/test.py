"""Checks of check.py and names.py: test.py FOLDER, which run.sh makes."""
import contextlib, importlib.machinery, importlib.util, io, os, sys
from pathlib import Path

import check, names

B, failed = Path(sys.argv[1]), 0
OLD, NEW, BRIDGE = B / "old", B / "new", B / "bridge"


def same(about, got, wanted):
    global failed
    failed += got != wanted
    print("ok   " if got == wanted else "FAIL ", about, "" if got == wanted else f"\n        expected {wanted!r}\n        got      {got!r}")


def says(*args):
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        code = check.main(list(args))
    return code, out.getvalue()


old = names.classes_of(OLD)
saved = names.names(old, BRIDGE)
same("the names that the source uses, also from a parent class and in what a method returns", saved, [
    "com.droidsim.Bars", "com.droidsim.Bars shown Z", "com.droidsim.Base current ()Ljava/lang/Object;", "com.droidsim.Found label Ljava/lang/String;",
    "com.droidsim.Tasks", "com.droidsim.Tasks count I", "com.droidsim.Tasks find ()Lcom/droidsim/Found;", "com.droidsim.Tasks start (Ljava/lang/String;I)V"])
same("the same version lacks nothing", names.changes(old, OLD, saved, BRIDGE), [])
(NEW / "host/bin/apksim_engine").unlink()
same("another version: each change once, and nothing else", names.changes(names.classes_of(NEW), NEW, saved, BRIDGE), [
    "the file host/bin/apksim_engine is gone",
    "com.droidsim.Bars is gone  (used in Uses.java)",
    "com.droidsim.Found.label is gone  (used in Uses.java)",
    "com.droidsim.Tasks.count has changed: it was I and is J  (used in Uses.java)",
    "com.droidsim.Tasks.start has changed: it was (Ljava/lang/String;I)V and is (Ljava/lang/String;)V or (Ljava/lang/String;J)V  (used in Uses.java)"])
try:
    names.Dex(b"dex\n041\0" + bytes(200))
    same("a new format is not taken for a good one", "read", "refused")
except ValueError as e:
    same("a new format is not taken for a good one", "new format" in str(e), True)

# Google's server, with this version and then with a newer one
check.URL, known = (B / "server").as_uri() + "/", check.tested()
(B / "server").mkdir()
os.environ["ANDROID_USER_HOME"] = str(B / "nothing installed")
sys.stdin = open(os.devnull)
(B / "server/METADATA").write_text(f"version={known}\ntimestamp=1\n")
same("no new version", says()[0], 0)
(B / "server/METADATA").write_text("version=99.1.2\ntimestamp=1\n")
code, said = says()
same("a new version, with nobody to ask: it says so and downloads nothing", (code, "99.1.2" in said and known in said), (1, True))
(B / "server/android-cli").write_text("#!/bin/sh\necho 99.1.2\n")
check.download(B / "home")
same("a downloaded version runs from the folder of the copy", check.cli(B / "home", "--version"), "99.1.2")
(B / "server/METADATA").write_text("<html>moved</html>")
same("an answer without a version is not taken for a good one", says()[0], 2)
(B / "server/METADATA").unlink()
same("nor is no answer", says()[0], 2)
same("nor is a Mac without the CLI", says("installed")[0], 2)

# capdroid doctor
loader = importlib.machinery.SourceFileLoader("capdroid", str(check.ROOT / "capdroid"))
capdroid = importlib.util.module_from_spec(importlib.util.spec_from_loader("capdroid", loader))
loader.exec_module(capdroid)
capdroid.TESTED_CLI = "1.1.900"
for version, word in (("1.1.900", "which CapDroid was tested with"), ("1.1.1000", "NEWER"), ("1.0.9999", "older"), ("2.0", "NEWER"), ("what?", "unknown")):
    same(f"doctor, with {version}", word in capdroid.about_version(version + "\n"), True)
sys.exit(bool(failed))
