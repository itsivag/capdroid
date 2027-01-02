#!/bin/bash
# Build CapDroid.app, the emulator window (needs Xcode or its command line tools). capdroid starts it.
set -euo pipefail
cd "$(dirname "$0")"
APP="${CAPDROID_SCREEN_APP:-../CapDroid.app}"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
rm -f "$APP/Contents/MacOS/capdroid-screen"  # macOS stops a signed program whose file changed in place
cp ../icon/built/{AppIcon.icns,Assets.car} "$APP/Contents/Resources/"
if [ -f ../bridge/bridge.dylib ]; then # what capdroid loads into apps, see bridge/README.md
  rm -rf "$APP/Contents/Resources/bridge"; mkdir "$APP/Contents/Resources/bridge"
  cp ../bridge/bridge.dylib ../bridge/bridge.jar ../bridge/libvulkan.so ../bridge/libcamera2ndk.so ../bridge/switchboard.py ../bridge/installer.py ../bridge/relay.py ../bridge/events.py ../bridge/sides.py ../bridge/permissions.py ../bridge/settings.py ../bridge/debugger.py ../launcher/settings.apk ../bridge/inspector.py ../bridge/inspector.html ../bridge/studio.py ../bridge/mirror.py ../bridge/uiautomator.py "$APP/Contents/Resources/bridge/"
fi
cat > "$APP/Contents/Info.plist" <<'P'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>CFBundleIdentifier</key><string>dev.apkbox.screen</string>
  <key>CFBundleName</key><string>CapDroid</string>
  <key>CFBundleExecutable</key><string>capdroid-screen</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>1.19</string>
  <key>CFBundleVersion</key><string>1</string>
  <key>CFBundleIconFile</key><string>AppIcon</string>
  <key>CFBundleIconName</key><string>AppIcon</string>
  <key>NSDesktopFolderUsageDescription</key><string>Screenshots and recordings of the phone are saved here.</string>
  <key>NSCameraUsageDescription</key><string>Apps on the phone that use its camera see the picture of this Mac's camera while you use them.</string>
  <key>LSMinimumSystemVersion</key><string>14.0</string>
  <key>NSHighResolutionCapable</key><true/>
</dict></plist>
P
swiftc -O -swift-version 5 -target arm64-apple-macos14 ${SWIFT_FLAGS:-} *.swift -o "$APP/Contents/MacOS/capdroid-screen"
swiftc -O -swift-version 5 -target arm64-apple-macos14 ${SWIFT_FLAGS:-} ../dial/main.swift -o "$APP/Contents/MacOS/capdroid-dial.new"
swiftc -O -swift-version 5 -target arm64-apple-macos14 ${SWIFT_FLAGS:-} mirror/main.swift direct.swift link.swift look.swift -o "$APP/Contents/MacOS/capdroid-mirror.new"
mv -f "$APP/Contents/MacOS/capdroid-dial.new" "$APP/Contents/MacOS/capdroid-dial"
mv -f "$APP/Contents/MacOS/capdroid-mirror.new" "$APP/Contents/MacOS/capdroid-mirror"
codesign --force --sign - "$APP/Contents/MacOS/capdroid-dial" 2>/dev/null
codesign --force --sign - "$APP/Contents/MacOS/capdroid-mirror" 2>/dev/null
codesign --force --sign - "$APP" 2>/dev/null
echo "built CapDroid.app"
