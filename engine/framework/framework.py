#!/usr/bin/env python3
"""Builds Android's Java framework from public source, as dex files:

    out/java/framework.jar           framework-minus-apex and ext (also framework.classes.jar)
    out/java/framework-modules.jar   what the Mainline modules add to the boot classpath
    out/java/framework-res.apk       the system's resources, which also give android.R and com.android.internal.R

    framework.py [SOURCE OUT]        after art/corelib.py; needs a JDK 21 (JAVA_HOME) and the Android SDK (ANDROID_HOME)"""
import hashlib, os, re, shutil, subprocess, sys, zipfile
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import generate, hal, protoc, stubs
from collect import Sources
from soong import Tree

ART = HERE.parent / "build"
SRC, OUT = (Path(a).resolve() for a in sys.argv[1:3]) if len(sys.argv) > 2 else (ART / "src", ART / "out")
JAVA = OUT / "java"
WORK = JAVA / "framework"
GEN = WORK / "gen"
SDK = Path(os.environ.get("ANDROID_HOME") or Path.home() / "Library/Android/sdk")
HOME = Path(os.environ.get("JAVA_HOME") or subprocess.run(["/usr/libexec/java_home", "-v", "21"], capture_output=True, text=True).stdout.strip())
BUILD_TOOLS = max((SDK / "build-tools").iterdir(), key=lambda p: [int(n) for n in re.findall(r"\d+", p.name)])

FRAMEWORK = ["framework-minus-apex", "framework-graphics", "ext"]
MODULES = """conscrypt framework-connectivity framework-connectivity-t framework-tethering framework-statsd framework-permission
    framework-permission-s framework-media updatable-media framework-mediaprovider framework-wifi framework-bluetooth framework-appsearch
    framework-sdkextensions framework-configinfrastructure framework-platformtelephony framework-telecom framework-location
    framework-virtualization framework-nfc framework-uwb framework-ranging framework-profiling framework-scheduling
    framework-ondeviceintelligence framework-healthfitness framework-ondevicepersonalization framework-adservices framework-sdksandbox
    framework-pdf framework-pdf-v framework-photopicker framework-crashrecovery framework-conscrypt-nsc android.net.ipsec.ike
    framework-anomaly-detector framework-annotations-lib framework-connectivity-b framework-ondeviceintelligence-platform net-utils-device-common-struct net-utils-device-common-bpf""".split()


def run(command, log=None, **kwargs):
    done = subprocess.run([str(c) for c in command], capture_output=True, text=True, **kwargs)
    if log:
        (WORK / log).write_text(done.stdout + done.stderr)
    if done.returncode:
        raise SystemExit(f"framework.py: {Path(str(command[0])).name} failed: " + (f"see {WORK / log}" if log else (done.stdout + done.stderr)[:3000]))
    return done.stdout


KEPT = ("aidl", "aidl.stamp", "proto", "proto.stamp")


def unchanged(kind, inputs):
    """True when GEN/kind was made from the same files and arguments; otherwise empties it."""
    stamp = GEN / f"{kind}.stamp"
    state = hashlib.sha256("\n".join(sorted(f"{f} {f.stat().st_mtime_ns} {extra}" for f, extra in inputs)).encode()).hexdigest()
    if stamp.exists() and stamp.read_text() == state:
        return True
    stamp.unlink(missing_ok=True)
    shutil.rmtree(GEN / kind, ignore_errors=True)
    (GEN / kind).mkdir()
    return False


def stamp(kind, inputs):
    state = hashlib.sha256("\n".join(sorted(f"{f} {f.stat().st_mtime_ns} {extra}" for f, extra in inputs)).encode()).hexdigest()
    (GEN / f"{kind}.stamp").write_text(state)


def write_to(folder, name, text):
    to = GEN / folder / (name.replace(".", "/") + ".java")
    to.parent.mkdir(parents=True, exist_ok=True)
    to.write_text(text)
    return to


def write(name, text):
    return write_to("java", name, text)


