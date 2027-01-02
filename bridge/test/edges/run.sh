#!/bin/bash
# The camera's hole, areas that an app keeps from the gesture for Back, dialogs and the bars, buttons at the side. Exits 1 if a check fails.
set -uo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-edges.XXXXXX)"  # a short path: sockets allow 103 characters
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
javac -nowarn -Xlint:-options --release 17 -cp "$JAR" -d "$B/c" src/*.java 2>&1 | grep -v ^Note; find "$B/c" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --output "$B" || exit 1
for TARGET in 28 34 36; do
  sed "s/targetSdkVersion=\"36\"/targetSdkVersion=\"$TARGET\"/" AndroidManifest.xml > "$B/$TARGET.xml"
  "$BT/aapt2" link -o "$B/u$TARGET.apk" -I "$JAR" --manifest "$B/$TARGET.xml" && (cd "$B" && zip -q "u$TARGET.apk" classes.dex)
  "$BT/zipalign" -f 4 "$B/u$TARGET.apk" "$B/z$TARGET.apk"
  "$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/$TARGET.apk" "$B/z$TARGET.apk" 2>/dev/null || exit 1
done
one() { # TARGET BARS
  local NAME="edgestest-$1-$2-$$" LOG="$B/$1-$2.log" RESULT BUS="$B/$1$2"
  mkdir "$BUS"; echo "720 1560 340 16 380 56" > "$BUS/holes"
  echo "{\"name\":\"edges\",\"width\":720,\"height\":1560,\"densityDpi\":280,\"systemBars\":true,\"statusBarHeight\":36,\"navigationBarHeight\":$([ "$2" = gestures ] && echo 24 || echo 48),\"apiLevel\":37,\"locale\":\"en-US\",\"night\":false,\"fontScale\":1.0,\"refreshRate\":120}" > "$B/$1-$2.json"
  APKBOX_BUS="$BUS" APKBOX_INSTANCE="$NAME" DYLD_INSERT_LIBRARIES="$PWD/../../bridge.dylib" \
    "$CAPDROID_ENGINE" run "$B/$1.apk" --instance "$NAME" --fresh --headless --timeout 100 --profile "$B/$1-$2.json" >"$LOG" 2>&1 &
  local APP=$!
  for _ in $(seq 200); do [ -S "$BUS/$NAME.screen" ] && grep -q "resumed component" "$LOG" && break; sleep .1; done; sleep .5
  python3 check.py "$BUS" "$NAME" "$LOG" "$1" "$2"; RESULT=$?
  "$CAPDROID_ENGINE" ctl "$NAME" quit >/dev/null 2>&1; wait $APP
  "$CAPDROID_ENGINE" reset "$NAME" >/dev/null 2>&1; rm -f "$DROIDSIM_ROOT"/run/"$NAME"/.lock; rmdir "$DROIDSIM_ROOT"/run/"$NAME" 2>/dev/null
  return $RESULT
}
window() {
  xcrun swiftc -swift-version 5 -target arm64-apple-macos14 main.swift ../../../screen/{edges,gestures,plain,skin,toolbar}.swift -o "$B/window" 2>"$B/window.log" || { cat "$B/window.log"; return 1; }
  "$B/window" && python3 phone.py "$B"
}
JOBS=()
window & JOBS+=($!)
one 28 gestures & JOBS+=($!); one 34 gestures & JOBS+=($!); one 36 gestures & JOBS+=($!); one 34 buttons & JOBS+=($!)
RESULT=0; for JOB in "${JOBS[@]}"; do wait "$JOB" || RESULT=1; done
[ $RESULT = 0 ] && rm -rf "$B" || echo "logs: $B"
exit $RESULT
