#!/bin/bash
# Services that a phone may lack say so at once instead of never, and the vibrator is quiet. Exits 1 if a check fails.
#   run.sh         with the bridge      run.sh plain   only apksim, to see what it does by itself (takes minutes)
set -uo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-atonce.XXXXXX)"; N="atonce-t$$"
engine=("$CAPDROID_ENGINE")
export DROIDSIM_ROOT="$B/runs"
clean() { "${engine[@]}" ctl "$N" quit >/dev/null 2>&1; wait; "${engine[@]}" reset "$N" >/dev/null 2>&1; rm -f "$DROIDSIM_ROOT"/run/"$N"/.lock; rmdir "$DROIDSIM_ROOT"/run/"$N" 2>/dev/null; rm -rf "${B:?}"; }
trap clean EXIT
javac -nowarn -Xlint:-options --release 17 -cp "$JAR" -d "$B/c" src/atonce/*.java 2>&1 | grep -v ^Note
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class') || exit 1
"$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest AndroidManifest.xml && (cd "$B" && zip -q u.apk classes.dex) && "$BT/zipalign" -f 4 "$B/u.apk" "$B/z.apk"
"$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/a.apk" "$B/z.apk" 2>/dev/null || exit 1
[ "${1:-}" = plain ] || export APKBOX_BUS="$B/bus" APKBOX_INSTANCE="$N" DYLD_INSERT_LIBRARIES="$PWD/../../bridge.dylib"
"${engine[@]}" run "$B/a.apk" --instance "$N" --fresh --headless --audio null --timeout "$([ "${1:-}" = plain ] && echo 400 || echo 60)" >"$B/log" 2>&1 & APP=$!
until grep -q "ATONCE.*: done" "$B/log" || ! kill -0 $APP 2>/dev/null; do sleep .2; done
grep -a "ATONCE" "$B/log" | sed 's/.*ATONCE *: : //' | grep -v '^done$' | tee "$B/said"
grep -aA12 "FATAL EXCEPTION" "$B/log" && exit 1
[ "$(grep -c ^pass "$B/said")" = 26 ] && ! grep -q ^FAIL "$B/said"
