#!/bin/bash
# Debuggers over the phone's adb device: a phone without a window, an adb server of its own, and a small stand-in for a debugger
# (jdwp.py). Needs CapDroid.app and the built library. Exits 1 if a check fails.
set -euo pipefail
cd "$(dirname "$0")"
export ANDROID_CLI_APKSIM=1
B="$(mktemp -d /tmp/apkbox-dbg.XXXXXX)"  # a short path: sockets allow 103 characters
# With KEEP=1, the folder with the phone's logs stays.
trap 'rm -f "${B:?}"/home/.android; if [ -n "${KEEP:-}" ]; then echo "logs: $B"; else rm -rf "${B:?}"; fi' EXIT
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}" \
  PATH="${JAVA_HOME:+$JAVA_HOME/bin:}$PATH" ./build.sh "$B/apps" 2>&1 | grep -v '^Note:' || true
python3 -B check.py "$B" "$PWD/../../.."
