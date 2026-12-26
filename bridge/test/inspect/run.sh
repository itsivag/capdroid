#!/bin/bash
# `capdroid inspect`: a test app on a phone of its own, without a window. Exits 1 if a check fails. `run.sh build` only builds, and says where.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH" ANDROID_CLI_APKSIM=1
B="$(mktemp -d /tmp/apkbox-ins.XXXXXX)"  # a short path: sockets allow 103 characters
trap 'rm -f "${B:?}/h/.android"; rm -rf "${B:?}"' EXIT
mkdir "$B/c" "$B/gen"
"$BT/aapt2" compile --dir res -o "$B/res.zip"
"$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest AndroidManifest.xml --java "$B/gen" "$B/res.zip"
javac -nowarn -Xlint:-options --release 17 -g -cp "$JAR" -d "$B/c" src/*.java "$B/gen/dev/apkbox/inspected/R.java"
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class')
(cd "$B" && zip -q u.apk classes.dex)
"$BT/zipalign" -f 4 "$B/u.apk" "$B/a.apk"
"$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/inspected.apk" "$B/a.apk" 2>/dev/null
[ "${1:-}" = build ] && { trap - EXIT; echo "$B"; exit; }
PYTHONPATH=../permissions python3 -B check.py "$B" "$PWD/../../.."
