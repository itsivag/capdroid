#!/bin/bash
# Tasks: which one an activity goes to, what the others go through meanwhile, and what is shown when one ends. Two apps,
# made from the same code. Three phones run at the same time, each with a part: run.sh first,second,third
set -uo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-tasks.XXXXXX)"  # a short path: sockets allow 103 characters
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
javac -nowarn -Xlint:-options --release 17 -cp "$JAR" -d "$B/c" src/*.java || exit 1
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class') || exit 1
for app in one two; do
  sed "s/tasks\.NAME/tasks.$app/;s/\"NAME\"/\"$app\"/" AndroidManifest.xml > "$B/$app.xml"
  "$BT/aapt2" link -o "$B/$app.u" -I "$JAR" --manifest "$B/$app.xml" || exit 1
  (cd "$B" && cp "$app.u" "$app.zip" && zip -q "$app.zip" classes.dex)
  "$BT/zipalign" -f 4 "$B/$app.zip" "$B/$app.a"
  "$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/$app.apk" "$B/$app.a" || exit 1
done
code=0 all=()
for part in $(tr , ' ' <<< "${1:-first,second,third}"); do
  mkdir "$B/$part"; cp "$B"/{one,two}.apk "$B/$part"
  /usr/bin/python3 test.py "$B/$part" "-$part-$$" "$part" > "$B/$part.txt" 2>&1 & all+=("$!:$part")
done
for each in "${all[@]}"; do
  wait "${each%%:*}" || code=1
  cat "$B/${each#*:}.txt"
  for app in one two; do n="$app-${each#*:}-$$"; "$CAPDROID_ENGINE" reset "$n" >/dev/null 2>&1; rm -f "$DROIDSIM_ROOT"/run/"$n"/.lock; rmdir "$DROIDSIM_ROOT"/run/"$n" 2>/dev/null; done
done
if [ $code = 0 ]; then rm -rf "${B:?}"; else echo "logs: $B"; fi
exit $code