def package_of_text(text):
    m = re.search(r"^\s*package\s+([\w.]+)\s*;", text, re.M)
    return m[1] if m else ""


def package_of(path):
    return package_of_text(path.read_text(errors="replace"))


def aidl(sources):
    """Runs the SDK's aidl on every file, over one folder that holds each type under its package."""
    include = GEN / "aidl-include"
    named = {}
    inputs = [(f, f"{number} {args}") for number, s in enumerate(sources) for f, args in s.aidl.items()]
    if unchanged("aidl", inputs):
        for line in (GEN / "aidl" / "owners.txt").read_text().splitlines():
            number, path = line.split(" ", 1)
            sources[int(number)].java.setdefault(Path(path))
        return

    def qualified(f):
        return f"{package_of(f)}.{f.stem}"

    def version(args):
        return int(args[args.index("--version") + 1]) if "--version" in args else 1000

    for s in sources:
        for f, args in s.aidl.items():
            q = qualified(f)
            if q not in named or version(args) > version(named[q][1]):
                named[q] = (f, args, s)
    # Types that are only imported.
    rest = {}
    for f in sorted(SRC.rglob("*.aidl")):
        if "aidl_api" not in f.parts and not {"tests", "test"} & set(f.parts) and package_of(f):
            rest.setdefault(qualified(f), f)
    for q, f in {**rest, **{q: v[0] for q, v in named.items()}}.items():
        link = include / (q.replace(".", "/") + ".aidl")
        link.parent.mkdir(parents=True, exist_ok=True)
        link.symlink_to(f)

    def compile_one(item):
        q, (f, args, s) = item
        text = re.sub(r"//[^\n]*|/\*.*?\*/", "", f.read_text(errors="replace"), flags=re.S)
        if not re.search(r"\b(interface|union|enum|parcelable)\s+[\w.]+\s*(<[^>{]*>\s*)?\{", text):
            return None, None  # only names a class that is written in Java or C++
        out = GEN / "aidl" / (q.replace(".", "/") + ".java")
        done = subprocess.run([BUILD_TOOLS / "aidl", "--lang=java", "--transaction_names", "--min_sdk_version", "36", f"-I{include}", f"-p{SDK}/platforms/android-37.0/framework.aidl", *args,
                               "-o", GEN / "aidl", include / (q.replace(".", "/") + ".aidl")], capture_output=True, text=True)
        return (out, s) if done.returncode == 0 else (None, f"{f}: {done.stderr.strip()[:300]}")

    failed, owners = [], []
    with ThreadPoolExecutor(6) as pool:
        for out, owner in pool.map(compile_one, named.items()):
            if out:
                owner.java.setdefault(out)
                owners.append(f"{sources.index(owner)} {out}")
            elif owner:
                failed.append(owner)
    (WORK / "aidl.txt").write_text("\n".join(failed))
    (GEN / "aidl" / "owners.txt").write_text("\n".join(owners))
    if not failed:
        stamp("aidl", inputs)
    print(f"aidl: {len(named)} types, {len(failed)} failed (see {WORK}/aidl.txt)")


def protos(sources):
    tools = OUT / "tools"
    inputs = [(f, f"{number} {n} {kind}") for number, s in enumerate(sources) for n, (files, kind, _) in enumerate(s.proto) for f in files]
    if unchanged("proto", inputs):
        for number, s in enumerate(sources):
            s.java.update(dict.fromkeys(sorted((GEN / "proto").glob(f"{number}-*/**/*.java"))))
        return
    for number_of_source, s in enumerate(sources):
        for number, (files, kind, include) in enumerate(s.proto):
            out = GEN / "proto" / f"{number_of_source}-{number:02}"
            out.mkdir(parents=True)
            option = {"nano": "javanano", "stream": "javastream"}.get(kind)
            plugin = [f"--plugin=protoc-gen-{option}={tools}/protoc-gen-{option}", f"--{option}_out={out}"] if option else \
                     [f"--java_out={'lite:' if kind == 'lite' else ''}{out}"]
            # Files must be named as their imports name each other, so the folder that most imports start from goes first.
            imports = [i for f in files for i in re.findall(r'^import\s+(?:public\s+)?"([^"]+)"', f.read_text(), re.M)]
            roots = [*include, SRC, SRC / "external/perfetto", SRC / "frameworks/base"]
            roots.sort(key=lambda r: -sum((r / i).exists() for i in imports))
            roots.append(SRC / "external/protobuf/src")
            run([tools / "aprotoc", *[f"-I{r}" for r in dict.fromkeys(roots) if r.is_dir()], *plugin, *files])
            s.java.update(dict.fromkeys(sorted(out.rglob("*.java"))))
    stamp("proto", inputs)


