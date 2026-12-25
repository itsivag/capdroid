#!/bin/bash
# Build launcher.apk with the Android SDK's own tools (no Gradle).
# Usage: build.sh [OUTPUT]   (default: launcher.apk in the folder above)
set -euo pipefail
OUT="${1:-}"; case "$OUT" in ""|/*) ;; *) OUT="$PWD/$OUT" ;; esac
cd "$(dirname "$0")"
OUT="${OUT:-../launcher.apk}"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d "${TMPDIR:-/tmp}/apkbox-launcher.XXXXXX")"
KEY="debug.keystore"
[ -f "$KEY" ] || keytool -genkeypair -keystore "$KEY" -storepass android -alias capdroid -keyalg RSA -validity 10000 -dname "CN=capdroid debug" 2>/dev/null
build() { # NAME OUTPUT MANIFEST RESOURCES SOURCES...
  local b="$B/$1" out="$2" manifest="$3" res="$4"; shift 4; mkdir "$b"
  javac -nowarn --release 11 -cp "$JAR" -d "$b/classes" $(find "$@" -name '*.java')
  find "$b/classes" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 30 --lib "$JAR" --output "$b"
  if [ -n "$res" ]; then "$BT/aapt2" compile --dir "$res" -o "$b/res.zip"; res="$b/res.zip"; fi
  "$BT/aapt2" link -o "$b/u.apk" -I "$JAR" --manifest "$manifest" ${res:+"$res"}
  (cd "$b" && zip -q u.apk classes.dex)
  "$BT/zipalign" -f 4 "$b/u.apk" "$b/a.apk"
  "$BT/apksigner" sign --v4-signing-enabled false --ks "$KEY" --ks-pass pass:android --out "$out" "$b/a.apk"
  echo "built $out"
}
build launcher "$OUT" AndroidManifest.xml "" src
# The Settings app, with the launcher's look. screen/build.sh puts it into CapDroid.app.
[ -n "${1:-}" ] || build settings settings.apk settings/AndroidManifest.xml settings/res src settings/src
