#!/bin/bash
# The phone's size while the user drags an edge or corner of its window. Exits 1 if a check fails.
set -euo pipefail
cd "$(dirname "$0")"
B="$(mktemp -d)"; trap 'rm -rf "${B:?}"' EXIT
swiftc -swift-version 5 ../../../screen/grip.swift main.swift -o "$B/test"
"$B/test"
