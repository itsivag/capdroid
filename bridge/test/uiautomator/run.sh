#!/bin/bash
# `adb shell uiautomator dump` and `screencap`, with the ordinary adb, on a phone without a window that has a home folder and
# an adb server of its own. Needs CapDroid.app and launcher.apk. Exits 1 if a check fails.    KEEP=1 keeps the files
# Runs on CapDroid's own engine, or the one CAPDROID_ENGINE names. The suite never uses the Mac's ~/.android.
set -uo pipefail
cd "$(dirname "$0")"
ROOT="$(cd ../../.. && pwd)"
B="$(mktemp -d /tmp/apkbox-ui.XXXXXX)"  # a short path: sockets allow 103 characters
# Build with the real home so the SDK and JDK stay visible; the phone itself gets a private HOME in check.py.
unset ANDROID_CLI_APKSIM || true
unset DYLD_INSERT_LIBRARIES || true
export CAPDROID_ENGINE_HOME="${CAPDROID_ENGINE_HOME:-$ROOT/engine/build/out/home}"
export ANDROID_HOME="${ANDROID_HOME:-/Users/itsivag/Library/Android/sdk}"
export JAVA_HOME="${JAVA_HOME:-/Users/itsivag/Library/Java/JavaVirtualMachines/ms-21.0.8/Contents/Home}"
HOME="${CAPDROID_BUILD_HOME:-/Users/itsivag}" ./build.sh "$B" > "$B/build.log" 2>&1 || { cat "$B/build.log"; exit 1; }
python3 -B check.py "$B" "$ROOT"; code=$?
if [ $code = 0 ] && [ -z "${KEEP:-}" ]; then rm -rf "${B:?}"; else echo "files: $B"; fi
exit $code
