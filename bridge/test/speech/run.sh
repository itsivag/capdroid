#!/bin/bash
# Text-to-speech with the voices of the Mac, into files and an output that goes nowhere. Exits 1 if a check fails.
set -uo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-speech.XXXXXX)"; N="speech-t$$"
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
clean() { "$CAPDROID_ENGINE" ctl "$N" quit >/dev/null 2>&1; wait; "$CAPDROID_ENGINE" reset "$N" >/dev/null 2>&1; rm -f "$DROIDSIM_ROOT"/run/"$N"/.lock; rmdir "$DROIDSIM_ROOT"/run/"$N" 2>/dev/null; rm -rf "${B:?}"; }
trap clean EXIT
javac -nowarn -Xlint:-options --release 17 -cp "$JAR" -d "$B/c" src/speech/*.java 2>&1 | grep -v ^Note
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class') || exit 1
"$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest AndroidManifest.xml && (cd "$B" && zip -q u.apk classes.dex) && "$BT/zipalign" -f 4 "$B/u.apk" "$B/z.apk"
"$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/a.apk" "$B/z.apk" 2>/dev/null || exit 1
export APKBOX_BUS="$B/bus" APKBOX_INSTANCE="$N" DYLD_INSERT_LIBRARIES="$PWD/../../bridge.dylib"
"$CAPDROID_ENGINE" run "$B/a.apk" --instance "$N" --fresh --headless --audio null --timeout 100 >"$B/log" 2>&1 & APP=$!
until grep -q "SPEECH.*: done" "$B/log" || ! kill -0 $APP 2>/dev/null; do sleep .2; done
grep -a "SPEECH" "$B/log" | sed 's/.*SPEECH *: : //' | grep -v '^done$' | tee "$B/said"
grep -aA12 "FATAL EXCEPTION" "$B/log" && exit 1
[ "$(grep -c ^pass "$B/said")" = 34 ] && ! grep -q ^FAIL "$B/said"
