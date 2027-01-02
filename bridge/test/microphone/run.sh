#!/bin/bash
# The Mac's microphone, which this really listens to for a while: who hears it, and who does not. The app says how loud it was and keeps
# nothing. macOS has to allow your terminal to use the microphone. With "tone" it also plays one, and looks for it in what was recorded.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH" ANDROID_CLI_APKSIM=1
B="$(mktemp -d /tmp/apkbox-mic.XXXXXX)"; KEY="$PWD/../../../launcher/debug.keystore"
trap 'rm -rf "${B:?}" 2>/dev/null || { sleep 2; rm -rf "${B:?}"; }' EXIT  # Google's tool may still write there for a moment
javac -nowarn --release 17 -cp "$JAR" -d "$B/c" src/*.java
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class')
"$BT/aapt2" link -o "$B/app.zip" -I "$JAR" --manifest AndroidManifest.xml
CC="$(ls "$SDK"/ndk/*/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android34-clang | sort -V | tail -1)"
mkdir -p "$B/lib/arm64-v8a"; "$CC" -O2 -Wall -shared -fPIC -Wl,-z,max-page-size=16384 mic.c -o "$B/lib/arm64-v8a/libmic.so" -laaudio
(cd "$B" && zip -q app.zip classes.dex && zip -q0r app.zip lib)
"$BT/zipalign" -P 16 -f 4 "$B/app.zip" "$B/app.0"
"$BT/apksigner" sign --v4-signing-enabled false --ks "$KEY" --ks-pass pass:android --out "$B/app.apk" "$B/app.0" 2>/dev/null
[ "${1:-}" = build ] && { trap - EXIT; echo "$B"; exit; }
python3 -B check.py "$B" "$PWD/../../.." "${1:-}"
