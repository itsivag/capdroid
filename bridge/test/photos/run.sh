#!/bin/bash
# The photos that all apps share: one app adds some, another changes them, a third has no permission, and a fourth is given one.
set -euo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
LIBRARY="$PWD/../../bridge.dylib"; KEY="$PWD/../../../launcher/debug.keystore"
B="$(mktemp -d "${TMPDIR:-/tmp}/apkbox-photos.XXXXXX")"
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
clean() {
  for i in writer reader other late; do
    "$CAPDROID_ENGINE" reset "phototest-$i" >/dev/null 2>&1 || true
    rm -f "$DROIDSIM_ROOT"/run/phototest-$i/.lock; rmdir "$DROIDSIM_ROOT"/run/phototest-$i 2>/dev/null || true
  done
}
trap 'clean; rm -rf "${B:?}"' EXIT
clean
javac -nowarn --release 17 -cp "$JAR" -d "$B/c" src/Main.java
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class')
for app in writer reader other late; do
  case $app in writer) p='<uses-permission android:name="android.permission.READ_MEDIA_IMAGES"/>';; reader) p='<uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE"/>';; *) p='';; esac
  sed "s#PERMISSION#$p#; s#APP#$app#" AndroidManifest.xml > "$B/AndroidManifest.xml"
  "$BT/aapt2" link -o "$B/$app.zip" -I "$JAR" --manifest "$B/AndroidManifest.xml"
  (cd "$B" && zip -q $app.zip classes.dex)
  "$BT/zipalign" -f 4 "$B/$app.zip" "$B/$app.0"
  "$BT/apksigner" sign --v4-signing-enabled false --ks "$KEY" --ks-pass pass:android --out "$B/$app.apk" "$B/$app.0" 2>/dev/null
done
cd "$B"
P="$B/photos"; mkdir -p turns "$P/DCIM/Trip"
# A photo with a note in it that it is to be turned by 90 degrees.
python3 - "$P/DCIM/Trip/drop.jpg" <<'P'
import struct, subprocess, sys, zlib
raw = b''.join(b'\0' + b'\x20\x80\xf0' * 640 for _ in range(480))
chunk = lambda t, d: struct.pack('>I', len(d)) + t + d + struct.pack('>I', zlib.crc32(t + d))
png = sys.argv[1] + '.png'
open(png, 'wb').write(b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', 640, 480, 8, 2, 0, 0, 0)) + chunk(b'IDAT', zlib.compress(raw)) + chunk(b'IEND', b''))
subprocess.run(['sips', '-s', 'format', 'jpeg', png, '--out', sys.argv[1]], check=True, stdout=subprocess.DEVNULL)
jpg = open(sys.argv[1], 'rb').read()
while jpg[2] == 0xff and jpg[3] in (0xe0, 0xe1): jpg = jpg[:2] + jpg[4 + struct.unpack('>H', jpg[4:6])[0]:]    # the Mac's own notes
exif = b'Exif\0\0MM\0*\0\0\0\x08\0\x01\x01\x12\0\x03\0\0\0\x01\0\x06\0\0\0\0\0\0'
open(sys.argv[1], 'wb').write(jpg[:2] + b'\xff\xe1' + struct.pack('>H', len(exif) + 2) + exif + jpg[2:])
subprocess.run(['rm', '-f', png])
P
sips -z 100 100 "$P/DCIM/Trip/drop.jpg" -s format png --out finder.png >/dev/null
mkdir -p "$DROIDSIM_ROOT"/run/phototest-other/sdcard/Movies; echo mine > "$DROIDSIM_ROOT"/run/phototest-other/sdcard/Movies/mine.txt
run() { env APKBOX_BUS="$B/bus" APKBOX_PHOTOS="$P" APKBOX_INSTANCE="phototest-$1" DYLD_INSERT_LIBRARIES="$LIBRARY" \
  "$CAPDROID_ENGINE" run "$B/$1.apk" --instance "phototest-$1" --headless --timeout 20 -- --es turns "$B/turns" > "$1.log" 2>&1 || true; }
run writer & run reader & run other & run late &
for i in $(seq 200); do [ -e turns/"other done" ] && break; sleep 0.1; done
cp finder.png "$P/Pictures/"; touch turns/dropped
wait
grep -ho 'PHOTOS *: .*' writer.log reader.log other.log late.log | sed 's/^PHOTOS *: //' | grep -v '^done' || true
bad=0
for app in writer reader other late; do grep -q 'PHOTOS *: done' $app.log || { echo "FAIL  $app did not finish"; tail -20 $app.log; bad=1; }; done
for app in writer reader other late; do ! grep -q 'PHOTOS *: FAIL' $app.log || bad=1; done
# Taking the apps away must leave the photos alone.
before="$(cd "$P" && find DCIM Pictures Movies -type f | sort)"; clean
if [ "$before" = "$(cd "$P" && find DCIM Pictures Movies -type f | sort)" ] && [ -n "$before" ]; then echo "ok    the photos outlive the apps"; else echo "FAIL  photos went with the apps"; bad=1; fi
exit $bad
