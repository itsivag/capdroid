#!/usr/bin/env python3
"""Run the ART JIT field-access regression: field_access.py OUT RUN."""
import os, subprocess, sys, tempfile
from pathlib import Path

OUT, RUN = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve()
JAVA = OUT / "java"
BOOT = ":".join(str(JAVA / f"{n}.jar") for n in ("core-oj", "core-libart", "okhttp", "core-icu4j"))
D8 = os.environ.get("D8") or str(max(Path.home().glob("Library/Android/sdk/build-tools/*/d8")))
ENVIRONMENT = {**os.environ, "ANDROID_ROOT": str(RUN / "system"), "ANDROID_ART_ROOT": str(RUN / "art"), "ANDROID_I18N_ROOT": str(RUN / "i18n"),
               "ANDROID_TZDATA_ROOT": str(RUN / "tzdata"), "ANDROID_LOG_TAGS": "*:v"}

# A short path: a name in the Unix domain has room for little more than 100 bytes.
with tempfile.TemporaryDirectory(dir="/tmp", prefix="fields") as made:
    made = Path(made).resolve()
    classes = ":".join(str(JAVA / f"{n}.classes.jar") for n in ("core-oj", "core-libart"))
    subprocess.run(["javac", "-nowarn", "-proc:none", "-XDstringConcat=inline", "-source", "8", "-target", "8", "-bootclasspath", classes,
                    "-d", made / "classes", Path(__file__).parent / "FieldAccessTest.java"], check=True)
    subprocess.run([D8, "--min-api", "35", "--output", made / "test.jar", *sorted((made / "classes").glob("*.class"))], check=True)
    data = made / "data"
    (data / "dalvik-cache").mkdir(parents=True)
    run = subprocess.run([OUT / "dalvikvm", f"-Xbootclasspath:{BOOT}", f"-Xbootclasspath-locations:{BOOT}",
                    "-Ximage:/nonexistent.art", "-Xnoimage-dex2oat", "-Xusejit:true", "-verbose:jit", "-Xjitthreshold:0",
                    "-cp", made / "test.jar", "FieldAccessTest"],
                   env={**ENVIRONMENT, "ANDROID_DATA": str(data), "TMPDIR": str(data)}, capture_output=True, text=True, errors="replace", timeout=90)
    if run.returncode or "FieldAccessTest passed" not in run.stdout:
        raise SystemExit(f"FieldAccessTest exited {run.returncode}\n{run.stderr[-3000:]}")
    for cls in ("Box", "Ref"):
        for method in ("<init>", "read", "write"):
            name = f"FieldAccessTest${cls}.{method}("
            if not any("Successfully pattern matched" in line and name in line for line in run.stderr.splitlines()):
                raise SystemExit(f"JIT did not exercise {name}")
    print("FieldAccessTest passed with six JIT patterns")