def resources(values):
    """framework-res.apk, and the folder with its R.java and Manifest.java."""
    res = SRC / "frameworks/base/core/res"
    used = {n for f in res.rglob("*.xml") for n in re.findall(r'(?:android:)?featureFlag\s*=\s*"!?\s*([\w.]+)"', f.read_text(errors="replace"))}
    flags = ",".join(f"{n}:ro={'true' if values.get(n) else 'false'}" for n in sorted(used))
    run([BUILD_TOOLS / "aapt2", "compile", "--dir", res / "res", "--feature-flags", flags, "-o", WORK / "res.zip"], "aapt2.txt")
    remote = res / "remote_color_resources_res"
    run([BUILD_TOOLS / "aapt2", "compile", remote / "values/public.xml", "-o", WORK], "aapt2.txt")
    run([BUILD_TOOLS / "aapt2", "compile", remote / "values/colors.xml", "-o", WORK], "aapt2.txt")
    run([BUILD_TOOLS / "aapt2", "link", "-o", WORK / "colors.apk", "--manifest", res / "RemoteThemeColorsAndroidManifest.xml",
         WORK / "values_public.arsc.flat", WORK / "values_colors.arsc.flat"], "aapt2.txt")
    extra = WORK / "extra-res"
    (extra / "raw").mkdir(parents=True)
    (extra / "values").mkdir()
    with zipfile.ZipFile(WORK / "colors.apk") as z:
        (extra / "raw/remote_views_color_resources.arsc").write_bytes(z.read("resources.arsc"))
    shutil.copy(remote / "symbols.xml", extra / "values/symbols.xml")
    run([BUILD_TOOLS / "aapt2", "compile", "--dir", extra, "-o", WORK / "extra.zip"], "aapt2.txt")
    run([BUILD_TOOLS / "aapt2", "link", "-o", WORK / "framework-res.apk", "--manifest", res / "AndroidManifest.xml", WORK / "res.zip", "-R", WORK / "extra.zip",
         "-A", res / "assets", "--java", GEN / "res", "--private-symbols", "com.android.internal", "--no-auto-version", "--auto-add-overlay",
         "--enable-sparse-encoding", "--feature-flags", flags, "--min-sdk-version", "37", "--target-sdk-version", "37",
         "--version-code", "37", "--version-name", "17"], "aapt2.txt")
    return sorted((GEN / "res").rglob("*.java"))


def conscrypt(sources):
    tools, root = OUT / "tools", SRC / "external/conscrypt"
    made = [write("com.android.org.conscrypt.NativeConstants", run([tools / "conscrypt-constants", "com.android.org.conscrypt"])),
            write("com.android.org.conscrypt.StaticBlocklist",
                  run(["awk", "-v", "package=com.android.org.conscrypt", "-f", root / "constants/src/gen/java/generate_blocklist.awk",
                       root / "constants/src/gen/java/cert_verify_proc_blocklist.inc"]))]
    fbs = GEN / "fbs"
    run([tools / "flatc", "-o", fbs, "--java", *sorted(root.glob("platform/src/**/*.fbs"))])
    sources.java.update(dict.fromkeys(made + sorted(fbs.rglob("*.java"))))


