#!/bin/bash
# The code of an app is checked when it is installed, its process uses that, and it does not copy Android's boot image. Exits 1 if a check fails.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/capdroid-prepare.XXXXXX)"; trap 'rm -rf "${B:?}"' EXIT
. ../../../../bridge/test/engine.sh
mkdir "$B/apks"
javac -nowarn --release 17 -cp "$JAR" -d "$B/c" src/*/*.java
build() {   # NAME MANIFEST CLASSES
    mkdir "$B/$1"
    "$BT/d8" --min-api 34 --lib "$JAR" --classpath "$B/c" --output "$B/$1" $(find "$B/c/$3" -name '*.class')
    "$BT/aapt2" link -o "$B/$1/u.apk" -I "$JAR" --manifest "$2"
    (cd "$B/$1" && zip -q u.apk classes.dex)
    "$BT/zipalign" -f 4 "$B/$1/u.apk" "$B/$1/a.apk"
    "$BT/apksigner" sign --v4-signing-enabled false --ks ../../../../launcher/debug.keystore --ks-pass pass:android --out "$B/apks/$1.apk" "$B/$1/a.apk" 2>/dev/null
}
build base AndroidManifest.xml base
build more Split.xml more
python3 check.py "$B"
