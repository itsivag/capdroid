#!/bin/bash
# Android Studio's Layout Inspector: a phone without a window, and a stand-in for Studio that takes its steps through adb and uses
# the parts of the Studio that is installed here ($STUDIO, or the first one found). Without one, there is nothing to test.
# Needs CapDroid.app and the built library. Exits 1 if a check fails.
set -euo pipefail
cd "$(dirname "$0")"
export ANDROID_CLI_APKSIM=1
for app in "${STUDIO:-}" /Applications/Android\ Studio*.app "$HOME"/Applications/Android\ Studio*.app; do
  PARTS="$app/Contents/plugins/android/resources"
  [ -f "$PARTS/perfa.jar" ] && break
done
[ -f "$PARTS/perfa.jar" ] || { echo "skipped: Android Studio is not installed"; exit; }
B="$(mktemp -d /tmp/apkbox-stu.XXXXXX)"  # a short path: sockets allow 103 characters
trap 'rm -f "${B:?}"/home/.android; rm -rf "${B:?}"' EXIT
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "$app/Contents/jbr/Contents/Home")}" \
  PATH="${JAVA_HOME:+$JAVA_HOME/bin:}$PATH" ../debugger/build.sh "$B/apps" 2>&1 | grep -v '^Note:' || true
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; JAR="$SDK/platforms/android-36/android.jar"
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "$app/Contents/jbr/Contents/Home")}" PATH="${JAVA_HOME:+$JAVA_HOME/bin:}$PATH"
mkdir -p "$B/counter/META-INF/services"    # an inspector of our own, that watches methods
"$JAVA_HOME/bin/javac" -nowarn --release 11 -cp "$JAR" -d "$B/stubs" $(find inspector/stubs -name '*.java')
"$JAVA_HOME/bin/javac" -nowarn --release 11 -cp "$B/stubs:$JAR" -d "$B/classes" inspector/src/Counter.java
"$SDK/build-tools/36.0.0/d8" --min-api 34 --lib "$JAR" --classpath "$B/stubs" --output "$B/counter" $(find "$B/classes" -name '*.class')
echo 'counter.Counter$Factory' > "$B/counter/META-INF/services/androidx.inspection.InspectorFactory"
(cd "$B/counter" && zip -qr ../counter.jar .)
PYTHONPATH=../debugger:../.. python3 -B check.py "$B" "$PWD/../../.." "$PARTS"
