#!/bin/bash
# The relay between the phone's browser and sites, with sites on this Mac: which it signs again, which it leaves alone, and that all goes through capdroid-dial.
set -euo pipefail
cd "$(dirname "$0")"
B="$(mktemp -d /tmp/apkbox-relay.XXXXXX)"; trap 'rm -rf "${B:?}"' EXIT
/usr/bin/python3 -B check.py "$B" "$PWD/../.." "${1:-$PWD/../../../CapDroid.app/Contents/MacOS/capdroid-dial}"
