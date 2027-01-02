#!/usr/bin/env python3
"""Runs Android's own tests of its runtime on ours:  runtests.py SOURCE OUT RUN [--mode int|nterp|jit] [--fresh] [--smali PROGRAM] [NAME...]

SOURCE has Android's source, OUT what build.py and corelib.py made, RUN the folders that stand for a phone's. Each test is built once with
Android's own script, by the tools of the Android SDK. NAME is the beginning of a test's name. What a test printed is in OUT/tests."""
import argparse, concurrent.futures, json, os, re, shlex, shutil, signal, stat, subprocess, sys, tempfile, threading, time, traceback, zipfile
from importlib.machinery import SourceFileLoader
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from blueprint import Blueprint

parser = argparse.ArgumentParser()
parser.add_argument("source", type=Path)
parser.add_argument("out", type=Path)
parser.add_argument("run", type=Path)
parser.add_argument("--mode", default="nterp", choices=["int", "nterp", "jit", "aot"], help="aot: the core and each test are compiled before they run")
parser.add_argument("--fresh", action="store_true")
parser.add_argument("--jobs", type=int, default=max(2, os.cpu_count() - 2))
parser.add_argument("--seconds", type=int, default=150)  # some tests wait a minute for the runtime to give up
parser.add_argument("--smali", type=Path, help="the assembler, built from Android's external/google-smali")
parser.add_argument("names", nargs="*")
given = parser.parse_args()
TESTS, OUT, RUN = (given.source / "art/test").resolve(), given.out.resolve(), given.run.resolve()
BUILT, TOOLS, JAVA = OUT / "tests/built", OUT / "tests/tools", OUT / "java"
SDK = Path(os.environ.get("ANDROID_HOME", Path.home() / "Library/Android/sdk"))
MODES = {"int": ["-Xint"], "nterp": ["-Xusejit:false"], "jit": ["-Xusejit:true"], "aot": ["-Xusejit:false"]}
BOOT = [JAVA / f"{n}.jar" for n in ("core-oj", "core-libart", "okhttp", "core-icu4j")]

D8 = '''#!/bin/bash
a=(); for x in "$@"; do [ "$x" = --verbose-synthetic-names ] || a+=("$x"); done  # newer than the SDK's d8
exec {}/d8 "${{a[@]}}"
'''

ZIP = '''#!/usr/bin/env python3
# Android's soong_zip, as far as its tests need it
import os, sys, zipfile
to, root, how, args = None, ".", zipfile.ZIP_DEFLATED, sys.argv[1:]
files, junk = [], False
while args:
    a = args.pop(0)
    if a == "-o": to = args.pop(0)
    elif a == "-C": root = args.pop(0)
    elif a == "-L": how = zipfile.ZIP_STORED if args.pop(0) == "0" else how
    elif a == "-f": files.append((args.pop(0), None if junk else root))
    elif a == "-D":
        top = args.pop(0)
        files += [(os.path.join(d, f), root) for d, _, fs in os.walk(top) for f in fs]
    elif a == "-j": junk = True
    elif a in ("--jar", "-jar"): pass
    else: sys.exit("soong_zip: " + a)
with zipfile.ZipFile(to, "w", how) as z:
    for f, r in files:
        z.write(f, os.path.basename(f) if r is None else os.path.relpath(f, r))
'''

IMAGE, AOT = RUN / "system/framework/art-tests", given.mode == "aot"  # where only a phone's own compiled code may be
DEX2OAT = [OUT / "dex2oat", "--runtime-arg", "-Xms64m", "--runtime-arg", "-Xmx512m", f"--android-root={RUN / 'system'}", "--instruction-set=arm64",
           "--instruction-set-variant=cortex-a76", "--no-watch-dog"]


