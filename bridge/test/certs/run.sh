#!/bin/bash
# Who trusts an authority that the user added: an app that accepts those, one that does not, and the phone's browser.
set -euo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
APKBOX="$PWD/../../../capdroid"; LIBRARY="$PWD/../../bridge.dylib"; KEY="$PWD/../../../launcher/debug.keystore"
B="$(mktemp -d /tmp/apkbox-certs.XXXXXX)"  # a short path: sockets allow 103 characters
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
clean() {
  for i in accepts plain browser before; do
    "$CAPDROID_ENGINE" reset "certtest-$i" >/dev/null 2>&1 || true
    rm -f "$DROIDSIM_ROOT"/run/certtest-$i/.lock; rmdir "$DROIDSIM_ROOT"/run/certtest-$i 2>/dev/null || true
  done
  rm -rf "$B"
}
trap clean EXIT
javac -nowarn --release 17 -cp "$JAR" -d "$B/c" src/Main.java
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class')
"$BT/aapt2" compile --dir res -o "$B/res.zip"
for app in accepts plain; do
  [ $app = accepts ] && config='android:networkSecurityConfig="@xml/accepts"' || config=''
  sed "s#CONFIG#$config#" AndroidManifest.xml > "$B/AndroidManifest.xml"
  "$BT/aapt2" link -o "$B/$app.zip" -I "$JAR" --manifest "$B/AndroidManifest.xml" "$B/res.zip"
  (cd "$B" && zip -q $app.zip classes.dex)
  "$BT/zipalign" -f 4 "$B/$app.zip" "$B/$app.0"
  "$BT/apksigner" sign --v4-signing-enabled false --ks "$KEY" --ks-pass pass:android --out "$B/$app.apk" "$B/$app.0" 2>/dev/null
done
# An authority, and a site's certificate from it. The other two authorities have the same name, so the same hash.
cd "$B"
for n in 1 2 3; do openssl req -x509 -newkey rsa:2048 -nodes -keyout ca$n.key -out ca$n.pem -days 30 -subj "/O=apkbox/CN=Test authority" -addext "basicConstraints=critical,CA:TRUE" 2>/dev/null; done
openssl req -newkey rsa:2048 -nodes -keyout site.key -out site.csr -subj "/CN=shop.example.com" 2>/dev/null
echo "subjectAltName=DNS:shop.example.com" > ext
openssl x509 -req -in site.csr -CA ca3.pem -CAkey ca3.key -CAcreateserial -days 20 -extfile ext -out site.pem 2>/dev/null
export APKBOX_HOME="$B/home"
for n in 1 2 3; do "$APKBOX" cert add ca$n.pem >/dev/null; done
"$APKBOX" cert remove "$(basename "$(ls "$B"/home/certs/*.0)")" >/dev/null     # leaves no gap
run() { # name app, and what the phone sets
  local name=$1 app=$2; shift 2
  env APKBOX_BUS="$B/bus-$name" APKBOX_INSTANCE="certtest-$name" DYLD_INSERT_LIBRARIES="$LIBRARY" "$@" \
    "$CAPDROID_ENGINE" run "$B/$app.apk" --instance "certtest-$name" --fresh --headless --timeout 8 -- --es site "$B/site.pem" > "$name.log" 2>&1 || true
}
C="APKBOX_CERTS=$B/home/certs"
run accepts accepts "$C" & run plain plain "$C" & run browser plain "$C" "APKBOX_ALL_CERTS=$B/all" & run before accepts A=1 & wait
bad=0
check() { # log, what it says, how many more authorities than built in
  local said; said="$(grep -o 'site [a-z]*, authorities [0-9]*' "$1.log" || echo nothing)"
  local want="site $2, authorities $((builtin + $3))"
  if [ "$said" = "$want" ]; then echo "ok    $4"; else echo "FAIL  $4: $said, not $want"; bad=1; fi
}
builtin="$(grep -oE 'authorities [0-9]+' before.log | grep -oE '[0-9]+')"
check before refused 0 "nobody trusts it before it is added"
check accepts trusted 2 "an app that accepts added authorities trusts it"
check plain refused 0 "another app does not"
check browser trusted 2 "the browser does"
exit $bad
