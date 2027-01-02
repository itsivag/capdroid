#!/bin/bash
# Video: decoders, files, MediaPlayer and, if Gradle has a copy, Media3. The videos are made here, and their pictures say which they are.
# run.sh [GROUP...]: only some of Codec, Store, Play, Exo, Speed
set -euo pipefail
cd "$(dirname "$0")"
. ../engine.sh
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"; JAR="$SDK/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
LIBRARY="$PWD/../../bridge.dylib"; KEY="$PWD/../../../launcher/debug.keystore"; HERE="$PWD"
B="$(mktemp -d /tmp/apkbox-video.XXXXXX)"; ALL="${*:-Codec Store Play Exo Speed}"; SERVER=
export DROIDSIM_ROOT="${DROIDSIM_ROOT:-$B/runs}"
mkdir -p "$DROIDSIM_ROOT/run"
clean() {
    [ -z "$SERVER" ] || kill "$SERVER" 2>/dev/null || true
    for each in Codec Store Play Exo Speed; do
        "$CAPDROID_ENGINE" reset "video$each$$" >/dev/null 2>&1 || true
        rm -f "$DROIDSIM_ROOT"/run/"video$each$$"/.lock; rmdir "$DROIDSIM_ROOT"/run/"video$each$$" 2>/dev/null || true
    done
}
trap 'clean; rm -rf "${B:?}"' EXIT
V="$B/v"; mkdir -p "$V" "$B/c" "$B/x"
swiftc -O make.swift -o "$B/make" 2>/dev/null
"$B/make" "$V/a.mp4" 640 360 30 3 sound
"$B/make" "$V/old.mp4" 640 360 30 2 601 & "$B/make" "$V/full.mp4" 640 360 30 2 full & "$B/make" "$V/hevc.mp4" 640 360 30 3 hevc &
"$B/make" "$V/base.mp4" 640 360 30 2 baseline & "$B/make" "$V/odd.mp4" 638 358 25 2 & "$B/make" "$V/turned.mp4" 640 360 30 3 turn=90 sound &
"$B/make" "$V/small.mp4" 320 240 30 1 & "$B/make" "$V/hd30.mp4" 1920 1080 30 5 & "$B/make" "$V/hd60.mp4" 1920 1080 60 5 sound &
wait
python3 files.py "$V"
# Media3, only from what Gradle has already
G=~/.gradle/caches/modules-2/files-2.1; [ -d "$G" ] || G="${GRADLE_CACHE:-/nowhere}"
newest() { ls -t "$G/$1"/$2/*/* 2>/dev/null | grep -E '\.(aar|jar)$' | grep -v -- '-sources\|-javadoc' | head -1 || true; }
MEDIA=; EXO=yes; n=0
for each in androidx.media3/media3-{common,exoplayer,extractor,decoder,datasource,container,database}:1.8.0 com.google.guava/guava:33.3.1-android com.google.guava/failureaccess:'1.0*' \
    androidx.annotation/annotation-jvm:'1.*' androidx.annotation/annotation-experimental:'1.*' androidx.collection/collection-jvm:'1.*' androidx.core/core:'1.1*' androidx.lifecycle/lifecycle-common-jvm:'2.*' \
    androidx.versionedparcelable/versionedparcelable:'1.*' org.jetbrains.kotlin/kotlin-stdlib:2.2.21; do
    file="$(newest "${each%%:*}" "${each#*:}")"; n=$((n + 1))
    if [ -z "$file" ]; then echo "     (no Media3 check: Gradle's cache lacks $each)"; EXO=; break; fi
    if [[ "$file" == *.aar ]]; then unzip -qp "$file" classes.jar > "$B/x/$n.jar"; else cp "$file" "$B/x/$n.jar"; fi
    MEDIA="$MEDIA:$B/x/$n.jar"
done
SOURCES=(src/*.java); LIBS=()
if [ -n "$EXO" ]; then LIBS=("$B"/x/*.jar); else SOURCES=($(ls src/*.java | grep -v Exo)); ALL="${ALL/Exo/}"; MEDIA=; fi
javac -nowarn --release 17 -cp "$JAR$MEDIA" -d "$B/c" "${SOURCES[@]}" 2> "$B/javac" || { grep -A3 "error:" "$B/javac"; exit 1; }
"$BT/d8" --min-api 34 --lib "$JAR" --output "$B" $(find "$B/c" -name '*.class') ${LIBS[@]+"${LIBS[@]}"} > "$B/d8" 2>&1 || { tail -5 "$B/d8"; exit 1; }
"$BT/aapt2" link -o "$B/app.zip" -I "$JAR" --manifest AndroidManifest.xml
(cd "$B" && zip -q app.zip classes*.dex)
"$BT/zipalign" -f 4 "$B/app.zip" "$B/app.0"
"$BT/apksigner" sign --v4-signing-enabled false --ks "$KEY" --ks-pass pass:android --out "$B/app.apk" "$B/app.0" 2>/dev/null
# A server on this Mac that can start in the middle of a file (see files.py)
python3 files.py "$V" serve > "$B/port" & SERVER=$!; disown
for i in $(seq 50); do [ -s "$B/port" ] && break; sleep 0.1; done
group() {
    mkdir -p "$B/bus$1"; : > "$B/log$1"
    APKBOX_BUS="$B/bus$1" APKBOX_INSTANCE="video$1$$" DYLD_INSERT_LIBRARIES="$LIBRARY" "$CAPDROID_ENGINE" run "$B/app.apk" --instance "video$1$$" --audio null --headless --timeout "${2:-75}" \
        -- --es what "$1" --es dir "$V" --es server "http://127.0.0.1:$(cat "$B/port")/" > "$B/log$1" 2>&1 &
    local pid=$!
    while kill -0 $pid 2>/dev/null && ! grep -q "VIDEOTEST.*done $1" "$B/log$1"; do
        sleep 0.3
        # What the app asks for: how much memory it has now
        local wanted; wanted="$(sed -nE 's/^[^ ]+ [^ ]+ +([0-9]+) .*VIDEOTEST *: weigh (.*)$/\1 \2/p' "$B/log$1" | tail -1)"
        [ -z "$wanted" ] || [ -s "${wanted#* }" ] || { footprint "${wanted%% *}" 2>/dev/null | sed -nE 's/.*Footprint: ([0-9]+) ([KMG]B).*/\1 \2/p' | head -1 > "$B/weight"; mv "$B/weight" "${wanted#* }"; }
    done
    pkill -P $pid 2>/dev/null || true; kill $pid 2>/dev/null || true; wait $pid 2>/dev/null || true
}
for each in $ALL; do [ "$each" = Speed ] || group "$each" & done
wait
[[ "$ALL" != *Speed* ]] || group Speed # alone, as it measures
BAD=0
for each in $ALL; do
    echo "== $each"
    grep -E "VIDEOTEST *: (ok|FAIL)" "$B/log$each" | sed -E 's/^.*VIDEOTEST *: //' || true
    grep -q "VIDEOTEST.*done $each" "$B/log$each" || { echo "FAIL $each did not come to its end"; tail -5 "$B/log$each"; BAD=1; }
    ! grep -qE "VIDEOTEST *: FAIL" "$B/log$each" || BAD=1
    [ -z "${KEEP:-}" ] || cp "$B/log$each" "$KEEP/"
done
exit $BAD
