#!/bin/bash
# Memory faults: null pointers and stack overflows stay exceptions, and scripts run, also once WebView has started.
set -euo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
CC="$(ls "$SDK"/ndk/*/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android34-clang | sort -V | tail -1)"
LIBRARY="$PWD/../../bridge.dylib"; KEY="$PWD/../../../launcher/debug.keystore"
B="$(mktemp -d /tmp/apkbox-faults.XXXXXX)"
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
clean() { "$CAPDROID_ENGINE" reset faultstest-$$ >/dev/null 2>&1 || true; rm -f "$DROIDSIM_ROOT"/run/faultstest-$$/.lock; rmdir "$DROIDSIM_ROOT"/run/faultstest-$$ 2>/dev/null || true; }
trap 'clean; rm -rf "${B:?}"' EXIT
clean
L="$B/lib/arm64-v8a"; mkdir -p "$L"
"$CC" -shared -fPIC -Wl,-z,max-page-size=16384 lib.c -o "$L/liblate.so"
javac -nowarn --release 17 -cp "$JAR" -d "$B/c" src/Main.java
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class')
"$BT/aapt2" link -o "$B/app.zip" -I "$JAR" --manifest AndroidManifest.xml
(cd "$B" && zip -q app.zip classes.dex && zip -q0r app.zip lib)
"$BT/zipalign" -P 16 -f 4 "$B/app.zip" "$B/app.0"
"$BT/apksigner" sign --v4-signing-enabled false --ks "$KEY" --ks-pass pass:android --out "$B/app.apk" "$B/app.0" 2>/dev/null
APKBOX_BUS="$B" APKBOX_INSTANCE=faultstest-$$ DYLD_INSERT_LIBRARIES="$LIBRARY" "$CAPDROID_ENGINE" run "$B/app.apk" --instance faultstest-$$ --headless --timeout ${LIMIT:-15} > "$B/log" 2>&1 || true
grep -o 'FAULTS *: .*' "$B/log" | sed 's/^FAULTS *: //' | grep -v '^end' || true
grep -q 'FAULTS *: end' "$B/log" && ! grep -q 'FAULTS *: FAIL' "$B/log" || { tail -15 "$B/log"; exit 1; }
