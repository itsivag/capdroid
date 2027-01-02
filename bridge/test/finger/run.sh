#!/bin/bash
# The fingerprint prompt, the screen lock, and keys that need them; with the sensor and without. Exits 1 if a check fails.
set -uo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-finger.XXXXXX)"  # a short path: sockets allow 103 characters
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
# The androidx part needs these libraries, and is left out unless Gradle has them already.
LIBS=(); for lib in biometric/1.2.0-alpha05 activity/1.5.1 fragment/1.5.4 lifecycle-{runtime,common,viewmodel,viewmodel-savedstate,livedata-core}/2.5.1 lifecycle-process/2.4.0 savedstate/1.2.0 startup-runtime/1.1.1 \
        core/1.8.0 core-common/2.1.0 core-runtime/2.1.0 tracing/1.0.0 collection/1.1.0 annotation/1.3.0 versionedparcelable/1.1.1 loader/1.0.0 viewpager/1.0.0 customview/1.0.0 concurrent-futures/1.1.0 kotlin-stdlib/1.8.21; do
    file="$(find ~/.gradle/caches/modules-2/files-2.1/{androidx.*,org.jetbrains.kotlin}/"$lib" -name "${lib%/*}-${lib#*/}.?ar" 2>/dev/null | head -1)"
    [ -n "$file" ] && LIBS+=("$file") || { LIBS=(); break; }
done
mkdir -p "$B/c" "$B/gen" "$B/lib"; cp AndroidManifest.xml "$B"; CP="$JAR"; JARS=(); RES=(); X=()
if [ ${#LIBS[@]} -gt 0 ]; then
    X=(x/X.java); packages=
    for file in "${LIBS[@]}"; do
        name="$(basename "${file%.?ar}")"; jar="$file"
        if [ "${file##*.}" = aar ]; then
            unzip -qo "$file" -d "$B/lib/$name"; jar="$B/lib/$name/classes.jar"
            packages="$packages:$(sed -n 's/.*package="\([^"]*\)".*/\1/p' "$B/lib/$name/AndroidManifest.xml" | head -1)"
            [ -n "$(ls "$B/lib/$name/res" 2>/dev/null)" ] && "$BT/aapt2" compile --dir "$B/lib/$name/res" -o "$B/lib/$name.zip" && RES+=(-R "$B/lib/$name.zip")
        fi
        JARS+=("$jar"); CP="$CP:$jar"
    done
    RES+=(--auto-add-overlay --java "$B/gen" --extra-packages "${packages#:}")
    sed -i '' 's|<!-- X_ACTIVITY -->|<activity android:name="finger.X" android:theme="@android:style/Theme.DeviceDefault.Light.NoActionBar" />|' "$B/AndroidManifest.xml"
fi
"$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest "$B/AndroidManifest.xml" ${RES[@]+"${RES[@]}"} || exit 1
javac -nowarn -Xlint:-options --release 17 -cp "$CP" -d "$B/c" src/finger/*.java ${X[@]+"${X[@]}"} $(find "$B/gen" -name '*.java') 2>&1 | grep -v ^Note
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class') ${JARS[@]+"${JARS[@]}"} 2>&1 | grep -A3 -i "error"
(cd "$B" && zip -q u.apk classes*.dex) && "$BT/zipalign" -f 4 "$B/u.apk" "$B/z.apk"
"$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/finger.apk" "$B/z.apk" 2>/dev/null || exit 1
[ ${#LIBS[@]} -gt 0 ] || echo "left out: androidx.biometric (Gradle does not have it here)"
one() {
    local NAME="finger-$1-$$" RESULT
    APKBOX_FINGERPRINT=$2 APKBOX_BUS="$B/$1" APKBOX_INSTANCE="$NAME" DYLD_INSERT_LIBRARIES="$PWD/../../bridge.dylib" \
        "$CAPDROID_ENGINE" run "$B/finger.apk" --instance "$NAME" --fresh --headless --audio null --timeout 240 >"$B/$1.log" 2>&1 &
    local APP=$!
    WITH_X=${#LIBS[@]} python3 -u check.py "$1" "$NAME" "$B/$1.log" "$B/$1/$NAME.tray"; RESULT=$?
    "$CAPDROID_ENGINE" ctl "$NAME" quit >/dev/null 2>&1; wait $APP
    "$CAPDROID_ENGINE" reset "$NAME" >/dev/null 2>&1; rm -f "$DROIDSIM_ROOT"/run/"$NAME"/.lock; rmdir "$DROIDSIM_ROOT"/run/"$NAME" 2>/dev/null
    return $RESULT
}
JOBS=(); one on on & JOBS+=($!); one keys on & JOBS+=($!); one off off & JOBS+=($!)
RESULT=0; for JOB in "${JOBS[@]}"; do wait "$JOB" || RESULT=1; done
[ $RESULT = 0 ] && rm -rf "${B:?}" || echo "logs: $B"
exit $RESULT
