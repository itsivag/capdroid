#!/bin/bash
# The lifecycle of an ordinary test app, compared with Android's. Exits 1 if a check fails.
#   run.sh         with the bridge      run.sh plain   only apksim, to see what it does by itself
set -uo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d /tmp/apkbox-life.XXXXXX)"  # a short path: sockets allow 103 characters
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
N="life-t$$"
# The androidx part needs these libraries, and is left out unless Gradle has them already.
LIBS=(); for lib in activity/1.5.1 fragment/1.5.4 lifecycle-{runtime,common,viewmodel,viewmodel-savedstate,livedata-core}/2.5.1 lifecycle-process/2.4.0 savedstate/1.2.0 startup-runtime/1.1.1 \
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
    sed -i '' 's|<!-- X_ACTIVITY -->|<activity android:name="life.X" /><provider android:name="androidx.startup.InitializationProvider" android:authorities="dev.apkbox.lifetest.startup"><meta-data android:name="androidx.lifecycle.ProcessLifecycleInitializer" android:value="androidx.startup" /></provider>|' "$B/AndroidManifest.xml"
fi
"$BT/aapt2" link -o "$B/u.apk" -I "$JAR" --manifest "$B/AndroidManifest.xml" ${RES[@]+"${RES[@]}"} || exit 1
javac -nowarn --release 17 -cp "$CP" -d "$B/c" src/*.java ${X[@]+"${X[@]}"} $(find "$B/gen" -name '*.java') 2>&1 | grep -v ^Note
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class') ${JARS[@]+"${JARS[@]}"} 2>&1 | grep -A3 -i "error"
(cd "$B" && zip -q u.apk classes*.dex)
"$BT/zipalign" -f 4 "$B/u.apk" "$B/a.apk"
"$BT/apksigner" sign --v4-signing-enabled false --ks ../../../launcher/debug.keystore --ks-pass pass:android --out "$B/life.apk" "$B/a.apk" || exit 1
app() { "$CAPDROID_ENGINE" run "$B/life.apk" --instance "$N" --headless --timeout 55 "${@:2}" >"$B/$1.log" 2>&1; }
ctl() { "$CAPDROID_ENGINE" ctl "$N" "$@"; }
ask() { python3 -c 'import socket,struct,sys
s=socket.socket(socket.AF_UNIX); s.settimeout(15); s.connect(sys.argv[1]); t=sys.argv[2].encode().decode("unicode_escape").encode()
s.sendall(struct.pack(">I",len(t))+t); s.recv(1)' "$APKBOX_BUS/$N.tray" "$1"; }
until_done() { for _ in $(seq 500); do grep -q "LIFETEST.*: done" "$B/$1.log" 2>/dev/null && return; kill -0 "$APP" 2>/dev/null || break; sleep .1; done; echo "FAIL $1 did not end"; }
check() { if [ "$2" = "$3" ]; then echo "pass $1"; else echo "FAIL $1 | expected $2 | got $3"; fi; }
show() { grep -A2 -h LIFETEST "$B/$1.log" | grep -E "LIFETEST|^    (expected|got)" | sed 's/.*LIFETEST *: //' | grep -v '^done$'; }
clean() { ctl quit >/dev/null 2>&1; wait; "$CAPDROID_ENGINE" reset "$N" >/dev/null 2>&1; rm -f "$DROIDSIM_ROOT"/run/"$N"/.lock; rmdir "$DROIDSIM_ROOT"/run/"$N" 2>/dev/null; }
trap clean EXIT

everything() {
    app cases --fresh -- --es k v & APP=$!
    until_done cases; show cases
    [ -n "$PLAIN" ] && { sleep 3; return; }
    check "alive without activities" pong "$(ctl ping | tr -d '[:space:]')"
    ctl quit >/dev/null; wait $APP; check "exit status" 0 $?

    app before --fresh -- --es mode die & wait $!
    app after & APP=$!
    until_done after; show after
    "$CAPDROID_ENGINE" screenshot "$N" "$B/1.png" >/dev/null; ask 'background\t1'
    check "in the background it answers" pong "$(ctl ping | tr -d '[:space:]')"
    "$CAPDROID_ENGINE" screenshot "$N" "$B/2.png" >/dev/null; check "  and shows its last picture" "$(md5 -q "$B/1.png")" "$(md5 -q "$B/2.png")"
    ask foreground; "$CAPDROID_ENGINE" screenshot "$N" "$B/3.png" >/dev/null; check "  and the same in front again" "$(md5 -q "$B/1.png")" "$(md5 -q "$B/3.png")"
    pid=$(awk '/process identity/ {print $3; exit}' "$B/after.log"); files() { lsof -p "$pid" 2>/dev/null | wc -l; }
    before=$(files); for _ in $(seq 20); do ask 'background\t1'; ask foreground; done; now=$(files)
    check "20 times leave no files open ($before, $now)" 1 $((now <= before + 4))
    ask 'background\t1'; check "  its activities are kept" 1 "$(find "$DROIDSIM_ROOT"/run/"$N" -name .apkbox-stack | wc -l | tr -d ' ')"
    ctl quit >/dev/null; wait $APP; check "quit in the background" 0 $?
    check "  forgets the activities" "" "$(find "$DROIDSIM_ROOT"/run/"$N" -name .apkbox-stack)"

    rm -f "$APKBOX_BUS/$N.tray"
    app early --fresh & APP=$!
    until [ -S "$APKBOX_BUS/$N.tray" ]; do sleep .01; done
    ask 'background\t1'; check "background while it starts" "background asked" "$(cut -f1,2 "$APKBOX_BUS/$N.life" | tr '\t' ' ')"
    ask foreground; check "  and in front" "foreground asked" "$(cut -f1,2 "$APKBOX_BUS/$N.life" | tr '\t' ' ')"
    ctl quit >/dev/null; wait $APP
}
PLAIN="${1:-}"; export APKBOX_BUS="$B/bus"
[ -n "$PLAIN" ] || export APKBOX_INSTANCE="$N" DYLD_INSERT_LIBRARIES="$PWD/../../bridge.dylib"
everything | tee "$B/result"
echo "$(grep -c ^pass "$B/result") passed, $(grep -c ^FAIL "$B/result") failed"
grep -q ^FAIL "$B/result" && { echo "logs: $B"; exit 1; }
rm -rf "${B:?}"
