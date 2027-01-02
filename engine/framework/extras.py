#!/usr/bin/env python3
"""Builds two more jars of Android's boot class path, bouncycastle.jar (encryption) and apache-xml.jar (XPath, XSLT), after art/corelib.py.

    extras.py SOURCE OUT"""
import os, re, shutil, subprocess, sys, zipfile
from pathlib import Path

SRC, JAVA = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve() / "java"
HOME = Path(os.environ.get("JAVA_HOME") or subprocess.run(["/usr/libexec/java_home", "-v", "21"], capture_output=True, text=True).stdout.strip())
D8 = max((Path.home() / "Library/Android/sdk/build-tools").glob("*/lib/d8.jar"), key=lambda p: [int(n) for n in re.findall(r"\d+", p.parent.parent.name)])
CORE = [JAVA / f"{n}.classes.jar" for n in ("core-oj", "core-libart", "okhttp", "core-icu4j")]
JARS = {"bouncycastle": ("external/bouncycastle/repackaged/bcprov/src/main/java", []),
        "apache-xml": ("external/apache-xml/src/main/java", ["external/apache-xml/src/main/java"])}


def run(*command):
    done = subprocess.run([str(c) for c in command], capture_output=True, text=True)
    if done.returncode:
        raise SystemExit(f"extras.py: {Path(command[0]).name} failed:\n" + (done.stdout + done.stderr)[-4000:])


def build(name, java, resources):
    work = JAVA / "extras" / name
    shutil.rmtree(work, ignore_errors=True)
    (work / "classes").mkdir(parents=True)
    sources = sorted((SRC / java).rglob("*.java"))
    (work / "sources.txt").write_text("\n".join(f'"{f}"' for f in sources) + f'\n"{SRC}/libcore/luni/src/module/java/module-info.java"\n')
    run(HOME / "bin/javac", "-J-Xmx4g", "-nowarn", "-proc:none", "-XDignore.symbol.file", "-XDstringConcat=inline", "-g", "-encoding", "UTF-8", "--system=none",
        "-source", "21", "-target", "21", "-Xprefer:source", "--patch-module", "java.base=" + ":".join(map(str, CORE)), "-d", work / "classes", f"@{work}/sources.txt")
    with zipfile.ZipFile(JAVA / f"{name}.classes.jar", "w") as z:
        for c in sorted((work / "classes").rglob("*.class")):
            if c.stem != "module-info":
                z.write(c, c.relative_to(work / "classes"))
    run(HOME / "bin/java", "-Xmx4g", "-cp", D8, "com.android.tools.r8.D8", "--release", "--android-platform-build", "--min-api", "10000",
        *(a for c in CORE for a in ("--classpath", c)), "--output", work / f"{name}.jar", JAVA / f"{name}.classes.jar")
    with zipfile.ZipFile(work / f"{name}.jar", "a") as z:
        for folder in resources:
            for f in sorted((SRC / folder).rglob("*")):
                if f.is_file() and f.suffix not in (".java", ".html", ".bp"):
                    z.write(f, f.relative_to(SRC / folder))
    os.replace(work / f"{name}.jar", JAVA / f"{name}.jar")
    print(name, len(sources), "files", (JAVA / f"{name}.jar").stat().st_size)


for name in sys.argv[3:] or JARS:
    build(name, *JARS[name])
