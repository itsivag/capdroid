#!/bin/bash
# What the system tells apps, on whole phones without a window, each in a home folder of its own, with stand-ins for the
# Mac's clock, zone and battery. The parts run at the same time, unless some are named: run.sh "choices events alarms memory play".
# Exits 1 if a check fails. KEEP=1 keeps the logs.
set -uo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH" ANDROID_CLI_APKSIM=1
B="$(mktemp -d /tmp/apkbox-sys-XXXXXX)"  # a short path: sockets allow 103 characters
trap '[ -n "${KEEP:-}" ] && echo "logs: $B" || rm -rf "${B:?}"' EXIT
javac -nowarn -Xlint:-options --release 17 -cp "$JAR" -d "$B/c" $(find src -name '*.java') || exit 1
find "$B/c" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --output "$B"
"$BT/aapt2" compile --dir res -o "$B/res.zip"
pack() { # NAME TARGET
  mkdir "$B/$1"; sed "s/NAME/$1/;s/TARGET/$2/" AndroidManifest.xml > "$B/$1/AndroidManifest.xml"
  [ $1 = two ] && sed -i '' 's|</application>|<meta-data android:name="com.google.android.gms.version" android:value="12451000"/></application>|' "$B/$1/AndroidManifest.xml"
  "$BT/aapt2" link -o "$B/$1/u.apk" -I "$JAR" --manifest "$B/$1/AndroidManifest.xml" "$B/res.zip" && zip -qj "$B/$1/u.apk" "$B/classes.dex"
  "$BT/zipalign" -f 4 "$B/$1/u.apk" "$B/$1/a.apk"
  "$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/$1.apk" "$B/$1/a.apk"
}
pack one 34 & pack two 34 & pack old 25 & pack never 34 & wait
code=0; running=()
for part in ${1:-choices events alarms memory play}; do
  mkdir "$B/$part"; ln -s "$HOME/.android" "$B/$part/.android"
  MICROG="${MICROG:-$HOME/.apkbox/microg}" HOME="$B/$part" /usr/bin/python3 -B phone.py $part "$B" > "$B/$part.txt" 2>&1 & running+=($!)
done
for each in "${running[@]}"; do wait "$each" || code=1; done
for part in ${1:-choices events alarms memory play}; do sed "s/^/$part: /" "$B/$part.txt"; done
exit $code