def scan(java):
    """The names "package.Flags" (or FeatureFlags...) that the code mentions."""
    found = set()
    kinds = r"(?:Flags|FeatureFlags|FeatureFlagsImpl|FakeFeatureFlagsImpl|CustomFeatureFlags)"
    for f in java:
        text = f.read_text(errors="replace")
        if "Flags" not in text:
            continue
        found.update(re.findall(rf"\b((?:android|com)(?:\.[a-z0-9_]+)+)\.{kinds}\b", text))
        imported = {m[0] for m in re.findall(rf"^import\s+(?:static\s+)?([\w.]+)\.{kinds}\b", text, re.M)}
        if not imported and re.search(rf"(?<![\w.]){kinds}\s*\.", text):
            found.add(package_of(f))  # a class of its own package
    return found


def flag_classes(sources, have, values):
    """One set of flag classes per package that the code asks for and that no jar has yet."""
    declared = generate.aconfig_declarations(sorted(f for f in SRC.rglob("*.aconfig") if f.is_file()))
    everything = [f for s in sources for f in s.java]
    wanted = scan(everything)
    written = {package_of(f) for f in everything if f.stem == "Flags"}
    texts = [(f, t) for f in everything if "Flags" in (t := f.read_text(errors="replace"))]
    for package in sorted(wanted - written - have):
        # Some flags are declared in repositories that are not here: add the names that the code uses.
        camel = {generate.camel(n): n for n in declared.get(package, [])}
        prefix = package + "."
        for n in values:
            if n.startswith(prefix) and "." not in n[len(prefix):]:
                camel.setdefault(generate.camel(n[len(prefix):]), n[len(prefix):])
        for f, text in texts:
            if f"{package}.Flags" in text or package_of_text(text) == package:
                for constant, method in re.findall(r"\bFlags\.(?:FLAG_(\w+)|(\w+)\()", text):
                    name = constant.lower() or re.sub(r"(?<!^)(?=[A-Z])", "_", method).lower()
                    camel.setdefault(generate.camel(name), name)
        names = list(camel.values())
        if not names:
            continue
        made = generate.flags(package, names, values)
        sources[0].java.update(dict.fromkeys(write(f"{package}.{n}", t) for n, t in made.items()))


def inspector_processor():
    """Android's annotation processor that writes a class$InspectionCompanion for every view with @InspectableProperty, which is how
    Layout Inspector learns a view's attributes. Returns javac's options to run it."""
    java = [*sorted((SRC / "frameworks/base/tools/processors/view_inspector/src/java").rglob("*.java")),
            *sorted((SRC / "external/javapoet/src/main/java").rglob("*.java"))]
    java += [write_to("inspector", n, t) for n, t in stubs.annotations(java).items()]
    out = WORK / "inspector"
    run([HOME / "bin/javac", "-nowarn", "-proc:none", "-d", out, *java], "inspector.txt")
    return ["-processor", "android.processor.view.inspector.PlatformInspectableProcessor", "-processorpath", str(out), "-s", str(WORK / "companions")]


def compile_java(sources):
    core = sorted(p for p in JAVA.glob("*.classes.jar") if p.name.split(".")[0] in ("core-oj", "core-libart", "okhttp", "core-icu4j"))
    classes = WORK / "classes.zip"
    # javac knows no java.lang outside module java.base: everything is compiled as a part of it, beside the core classes.
    listing = [f'"{f}"' for s in sources for f in s.java] + [f'"{SRC}/libcore/luni/src/module/java/module-info.java"']
    (WORK / "sources.txt").write_text("\n".join(listing))
    print(f"javac: {len(listing)} files")
    processor = inspector_processor()
    (WORK / "companions").mkdir()
    run([HOME / "bin/java", "-Xmx6g", HERE / "Javac.java", classes, WORK / "sources.txt", "-nowarn", *processor, "-XDignore.symbol.file", "-XDstringConcat=inline", "-Xmaxerrs", "20000",
         "-g", "-encoding", "UTF-8", "--system=none", "-source", "21", "-target", "21", "-Xprefer:source",
         "--patch-module", "java.base=" + ":".join(map(str, core))], "javac.txt")
    return classes, core


