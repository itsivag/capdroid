#!/usr/bin/env python3
"""Builds Java's core library, as dex files, from Android's public source:
core-oj.jar, core-libart.jar, core-icu4j.jar and okhttp.jar.

    corelib.py SOURCE OUT       needs a JDK 21 (JAVA_HOME) and d8 (D8, else the newest of the Android SDK)"""
import os, re, shutil, subprocess, sys, zipfile
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from blueprint import Blueprint

SRC, OUT = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve() / "java"
CORE, ICU = SRC / "libcore", SRC / "external/icu/android_icu4j"
ALL = "ElementType.TYPE, ElementType.FIELD, ElementType.METHOD, ElementType.CONSTRUCTOR, ElementType.PARAMETER, ElementType.PACKAGE, ElementType.LOCAL_VARIABLE, ElementType.ANNOTATION_TYPE"

# Annotations that other parts of Android bring. They only inform build tools.
NOTES = {
    "android.compat.annotation.UnsupportedAppUsage": 'long trackingBug() default 0; int maxTargetSdk() default Integer.MAX_VALUE; String publicAlternatives() default ""; String expectedSignature() default ""; String implicitMember() default ""; String overrideSourcePosition() default "";',
    "android.compat.annotation.ChangeId": "", "android.compat.annotation.Disabled": "", "android.compat.annotation.LoggingOnly": "",
    "android.compat.annotation.Overridable": "",
    "android.compat.annotation.EnabledSince": "int targetSdkVersion();", "android.compat.annotation.EnabledAfter": "int targetSdkVersion();",
    "android.annotation.SystemApi": "enum Client { PRIVILEGED_APPS, MODULE_LIBRARIES, SYSTEM_SERVER } Client client() default Client.PRIVILEGED_APPS;",
    "android.annotation.TestApi": "", "android.annotation.UserIdInt": "", "com.android.icu.optimization.NeverInline": "",
    "android.annotation.FlaggedApi": "String value();", "android.annotation.NonNull": "", "android.annotation.Nullable": "",
    "android.annotation.IntDef": "int[] value() default {}; boolean flag() default false; String[] prefix() default {};",
}


def files(blueprints, name):
    """The files of a list that may name other lists."""
    for b in blueprints:
        if name in b.modules:
            out = []
            for s in b.sources(name):
                out += files(blueprints, s[1:]) if s.startswith(":") else [b.dir / s]
            return out
    raise SystemExit(f"corelib.py: no list {name}")


def flags(package, sources, on=()):
    names = [n for s in sources for n in re.findall(r'^\s*name:\s*"(\w+)"', s.read_text(), re.M)]
    camel = lambda n: re.sub(r"_(\w)", lambda m: m.group(1).upper(), n)
    body = "".join(f'  public static final String FLAG_{n.upper()} = "{package}.{n}";\n'
                   f'  public static boolean {camel(n)}() {{ return {"true" if n in on else "false"}; }}\n' for n in names)
    return f"package {package};\npublic final class Flags {{\n{body}}}\n"


# Classes that come with a jar that is built later: enough of them to compile against, and not part of any jar here.
ELSEWHERE = {"android.net.ssl.SSLSockets": """package android.net.ssl;
public class SSLSockets {
  public static native boolean isSupportedSocket(javax.net.ssl.SSLSocket socket);
  public static native void setUseSessionTickets(javax.net.ssl.SSLSocket socket, boolean on);
}
"""}


def write(made):
    out = []
    for name, text in made.items():
        to = OUT / "gen" / (name.replace(".", "/") + ".java")
        to.parent.mkdir(parents=True, exist_ok=True)
        to.write_text(text)
        out.append(to)
    return out


def generated():
    made = {}
    for name, body in NOTES.items():
        package, _, short = name.rpartition(".")
        made[name] = (f"package {package};\nimport java.lang.annotation.*;\n@Retention(RetentionPolicy.CLASS) @Target({{{ALL}}})\n"
                      f"public @interface {short} {{ {body} }}\n")
    # v_apis: Android 15's additions, on in every release since. art.flags.test: on wherever Android's own tests run.
    made["com.android.libcore.Flags"] = flags("com.android.libcore", [CORE / "libcore.aconfig"], on=("v_apis",))
    made["com.android.art.flags.Flags"] = flags("com.android.art.flags", [SRC / "art/build/flags/art-flags.aconfig"], on=("test",))
    made["com.android.icu.Flags"] = flags("com.android.icu", [SRC / "external/icu/icu.aconfig"])
    return write(made)


def d8():
    if "D8" in os.environ:
        return Path(os.environ["D8"])
    found = Path.home().glob("Library/Android/sdk/build-tools/*/lib/d8.jar")
    return max(found, key=lambda p: [int(n) for n in re.findall(r"\d+", p.parent.parent.name)])


