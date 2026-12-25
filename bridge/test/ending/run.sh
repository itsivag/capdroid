#!/bin/bash
# What is left when a phone is ended from outside, as kill or closing the terminal does: nothing. Five phones without a window, at the
# same time, each with a home folder of its own. Exits 1 if a check fails.
set -euo pipefail
cd "$(dirname "$0")"
export ANDROID_CLI_APKSIM=1
B="$(mktemp -d /tmp/apkbox-end.XXXXXX)"  # a short path: sockets allow 103 characters
trap 'rm -rf "${B:?}"' EXIT
python3 -B check.py "$B" "$PWD/../../.."
