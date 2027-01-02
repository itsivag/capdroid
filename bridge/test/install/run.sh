#!/bin/bash
# Installing and removing apps on phones without a window (user.py), as an app, the user and the Mac do it. Four phones
# run at the same time, one for each part, unless some are named: run.sh "session remove change wrong".
# Exits 1 if a check fails. Close the phone of another copy of this test first: the test apps are installed for all phones.
#   KEEP=1 keeps the logs      SHOTS=FOLDER saves pictures of the sheets
set -uo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-inst-XXXXXX)"  # a short path: sockets allow 103 characters
. ../engine.sh
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
keytool -genkeypair -keystore "$B/other.keystore" -storepass android -keypass android -alias other -keyalg RSA -dname CN=Other >/dev/null 2>&1
code() ( # SOURCES
  javac -nowarn -Xlint:-options --release 17 -cp "$JAR" -d "$B/$1/c" "$1"/*.java || exit 1
  find "$B/$1/c" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --output "$B/$1"
)
pack() ( # NAME SOURCES or "", KEYS, sed script for the manifest in $5
  mkdir "$F/$1.d"; sed "$4" "$5/AndroidManifest.xml" > "$F/$1.d/AndroidManifest.xml"
  "$BT/aapt2" link -o "$F/$1.d/u.apk" -I "$JAR" --manifest "$F/$1.d/AndroidManifest.xml" || exit 1
  [ -n "$2" ] && zip -qj "$F/$1.d/u.apk" "$B/$2/classes.dex"
  "$BT/zipalign" -f 4 "$F/$1.d/u.apk" "$F/$1.d/a.apk"
  "$BT/apksigner" sign --v4-signing-enabled false --ks "$3" --ks-pass pass:android --out "$F/$1.apk" "$F/$1.d/a.apk"
)
KEYS=../../../launcher/debug.keystore
MAY='s|<!-- PERMISSIONS -->|<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES"/><uses-permission android:name="android.permission.REQUEST_DELETE_PACKAGES"/>|'
code asker & code target & wait
SHOWN='s|<!-- ACTIVITY -->|<activity android:name="installs.Main" android:exported="true"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter><intent-filter><action android:name="android.intent.action.VIEW"/><category android:name="android.intent.category.BROWSABLE"/><category android:name="android.intent.category.DEFAULT"/><data android:scheme="ROOT.target"/></intent-filter></activity>|;s/CODE//'
asker() { pack "$1" asker $KEYS "s/ROOT/$ROOT/g;s/NAME/$2/g;s/VERSION/$3/g;s/LABEL/$4$N/;$5" asker; }
target() { pack "$1" target "$2" "$SHOWN;s/ROOT/$ROOT/g;s/LABEL/Target$N/;s/VERSION/$3/g;s/SPLIT/$4/" target; }
phone() (  # NUMBER PART, with apps of its own
  N=$1 ROOT="dev.apkbox.inst$1"; F="$B/$N"; mkdir -p "$F/home"
  asker asker1 asker 1 Store "$MAY" & asker asker2 asker 2 Store "$MAY" & asker plain1 plain 1 Plain "" &
  target one $KEYS 1 "" & target two $KEYS 2 "" & target other "$B/other.keystore" 3 "" & target base $KEYS 4 'android:isSplitRequired="true"' &
  pack part "" $KEYS "s/ROOT/$ROOT/;s/VERSION/4/g;s/SPLIT/split=\"extra\"/;s/CODE/android:hasCode=\"false\"/;s/ android:label=\"LABEL\" android:theme=\"[^\"]*\"//;/uses-permission/d" target & wait
  for each in asker1 asker2 plain1 one two other base part; do [ -f "$F/$each.apk" ] || { echo "no $each.apk"; exit 1; }; done
  echo '{"microg": false, "browser": false, "camera": "off", "gallery": false, "dark": false, "volume": 0}' > "$F/home/config.json"
  APKBOX_HOME="$F/home" APKBOX_HOME_INSTANCE="apkbox-inst$N-$$" /usr/bin/python3 -B user.py "$F" $ROOT $N $2; code=$?
  for each in $ROOT.{asker,plain,target} apkbox-inst$N-$$; do
    ../../../capdroid raw -- reset $each >/dev/null 2>&1; rm -f "$DROIDSIM_ROOT/run/$each/.lock"; rmdir "$DROIDSIM_ROOT/run/$each" 2>/dev/null
  done
  exit $code
)
code=0 phones=()
for part in ${1:-session remove change wrong}; do
  phone ${#phones[@]} $part > "$B/$part.txt" 2>&1 & phones+=("$!:$part")
done
for each in "${phones[@]}"; do
  wait ${each%%:*} || code=1
  echo "${each#*:}:"; cat "$B/${each#*:}.txt"
done
if [ $code = 0 ] && [ -z "${KEEP:-}" ]; then rm -rf "$B"; else echo "logs: $B"; fi
exit $code
