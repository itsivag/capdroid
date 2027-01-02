#!/bin/bash
# Two ordinary test apps in two apksim processes: the client uses the server through the bridge. Exits 1 if a check fails.
set -uo pipefail
cd "$(dirname "$0")"
. ./engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-ipc.XXXXXX)"  # a short path: sockets allow 103 characters
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
make() (
  javac -nowarn --release 17 -cp "$JAR" -d "$B/$1/c" "$1"/src/*.java || exit 1
  find "$B/$1/c" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --output "$B/$1"
  "$BT/aapt2" link -o "$B/$1/u.apk" -I "$JAR" --manifest "$1/AndroidManifest.xml"
  (cd "$B/$1" && zip -q u.apk classes.dex)
  "$BT/zipalign" -f 4 "$B/$1/u.apk" "$B/$1/a.apk"
  "$BT/apksigner" sign --v4-signing-enabled false --ks ../../launcher/debug.keystore --ks-pass pass:android --out "$B/$1.apk" "$B/$1/a.apk"
)
make server & make client & wait
[ -f "$B/server.apk" ] && [ -f "$B/client.apk" ] || exit 1
app() { APKBOX_BUS="$B/bus" DYLD_INSERT_LIBRARIES="$PWD/../bridge.dylib" "$CAPDROID_ENGINE" run "$B/$1.apk" --instance "ipctest-$1-$$" --fresh --headless --timeout "$2" >"$B/$1.log" 2>&1; }
app server 45 &
for _ in $(seq 100); do grep -q "resumed component" "$B/server.log" 2>/dev/null && break; sleep .1; done
app client 40 & CLIENT=$!
for _ in $(seq 350); do grep -q "IPCTEST *: done" "$B/client.log" 2>/dev/null && break; sleep .1; done
"$CAPDROID_ENGINE" ctl "ipctest-client-$$" quit >/dev/null 2>&1; "$CAPDROID_ENGINE" ctl "ipctest-server-$$" quit >/dev/null 2>&1; wait
grep -h "IPCTEST" "$B/client.log" | sed 's/.*IPCTEST *: //'
for each in server client; do grep -hE "apkbox-bridge|capdroid bridge:|FATAL" "$B/$each.log" | sed "s/^.*apkbox-bridge: /$each: /" | head -"${LOG:-25}"; "$CAPDROID_ENGINE" reset "ipctest-$each-$$" >/dev/null 2>&1; rm -f "$DROIDSIM_ROOT"/run/"ipctest-$each-$$"/.lock; rmdir "$DROIDSIM_ROOT"/run/"ipctest-$each-$$" 2>/dev/null; done
echo "logs: $B"
grep -q "IPCTEST *: done" "$B/client.log" && ! grep -q "IPCTEST *: FAIL" "$B/client.log"