# Protobuf lite calls methods that Android's Unsafe does not have (Soong compiles it against the SDK's stubs).
NO = "throw new UnsupportedOperationException();"
PATCHES = {
    # macOS cannot keep this class beside MultiuserManagedUserProvisioningParams, whose file name differs in one capital letter only
    # The system server is in the same process here, so what it hands out is a local object; recreate() takes those for not its own
    "ActivityThread.java": [("(r.activity != null && r.activity.mFinished) || r.token instanceof Binder", "r.activity != null && r.activity.mFinished")],
    "DevicePolicyManager.java": [("@NonNull MultiUserManagedUserProvisioningParams", "@NonNull MultiuserManagedUserProvisioningParams")],
    "AconfigdProtoStreamer.java": [("android.internal.configinfra.aconfigd.x.", "android.internal.configinfra.aconfigd.")],
    "FlagManager.java": [("android.internal.configinfra.aconfigd.x.", "android.internal.configinfra.aconfigd.")],
    # The flags that a manifest names are the ones compiled in: there is no partition that could have other values
    "AconfigFlags.java": [("        Boolean value = null;\n        AconfigPackage aconfigPackage", """        Boolean value = null;
        if (true) {
            try {
                StringBuilder method = new StringBuilder();
                for (String word : flagName.split("_")) {
                    method.append(method.isEmpty() || word.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1));
                }
                return (Boolean) Class.forName(flagPackage + ".Flags").getMethod(method.toString()).invoke(null);
            } catch (ReflectiveOperationException e) {
                return null;
            }
        }
        AconfigPackage aconfigPackage""")],
    # Drawing is the CPU pipeline, which has no GL functor. A software layer makes WebView paint the page into its canvas.
    "WebView.java": [("        super(context, attrs, defStyleAttr, defStyleRes);\n",
                      "        super(context, attrs, defStyleAttr, defStyleRes);\n        setLayerType(LAYER_TYPE_SOFTWARE, null);\n")],
    # This phone has no isolated renderer process yet. WebView's in-process renderer is the one that can draw here.
    "WebViewDelegate.java": [("        return true;\n    }\n\n    /**\n     * Returns the data directory suffix",
                              "        return false;\n    }\n\n    /**\n     * Returns the data directory suffix")],
    # Asks the operator's server for the phone number, with a library that is not built
    "PhoneNumberManagerService.java": [("private Ts43PhoneNumberController ", "private Object "), ("new Ts43PhoneNumberController(context)", "null")],
"UnsafeUtil.java": [
    ("} catch (InstantiationException e) {", "} catch (RuntimeException e) {"),  # Android's Unsafe does not declare it
    ("unsafe.copyMemory(null, srcOffset, target, BYTE_ARRAY_BASE_OFFSET + targetIndex, length);", NO),
    ("unsafe.copyMemory(src, BYTE_ARRAY_BASE_OFFSET + srcIndex, null, targetOffset, length);", NO),
    ("return getObject(unsafe.staticFieldBase(field), unsafe.staticFieldOffset(field));", NO)]}


def rename(sources, rules):
    """What jarjar does to the jars, done to the sources: packages are renamed as the "rule a.** b.@1" lines say."""
    found = []
    for f in rules:
        for old, new in re.findall(r"^rule\s+([\w.$]+?)(?:\.\*\*|\*)\s+([\w.$]+?)\.?@1", f.read_text(), re.M):
            if old.rpartition(".")[2][0].isupper():
                continue  # one class moved to another package: nothing clashes without that
            if old.startswith("com.android.internal."):
                continue  # a module's copy of the framework's own classes: here both use the framework's
            found.append((old, new, re.compile(rf"(?<![\w.]){re.escape(old)}(?=[.;\w])")))
    print("renamed packages:", ", ".join(f"{old} -> {new}" for old, new, _ in found))
    for s in sources:
        for f in list(s.java):
            text = f.read_text(errors="replace")
            changed = text
            for old, new in PATCHES.get(f.name, []):
                if old not in changed:
                    raise SystemExit(f"framework.py: {f.name} no longer says: {old}")
                changed = changed.replace(old, new)
            for old, new, pattern in found:
                if old in changed:
                    changed = pattern.sub(new, changed)
            if changed != text:
                del s.java[f]
                s.java[write_to("renamed", f"{package_of_text(changed)}.{f.stem}", changed)] = None


