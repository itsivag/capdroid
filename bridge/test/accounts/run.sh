#!/bin/bash
# Native-only, isolated account service test. Synthetic credentials; no user account data.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/capdroid-accounts-XXXXXX)"
trap 'rm -rf "$B"' EXIT
javac --release 17 -cp "$JAR" -d "$B/classes" src/*.java
find "$B/classes" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --output "$B"
"$BT/aapt2" compile --dir res -o "$B/res.zip"
"$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest AndroidManifest.xml "$B/res.zip"
(cd "$B" && zip -q u.apk classes.dex)
"$BT/zipalign" -f 4 "$B/u.apk" "$B/z.apk"
"$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/a.apk" "$B/z.apk"
if [ "${1:-}" = --build-only ]; then echo "account fixture build passed"; exit 0; fi
: "${CAPDROID_ENGINE:?set CAPDROID_ENGINE to the independently built engine executable}"
export DROIDSIM_ROOT="$B/runs" APKBOX_BUS="$B/bus" DYLD_INSERT_LIBRARIES="$PWD/../../bridge.dylib"
unset ANDROID_CLI_APKSIM
mkdir -p "$APKBOX_BUS"
N="account-fixture"
for phase in write read; do
  args=("$B/a.apk" --fresh)
  if [ "$phase" = read ]; then args=("dev.apkbox.accounts.fixture"); fi
  "$CAPDROID_ENGINE" run "${args[@]}" --instance "$N" --headless --timeout 30 --es phase "$phase" > "$B/$phase.log" 2>&1 &
  pid=$!
  while kill -0 "$pid" 2>/dev/null && ! grep -q 'ACCOUNTTEST.*done ' "$B/$phase.log"; do sleep .2; done
  "$CAPDROID_ENGINE" ctl "$N" quit >/dev/null 2>&1 || true
  wait "$pid" || true
  grep 'ACCOUNTTEST' "$B/$phase.log" || { echo "fixture did not reach account tests"; tail -25 "$B/$phase.log"; exit 1; }
  count=10; [ "$phase" = read ] && count=7
  grep -q "ACCOUNTTEST.*done $count 0" "$B/$phase.log"
done
echo "account fixture passed (17 checks across restart)"
