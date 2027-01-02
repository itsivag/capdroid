#!/usr/bin/env python3
"""Builds Main and its Android libraries, and runs them on our runtime:  run.py WORK [VM ARGS...]

WORK is the folder that holds vm.sh and out/ (the runtime's build)."""
import os, shutil, subprocess, sys, zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
WORK = Path(sys.argv[1]).resolve()
OUT = WORK / "guest-test"
SDK = Path(os.environ.get("ANDROID_HOME", Path.home() / "Library/Android/sdk"))
NDK = max((SDK / "ndk").iterdir(), key=lambda p: [int(n) for n in p.name.split(".") if n.isdigit()])
TOOLS = NDK / "toolchains/llvm/prebuilt/darwin-x86_64"
D8 = max((SDK / "build-tools").iterdir()) / "d8"
JDK = os.environ.get("JAVA_HOME") or subprocess.run(["/usr/libexec/java_home", "-v", "21"], capture_output=True, text=True).stdout.strip()
JAVAC = Path(JDK) / "bin/javac"


def run(*command):
    subprocess.run([str(c) for c in command], check=True)


def library(name, *sources, flags=()):
    cc = TOOLS / "bin" / ("aarch64-linux-android26-clang" + ("++" if sources[0].endswith(".cc") else ""))
    run(cc, "-O2", "-fPIC", "-shared", "-o", OUT / f"lib{name}.so", *[HERE / s for s in sources], *flags)


shutil.rmtree(OUT, ignore_errors=True)
(OUT / "classes").mkdir(parents=True)
core = [WORK / "out/java" / f for f in ("core-oj.jar", "core-libart.jar")]
classes = [WORK / "out/java" / f for f in ("core-oj.classes.jar", "core-libart.classes.jar")]
run(JAVAC, "-nowarn", "-encoding", "utf-8", "-source", "8", "-target", "8",
    "-bootclasspath", ":".join(map(str, classes)), "-d", OUT / "classes", HERE / "Main.java", HERE / "Calls.java")
os.environ["JAVA_HOME"] = JDK
run(D8, "--min-api", "26", "--output", OUT / "test.jar", *[a for c in classes for a in ("--classpath", c)], *(OUT / "classes").glob("*.class"))

# The system's libraries before libc++, so that a lookup asks them first
shutil.copy(TOOLS / "sysroot/usr/lib/aarch64-linux-android/libc++_shared.so", OUT)
library("cxxpart", "cxx.cc", flags=("-llog", "-landroid", "-lz", "-lc++_shared"))
library("guest", "guest.c", "android.c", flags=("-Wl,--no-as-needed", f"-L{OUT}", "-lcxxpart", "-landroid"))
library("zipped", "zipped.c", flags=("-lz", "-llog"))
library("gone", "zipped.c", flags=("-lz", "-llog"))
library("needy", "zipped.c", flags=("-lz", "-llog", "-Wl,--no-as-needed", f"-L{OUT}", "-lgone"))
(OUT / "libgone.so").unlink()
(OUT / "libbroken.so").write_bytes(b"\x7fELF" + bytes(100))
with zipfile.ZipFile(OUT / "app.apk", "w", zipfile.ZIP_STORED) as apk:
    apk.write(OUT / "libzipped.so", "lib/arm64-v8a/libzipped.so")
(OUT / "libzipped.so").unlink()

code = subprocess.run([str(WORK / "vm.sh"), f"-Djava.library.path={OUT}", *sys.argv[2:], "-cp", str(OUT / "test.jar"), "Main", str(OUT)]).returncode
sys.exit(code)
