#!/bin/bash
# The phone's camera, with a picture in place of the Mac's camera: which way up it is, that it stops, and what there is without one.
set -euo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
LIBRARY="$PWD/../../bridge.dylib"; KEY="$PWD/../../../launcher/debug.keystore"
B="$(mktemp -d /tmp/apkbox-camera.XXXXXX)"    # short, for the names of the sockets
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
WITH="phone0 phone1 tablet0 tablet1 old0 old1 oldtablet surface0 surface1 surfacetablet zoom0 zoom1 crash crashold"; ALL="$WITH denied ndk nowindow off"; HELPERS=""
clean() {
  for i in $ALL; do
    "$CAPDROID_ENGINE" reset "cameratest$$-$i" >/dev/null 2>&1 || true
    rm -f "$DROIDSIM_ROOT"/run/cameratest$$-$i/.lock; rmdir "$DROIDSIM_ROOT"/run/cameratest$$-$i 2>/dev/null || true
  done
}
trap 'kill $HELPERS 2>/dev/null || true; wait 2>/dev/null || true; clean; rm -rf "${B:?}"' EXIT
clean
javac -nowarn --release 17 -cp "$JAR" -d "$B/c" src/*.java 2>/dev/null
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class')
"$BT/aapt2" link -o "$B/app.zip" -I "$JAR" --manifest AndroidManifest.xml
CC="$(ls "$SDK"/ndk/*/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android34-clang | sort -V | tail -1)"
mkdir -p "$B/lib/arm64-v8a"; "$CC" -shared -fPIC -Wl,-z,max-page-size=16384 ndk.c -o "$B/lib/arm64-v8a/libndk.so" -lcamera2ndk
(cd "$B" && zip -q app.zip classes.dex && zip -q0r app.zip lib)
"$BT/zipalign" -P 16 -f 4 "$B/app.zip" "$B/app.0"
"$BT/apksigner" sign --v4-signing-enabled false --ks "$KEY" --ks-pass pass:android --out "$B/app.apk" "$B/app.0" 2>/dev/null
for i in $ALL; do mkdir "$B/$i"; done
for i in $WITH denied ndk; do python3 window.py "$B/$i" & HELPERS="$HELPERS $!"; done
for i in $WITH denied ndk; do for n in $(seq 50); do [ -e "$B/$i/log" ] && break; sleep 0.1; done; done
run() { # NAME PROFILE [SETTING=VALUE…] -- EXTRA…
  local name=$1 profile=$2 set=(); shift 2
  while [ "$1" != -- ]; do set+=("$1"); shift; done; shift
  env APKBOX_BUS="$B/$name" APKBOX_INSTANCE="cameratest$$-$name" ${set[@]+"${set[@]}"} DYLD_INSERT_LIBRARIES="$LIBRARY" \
    "$CAPDROID_ENGINE" run "$B/app.apk" --instance "cameratest$$-$name" --profile $profile --headless --timeout 50 $([ $name != denied ] || echo --deny-permissions=android.permission.CAMERA) -- --es bus "$B/$name" "$@" > "$B/$name.txt" 2>&1 || true
}
# The app asks for the display to be turned, as only the outside can do that. It counts its wishes.
turner() {
  local name=$1 n=1
  while [ -d "$B/$name" ]; do
    if [ -s "$B/$name/turn$n" ]; then python3 ctl.py "cameratest$$-$name" "rotate $(cat "$B/$name/turn$n")" || true; n=$((n + 1)); fi
    sleep 0.05
  done
}
JOBS=""
for camera in 0 1; do for device in phone tablet; do
  turner $device$camera & HELPERS="$HELPERS $!"
  run $device$camera $device -- --es mode $camera & JOBS="$JOBS $!"
done; done
run nowindow phone -- --es mode none & JOBS="$JOBS $!"
run off phone APKBOX_CAMERA=off -- --es mode off & JOBS="$JOBS $!"
run crash phone -- --es crash yes & JOBS="$JOBS $!"
run crashold phone -- --es crash old & JOBS="$JOBS $!"
run denied phone -- --es mode denied & JOBS="$JOBS $!"
run ndk phone -- --es mode ndk & JOBS="$JOBS $!"
wait $JOBS; JOBS=""
for i in 0 1; do for mode in old surface zoom; do
  turner $mode$i & HELPERS="$HELPERS $!"
  run $mode$i phone -- --es mode $mode$i & JOBS="$JOBS $!"
done; done
for mode in old surface; do
  turner ${mode}tablet & HELPERS="$HELPERS $!"
  run ${mode}tablet tablet -- --es mode ${mode}1 & JOBS="$JOBS $!"
done
wait $JOBS
bad=0
for i in $ALL; do
  grep -o 'CAMERATEST *: .*' "$B/$i.txt" | sed "s/^CAMERATEST *: //" | grep -v "^done" | sed -E "s/^(ok|FAIL) +/&$i: /" || true
  [[ $i = crash* ]] || grep -q 'CAMERATEST *: done' "$B/$i.txt" && ! grep -q 'CAMERATEST *: FAIL' "$B/$i.txt" || { echo "FAIL  $i did not finish well"; tail -15 "$B/$i.txt" | cut -c1-300; bad=1; }
done
if grep "writable file" "$B"/*.txt; then echo "FAIL  Android refused a library"; bad=1; fi
sleep 0.3
for i in $WITH; do
  o=$(grep -c '^open' "$B/$i/log" || true); c=$(grep -c '^close' "$B/$i/log" || true)
  if [ "$o" -gt 0 ] && [ "$o" = "$c" ]; then echo "ok    $i: the camera was closed each time ($o)"; else echo "FAIL  $i: opened $o times and closed $c"; bad=1; fi
done
for i in denied ndk; do
  if grep -q '^open' "$B/$i/log"; then echo "FAIL  $i: the camera was opened"; bad=1; else echo "ok    $i: the camera stayed off"; fi
done
exit $bad
