#!/bin/bash
# Picture-in-picture: what the app sees, what capdroid does, and the picture in the window. Exits 1 if a check fails.
set -uo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-pip.XXXXXX)"  # a short path: sockets allow 103 characters
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
javac -nowarn -Xlint:-options --release 17 -cp "$JAR" -d "$B/c" src/*.java 2>&1 | grep -v ^Note; find "$B/c" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --output "$B" || exit 1
"$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest AndroidManifest.xml && (cd "$B" && zip -q u.apk classes.dex) && "$BT/zipalign" -f 4 "$B/u.apk" "$B/z.apk" \
  && "$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/pip.apk" "$B/z.apk" 2>/dev/null || exit 1
NAME="piptest-$$"; BUS="$B/bus"; mkdir "$BUS"; echo "720 1560 340 16 380 56" > "$BUS/holes"
echo '{"name":"pip","width":720,"height":1560,"densityDpi":280,"systemBars":true,"statusBarHeight":36,"navigationBarHeight":24,"apiLevel":37,"locale":"en-US","night":false,"fontScale":1.0,"refreshRate":120}' > "$B/profile.json"
start() { # NAME: a phone's app
  APKBOX_BUS="$BUS" APKBOX_INSTANCE="$1" DYLD_INSERT_LIBRARIES="$PWD/../../bridge.dylib" \
    "$CAPDROID_ENGINE" run "$B/pip.apk" --instance "$1" --fresh --headless --timeout 100 --profile "$B/profile.json" >"$B/$1.log" 2>&1 & APPS+=($!)
}
ready() { for _ in $(seq 200); do [ -S "$BUS/$1.tray" ] && [ -S "$BUS/$1.screen" ] && grep -q "PIP *: Main resume" "$B/$1.log" && break; sleep .1; done; sleep .5; }
window() {
  xcrun swiftc -swift-version 5 -target arm64-apple-macos14 main.swift ../../../screen/pip.swift -o "$B/window" 2>"$B/window.log" || { cat "$B/window.log"; return 1; }
  "$B/window"
}
APPS=() JOBS=(); start "$NAME"; start "$NAME-a"; start "$NAME-b"
window & JOBS+=($!)
(ready "$NAME"; python3 check.py "$BUS" "$NAME" "$B/$NAME.log") & JOBS+=($!)
(ready "$NAME-a"; ready "$NAME-b"; python3 phone.py "$BUS" "$B" "$NAME-a" "$NAME-b") & JOBS+=($!)
RESULT=0; for JOB in "${JOBS[@]}"; do wait "$JOB" || RESULT=1; done
for N in "$NAME" "$NAME-a" "$NAME-b"; do "$CAPDROID_ENGINE" ctl "$N" quit >/dev/null 2>&1; done; wait "${APPS[@]}"
for N in "$NAME" "$NAME-a" "$NAME-b"; do "$CAPDROID_ENGINE" reset "$N" >/dev/null 2>&1; rm -f "$DROIDSIM_ROOT"/run/"$N"/.lock; rmdir "$DROIDSIM_ROOT"/run/"$N" 2>/dev/null; done
[ $RESULT = 0 ] && rm -rf "$B" || echo "logs: $B"
exit $RESULT