def core_image():
    """Compile Android's core into machine code."""
    shutil.rmtree(IMAGE, ignore_errors=True)
    (IMAGE / "arm64").mkdir(parents=True)
    environment = {**os.environ, "ANDROID_ROOT": str(RUN / "system"), "ANDROID_DATA": str(RUN / "data"), "ANDROID_ART_ROOT": str(RUN / "art"),
                   "ANDROID_I18N_ROOT": str(RUN / "i18n"), "ANDROID_TZDATA_ROOT": str(RUN / "tzdata")}
    subprocess.run([*DEX2OAT, *(f"--dex-{what}={jar}" for jar in BOOT for what in ("file", "location")), f"--image={IMAGE}/arm64/boot.art",
                    f"--oat-file={IMAGE}/arm64/boot.oat", "--base=0x7070000000", "--compiler-filter=speed"], env=environment, check=True, capture_output=True)


def tool(name, text):
    path = TOOLS / name
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)
    path.chmod(0o755)
    return path


def java_home():
    return subprocess.run(["/usr/libexec/java_home", "-v", "21"], capture_output=True, text=True, check=True).stdout.strip()


def system_modules(classes):
    """What javac --system takes in place of the JDK's own classes: Android's, as the module java.base, packed as Android's build does."""
    jdk = Path(java_home())
    stubs = Blueprint(given.source / "libcore/openjdk_java_files.bp")
    with tempfile.TemporaryDirectory() as made:
        made = Path(made)
        jar = made / "core.jar"
        shutil.copy(classes, jar)
        # What javac writes calls to and Android has no code for, as d8 takes them away again.
        with zipfile.ZipFile(jar) as z:
            have = set(z.namelist())
        lambdas = (stubs.dir / "ojluni/src/lambda/java").resolve()
        sources = {(stubs.dir / f).resolve() for n in ("openjdk_lambda_stub_files", "openjdk_lambda_duplicate_stub_files") for f in stubs.sources(n)}
        sources = [f for f in sources if str(f.relative_to(lambdas).with_suffix(".class")) not in have and f.stem != "EnumDesc"]
        # (As Java 8, the last that takes such classes from the class path.)
        subprocess.run([jdk / "bin/javac", "-nowarn", "-proc:none", "-XDstringConcat=inline", "-source", "8", "-target", "8", "-bootclasspath", jar,
                        "-d", made / "stubs", *sorted(sources)], check=True, capture_output=True)
        with zipfile.ZipFile(jar, "a") as z:
            for c in sorted((made / "stubs").rglob("*.class")):
                if str(c.relative_to(made / "stubs")) not in have:
                    z.write(c, c.relative_to(made / "stubs"))
            packages = sorted({n.rpartition("/")[0].replace("/", ".") for n in z.namelist() if n.endswith(".class") and "/" in n})
        # Android's build exports every package, so that a test may name any of them.
        (made / "module-info.java").write_text("module java.base {\n" + "".join(f"  exports {p};\n" for p in packages) + "}\n")
        subprocess.run([jdk / "bin/javac", "--system=none", f"--patch-module=java.base={jar}", "-d", made / "info", made / "module-info.java"],
                       check=True, capture_output=True)
        with zipfile.ZipFile(jar, "a") as z:
            z.write(made / "info/module-info.class", "module-info.class")
        version = subprocess.run([jdk / "bin/jlink", "--version"], capture_output=True, text=True, check=True).stdout.strip()
        subprocess.run([jdk / "bin/jmod", "create", "--module-version", version, "--target-platform", "linux-aarch64", "--class-path", jar,
                        made / "java.base.jmod"], check=True)
        subprocess.run([jdk / "bin/jlink", "--module-path", made / "java.base.jmod", "--add-modules", "java.base", "--output", made / "system",
                        "--disable-plugin", "system-modules"], check=True)
        shutil.copy(jdk / "lib/jrt-fs.jar", made / "system/lib")
        with zipfile.ZipFile(JAVA / "system.zip", "w") as z:
            for f in ("release", "lib/modules", "lib/jrt-fs.jar"):
                z.write(made / "system" / f, f)


