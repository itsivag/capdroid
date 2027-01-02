#!/usr/bin/env python3
"""Runs OsNumbersTest.java on our runtime, interpreted and then compiled ahead of time.

    os_numbers.py OUT RUN       OUT: build.py's and corelib.py's output; RUN: the folder with system/, art/ and the like, as for runtests.py"""
import os, shutil, subprocess, sys, tempfile
from pathlib import Path

OUT, RUN = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve()
JAVA = OUT / "java"
BOOT = ":".join(str(JAVA / f"{n}.jar") for n in ("core-oj", "core-libart", "okhttp", "core-icu4j"))
D8 = os.environ.get("D8") or str(max(Path.home().glob("Library/Android/sdk/build-tools/*/d8")))
ENVIRONMENT = {**os.environ, "ANDROID_ROOT": str(RUN / "system"), "ANDROID_ART_ROOT": str(RUN / "art"), "ANDROID_I18N_ROOT": str(RUN / "i18n"),
               "ANDROID_TZDATA_ROOT": str(RUN / "tzdata"), "ANDROID_LOG_TAGS": "*:e"}

# A short path: a name in the Unix domain has room for little more than 100 bytes.
with tempfile.TemporaryDirectory(dir="/tmp", prefix="osn") as made:
    made = Path(made).resolve()
    classes = ":".join(str(JAVA / f"{n}.classes.jar") for n in ("core-oj", "core-libart"))
    subprocess.run(["javac", "-nowarn", "-proc:none", "-XDstringConcat=inline", "-source", "8", "-target", "8", "-bootclasspath", classes,
                    "-d", made / "classes", Path(__file__).parent / "OsNumbersTest.java"], check=True)
    subprocess.run([D8, "--min-api", "35", "--output", made / "test.jar", *sorted((made / "classes").glob("*.class"))], check=True)
    failed = False
    for mode in ("int", "aot"):
        data, oat = made / mode, made / "oat/arm64"
        data.mkdir()
        (data / "dalvik-cache").mkdir()
        if mode == "aot":
            oat.mkdir(parents=True)
            subprocess.run([OUT / "dex2oat", "--runtime-arg", "-Xms64m", "--runtime-arg", "-Xmx512m", f"--android-root={RUN / 'system'}",
                            "--instruction-set=arm64", "--no-watch-dog", "--runtime-arg", f"-Xbootclasspath:{BOOT}", "--runtime-arg", f"-Xbootclasspath-locations:{BOOT}",
                            "--boot-image=/nonexistent/boot.art", f"--dex-file={made}/test.jar", f"--oat-file={oat}/test.odex",
                            "--compiler-filter=speed"], env={**ENVIRONMENT, "ANDROID_DATA": str(data)}, check=True)
        run = subprocess.run([OUT / "dalvikvm", f"-Xbootclasspath:{BOOT}", f"-Xbootclasspath-locations:{BOOT}", "-Ximage:/nonexistent.art",
                              "-Xnoimage-dex2oat", "-Xint" if mode == "int" else "-Xusejit:false", "-cp", made / "test.jar", "OsNumbersTest", data],
                             env={**ENVIRONMENT, "ANDROID_DATA": str(data), "TMPDIR": str(data)}, capture_output=True, text=True, errors="replace", timeout=300)
        print(f"{mode}: exit {run.returncode}\n{run.stdout}" + ("" if run.returncode == 0 else run.stderr[-3000:]))
        failed |= run.returncode != 0
    sys.exit(failed)
