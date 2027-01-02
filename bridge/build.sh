#!/bin/bash
# Build bridge.jar and bridge.dylib with the Android SDK's and Xcode's own tools.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d "${TMPDIR:-/tmp}/apkbox-bridge.XXXXXX")"
trap 'rm -rf "$B"' EXIT
javac -nowarn --release 11 -cp "$JAR" -d "$B/stubs" $(find stubs -name '*.java')
javac -nowarn --release 11 -cp "$B/stubs:$JAR" -d "$B/classes" $(find src -name '*.java')
find "$B/classes" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --classpath "$B/stubs" --output "$B/bridge.jar"
JNI="$(find "$SDK/ndk" -path '*sysroot/usr/include/jni.h' | sort | tail -1)"
mkdir "$B/include" && cp "$JNI" "$B/include/"  # only this header: the rest of the NDK's are for Android
# xcrun takes the SDK that belongs to the chosen Xcode. Plain clang may take a newer one of the command line tools, which it cannot read.
xcrun --sdk macosx clang -O2 -Wall -Wno-unused-parameter -arch arm64 -mmacosx-version-min=14 -dynamiclib -I "$B/include" loader.c deopt.c oldcamera.c natives.c video.c -lffi \
  -framework VideoToolbox -framework CoreMedia -framework CoreVideo -framework CoreFoundation -framework Accelerate -o "$B/bridge.dylib"
codesign --force --sign - "$B/bridge.dylib" 2>/dev/null
# The empty Vulkan is a library for Android, so this one takes the NDK's compiler. Android loads it only if it is read-only.
NDK="$(ls -d "$SDK"/ndk/*/toolchains/llvm/prebuilt/* | sort -V | tail -1)/bin"
"$NDK/aarch64-linux-android34-clang" -O2 -Wall -shared -fPIC -Wl,-soname,libvulkan.so -Wl,-z,max-page-size=16384 vulkan/vulkan.c -o "$B/libvulkan.so"
"$NDK/llvm-strip" "$B/libvulkan.so" && chmod 444 "$B/libvulkan.so"
"$NDK/aarch64-linux-android34-clang" -O2 -Wall -Wno-availability -shared -fPIC -Wl,-soname,libcamera2ndk.so -Wl,-z,max-page-size=16384 ndkcamera/ndkcamera.c -o "$B/libcamera2ndk.so"
"$NDK/llvm-strip" "$B/libcamera2ndk.so" && chmod 444 "$B/libcamera2ndk.so" && rm -f libcamera2ndk.so && mv "$B/libcamera2ndk.so" .
rm -f bridge.jar bridge.dylib libvulkan.so && mv "$B/bridge.jar" "$B/bridge.dylib" "$B/libvulkan.so" .
echo "built bridge.jar, bridge.dylib, libvulkan.so and libcamera2ndk.so"
