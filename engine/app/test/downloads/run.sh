#!/bin/bash
# DownloadManager on the engine alone: a local web server, errors, redirects, names, removing, and an app killed in the middle.
#     ENGINE=…/home/bin/capdroid-engine run.sh       exits 1 if a check fails
set -uo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21)}" PATH="${JAVA_HOME:-}/bin:$PATH"
B="$(mktemp -d /tmp/cde-downloads.XXXXXX)"; export DROIDSIM_ROOT="$B/phone"
"$JAVA_HOME/bin/javac" -nowarn --release 17 -cp "$JAR" -d "$B/c" src/*.java && find "$B/c" -name '*.class' -print0 | xargs -0 "$BT/d8" --min-api 34 --lib "$JAR" --output "$B" || exit 1
"$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest AndroidManifest.xml && (cd "$B" && zip -q u.apk classes.dex)
"$BT/zipalign" -f 4 "$B/u.apk" "$B/a.apk"
"$BT/apksigner" sign --v4-signing-enabled false --ks ../../../../launcher/debug.keystore --ks-pass pass:android --out "$B/downloads.apk" "$B/a.apk" 2>/dev/null
[ -f "$B/downloads.apk" ] || exit 1
[ "${1:-}" = build ] && { echo "$B/downloads.apk"; exit; }
python3 check.py "$ENGINE" "$B"; RESULT=$?
[ $RESULT = 0 ] && rm -rf "$B" || echo "logs: $B"
exit $RESULT
