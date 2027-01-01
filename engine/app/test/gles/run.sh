#!/bin/bash
# OpenGL ES on the engine: two GLSurfaceViews (ES 2 and 3) and native code, compared by the screen's pixels.
#     ENGINE=…/home/bin/capdroid-engine run.sh       exits 1 if a check fails
set -uo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
CC="$(ls "$SDK"/ndk/*/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android34-clang | sort -V | tail -1)"
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21)}" PATH="${JAVA_HOME:-}/bin:$PATH"
B="$(mktemp -d /tmp/cde-gles.XXXXXX)"; export DROIDSIM_ROOT="$B/phone"
# libandroid.so comes first, as in Flutter's library: it must not answer for OpenGL with functions that read their arguments as macOS does
mkdir -p "$B/lib/arm64-v8a" && "$CC" -shared -fPIC -Wl,-z,max-page-size=16384 lib.c -o "$B/lib/arm64-v8a/libglestest.so" -Wl,--no-as-needed -landroid -lEGL -lGLESv3 || exit 1
"$JAVA_HOME/bin/javac" -nowarn --release 17 -cp "$JAR" -d "$B/c" src/*.java && find "$B/c" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --output "$B" || exit 1
"$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest AndroidManifest.xml && (cd "$B" && zip -q u.apk classes.dex && zip -q0r u.apk lib)
"$BT/zipalign" -P 16 -f 4 "$B/u.apk" "$B/a.apk"
"$BT/apksigner" sign --v4-signing-enabled false --ks ../../../../launcher/debug.keystore --ks-pass pass:android --out "$B/gles.apk" "$B/a.apk" 2>/dev/null
[ -f "$B/gles.apk" ] || exit 1
python3 check.py "$ENGINE" "$B"; RESULT=$?
[ $RESULT = 0 ] && rm -rf "$B" || echo "logs: $B"
exit $RESULT