def main():
    home = Path(os.environ.get("JAVA_HOME") or subprocess.run(["/usr/libexec/java_home", "-v", "21"], capture_output=True, text=True).stdout.strip())
    blueprints = [Blueprint(CORE / f) for f in ("openjdk_java_files.bp", "non_openjdk_java_files.bp", "JavaLibrary.bp")]
    parts = {"core-oj": files(blueprints, "core_oj_java_files"), "core-libart": files(blueprints, "core_libart_java_files") + generated(),
             "core-icu4j": sorted(ICU.glob("src/main/java/android/icu/**/*.java")) + sorted(ICU.glob("libcore_bridge/src/java/**/*.java")),
             "okhttp": files([Blueprint(SRC / "external/okhttp/Android.bp")], "okhttp_impl_files"),
             "elsewhere": write(ELSEWHERE)}
    seen = set()
    for p in parts:
        parts[p] = [f for f in parts[p] if f.suffix == ".java" and not (f in seen or seen.add(f))]
        print(p, len(parts[p]), "files")
    classes = OUT / "classes"
    shutil.rmtree(classes, ignore_errors=True)
    classes.mkdir(parents=True)
    (OUT / "sources.txt").write_text("\n".join(f'"{f}"' for p in parts.values() for f in p) + f'\n"{CORE}/luni/src/module/java/module-info.java"\n')
    run = subprocess.run([home / "bin/javac", "-J-Xmx6g", "-nowarn", "-proc:none", "-XDignore.symbol.file", "-XDstringConcat=inline", "-Xmaxerrs", "2000", "-g", "-encoding", "UTF-8",
                          "--system=none", "-source", "21", "-target", "21", "-d", classes, f"@{OUT}/sources.txt"],
                         capture_output=True, text=True)
    (OUT / "javac.txt").write_text(run.stdout + run.stderr)
    if run.returncode:
        raise SystemExit(f"corelib.py: javac failed, see {OUT}/javac.txt")

    # Which class belongs to which of the three: by its file, or by what else is in its package.
    owner, package = {}, {}
    for p, fs in parts.items():
        for f in fs:
            named = re.search(r"^\s*package\s+([\w.]+)\s*;", f.read_text(errors="replace"), re.M)
            folder = named.group(1).replace(".", "/") if named else ""
            owner[f"{folder}/{f.stem}"] = p
            package.setdefault(folder, Counter())[p] += 1
    split = {p: [] for p in parts}
    for c in sorted(classes.rglob("*.class")):
        name = str(c.relative_to(classes))[:-6]
        if name == "module-info":
            continue
        p = owner.get(name.split("$")[0]) or package[str(Path(name).parent)].most_common(1)[0][0]
        split[p].append((name, c))
    for p, cs in split.items():
        jar = OUT / f"{p}.classes.jar"
        with zipfile.ZipFile(jar, "w") as z:
            for name, c in cs:
                z.write(c, name + ".class")
    resources = {"core-oj": [(CORE / "luni/src/main/java", f) for f in ("java/util/logging/logging.properties", "java/security/security.properties")],
                 "core-libart": [], "core-icu4j": [], "okhttp": []}
    for p, root in (("core-oj", CORE / "ojluni/src/main/resources"), ("core-icu4j", ICU / "resources")):
        resources[p] += [(root, str(f.relative_to(root))) for f in sorted(root.rglob("*")) if f.is_file()]
    for p in resources:
        others = [a for q in parts if q != p for a in ("--classpath", OUT / f"{q}.classes.jar")]
        jar = OUT / f"{p}.jar"
        run = subprocess.run([home / "bin/java", "-Xmx4g", "-cp", d8(), "com.android.tools.r8.D8", "--release", "--android-platform-build",
                              "--min-api", "10000", *others, "--output", jar, OUT / f"{p}.classes.jar"], capture_output=True, text=True)
        (OUT / f"{p}.d8.txt").write_text(run.stdout + run.stderr)
        if run.returncode:
            raise SystemExit(f"corelib.py: d8 failed for {p}, see {OUT}/{p}.d8.txt")
        with zipfile.ZipFile(jar, "a") as z:
            for root, f in resources[p]:
                z.write(root / f, f)
            if p == "core-icu4j":
                add_icu4j_data(z)
        print(jar, jar.stat().st_size)


def add_icu4j_data(jar):
    """Android's ICU4J reads its tables from android/icu, renamed from the ICU4J jars in the source tree."""
    data = SRC / "external/icu/icu4j/main/shared/data"
    for name in ("icudata.jar", "icutzdata.jar"):
        source = data / name
        if not source.is_file():
            raise SystemExit(f"corelib.py: ICU4J data is missing at {source}")
        with zipfile.ZipFile(source) as incoming:
            for info in incoming.infolist():
                if info.filename.startswith("com/ibm/icu/") and not info.is_dir():
                    jar.writestr("android/icu/" + info.filename[len("com/ibm/icu/"):], incoming.read(info))


main()
