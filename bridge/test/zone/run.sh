#!/bin/bash
# Apps have the Mac's time zone, in summer and winter, in Java, ICU and their own code.
set -euo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
CC="$(ls "$SDK"/ndk/*/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android34-clang | sort -V | tail -1)"
LIBRARY="$PWD/../../bridge.dylib"; KEY="$PWD/../../../launcher/debug.keystore"
B="$(mktemp -d /tmp/apkbox-zone.XXXXXX)"
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
clean() { "$CAPDROID_ENGINE" reset zonetest >/dev/null 2>&1 || true; rm -f "$DROIDSIM_ROOT"/run/zonetest/.lock; rmdir "$DROIDSIM_ROOT"/run/zonetest 2>/dev/null || true; }
trap 'clean; rm -rf "${B:?}"' EXIT
clean
L="$B/lib/arm64-v8a"; mkdir -p "$L"
"$CC" -shared -fPIC -Wl,-z,max-page-size=16384 lib.c -o "$L/libzone.so"
javac -nowarn --release 17 -cp "$JAR" -d "$B/c" src/*.java
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class')
"$BT/aapt2" link -o "$B/app.zip" -I "$JAR" --manifest AndroidManifest.xml
(cd "$B" && zip -q app.zip classes.dex && zip -q0r app.zip lib)
"$BT/zipalign" -P 16 -f 4 "$B/app.zip" "$B/app.0"
"$BT/apksigner" sign --v4-signing-enabled false --ks "$KEY" --ks-pass pass:android --out "$B/app.apk" "$B/app.0" 2>/dev/null
APKBOX_BUS="$B" APKBOX_INSTANCE=zonetest DYLD_INSERT_LIBRARIES="$LIBRARY" "$CAPDROID_ENGINE" run "$B/app.apk" --instance zonetest --headless --timeout 20 > "$B/log" 2>&1 || true
python3 - "$B/log" <<'P'
import os, re, sys, time
said = dict(re.findall(r"ZONETEST *: ([^=]*)=(.*)", open(sys.argv[1], errors="replace").read()))
zone = os.readlink("/etc/localtime").split("/zoneinfo/")[1]
bad = "done" not in said
for what in ("at first", "in Java", "in java.time", "in ICU"):
    want = {f"zone {what}": zone}
    for at in (1767225600, 1782864000):
        if what != "at first": want[f"{at} {what}"] = time.strftime("%Y-%m-%d %H:%M %z", time.localtime(at))
        if what == "at first": want[f"{at} in the app's own code"] = time.strftime("%Y-%m-%d %H:%M %z", time.localtime(at))
    for name, value in want.items():
        ok = said.get(name) == value
        bad |= not ok
        print("ok   " if ok else "FAIL ", name, said.get(name), *([] if ok else ["not", value]))
sys.exit(bad)
P
