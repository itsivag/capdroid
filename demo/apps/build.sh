#!/bin/bash
# Builds postcard.apk and stamps.apk, the two small apps for the demo videos. Same tools as launcher/build.sh.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"; export PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d)"; trap 'rm -rf "${B:?}"' EXIT
make() {
  local o="$B/$1"; mkdir -p "$o/c" "$o/gen"
  "$BT/aapt2" compile --dir "$1/res" -o "$o/res.zip"
  "$BT/aapt2" link -o "$o/u.apk" -I "$JAR" --manifest "$1/AndroidManifest.xml" --java "$o/gen" -R "$o/res.zip" --auto-add-overlay
  javac -nowarn -Xlint:-options --release 17 -cp "$JAR" -d "$o/c" "$1"/src/*.java $(find "$o/gen" -name '*.java')
  find "$o/c" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --output "$o"
  (cd "$o" && zip -q u.apk classes.dex)
  "$BT/zipalign" -f 4 "$o/u.apk" "$o/a.apk"
  "$BT/apksigner" sign --v4-signing-enabled false --ks ../../launcher/debug.keystore --ks-pass pass:android --out "../apks/$1.apk" "$o/a.apk"
  echo "demo/apks/$1.apk"
}
make postcard & a=$!; make stamps & b=$!; wait $a; wait $b
