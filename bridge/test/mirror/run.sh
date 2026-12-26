#!/bin/bash
# The phone in Android Studio's Running Devices window: a phone without a window, and a stand-in for Studio that takes its steps through
# adb, decodes the video, and sends touches and keys. Studio is not needed. Needs CapDroid.app and the built library.
# Exits 1 if a check fails.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH" ANDROID_CLI_APKSIM=1
B="$(mktemp -d /tmp/apkbox-mir.XXXXXX)"  # a short path: sockets allow 103 characters
trap 'rm -f "${B:?}"/home/.android; rm -rf "${B:?}"' EXIT
swiftc -O decode.swift -o "$B/decode" 2>/dev/null & 
javac -nowarn --release 17 -cp "$JAR" -d "$B/c" src/*.java
find "$B/c" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --output "$B"
make() {    # name package
    sed "s/dev\.apkbox\.mirrored/$2/" AndroidManifest.xml > "$B/AndroidManifest.xml"
    "$BT/aapt2" link -o "$B/$1.u.apk" -I "$JAR" --manifest "$B/AndroidManifest.xml"
    (cd "$B" && zip -q "$1.u.apk" classes.dex)
    "$BT/zipalign" -f 4 "$B/$1.u.apk" "$B/$1.a.apk"
    "$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/$1.apk" "$B/$1.a.apk"
}
make first dev.apkbox.mirrored
make second dev.apkbox.second
wait
python3 -B check.py "$B" "$PWD/../../.."
