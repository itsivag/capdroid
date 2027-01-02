#!/bin/bash
# Real native engine, actual Gboard, isolated fixture. Never modifies the user's phone.
set -euo pipefail
cd "$(dirname "$0")"
: "${CAPDROID_ENGINE:?set CAPDROID_ENGINE to the native capdroid-engine binary}"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21)}"
B=$(mktemp -d /tmp/cd-ime-fixture-XXXXXX); mkdir "$B/classes"
export DROIDSIM_ROOT="$B/runs" CAPDROID_GBOARD=on
"$JAVA_HOME/bin/javac" -nowarn --release 17 -cp "$JAR" -d "$B/classes" src/*.java
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/classes" -name '*.class')
"$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest AndroidManifest.xml
(cd "$B" && zip -q u.apk classes.dex)
"$BT/zipalign" -f 4 "$B/u.apk" "$B/z.apk"
"$BT/apksigner" sign --v4-signing-enabled false --ks ../../../../launcher/debug.keystore --ks-pass pass:android --out "$B/a.apk" "$B/z.apk"
"$CAPDROID_ENGINE" run "$B/a.apk" --instance ime-fixture --headless --timeout 35 >"$B/log" 2>&1 || true
grep 'IMETEST' "$B/log" | cut -c1-180 || true
if [ "$(grep -c 'IMETEST.*: pass ' "$B/log")" = 5 ] && ! grep -q 'IMETEST.*: FAIL' "$B/log"; then
  echo 'IME lifecycle fixture passed (5 checks)'
else
  echo "IME lifecycle fixture failed; logs: $B/log" >&2
  exit 1
fi
"$CAPDROID_ENGINE" run "$B/a.apk" --instance connection-input-fixture --activity org.capdroid.test.ime.ConnectionInput --headless --timeout 20 >"$B/connection-log" 2>&1 || true
grep 'CONNECTIONTEST' "$B/connection-log" | cut -c1-180 || true
if [ "$(grep -c 'CONNECTIONTEST.*: pass ' "$B/connection-log")" != 4 ] || grep -q 'CONNECTIONTEST.*: FAIL' "$B/connection-log"; then
  echo "Input connection fixture failed; logs: $B/connection-log" >&2
  exit 1
fi
# WebView needs shared-memory creation, which restricted build executors may deny.
[ "${CAPDROID_TEST_WEBVIEW:-0}" = 1 ] || exit 0
"$CAPDROID_ENGINE" run "$B/a.apk" --instance web-input-fixture --activity org.capdroid.test.ime.WebInput --headless --timeout 45 >"$B/web-log" 2>&1 || true
grep 'WEBINPUTTEST' "$B/web-log" | cut -c1-180 || true
if [ "$(grep -c 'WEBINPUTTEST.*: pass ' "$B/web-log")" = 2 ] && ! grep -q 'WEBINPUTTEST.*: FAIL' "$B/web-log"; then
  echo 'WebView input fixture passed (2 checks)'
else
  echo "WebView input fixture failed; logs: $B/web-log" >&2
  exit 1
fi
