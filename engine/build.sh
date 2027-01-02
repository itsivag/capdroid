#!/bin/bash
# Build CapDroid's engine from a clean checkout into BUILD/out/home.
#   engine/build.sh [BUILD]
# BUILD defaults to engine/build, or CAPDROID_ENGINE_BUILD. Needs Xcode command line tools, Rust, JDK 21,
# and the Android SDK with platforms;android-37.0 and build-tools.
set -euo pipefail
cd "$(dirname "$0")/.."
BUILD="${1:-${CAPDROID_ENGINE_BUILD:-engine/build}}"
SRC="$BUILD/src"
OUT="$BUILD/out"
export CAPDROID_ENGINE_BUILD="$BUILD"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21 2>/dev/null || true)}"
export PATH="/opt/homebrew/bin:${JAVA_HOME:+$JAVA_HOME/bin:}$PATH"
export JOBS="${JOBS:-4}"

[ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/javac" ] || { echo "engine/build.sh: JDK 21 is missing; set JAVA_HOME" >&2; exit 1; }
[ -d "$ANDROID_HOME/platforms/android-37.0" ] || { echo "engine/build.sh: install the SDK platform platforms;android-37.0" >&2; exit 1; }
command -v cargo >/dev/null || { echo "engine/build.sh: Rust is missing" >&2; exit 1; }
command -v clang >/dev/null || { echo "engine/build.sh: the Xcode command line tools are missing" >&2; exit 1; }
# AOSP's mterp generator uses f-string syntax that macOS's Python 3.9 rejects.
PYTHON=""
for candidate in python3.13 python3.12 python3.11 python3; do
  if command -v "$candidate" >/dev/null && "$candidate" -c 'import sys; raise SystemExit(sys.version_info < (3, 10))'; then
    PYTHON=$candidate
    break
  fi
done
[ -n "$PYTHON" ] || { echo "engine/build.sh: Python 3.10 or newer is missing" >&2; exit 1; }

if [ ! -d "$SRC/art" ] || [ ! -f "$BUILD/run/i18n/etc/icu/icudt78l.dat" ]; then
  engine/fetch.sh "$BUILD"
fi

"$PYTHON" -B engine/art/build.py "$SRC" "$OUT"
"$PYTHON" -B engine/art/corelib.py "$SRC" "$OUT"
"$PYTHON" -B engine/framework/extras.py "$SRC" "$OUT"
"$PYTHON" -B engine/framework/framework.py "$SRC" "$OUT"
"$PYTHON" -B engine/framework/compat.py "$OUT"
"$PYTHON" -B engine/framework/native.py "$SRC" "$OUT"
"$PYTHON" -B engine/art/ndk.py "$SRC" "$OUT"
"$PYTHON" -B engine/app/build.py "$SRC" "$OUT"

ENGINE="$OUT/home/bin/capdroid-engine"
[ -x "$ENGINE" ] || { echo "engine/build.sh: $ENGINE was not built" >&2; exit 1; }
for name in webview.apk libwebviewchromium_plat_support.so LICENSE; do
  [ -f "$OUT/home/webview/$name" ] || { echo "engine/build.sh: $OUT/home/webview/$name is missing; app/build.py packs WebView" >&2; exit 1; }
done
[ ! -e "$OUT/home/gboard" ] || { echo "engine/build.sh: Gboard must not be packed with the engine" >&2; exit 1; }
"$ENGINE" version
echo "built $ENGINE"
