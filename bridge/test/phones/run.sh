#!/bin/bash
# The buttons beside the phone, and File > New Window: a second phone with its own apps. Exits 1 if a check fails.
set -euo pipefail
cd "$(dirname "$0")"
B="$(../desktop/run.sh build)"; trap 'rm -rf "${B:?}"' EXIT
PYTHONPATH=../permissions:../desktop python3 -B check.py "$B" "$B/root"
