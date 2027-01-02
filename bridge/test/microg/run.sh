#!/bin/bash
# run.sh MICROG.apk COMPANION.apk: microG and microG Companion in two apksim processes, and in a third an app that uses them through Google's own client
# library. The library comes from Gradle's cache, so some project must have used play-services-location 21.3.0.
set -uo pipefail
[ -f "${1:-}" ] && [ -f "${2:-}" ] || { echo "usage: $0 com.google.android.gms-….apk com.android.vending-….apk   (from github.com/microg/GmsCore/releases)"; exit 2; }
APK="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"; STORE="$(cd "$(dirname "$2")" && pwd)/$(basename "$2")"; cd "$(dirname "$0")"; HERE="$PWD"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-mg.XXXXXX)"; mkdir "$B/lib" "$B/c"; CACHE="$HOME/.gradle/caches/modules-2/files-2.1"
engine=("$CAPDROID_ENGINE")
export DROIDSIM_ROOT="$B/runs"
# The cross-process suite needs a real phone socket; fail explicitly before
# compiling or starting apps if the execution environment prohibits it.
if ! python3 - "$B" <<'PY'
import os, socket, sys
path = os.path.join(sys.argv[1], 'socket-check')
with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as probe:
    probe.bind(path)
os.unlink(path)
PY
then
  echo 'microG integration requires Unix-domain socket binding in the test environment.' >&2
  echo "logs: $B" >&2
  exit 1
fi
add() { # group, name, version or nothing for the newest
  local x; for x in $(find "$CACHE/$1/$2/${3:-}" \( -name '*.aar' -o -name '*.jar' \) 2>/dev/null | grep -vE 'sources|javadoc|samples' | sort -Vr); do
    case "$x" in *.jar) cp "$x" "$B/lib/$2.jar"; return;; esac
    unzip -qop "$x" classes.jar > "$B/lib/$2.jar" 2>/dev/null; [ -s "$B/lib/$2.jar" ] && return
  done; echo "missing in Gradle's cache: $1:$2:${3:-any}"; exit 1; }
G=com.google.android.gms; add $G play-services-location 21.3.0; add $G play-services-base 18.5.0; add $G play-services-basement 18.5.0; add $G play-services-tasks 18.2.0; add $G play-services-ads-identifier 18.1.0
for m in core:core collection:collection-jvm fragment:fragment activity:activity lifecycle:lifecycle-common-jvm lifecycle:lifecycle-runtime-android lifecycle:lifecycle-viewmodel-android savedstate:savedstate arch.core:core-common annotation:annotation-jvm versionedparcelable:versionedparcelable; do add "androidx.${m%:*}" "${m#*:}"; done; add org.jetbrains.kotlin kotlin-stdlib
javac -nowarn -XDsuppressNotes --release 17 -cp "$JAR:$B/lib/*" -d "$B/c" src/*.java || exit 1
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name "*.class") "$B"/lib/*.jar >/dev/null 2>&1 || exit 1
"$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest AndroidManifest.xml; (cd "$B" && zip -q u.apk classes*.dex); "$BT/zipalign" -f 4 "$B/u.apk" "$B/a.apk"
"$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/client.apk" "$B/a.apk" 2>/dev/null
app() { local apk="$1" log="$2"; shift 2; APKBOX_BUS="$B/bus" APKBOX_INSTANCE="microgtest-$log-$$" DYLD_INSERT_LIBRARIES="$HERE/../../bridge.dylib" "${engine[@]}" run "$apk" --headless --timeout 50 "$@" > "$B/$log.log" 2>&1; }
app "$APK" gms --instance "microgtest-gms-$$" --no-activity &
app "$STORE" store --instance "microgtest-store-$$" --no-activity &
for _ in $(seq 150); do [ -S "$B/bus/20000.sock" ] && [ -S "$B/bus/20001.sock" ] && break; sleep .1; done
app "$B/client.apk" client --instance "microgtest-client-$$" &
for _ in $(seq 350); do grep -q "GMSTEST *: done" "$B/client.log" 2>/dev/null && break; sleep .1; done
for each in client store gms; do "${engine[@]}" ctl "microgtest-$each-$$" quit >/dev/null 2>&1; done; wait
grep -h "GMSTEST *: result" "$B/client.log" | sed 's/.*: result //'
for each in client store gms; do "${engine[@]}" reset "microgtest-$each-$$" >/dev/null 2>&1; R="$DROIDSIM_ROOT/run/microgtest-$each-$$"; rm -f "$R/.lock"; rmdir "$R" 2>/dev/null; done
echo "logs: $B"; [ "$(grep -h 'GMSTEST *: result' "$B/client.log" | grep -vcE 'ERROR|null|false')" = 8 ]
