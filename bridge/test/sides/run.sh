#!/bin/bash
# Services with android:isolatedProcess run in processes of their own, and in the app's when there is no phone to start one.
set -uo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-sides.XXXXXX)"; N="sides-t$$"  # a short path: sockets allow 103 characters
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
clean() { for n in "$N" "$N-0"; do "$CAPDROID_ENGINE" reset "$n" >/dev/null 2>&1; rm -f "$DROIDSIM_ROOT"/run/"$n"/.lock; rmdir "$DROIDSIM_ROOT"/run/"$n" 2>/dev/null; done; }
trap clean EXIT
javac -nowarn -Xlint:-options --release 17 -cp "$JAR" -d "$B/c" src/*.java || exit 1
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class') || exit 1
"$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest AndroidManifest.xml || exit 1
(cd "$B" && zip -q u.apk classes.dex)
"$BT/zipalign" -f 4 "$B/u.apk" "$B/a.apk"
"$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/sides.apk" "$B/a.apk" || exit 1
"$CAPDROID_ENGINE" install --instance "$N" "$B/sides.apk" >/dev/null || exit 1
code=0
APKBOX_BUS="$B/b0" DYLD_INSERT_LIBRARIES="$PWD/../../bridge.dylib" "$CAPDROID_ENGINE" run "$B/sides.apk" --instance "$N-0" --headless --timeout 12 -- --ez alone true > "$B/alone.log" 2>&1 &
/usr/bin/python3 phone.py "$B" "$N" > "$B/result" 2>&1 || code=1
wait
cat "$B/result"
echo "without a phone:"; sed -n 's/.*SIDES *: //p' "$B/alone.log"
grep -q "SIDES *: done" "$B/alone.log" && ! grep -q "SIDES *: FAIL" "$B/alone.log" || { echo "FAIL without a phone"; code=1; }
if [ $code = 0 ]; then rm -rf "${B:?}"; else echo "logs: $B"; fi
exit $code