def host_folders():
    """Android's build puts libraries in lib64 and programs in bin next to it, and tests find one from the other."""
    host = OUT / "tests/host"
    host.mkdir(parents=True, exist_ok=True)
    for name, to in (("lib64", OUT), ("bin/hprof-conv", OUT / "hprof-conv")):
        path = host / name
        path.parent.mkdir(exist_ok=True)
        if not path.is_symlink():
            try:
                path.symlink_to(to)
            except FileExistsError:  # another test's thread was quicker
                pass
    return host / "lib64"


def builder():
    """Android's script and what it is to use."""
    sys.path.insert(0, str(TESTS))
    module = SourceFileLoader("run_test_build", str(TESTS / "run_test_build.py")).load_module()
    os.environ["JAVA_HOME"] = java_home()
    tools = sorted((SDK / "build-tools").iterdir(), key=lambda p: [int(n) for n in re.findall(r"\d+", p.name)])[-1]
    classes = JAVA / "all.classes.jar"
    if not classes.exists() or any((JAVA / f"{b.stem}.classes.jar").stat().st_mtime > classes.stat().st_mtime for b in BOOT):
        with zipfile.ZipFile(classes, "w") as z:
            have = set()
            for b in BOOT:
                with zipfile.ZipFile(JAVA / f"{b.stem}.classes.jar") as part:
                    for n in part.namelist():
                        if n not in have and not n.endswith("/"):
                            have.add(n)
                            z.writestr(n, part.read(n))
    if not (JAVA / "system.zip").exists() or (JAVA / "system.zip").stat().st_mtime < classes.stat().st_mtime:
        system_modules(classes)
    missing = "#!/bin/sh\necho \"no such tool here: $0\"; exit 1\n"
    args = argparse.Namespace(bootclasspath=classes, systemmodule=JAVA / "system.zip", mode="host", d8=tool("d8", D8.format(tools)), smali=given.smali.resolve() if given.smali else tool("smali", missing),
                              jasmin=tool("jasmin", missing), rewrapper=TOOLS / "none", soong_zip=tool("soong_zip", ZIP), zipalign=tools / "zipalign",
                              hiddenapi=OUT / "hiddenapi")
    return lambda folder: module.BuildTestContext(args, given.source.resolve(), folder).build()


def build(name, make):
    to, done, files = BUILT / name, BUILT / name / ".built", BUILT / name / ".files"
    if done.exists() and not done.read_text() and files.exists():
        have = set(files.read_text().split("\n"))
        for left in to.iterdir():  # what an earlier run wrote is not there for the next
            if left.name not in have | {".built", ".files"}:
                shutil.rmtree(left) if left.is_dir() and not left.is_symlink() else left.unlink()
        return ""  # what could not be built is tried again
    shutil.rmtree(to, ignore_errors=True)
    shutil.copytree(TESTS / name, to)
    try:
        make(to)
        said = ""
    except BaseException as e:
        said = str(e) or traceback.format_exc()
    done.write_text(said)
    files.write_text("\n".join(p.name for p in to.iterdir()))
    return said


class Args:
    """What a test's run.py asks about, and may add to."""
    def __init__(self, folder):
        self.stdout_file, self.stderr_file = str(folder / "stdout.txt"), str(folder / "stderr.txt")
        self.testlib, self.test_args, self.runtime_option, self.android_runtime_option, self.Xcompiler_option = ["arttest"], [], [], [], []
        self.jvm, self.host, self.is64, self.O, self.prebuild, self.relocate, self.image, self.app_image = False, True, True, True, AOT, False, AOT, AOT
        self.interpreter, self.switch_interpreter, self.jit, self.optimize, self.verify = given.mode == "nterp", given.mode == "int", given.mode == "jit", True, True
        self.main, self.android_log_tags, self.expected_exit_code, self.jvmti, self.secondary = "Main", "*:i", 0, False, False

    def __getattr__(self, name):
        return False


