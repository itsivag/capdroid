#!/bin/bash
# Build out/CapDroid-VERSION.dmg, to publish: the menu bar app, a link to Applications and a note about the first start.
set -euo pipefail
cd "$(dirname "$0")"
CAPDROID_ENGINE_PLACE=/Applications/CapDroid.app/Contents/Resources/engine ./make-mac-app.sh
APP="menubar/CapDroid.app"
VERSION=$(defaults read "$PWD/$APP/Contents/Info" CFBundleShortVersionString)
DMG="out/CapDroid-$VERSION.dmg"
WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
mkdir "$WORK/disk"
cp -R "$APP" "dmg/Read Me First.txt" "$WORK/disk/"
cp dmg/DS_Store "$WORK/disk/.DS_Store"      # the size of the window and the places of the icons, made by dmg/layout.py
ln -s /Applications "$WORK/disk/Applications"
chmod -R u+w "$WORK/disk"                   # macOS cannot mark a file as allowed that is read-only. Bridge.load copes with that
xattr -cr "$WORK/disk"
codesign --verify --deep --strict "$WORK/disk/CapDroid.app"
if grep -rlE "/Users/[A-Za-z]" "$WORK/disk"; then echo "these files contain a path of this Mac" >&2; exit 1; fi
mkdir -p out
hdiutil create -quiet -volname CapDroid -srcfolder "$WORK/disk" -fs HFS+ -format UDZO -imagekey zlib-level=9 "$WORK/new.dmg"
hdiutil verify -quiet "$WORK/new.dmg"
mv -f "$WORK/new.dmg" "$DMG"
echo "built $DMG, $(($(stat -f %z "$DMG") / 1000)) kB"
shasum -a 256 "$DMG"
