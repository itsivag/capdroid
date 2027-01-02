#!/bin/bash
# Alarms, jobs and notifications of an app whose process is killed, in its next process. Exits 1 if a check fails.
set -uo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-later.XXXXXX)"; ID="latertest-$$"; KEYS="${KEYSTORE:-../../../launcher/debug.keystore}"
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
javac -nowarn --release 17 -cp "$JAR" -d "$B/c" src/*.java || exit 1
find "$B/c" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --output "$B"
"$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest AndroidManifest.xml && (cd "$B" && zip -q u.apk classes.dex)
"$BT/zipalign" -f 4 "$B/u.apk" "$B/a.apk" && "$BT/apksigner" sign --v4-signing-enabled false --ks "$KEYS" --ks-pass pass:android --out "$B/later.apk" "$B/a.apk" || exit 1
app() { APKBOX_ALONE=1 APKBOX_INSTANCE=$ID APKBOX_BUS="$B/bus" DYLD_INSERT_LIBRARIES="$PWD/../../bridge.dylib" exec "$CAPDROID_ENGINE" run "$B/later.apk" --instance $ID --headless --timeout 60 "${@:2}" >"$B/$1.log" 2>&1; }
until_seen() { for _ in $(seq "$3"); do grep -q "$1" "$2" 2>/dev/null && return; sleep .1; done; echo "FAIL waited for $1"; }
ask() { python3 - "$B/bus/$ID.tray" "$@" <<'P'
import socket, struct, sys
s = socket.socket(socket.AF_UNIX); s.connect(sys.argv[1]); b = "\t".join(sys.argv[2:]).encode(); s.sendall(struct.pack(">I", len(b)) + b); s.recv(1)
P
}
key() { python3 -c 'import json,sys; print(next(n["key"] for n in json.load(open(sys.argv[1])) if n["title"] == sys.argv[2]))' "$B/bus/$ID.notes" "$1"; }
app one --fresh & 
until_seen "LATERTEST: ready" "$B/one.log" 200; until_seen "job 3 in run 1" "$B/one.log" 50; sleep 2.5
[ -f "$B/bus/$ID.wake" ] || { "$CAPDROID_ENGINE" ctl $ID quit; grep -E -A12 "W apkbox-bridge|FATAL" "$B/one.log" | cut -c30-250 | head -40; exit 1; }
cat "$B/bus/$ID.wake"; echo
pkill -9 -f "run/$ID(/launcher.conf| )"; wait 2>/dev/null
key "Note 3" > "$B/bus/$ID.gone"
app two --no-activity &
until_seen "received.*exact" "$B/two.log" 250; until_seen "job 2" "$B/two.log" 50; sleep 1
python3 -c 'import json,sys; print("notes", *sorted(n["title"] for n in json.load(open(sys.argv[1]))))' "$B/bus/$ID.notes"
ask action "$(key "Note 1")" 0 $'oui "d\'accord"'; ask dismiss "$(key "Note 1")"; ask open "$(key "Note 2")"; until_seen "opened 2" "$B/two.log" 80; sleep .5
python3 -c 'import json,sys; print("notes", *sorted(n["title"] for n in json.load(open(sys.argv[1]))))' "$B/bus/$ID.notes"
cat "$B/bus/$ID.wake"; echo
"$CAPDROID_ENGINE" ctl $ID quit >/dev/null 2>&1; wait
grep -h "LATERTEST" "$B"/{one,two}.log | sed 's/.*LATERTEST *: //' | tee "$B/said"
[ "$(grep -c "in run 1" "$B/said")" = 1 ] || echo "the first process did not end in time"
grep -hE "W apkbox-bridge|FATAL" "$B"/{one,two}.log | head -12
"$CAPDROID_ENGINE" reset $ID >/dev/null 2>&1; rm -f "$DROIDSIM_ROOT"/run/$ID/.lock; rmdir "$DROIDSIM_ROOT"/run/$ID 2>/dev/null
code=0
while read -r line; do grep -qxF "$line" "$B/said" && echo "ok    $line" || { echo "FAIL  $line"; code=1; }; done <<'W'
far alarm known
jobs 3, in space 1
received é "exact" inner in run 2
job 1 in run 2
job 2 work in run 2
job 3 in run 2
received é "delete3" inner in run 2
received é "reply1" inner answer oui "d'accord" in run 2
received é "delete1" inner in run 2
opened 2 in run 2
W
for no in FAIL canceled "delete4"; do grep -q "$no" "$B/said" && { echo "FAIL  unexpected: $no"; code=1; }; done
echo "logs: $B"; exit $code
