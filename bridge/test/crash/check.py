"""What is said about a crash: check.py FOLDER ROOT"""
import importlib.machinery, importlib.util, json, os, re, signal, subprocess, sys, time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

B, ROOT = Path(sys.argv[1]), Path(sys.argv[2]).resolve()
loader = importlib.machinery.SourceFileLoader("capdroid", str(ROOT / "capdroid"))
capdroid = importlib.util.module_from_spec(importlib.util.spec_from_loader("capdroid", loader))
loader.exec_module(capdroid)

FIRST = "droidsim: dev.apkbox.home: profile capdroid: 720x1600 @280dpi (411x914 dp), en-US, light, API 37"
HEAD = "12-26 08:48:58.300 55614 1321497 "
LOGS = {    # what a log says, and what CapDroid is to say about it
    "macOS could not load it": ([FIRST, "dyld[7]: Library not loaded: @rpath/libart.dylib", "  Referenced from: <1> /x/apksim_engine",
                                 "  Reason: tried: '/x/libart.dylib' (no such file)"],
                                "Library not loaded: @rpath/libart.dylib Reason: tried: '/x/libart.dylib' (no such file)"),
    "Android ended it": ([FIRST, HEAD + "I apksim_engine: heap.cc:455 Using a GC.", HEAD + "F apksim_engine: heap.cc:9 No room for the heap",
                          "Fatal signal 6 (SIGABRT), code 0 in tid 1 (), pid 7"], "apksim_engine: heap.cc:9 No room for the heap"),
    "C++ ended it": ([FIRST, "libc++abi: terminating due to uncaught exception"], "libc++abi: terminating due to uncaught exception"),
    "a bad address": ([FIRST, "Fatal signal 11 (SIGSEGV), code 2, fault addr 0x0 in tid 1 (), pid 7", "  #00 0x1 /usr/lib/system/a.dylib+0x1 wait",
                       "  #01 0x2 /x/host/lib64/libhwui.dylib+0x2 draw", "DROIDSIM-RUN exit status=1"], "SIGSEGV in draw (libhwui.dylib)"),
    "a bad address, as Android tells it": ([FIRST, "Fatal signal 11 (SIGSEGV), code 2 (SEGV_ACCERR) fault addr 0x0", "Backtrace:",
                                            "\t#0 0x1 (_ZN3art15DumpNativeStackEv in /x y/libart.dylib)", "\t#1 0x2 (_sigtramp in /usr/lib/system/p.dylib)",
                                            "\t#2 0x3 (_ZN8droidsim9presenter17runMainThreadLoopEv in /x y/apksim_engine)"],
                                           "SIGSEGV in droidsim::presenter::runMainThreadLoop (apksim_engine)"),
    "an app's own error": ([FIRST, HEAD + "E AndroidRuntime: FATAL EXCEPTION: main", HEAD + "E AndroidRuntime: java.lang.IllegalStateException: no"],
                           "java.lang.IllegalStateException: no"),
    "apksim's own error": ([FIRST, "droidsim: no display"], "no display"),
    "no reason": ([FIRST, HEAD + "I apksim_engine: heap.cc:455 Using a GC."], "apksim_engine: heap.cc:455 Using a GC."),
    "only the first line": ([FIRST], ""),
}
failed = 0


def check(good, what, note=""):
    global failed
    failed += not good
    print("ok   " if good else "FAIL ", what, "" if good else f"\n        {note}", flush=True)


for name, (lines, wanted) in LOGS.items():
    (B / "log").write_text("\n".join(lines))
    got = capdroid.failure_reason(B / "log")
    check(got == wanted, f"log: {name}", repr(got))
for code, wanted in ((134, "crashed (SIGABRT)"), (-6, "crashed (SIGABRT)"), (1, "crashed"), (124, "timed out"), (77, "exit 77")):
    check(capdroid.outcome(code) == wanted, f"exit {code}: {wanted}", capdroid.outcome(code))


def crash(kind):
    """Sends the signal as soon as the log has the words, and returns how the phone ended and what it said."""
    name, words = kind
    home = B / f"{name}{len(words)}"
    (home / ".apkbox").mkdir(parents=True)
    (home / ".android").symlink_to(Path.home() / ".android")
    (home / ".apkbox/config.json").write_text(json.dumps({"microg": False, "browser": False, "gallery": False, "camera": "off", "volume": 0}))
    env = {k: v for k, v in os.environ.items() if not k.startswith(("APKBOX_", "DROIDSIM_"))}
    env.update(HOME=str(home), CFFIXED_USER_HOME=str(home), ANDROID_ADB_SERVER_PORT="1")
    phone = subprocess.Popen([sys.executable, "-B", str(ROOT / "capdroid"), "home", "--headless"], env=env, stdin=subprocess.DEVNULL,
                             stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    log, end = home / ".apkbox/home/launcher.log", time.monotonic() + 40
    while time.monotonic() < end and phone.poll() is None:
        text = log.read_text(errors="replace") if log.exists() else ""
        if words in text and (pid := re.search(r"^\d\d-\d\d \S+ +(\d+) ", text, re.M)):
            os.kill(int(pid.group(1)), getattr(signal, name))
            break
        time.sleep(0.02)
    try:
        return kind, phone.communicate(timeout=30)[0]
    except subprocess.TimeoutExpired:
        phone.terminate()
        return kind, "it did not end: " + phone.communicate()[0]


LATE = "Typeface"
KINDS = [("SIGABRT", "parsed_options"), ("SIGABRT", "heap.cc"), ("SIGABRT", LATE), ("SIGSEGV", LATE)]
# A signal from outside can come anywhere: while macOS loads a library (dyld), and in Java code too, where the runtime takes a bad address for its own mistake
WHERE = r" in \S+ \((lib[\w.+]+|dalvikvm|dyld)\)$| in Java code$|Check failed: "
with ThreadPoolExecutor(len(KINDS)) as pool:
    for (name, words), said in pool.map(crash, KINDS):
        last = said.strip().splitlines()[-1] if said.strip() else ""
        what = f"phone: {name} at {words}"
        check(last.startswith("capdroid: home screen crashed") and re.search(WHERE, last) and "profile" not in last, f"{what}: {last[10:]}", said[-1500:])
        check("macOS " in said and FIRST[:40] in said and "/Users/" not in said, f"{what}: the log is told, without the home folder", said[:1500])
sys.exit(bool(failed))