class Context:
    def __init__(self, name, folder):
        self.name, self.folder, self.failed = name, folder, None
        self.expected_stdout, self.expected_stderr = folder / "expected-stdout.txt", folder / "expected-stderr.txt"
        self.environment = {**os.environ, "ANDROID_ROOT": str(RUN / "system"), "ANDROID_DATA": str(folder / "data"), "ANDROID_ART_ROOT": str(RUN / "art"),
                            "ANDROID_I18N_ROOT": str(RUN / "i18n"), "ANDROID_TZDATA_ROOT": str(RUN / "tzdata"), "TMPDIR": str(folder / "tmp"),
                            "DEX_LOCATION": str(folder), "TEST_NAME": name, "BOOTCLASSPATH": ":".join(map(str, BOOT)),
                            "DEX2OATBOOTCLASSPATH": ":".join(map(str, BOOT)), "LANG": "en_US.UTF-8", "ANDROID_LOG_TAGS": "*:i", "PATH": f"{TOOLS}/bin:{os.environ['PATH']}", "ICU_DATA": "", "ANDROID_HOST_OUT": str(OUT)}
        self.env = argparse.Namespace(**{k: v for k, v in self.environment.items() if k.isidentifier()})

    def export(self, **more):
        self.environment.update(more)

    def echo(self, text):
        with open(self.folder / "stdout.txt", "a") as f:
            f.write(str(text) + "\n")

    def run(self, command, check=True, expected_exit_code=0):
        done = subprocess.run(["/bin/bash", "-c", command], cwd=self.folder, env=self.environment, capture_output=True, text=True)
        if check and done.returncode != expected_exit_code and not self.failed:
            self.failed = f"exit {done.returncode}: {command}\n{done.stderr}"

    def compile(self, now, boot):
        """What Android's test runner does before a test with --prebuild."""
        at = self.folder
        (at / "oat/arm64").mkdir(parents=True, exist_ok=True)
        for name in (self.name, f"{self.name}-ex"):
            second = name != self.name
            if not (at / f"{name}.jar").exists() or second and now.secondary_compilation is False and "secondary_compilation" in vars(now):
                continue
            more = [w for o in now.Xcompiler_option for w in shlex.split(o)]
            if now.profile:
                self.run(f"{OUT}/profman --apk={at}/{name}.jar --dex-location={at}/{name}.jar --create-profile-from={at}/profile --reference-profile-file={at}/{name}.prof")
                more += [f"--profile-file={at}/{name}.prof"]
            if second:
                context = now.secondary_class_loader_context or (f"PCL[{at}/{self.name}.jar]" if now.secondary else f"PCL[];PCL[{at}/{self.name}.jar]")
                more += [f"--class-loader-context={context}"]
            if now.app_image and (not second or vars(now).get("secondary_app_image", True)):
                more += [f"--app-image-file={at}/oat/arm64/{name}.art", "--resolve-startup-const-strings=true"]
            image = f"{IMAGE}/boot.art" if now.image else "/system/non-existent/boot.art"
            command = [*DEX2OAT, "--runtime-arg", f"-Xbootclasspath:{boot}", "--runtime-arg", f"-Xbootclasspath-locations:{boot}", "--runtime-arg", "-Xnorelocate",
                       f"--boot-image={image}", f"--dex-file={at}/{name}.jar", f"--oat-file={at}/oat/arm64/{name}.odex", "--generate-mini-debug-info", "--compile-art-test", *more]
            self.run(shlex.join(map(str, command)))
            if now.vdex and not second:
                self.run(shlex.join(map(str, [*command, f"--compiler-filter={now.vdex_filter}", f"--input-vdex={at}/oat/arm64/{name}.vdex"])) if now.vdex_filter
                         else f"rm {at}/oat/arm64/{name}.odex")

    def default_run(self, args, **more):
        now = Args(self.folder)
        now.__dict__.update({k: list(v) if isinstance(v, list) else v for k, v in vars(args).items()})
        for k, v in more.items():
            now.__dict__[k] = getattr(now, k) + v if isinstance(getattr(now, k), list) and isinstance(v, list) else v
        boot = BOOT + ([self.folder / f"{self.name}-bcpex.jar"] if (self.folder / f"{self.name}-bcpex.jar").exists() else [])
        boot = ":".join(map(str, boot))
        path = f"{self.folder}/{self.name}.jar" + (f":{self.folder}/{self.name}-ex.jar" if now.secondary else "")
        path += f":{self.folder}/{self.name}-aotex.jar" if (self.folder / f"{self.name}-aotex.jar").exists() else ""
        flags, last = list(MODES[given.mode]) + [w for o in ["--compile-art-test", *now.Xcompiler_option] for p in shlex.split(o) for w in ("-Xcompiler-option", p)], []
        if now.jit and "-Xusejit:false" in flags:  # a test may ask for the compiler whatever the way of running
            flags[flags.index("-Xusejit:false")] = "-Xusejit:true"
        if now.jvmti:
            flags += [f"-Xplugin:libopenjdkjvmti.so", f"-agentpath:libtiagent.so={self.name},art"]
            last = ["tiagent"]
        for left in ("oat", "dalvik-cache"):  # Android's runner starts each run of a test without what the last one compiled
            shutil.rmtree(self.folder / left, ignore_errors=True)
        if now.prebuild and AOT:
            self.compile(now, boot)
        command = [OUT / "dalvikvm", f"-Xbootclasspath:{boot}", f"-Xbootclasspath-locations:{boot}",
                   f"-Ximage:{IMAGE}/boot.art" if now.image else "-Ximage:/system/non-existent/boot.art",
                   "-Xnoimage-dex2oat", *(["-Xzygote"] if vars(now).get("zygote") else []), "-Xrelocate" if now.relocate else "-Xnorelocate", "-XjdwpProvider:none", "-Xjnigreflimit:512", "-Xcheck:jni", f"-Djava.library.path={host_folders()}",
                   *flags, *(w.replace("${DEX_LOCATION}", str(self.folder)) for o in now.runtime_option + now.android_runtime_option for w in shlex.split(str(o))), "-cp", path, now.main, *now.testlib, *now.test_args,
                   *([f"{host_folders()}/"] if now.add_libdir_argument else []), *last]
        command = [w for c in command for w in (shlex.split(str(c)) if c in now.test_args else [str(c).strip("'\"")])]
        (self.folder / "command.txt").write_text("\n".join(command))
        with open(self.folder / "stdout.txt", "ab") as out, open(self.folder / "stderr.txt", "ab") as err:
            process = subprocess.Popen(command, cwd=self.folder, env={**self.environment, "ANDROID_LOG_TAGS": now.android_log_tags}, stdout=out, stderr=err,
                                       stdin=subprocess.DEVNULL, start_new_session=True)
            try:
                code = process.wait(given.seconds)
            except subprocess.TimeoutExpired:
                process.send_signal(signal.SIGABRT)
                time.sleep(1)
                code = "none: it took too long"
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except (ProcessLookupError, PermissionError):
                pass
            process.wait()
        if code != now.expected_exit_code and not self.failed:
            self.failed = f"exit {code}"