def package_jars(sources, classes, core):
    """Splits the classes into the two jars by their source files, and makes dex of them."""
    owner, packages = {}, {}
    names = ("framework", "framework-modules")
    for name, s in zip(names, sources):
        for f in s.java:
            folder = package_of(f).replace(".", "/")
            owner.setdefault(f"{folder}/{f.stem}", name)
            packages.setdefault(folder, Counter())[name] += 1
    split = {n: [] for n in names}
    compiled = zipfile.ZipFile(classes)
    for name in sorted(n[:-6] for n in compiled.namelist()):
        if name == "module-info" or re.match(r"(androidx|org/jspecify|javax(?!/microedition/)|com/google/errorprone)/", name):
            continue
        jar = owner.get(name.split("$")[0]) or packages.get(str(Path(name).parent), Counter(framework=1)).most_common(1)[0][0]
        split[jar].append(name)
    for jar, found in split.items():
        with zipfile.ZipFile(WORK / f"{jar}.classes.jar", "w") as z:
            for name in found:
                z.writestr(name + ".class", compiled.read(name + ".class"))
    for jar in names:
        others = [a for p in [*core, *(WORK / f"{n}.classes.jar" for n in names if n != jar)] for a in ("--classpath", p)]
        run([HOME / "bin/java", "-Xmx4g", "-cp", BUILD_TOOLS / "lib/d8.jar", "com.android.tools.r8.D8", "--release", "--android-platform-build",
             "--min-api", "10000", *others, "--output", WORK / f"{jar}.jar", WORK / f"{jar}.classes.jar"], f"{jar}.d8.txt")


def mime_types(jar):
    """The lists of file types, without comments, as DefaultMimeMapFactory reads them."""
    own = SRC / "frameworks/base/mime/java-res"
    for name, file, mark in (("debian", SRC / "external/mime-support/mime.types", ""), ("android", own / "android.mime.types", ""),
                             ("vendor", own / "vendor.mime.types", "?")):
        lines = [line.split("#")[0].split() for line in file.read_text().splitlines()]
        jar.writestr(f"res/{name}.mime.types", "".join(" ".join(mark + w.removeprefix(mark) for w in words) + "\n" for words in lines if len(words) > 1))


