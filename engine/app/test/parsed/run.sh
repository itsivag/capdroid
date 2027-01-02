#!/bin/bash
# What the engine keeps of the manifests it has read is the same as what it would read again. Exits 1 if a check fails.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/capdroid-parsed.XXXXXX)"; trap 'rm -rf "${B:?}"' EXIT
. ../../../../bridge/test/engine.sh
cat > "$B/Parts.java" <<'J'
package parsed;
class Work extends android.app.Service { public android.os.IBinder onBind(android.content.Intent i) { return null; } }
class Hear extends android.content.BroadcastReceiver { public void onReceive(android.content.Context c, android.content.Intent i) {} }
J
cat > "$B/Give.java" <<'J'
package parsed;
public class Give extends android.content.ContentProvider {
    public boolean onCreate() { return true; }
    public android.database.Cursor query(android.net.Uri u, String[] p, String s, String[] a, String o) { return null; }
    public String getType(android.net.Uri u) { return null; }
    public android.net.Uri insert(android.net.Uri u, android.content.ContentValues v) { return null; }
    public int delete(android.net.Uri u, String s, String[] a) { return 0; }
    public int update(android.net.Uri u, android.content.ContentValues v, String s, String[] a) { return 0; }
}
J
javac -nowarn --release 17 -cp "$JAR" -d "$B/c" src/*.java "$B/Parts.java" "$B/Give.java"
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class')
for version in one two; do
    sed "s/versionCode=\"1\"/versionCode=\"$([ $version = one ] && echo 1 || echo 2)\"/; s/versionName=\"one\"/versionName=\"$version\"/" AndroidManifest.xml > "$B/$version.xml"
    "$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest "$B/$version.xml"
    (cd "$B" && zip -q u.apk classes.dex)
    "$BT/zipalign" -f 4 "$B/u.apk" "$B/a.apk"
    "$BT/apksigner" sign --v4-signing-enabled false --ks ../../../../launcher/debug.keystore --ks-pass pass:android --out "$B/$version.apk" "$B/a.apk" 2>/dev/null
done
python3 check.py "$B"
