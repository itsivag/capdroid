#!/bin/bash
# The direct line between an app and capdroid's window: touches, pictures, turning, and coming back. Exits 1 if a check fails.
set -uo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH" ANDROID_CLI_APKSIM=1
B="$(mktemp -d /tmp/apkbox-touch.XXXXXX)"; NAME="touchtest-$$"  # a short path: sockets allow 103 characters
javac -nowarn --release 17 -cp "$JAR" -d "$B/c" src/*.java && find "$B/c" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --output "$B" || exit 1
"$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest AndroidManifest.xml && (cd "$B" && zip -q u.apk classes.dex)
"$BT/zipalign" -f 4 "$B/u.apk" "$B/a.apk"
"$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/touch.apk" "$B/a.apk" 2>/dev/null
[ -f "$B/touch.apk" ] || exit 1
echo '{"name":"touch","width":720,"height":1560,"densityDpi":280,"systemBars":true,"statusBarHeight":36,"navigationBarHeight":24,"apiLevel":37,"locale":"en-US","night":false,"fontScale":1.0,"refreshRate":120}' > "$B/phone.json"
APKBOX_BUS="$B/bus" APKBOX_INSTANCE="$NAME" DYLD_INSERT_LIBRARIES="$PWD/../../bridge.dylib" \
  android apksim -- run "$B/touch.apk" --instance "$NAME" --fresh --headless --timeout 55 --profile "$B/phone.json" >"$B/log" 2>&1 &
for _ in $(seq 150); do [ -S "$B/bus/$NAME.screen" ] && grep -q "resumed component" "$B/log" && break; sleep .1; done; sleep .5
python3 check.py "$B/bus" "$NAME" "$B/log"; RESULT=$?
android apksim -- ctl "$NAME" quit >/dev/null 2>&1; wait
android apksim -- reset "$NAME" >/dev/null 2>&1; rm -f ~/.apksim/run/"$NAME"/.lock; rmdir ~/.apksim/run/"$NAME" 2>/dev/null
[ $RESULT = 0 ] && rm -rf "$B" || echo "logs: $B"
exit $RESULT
