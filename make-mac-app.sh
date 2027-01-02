#!/bin/bash
# Build "menubar/CapDroid.app": a self-contained menu bar launcher you can move to Applications.
set -euo pipefail
cd "$(dirname "$0")"
APP="${CAPDROID_MENU_APP:-menubar/CapDroid.app}"
SCREEN="${CAPDROID_SCREEN_APP:-CapDroid.app}"
ENGINE="${CAPDROID_ENGINE_BUILD:-engine/build}/out/home"
[ -x "$ENGINE/bin/capdroid-engine" ] || { echo "$ENGINE/bin/capdroid-engine is missing; build the engine first, see engine/README.md" >&2; exit 1; }
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
# Replace the files instead of overwriting them: macOS stops a signed program whose file changed in place.
rm -rf "$APP/Contents/Resources/"{capdroid,launcher.apk,CapDroid.app,engine} "$APP/Contents/MacOS/"*
cp -R LICENSE NOTICE capdroid launcher.apk icon/built/AppIcon.icns icon/built/Assets.car "$APP/Contents/Resources/"
cp -R "$SCREEN" "$APP/Contents/Resources/CapDroid.app"
for library in libvulkan.so libcamera2ndk.so; do   # Android does not load them if they are writable
  file="$APP/Contents/Resources/CapDroid.app/Contents/Resources/bridge/$library"
  [ -f "$file" ] && [ -z "$(find "$file" -perm +222)" ] || { echo "$file is missing or writable; run bridge/build.sh and screen/build.sh" >&2; exit 1; }
done
cat > "$APP/Contents/Info.plist" <<'P'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>CFBundleIdentifier</key><string>dev.apkbox.home</string>
  <key>CFBundleName</key><string>CapDroid</string>
  <key>CFBundleExecutable</key><string>capdroid-menu</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>1.22</string>
  <key>CFBundleVersion</key><string>1</string>
  <key>CFBundleIconFile</key><string>AppIcon</string>
  <key>CFBundleIconName</key><string>AppIcon</string>
  <key>NSDesktopFolderUsageDescription</key><string>Screenshots and recordings of the phone are saved here.</string>
  <key>NSCameraUsageDescription</key><string>Apps on the phone that use its camera see the picture of this Mac's camera while you use them.</string>
  <key>LSMinimumSystemVersion</key><string>14.0</string>
  <key>LSUIElement</key><true/>
  <key>CFBundleDocumentTypes</key><array><dict>
    <key>CFBundleTypeName</key><string>Android app</string>
    <key>CFBundleTypeRole</key><string>Viewer</string>
    <key>LSHandlerRank</key><string>Alternate</string>
    <key>CFBundleTypeExtensions</key><array><string>apk</string><string>apks</string><string>xapk</string><string>apkm</string></array>
  </dict></array>
</dict></plist>
P
# A release built on GitHub has a number of its own, see .github/workflows/release.yml.
[ -z "${CAPDROID_VERSION:-}" ] || plutil -replace CFBundleShortVersionString -string "$CAPDROID_VERSION" "$APP/Contents/Info.plist"
swiftc -O -swift-version 5 -target arm64-apple-macos14 ${SWIFT_FLAGS:-} menubar/main.swift menubar/Updates.swift -o "$APP/Contents/MacOS/capdroid-menu"
# ART boot images contain absolute paths. Build for the final bundle location.
python3 -B engine/pack.py "$APP/Contents/Resources/engine" "${CAPDROID_ENGINE_PLACE:-$APP/Contents/Resources/engine}"
codesign --force --sign - "$APP" 2>/dev/null  # "Open at Login" needs a signed app
echo "built $APP"
