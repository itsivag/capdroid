#!/bin/bash
# NsdManager: two apps find each other's services on the phone. Exits 1 if a check fails.
set -uo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-nearby.XXXXXX)"
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
clean() {
    for A in offers finds; do "$CAPDROID_ENGINE" ctl "$A-$$" quit; done >/dev/null 2>&1; wait
    for A in offers finds; do "$CAPDROID_ENGINE" reset "$A-$$" >/dev/null 2>&1; rm -f "$DROIDSIM_ROOT"/run/"$A-$$"/.lock; rmdir "$DROIDSIM_ROOT"/run/"$A-$$" 2>/dev/null; done
    rm -rf "${B:?}"
}
trap clean EXIT
javac -nowarn -Xlint:-options --release 17 -cp "$JAR" -d "$B/c" src/nearby/*.java 2>&1 | grep -v ^Note
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class') || exit 1
for A in offers finds; do
    sed "s/NAME/$A/" AndroidManifest.xml >"$B/$A.xml"
    "$BT/aapt2" link -o "$B/$A.u" -I "$JAR" --manifest "$B/$A.xml" && (cd "$B" && zip -q "$A.u" classes.dex) && "$BT/zipalign" -f 4 "$B/$A.u" "$B/$A.z"
    "$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/$A.apk" "$B/$A.z" 2>/dev/null || exit 1
done
for A in offers finds; do
    APKBOX_BUS="$B/bus" APKBOX_INSTANCE="$A-$$" DYLD_INSERT_LIBRARIES="$PWD/../../bridge.dylib" "$CAPDROID_ENGINE" run "$B/$A.apk" --instance "$A-$$" --fresh --headless --audio null --timeout 100 >"$B/$A.log" 2>&1 &
done
until grep -q "NEARBY.*: done" "$B/finds.log" || ! kill -0 $! 2>/dev/null; do
    if grep -q "NEARBY.*: kill" "$B/finds.log" && [ -z "${KILLED:-}" ]; then KILLED=1; pkill -9 -f "$B/offers.apk|/offers-$$ "; fi
    sleep .2
done
cat "$B/offers.log" "$B/finds.log" | grep -aA8 "NEARBY" | grep -a "NEARBY\|	at" | sed 's/.*NEARBY *: : //' | grep -v '^done$\|^kill$' | tee "$B/said"
[ "$(grep -c ^pass "$B/said")" = 19 ] && ! grep -q ^FAIL "$B/said"
