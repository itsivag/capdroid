#!/bin/bash
# The empty Vulkan: apps find the library, learn that there is no driver, and can go on with OpenGL.
set -euo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
CC="$(ls "$SDK"/ndk/*/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android34-clang | sort -V | tail -1)"
KEY="$PWD/../../../launcher/debug.keystore"
B="$(mktemp -d /tmp/apkbox-vulkan.XXXXXX)"
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
clean() { "$CAPDROID_ENGINE" reset vulkantest >/dev/null 2>&1 || true; rm -f "$DROIDSIM_ROOT"/run/vulkantest/.lock; rmdir "$DROIDSIM_ROOT"/run/vulkantest 2>/dev/null || true; }
trap 'clean; rm -rf "${B:?}"' EXIT
clean
# The library as it is in an app from the disk image, where all files are writable
mkdir "$B/bridge" "$B/bus"; LIBRARY="$B/bridge/bridge.dylib"
cp ../../bridge.dylib ../../bridge.jar ../../libvulkan.so ../../libcamera2ndk.so "$B/bridge/"; chmod u+w "$B"/bridge/*
L="$B/lib/arm64-v8a"; mkdir -p "$L"
"$CC" -shared -fPIC -Wl,-z,max-page-size=16384 lib.c -o "$L/liblooks.so" -lEGL
"$CC" -shared -fPIC -Wl,-z,max-page-size=16384 -DLINKED lib.c -o "$L/liblinked.so" -lvulkan
javac -nowarn --release 17 -cp "$JAR" -d "$B/c" src/*.java
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class')
"$BT/aapt2" link -o "$B/app.zip" -I "$JAR" --manifest AndroidManifest.xml
(cd "$B" && zip -q app.zip classes.dex && zip -q0r app.zip lib)
"$BT/zipalign" -P 16 -f 4 "$B/app.zip" "$B/app.0"
"$BT/apksigner" sign --v4-signing-enabled false --ks "$KEY" --ks-pass pass:android --out "$B/app.apk" "$B/app.0" 2>/dev/null
APKBOX_BUS="$B/bus" APKBOX_INSTANCE=vulkantest DYLD_INSERT_LIBRARIES="$LIBRARY" "$CAPDROID_ENGINE" run "$B/app.apk" --instance vulkantest --headless --timeout 20 > "$B/log" 2>&1 || true
grep -o 'VULKANTEST *: .*' "$B/log" | sed 's/^VULKANTEST *: //' | grep -v '^done' || true
grep -q 'VULKANTEST *: done' "$B/log" && ! grep -q 'VULKANTEST *: FAIL' "$B/log" || { tail -15 "$B/log"; exit 1; }
if grep 'writable file' "$B/log"; then echo "FAIL  Android refused a library"; exit 1; fi
for name in libvulkan.so libcamera2ndk.so; do
  [ -f "$B/bus/$name" ] && [ ! -w "$B/bus/$name" ] || { echo "FAIL  there is no read-only copy of $name"; exit 1; }
done
echo "ok    writable libraries are loaded from read-only copies"