def main():
    WORK.mkdir(parents=True, exist_ok=True)
    for old in WORK.iterdir():
        if old != GEN:
            shutil.rmtree(old) if old.is_dir() else old.unlink()
    GEN.mkdir(exist_ok=True)
    for old in GEN.iterdir():
        if old.name not in KEPT:
            shutil.rmtree(old) if old.is_dir() else old.unlink()
    (OUT / "tools").mkdir(exist_ok=True)
    tree = Tree(SRC)
    protoc.build(SRC, OUT / "tools")
    protoc.build_conscrypt_tools(SRC, OUT / "tools")

    framework = Sources(tree)
    for name in FRAMEWORK:
        framework.library(name)
    modules = Sources(tree, framework.seen)
    for name in MODULES:
        modules.library(name)
    for s in (framework, modules):
        for files in (s.java, s.aidl, s.logtags, s.sysprop):
            for f in [f for f in files if not f.exists()]:
                print("framework.py: not checked out:", f.relative_to(SRC))
                del files[f]
    for f in [f for f in modules.java if f.name.startswith("Ts43PhoneNumber") or "service_entitlement" in f.parts]:
        del modules.java[f]
    sources = [framework, modules]

    values = generate.flag_values(SRC / "build/release")
    aidl(sources)
    protos(sources)
    conscrypt(modules)
    for s in sources:
        for f in s.sysprop:
            s.java.setdefault(write(*generate.sysprop(f)))
        for f in s.logtags:
            s.java.setdefault(write(*generate.logtags(f)))
    framework.java.update(dict.fromkeys(resources(values)))
    framework.java.update(dict.fromkeys(write(n, t) for n, t in stubs.policy_metadata().items()))
    framework.java.update(dict.fromkeys(sorted((HERE / "stubs").rglob("*.java"))))
    # Two modules may generate or bring the same class: the first one stays.
    seen = set()
    for s in sources:
        for f in list(s.java):
            name = f"{package_of(f)}.{f.stem}"
            if name in seen:
                del s.java[f]
            seen.add(name)

    everything = [*framework.java, *modules.java]
    stats = set()
    for s in sources:
        for name in s.genrules:
            command = str(tree.module(name)[0].get("cmd", "")) if tree.module(name) else ""
            if (package := re.search(r"--javaPackage\s+([\w.]+)", command)) and (short := re.search(r"--javaClass\s+(\w+)", command)):
                stats.add(f"{package[1]}.{short[1]}")
    build_flags = tree.module("avf-build-flags-java-gen")[0]["cmd"]
    made = {**stubs.annotations(everything), **stubs.stats_logs(everything, package_of, stats),
            **stubs.safe_parcel_creators(everything, package_of),
            "android.system.virtualmachine.BuildFlags": generate.template(
                next((SRC / "packages/modules/Virtualization/libs/framework-virtualization/src").rglob("BuildFlags.java_template")), build_flags),
            "android.aconfig.DeviceProtos": generate.template(
                SRC / "build/make/tools/aconfig/aconfig_device_paths/src/DeviceProtosTemplate.java").replace("TEMPLATE", ""),
            "com.android.internal.pm.SystemFeaturesMetadata": generate.system_features_metadata(
                SRC / "frameworks/base/core/java/android/content/pm/PackageManager.java"),
            "com.android.internal.pm.RoSystemFeatures": generate.system_features(everything),
            "android.audio.policy.configuration.V7_0.AudioUsage": generate.xsd_enum(
                SRC / "hardware/interfaces/audio/7.0/config/audio_policy_configuration.xsd", "AudioUsage",
                "android.audio.policy.configuration.V7_0", "audioUsage")}
    hidl = {n for f in everything for n in re.findall(r"\bandroid\.(?:hardware|hidl)\.[a-z0-9_.]+\.V\d+_\d+\.\w+", f.read_text(errors="replace"))}
    made.update(hal.sources(SRC, {n for n in hidl if n not in seen}))
    framework.java.update(dict.fromkeys(write(n, t) for n, t in made.items() if n not in seen))
    have = {"com.android.libcore", "com.android.art.flags", "com.android.icu"}
    flag_classes(sources, have, values)

    # The boot classpath must not hold packages that apps bring themselves, such as protobuf and flatbuffers.
    texts = [f.read_text(errors="replace") for s in sources for f in s.java]
    needed = [f for f in modules.jarjar if "flatbuffers" in f.name or
              any(new in t for new in re.findall(r"^rule\s+\S+\s+([\w.]+?)\.@1", f.read_text(), re.M) if "aconfigd" in new for t in texts)]
    rename(sources, dict.fromkeys([*framework.jarjar, *needed]))
    for s in sources:
        print("left out (genrules):", " ".join(sorted(s.genrules)))
        print("not found:", " ".join(sorted(s.missing)))
    classes, core = compile_java(sources)
    package_jars(sources, classes, core)
    with zipfile.ZipFile(WORK / "framework.jar", "a") as z:
        mime_types(z)
    for jar in ("framework.jar", "framework.classes.jar", "framework-modules.jar", "framework-modules.classes.jar", "framework-res.apk"):
        os.replace(WORK / jar, JAVA / jar)
        print(JAVA / jar, (JAVA / jar).stat().st_size)


main()