def one(name, make):
    said = build(name, make)
    if said:
        return "unbuilt", said
    if not (BUILT / name / f"{name}.jar").exists():
        return "skipped", "it is not for this kind of machine"
    folder = BUILT / name
    for f in ("stdout.txt", "stderr.txt"):
        (folder / f).write_text("")
    shutil.rmtree(folder / "oat", ignore_errors=True)
    for f in ("data", "tmp"):
        shutil.rmtree(folder / f, ignore_errors=True)
        (folder / f).mkdir()
    context, args = Context(name, folder), Args(folder)
    tool("bin/sed", "#!/bin/bash\n[ \"$1\" = -i ] && { shift; exec /usr/bin/sed -i '' \"$@\"; }\nexec /usr/bin/sed \"$@\"\n") if not (TOOLS / "bin/sed").exists() else None
    try:
        if (folder / "run.py").exists():
            SourceFileLoader("run_" + name, str(folder / "run.py")).load_module().run(context, args)
        else:
            context.default_run(args)
    except Exception:
        return "unbuilt", "run.py: " + traceback.format_exc()
    got, want = (folder / "stdout.txt").read_bytes(), Path(context.expected_stdout).read_bytes()
    if context.failed:
        return "failed", context.failed
    return ("passed", "") if got == want else ("failed", "it printed something else")


