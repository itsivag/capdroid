#!/bin/bash
# Shortcuts, pinned shortcuts and widgets on phones without a window (user.py). One phone for each part, at the same time,
# unless some are named: run.sh "shortcuts pins widgets arrange". Exits 1 if a check fails.
#   KEEP=1 keeps the logs      SHOTS=FOLDER saves pictures of the home screen
set -uo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export APKBOX_WIDGET_PERIOD=8000
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-hs-XXXXXX)"  # a short path: sockets allow 103 characters
. ../engine.sh
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
KEYS=../../../launcher/debug.keystore
javac -nowarn -Xlint:-options --release 17 -cp "$JAR" -d "$B/c" app/*.java || exit 1
find "$B/c" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --output "$B" || exit 1
pack() ( # NAME VERSION, sed script
  D="$F/$1.d"; cp -R app "$D"; find "$D" -name '*.xml' -exec sed -i '' "s/ROOT/$ROOT/g;s/VERSION/$2/g;s/NUMBER/${ROOT##*guest}/g;$3" {} +
  "$BT/aapt2" compile --dir "$D/res" -o "$D/r.zip" && "$BT/aapt2" link -o "$D/u.apk" -I "$JAR" --manifest "$D/AndroidManifest.xml" "$D/r.zip" || exit 1
  zip -qj "$D/u.apk" "$B/classes.dex"; "$BT/zipalign" -f 4 "$D/u.apk" "$D/a.apk"
  "$BT/apksigner" sign --v4-signing-enabled false --ks "$KEYS" --ks-pass pass:android --out "$F/$1.apk" "$D/a.apk"
)
clean() { ../../../capdroid raw -- reset $1 >/dev/null 2>&1; rm -f "$DROIDSIM_ROOT/run/$1/.lock"; rmdir "$DROIDSIM_ROOT/run/$1" 2>/dev/null; }
phone() ( # NUMBER PART
  ROOT="dev.apkbox.guest$1"; F="$B/$1"; mkdir -p "$F/home"
  clean $ROOT    # left by a run that was stopped
  pack one 1 "" & pack two 2 's/"compose" android:icon/"write" android:icon/;s/@string\/compose"/@string\/second"/' & wait
  echo '{"microg": false, "browser": false, "camera": "off", "gallery": false, "dark": false, "volume": 0}' > "$F/home/config.json"
  APKBOX_HOME="$F/home" APKBOX_HOME_INSTANCE="apkbox-guest$1-$$" /usr/bin/python3 -B user.py "$F" $ROOT $2; code=$?
  clean $ROOT; clean apkbox-guest$1-$$
  exit $code
)
code=0 phones=()
for part in ${1:-shortcuts pins widgets arrange}; do
  phone ${#phones[@]} $part > "$B/$part.txt" 2>&1 & phones+=("$!:$part")
done
for each in "${phones[@]}"; do
  wait ${each%%:*} || code=1
  echo "${each#*:}:"; cat "$B/${each#*:}.txt"
done
if [ $code = 0 ] && [ -z "${KEEP:-}" ]; then rm -rf "$B"; else echo "logs: $B"; fi
exit $code
