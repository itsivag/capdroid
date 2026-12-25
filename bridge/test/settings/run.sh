#!/bin/bash
# The Settings app: its pages, what they change, and the intents that apps open them with. Runs a phone of its own, without a window. Exits 1 if a check fails.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH" ANDROID_CLI_APKSIM=1
B="$(mktemp -d /tmp/apkbox-set.XXXXXX)"; KEY="$PWD/../../../launcher/debug.keystore"
trap 'rm -rf "${B:?}"' EXIT
build() { # SOURCE NAME [TARGET]
  mkdir -p "$B/$2"
  sed -e "s/dev.apkbox.NAME/dev.apkbox.$2/" -e "s/\"NAME\"/\"$2\"/" -e "s/TARGET/${3:-}/" "$1/AndroidManifest.xml" > "$B/$2/AndroidManifest.xml"
  javac -nowarn --release 17 -cp "$JAR" -d "$B/$2/c" "$1"/src/*.java
  "$BT/d8" --min-api 34 --lib "$JAR" --output "$B/$2" $(find "$B/$2/c" -name '*.class')
  "$BT/aapt2" link -o "$B/$2/u.apk" -I "$JAR" --manifest "$B/$2/AndroidManifest.xml"
  (cd "$B/$2" && zip -q u.apk classes.dex)
  "$BT/zipalign" -f 4 "$B/$2/u.apk" "$B/$2/a.apk"
  "$BT/apksigner" sign --v4-signing-enabled false --ks "$KEY" --ks-pass pass:android --out "$B/$2.apk" "$B/$2/a.apk" 2>/dev/null
}
build changer changer
javap -constants -cp "$JAR" android.provider.Settings | sed -nE 's/.* ACTION_[A-Z_]* = "(.*)";/\1/p' > "$B/public.txt"
[ "${1:-}" = build ] && { trap - EXIT; echo "$B"; exit; }
PYTHONPATH=../permissions python3 -B check.py "$B" "$PWD/../../.."