VARIANT = {"host", "64", "ndebuggable", "no-relocate", "no-jvmti", "cms", "picimage"} | {"aot": {"optimizing", "prebuild"}, "jit": {"jit", "no-prebuild", "no-image"}}.get(
    given.mode, {"interpreter", "no-prebuild", "no-image"})


def not_here():
    """The tests that Android's own list expects to fail this way, each with Android's reason."""
    found = {}
    for entry in json.loads((TESTS / "knownfailures.json").read_text()):
        ways = [set(way.replace(" ", "").split("&")) for way in entry.get("variant", "").split("|")]
        if entry.get("env_vars") or entry.get("zipapex") or not any(way <= VARIANT or way == {""} for way in ways):
            continue
        why = entry.get("description") or entry.get("bug") or ""
        for name in [entry["tests"]] if isinstance(entry.get("tests"), str) else entry.get("tests", []):
            found[name] = "on Android's list of expected failures: " + (" ".join(why) if isinstance(why, list) else why)
        patterns = entry.get("test_patterns", [])
        for test in TESTS.iterdir() if patterns else ():
            if any(re.fullmatch(p, test.name) for p in patterns):
                found[test.name] = "on Android's list of expected failures: " + (" ".join(why) if isinstance(why, list) else why)
    return {**found, **{name: "not here: " + why for name, (modes, why) in OURS.items() if given.mode in modes}}


ALL = ("int", "nterp", "jit", "aot")
NEWER = "the SDK's d8 is newer than the test and reads Collections.EMPTY_LIST where the source calls emptyList()"
OURS = {    # tests that cannot pass on a Mac or with these tools, looked into one by one
    "137-cfi": (("aot",), "unwinds the stack of another process, which the test supports only on Linux"),
    "938-load-transform-bcp": (("aot",), "wants a class that nobody has loaded, but the boot image has all of them"),
    "988-method-trace": (ALL, NEWER), "2246-trace-stream": (ALL, NEWER), "2246-trace-v2": (ALL, NEWER), "2263-method-trace-jit": (ALL, NEWER),
    "2045-uffd-kernelfault": (ALL, "tests Linux's userfaultfd"),
    "2230-profile-save-hotness": (("int",), "asks for the compiler, and this mode is without"),
    "2392-virtual-thread-pinning-jni": (ALL, "tests virtual threads, which Android 17 comes with turned off"),
}


def main():
    sys.dont_write_bytecode = True
    if given.fresh:
        shutil.rmtree(BUILT, ignore_errors=True)
    names = sorted(p.name for p in TESTS.iterdir() if re.match(r"\d+-", p.name))
    names = [n for n in names if not given.names or any(n.startswith(g) for g in given.names)]
    make, results, began, known = builder(), {}, time.time(), not_here()
    if AOT:
        core_image()
    with concurrent.futures.ThreadPoolExecutor(given.jobs) as pool:
        for name, (how, why) in zip(names, pool.map(lambda n: ("expected", known[n]) if n in known else one(n, make), names)):
            results[name] = how, why
    record = OUT / f"tests/{given.mode}.json"
    before = json.loads(record.read_text()) if record.exists() else {}
    record.write_text(json.dumps({**before, **results}, indent=1))
    for how in ("failed", "unbuilt", "skipped", "expected"):
        some = [n for n in names if results[n][0] == how]
        if some:
            print(f"--- {how}: {len(some)}")
            for n in some[:400 if how == "failed" else 25]:
                print(f"{n}: {results[n][1].strip().splitlines()[0][:150] if how != 'skipped' else ''}")
    counts = {how: sum(r[0] == how for r in results.values()) for how in ("passed", "failed", "unbuilt", "skipped", "expected")}
    print(f"{given.mode}: {counts}, {time.time() - began:.0f} s")
    return 1 if counts["failed"] else 0


if __name__ == "__main__":
    sys.exit(main())
