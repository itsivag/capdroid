#!/bin/bash
# Three ordinary test apps that open each other's screens, share, and send broadcasts, with a small phone around them
# (phone.py). Exits 1 if a check fails. Two such phones run at the same time, each with half of the parts, unless some
# are named: run.sh apps,screens,links,broadcasts,background,sheets,files,own. "own,audit" also logs what the system says.
set -uo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-apps-XXXXXX)"  # a short path: sockets allow 103 characters
engine=("$CAPDROID_ENGINE")
export DROIDSIM_ROOT="$B/runs"
make() (
  javac -nowarn -Xlint:-options --release 17 -cp "$JAR" -d "$B/$1/c" "$1"/src/*.java || exit 1
  find "$B/$1/c" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --output "$B/$1"
  "$BT/aapt2" link -o "$B/$1/u.apk" -I "$JAR" --manifest "$1/AndroidManifest.xml"
  (cd "$B/$1" && zip -q u.apk classes.dex)
  "$BT/zipalign" -f 4 "$B/$1/u.apk" "$B/$1/a.apk"
  "$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/$1.apk" "$B/$1/a.apk"
)
make one & make two & make three & wait
[ -f "$B/one.apk" ] && [ -f "$B/two.apk" ] && [ -f "$B/three.apk" ] || exit 1
mkdir "$B/saved"
code=0 phones=()
for parts in ${1:-apps,screens,links,broadcasts background,sheets,files,own}; do
  number=$$-${#phones[@]}
  /usr/bin/python3 phone.py "$B" $number $parts > "$B/$number.txt" 2>&1 & phones+=("$!:$number")
done
for each in "${phones[@]}"; do
  number=${each#*:}
  wait ${each%%:*} || code=1
  cat "$B/$number.txt"
  for app in one two three; do
    [ -n "${LOG:-}" ] && grep -hE "apkbox-bridge *:|capdroid bridge: .*failed|FATAL" "$B/apps-$app-$number.log" 2>/dev/null | sed "s/^.*apkbox-bridge *: /$app: /" | head -"$LOG"
    "${engine[@]}" reset "apps-$app-$number" >/dev/null 2>&1; rm -f "$DROIDSIM_ROOT"/run/"apps-$app-$number"/.lock; rmdir "$DROIDSIM_ROOT"/run/"apps-$app-$number" 2>/dev/null
  done
done
if [ $code = 0 ] && [ -z "${KEEP:-}" ]; then rm -rf "$B"; else echo "logs: $B"; fi
exit $code
