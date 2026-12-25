#!/bin/bash
# Compile AppIcon.icon (made for Apple's Icon Composer) into icon/built. Needs Xcode; the result is kept, so this is rarely needed.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p built
xcrun actool "$PWD/AppIcon.icon" --compile "$PWD/built" --app-icon AppIcon --platform macosx \
  --minimum-deployment-target 14.0 --output-partial-info-plist "$PWD/built/partial.plist" >/dev/null
rm built/partial.plist
