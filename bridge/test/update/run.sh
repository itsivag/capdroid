#!/bin/bash
# Updates of the Mac app: finding a release, refusing a wrong or damaged one, and replacing the app. With small made-up apps and
# releases in a temporary folder, so it needs neither a phone nor the internet. Exits 1 if a check fails.
#   run.sh github    also downloads and checks the latest real release, without opening it
set -euo pipefail
cd "$(dirname "$0")"
B="$(mktemp -d "${TMPDIR:-/tmp}/apkbox-update.XXXXXX")"
trap 'chmod -R u+w "${B:?}"; rm -rf "${B:?}"' EXIT
build() { swiftc -O -swift-version 5 -target arm64-apple-macos14 "$@" main.swift ../../../menubar/Updates.swift; }
build -D TEST_UPDATES -o "$B/try" & TRY=$!
build -o "$B/real" & REAL=$!
wait $TRY; wait $REAL
python3 -B check.py "$B" ${1:+"$1"}
