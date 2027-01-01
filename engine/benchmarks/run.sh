#!/bin/bash
# Measures the engine, apart from any phone that is open:  run.sh start|scroll|touch|screenshot|idle [...]     see measure.py
# CAPDROID_TRACE=1 touch also says where the time goes, and KEEP=1 keeps the logs.
# HZ=120 measures with another refresh rate. Measure one thing at a time, on a Mac that is otherwise quiet.
set -euo pipefail
cd "$(dirname "$0")"
. ../../bridge/test/engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/capdroid-bench.XXXXXX)"; export DROIDSIM_ROOT="$B/runs"; mkdir -p "$DROIDSIM_ROOT/run" "$B/bus"
[ -n "${KEEP:-}" ] && echo "logs: $B" >&2 || trap 'rm -rf "${B:?}"' EXIT
javac -nowarn --release 17 -cp "$JAR" -d "$B/c" src/*.java
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class')
"$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest AndroidManifest.xml
(cd "$B" && zip -q u.apk classes.dex)
"$BT/zipalign" -f 4 "$B/u.apk" "$B/a.apk"
"$BT/apksigner" sign --v4-signing-enabled false --ks ../../launcher/debug.keystore --ks-pass pass:android --out "$B/bench.apk" "$B/a.apk" 2>/dev/null
if ! python3 measure.py "$B" "$@"; then
    trap - EXIT
    echo "logs: $B" >&2
    exit 1
fi
