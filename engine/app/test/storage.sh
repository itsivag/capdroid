#!/bin/bash
# Regression for the public storage statistics API using an isolated app.
set -euo pipefail
cd "$(dirname "$0")"
: "${CAPDROID_ENGINE:?set CAPDROID_ENGINE to the native engine binary}"
APK=$(./run.sh build | tail -1)
DIR=$(mktemp -d /tmp/cd-storage-fixture-XXXXXX)
export DROIDSIM_ROOT="$DIR/runs"
"$CAPDROID_ENGINE" run "$APK" --instance storage-fixture --activity org.capdroid.test.first.Storage --headless --timeout 12 >"$DIR/log" 2>&1 || true
grep 'STORAGETEST' "$DIR/log" || true
if [ "$(grep -c 'STORAGETEST.*: pass ' "$DIR/log")" != 6 ] || grep -q 'STORAGETEST.*: FAIL' "$DIR/log"; then
    echo "Storage statistics fixture failed; logs: $DIR/log" >&2
    exit 1
fi
echo 'Storage statistics fixture passed (6 checks)'
