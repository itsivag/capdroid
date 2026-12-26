#!/bin/bash
# build.sh FOLDER: the test apps, debuggable.apk, second.apk and release.apk, the same but for the package and, the last one, for
# android:debuggable.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
B="$1"
mkdir -p "$B/c" "$B/release" "$B/second"
javac -g -nowarn -Xlint:-options --release 17 -cp "$JAR" -d "$B/c" app/src/*.java
find "$B/c" -name '*.class' -print0 | xargs -0 "$BT/d8" --debug --min-api 34 --lib "$JAR" --output "$B"
sed -e 's/ android:debuggable="true"//' -e 's/dev\.apkbox\.debugme/dev.apkbox.release/' app/AndroidManifest.xml > "$B/release/AndroidManifest.xml"
sed -e 's/dev\.apkbox\.debugme/dev.apkbox.second/' app/AndroidManifest.xml > "$B/second/AndroidManifest.xml"
make() {    # name manifest
    "$BT/aapt2" link -o "$B/$1.u.apk" -I "$JAR" --manifest "$2"
    (cd "$B" && zip -q "$1.u.apk" classes.dex)
    "$BT/zipalign" -f 4 "$B/$1.u.apk" "$B/$1.a.apk"
    "$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/$1.apk" "$B/$1.a.apk"
}
make debuggable app/AndroidManifest.xml
make release "$B/release/AndroidManifest.xml"
make second "$B/second/AndroidManifest.xml"
