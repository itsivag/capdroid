#!/bin/bash
# What CapDroid says when the engine crashes: the reason, and never only the log's first line. Four phones without a window, at the same
# time, each with a home folder of its own, end by a signal while they start. Exits 1 if a check fails.
set -euo pipefail
cd "$(dirname "$0")"
export ANDROID_CLI_APKSIM=1
B="$(mktemp -d /tmp/apkbox-crash.XXXXXX)"  # a short path: sockets allow 103 characters
trap 'rm -f "${B:?}"/*/.android; rm -rf "${B:?}"' EXIT
python3 -B check.py "$B" "$PWD/../../.."
