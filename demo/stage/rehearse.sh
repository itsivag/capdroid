#!/bin/bash
# rehearse.sh TAKE [TIMES]: runs a take, with pictures in $LOOK. Stops at the first fault.
cd "$(dirname "$0")"; export LOOK="${LOOK:-$(mktemp -d)}"; mkdir -p "$LOOK"
for ((t = 1; t <= ${2:-1}; t++)); do rm -f "$LOOK"/*.png; python3 "take$1.py" || { echo "FAULT in run $t, see $LOOK/fault.png"; ./closeall.sh >/dev/null; exit 1; }; echo "run $t ok"; done
