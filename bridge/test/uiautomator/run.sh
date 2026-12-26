#!/bin/bash
# `adb shell uiautomator dump` and `screencap`, with the ordinary adb, on a phone without a window that has a home folder and
# an adb server of its own. Needs CapDroid.app and launcher.apk. Exits 1 if a check fails.    KEEP=1 keeps the files
set -uo pipefail
cd "$(dirname "$0")"
export ANDROID_CLI_APKSIM=1
B="$(mktemp -d /tmp/apkbox-ui.XXXXXX)"  # a short path: sockets allow 103 characters
./build.sh "$B" > "$B/build.log" 2>&1 || { cat "$B/build.log"; exit 1; }
python3 -B check.py "$B" "$PWD/../../.."; code=$?
rm -f "$B/home/.android"
if [ $code = 0 ] && [ -z "${KEEP:-}" ]; then rm -rf "${B:?}"; else echo "files: $B"; fi
exit $code
