#!/bin/bash
# The phone's files: test app one asks for them in the picker, a user (phone.py) taps, app two has files of its own to
# offer, and app three gets nothing. Then the phone starts again. Exits 1 if a check fails. SHOTS=FOLDER keeps pictures.
set -uo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-files-XXXXXX)"  # a short path: sockets allow 103 characters
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
make() (
  source=$2
  javac -nowarn -Xlint:-options --release 17 -cp "$JAR" -d "$B/$1/c" "src/$source"/*.java || exit 1
  find "$B/$1/c" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --output "$B/$1"
  sed "s/APP/$1/g" "$source.xml" > "$B/$1/AndroidManifest.xml"
  "$BT/aapt2" link -o "$B/$1/u.apk" -I "$JAR" --manifest "$B/$1/AndroidManifest.xml"
  (cd "$B/$1" && zip -q u.apk classes.dex)
  "$BT/zipalign" -f 4 "$B/$1/u.apk" "$B/$1/a.apk"
  "$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/$1.apk" "$B/$1/a.apk"
)
make one one & make two two & make three one & wait
[ -f "$B/one.apk" ] && [ -f "$B/two.apk" ] && [ -f "$B/three.apk" ] || exit 1
code=0
/usr/bin/python3 phone.py "$B" $$ || code=1
for app in one two three; do
  [ -n "${LOG:-}" ] && grep -hE "apkbox-bridge *:|capdroid bridge: .*failed|FATAL" "$B/files-$app-$$.log" 2>/dev/null | sed "s/^.*apkbox-bridge *: /$app: /" | head -"$LOG"
  "$CAPDROID_ENGINE" reset "files-$app-$$" >/dev/null 2>&1; rm -f "$DROIDSIM_ROOT"/run/"files-$app-$$"/.lock; rmdir "$DROIDSIM_ROOT"/run/"files-$app-$$" 2>/dev/null
done
if [ "$(cat "$B/files/Documents/Private.txt")" = private ] && [ "$(cat "$B/secret.txt")" = secret ]; then echo "pass the files outlive the apps"; else echo "FAIL files went with the apps"; code=1; fi
if [ $code = 0 ] && [ -z "${KEEP:-}" ]; then rm -rf "$B"; else echo "logs: $B"; fi
exit $code
