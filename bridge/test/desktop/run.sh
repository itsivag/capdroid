#!/bin/bash
# The desktop: several apps at the same time in windows that move and change their size, and the taskbar. Runs a phone of its own,
# whose window stays off the screen. Exits 1 if a check fails. `run.sh build` only builds, and says where.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-dsk.XXXXXX)"; KEY="$PWD/../../../launcher/debug.keystore"; ROOT="$PWD/../../.."
trap 'rm -rf "${B:?}"' EXIT
mkdir "$B/c" "$B/root" "$B/screen"
# The window's program, with the test's hook, and without what would bring it on screen
cp "$ROOT"/screen/*.swift hook.swift "$B/screen/"
python3 - "$B/screen/main.swift" <<'P'
import sys
text = open(sys.argv[1]).read()
for old, new in (("app.setActivationPolicy(.regular)", "app.setActivationPolicy(.prohibited); Hook.start()"), ("window.makeKeyAndOrderFront(nil)", ""),
                 ("NSApp.activate(ignoringOtherApps: true)", ""), ("NSApp.hide(nil)", "")):
    if old not in text: sys.exit(f"main.swift has changed: {old}")
    text = text.replace(old, new)
open(sys.argv[1], "w").write(text)
P
cp -R "$ROOT/CapDroid.app" "$B/root/"; cp "$ROOT/capdroid" "$ROOT/launcher.apk" "$B/root/"; ln -s "$ROOT/engine" "$B/root/engine"
(xcrun swiftc -O -swift-version 5 -target arm64-apple-macos14 "$B"/screen/*.swift -o "$B/window" 2>"$B/window.log" || { cat "$B/window.log"; exit 1; }) & WINDOW=$!
javac -nowarn -Xlint:-options --release 17 -cp "$JAR" -d "$B/c" src/*.java
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class')
build() { # NAME LABEL ORIENTATION
  mkdir "$B/$1"; cp "$B/classes.dex" "$B/$1/"
  sed -e "s/dev.apkbox.NAME/dev.apkbox.$1/" -e "s/LABEL/$2/" -e "s/ORIENTATION/$3/" AndroidManifest.xml > "$B/$1/AndroidManifest.xml"
  "$BT/aapt2" link -o "$B/$1/u.apk" -I "$JAR" --manifest "$B/$1/AndroidManifest.xml"
  (cd "$B/$1" && zip -q u.apk classes.dex)
  "$BT/zipalign" -f 4 "$B/$1/u.apk" "$B/$1/a.apk"
  "$BT/apksigner" sign --v4-signing-enabled false --ks "$KEY" --ks-pass pass:android --out "$B/$1.apk" "$B/$1/a.apk" 2>/dev/null
}
build one One unspecified & build two Two unspecified & build tall Tall portrait & wait $! ; wait $WINDOW; wait
mv -f "$B/window" "$B/root/CapDroid.app/Contents/MacOS/capdroid-screen"; codesign --force --sign - "$B/root/CapDroid.app" 2>/dev/null
[ "${1:-}" = build ] && { trap - EXIT; echo "$B"; exit; }
PYTHONPATH=../permissions python3 -B check.py "$B" "$B/root"
