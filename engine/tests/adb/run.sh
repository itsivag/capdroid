#!/bin/bash
# The engine's adb endpoint with the real adb: installs an app, runs it headless, and looks at it through adb. It has a phone of
# its own and an adb server of its own (port 5139), with a home folder of its own, so the Mac's adb and phone are left alone.
#     ENGINE=…/home/bin/capdroid-engine APK=…/first.apk run.sh      exits 1 if a check fails    KEEP=1 keeps the files
set -uo pipefail
: "${ENGINE:?path of capdroid-engine}" "${APK:?path of first.apk}"
ADB="${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb"
APP=org.capdroid.test.first
B="$(mktemp -d /tmp/cde-adb.XXXXXX)"
export DROIDSIM_ROOT="$B/phone"
mkdir -p "$B/home"
# adb's server keeps its key in the home folder, and must not take the Mac's USB devices and emulators
own() { HOME="$B/home" ANDROID_USER_HOME="$B/home" ADB_USB=0 ADB_MDNS=0 ADB_LOCAL_TRANSPORT_MAX_PORT=0 "$ADB" -P 5139 "$@"; }
if lsof -nP -iTCP:5139 -sTCP:LISTEN >/dev/null 2>&1; then echo "port 5139 is in use"; exit 2; fi

"$ENGINE" adbd --port 0 --headless --no-register >"$B/adbd.log" 2>&1 &
ADBD=$!
finish() {
    own shell am force-stop $APP >/dev/null 2>&1
    own kill-server >/dev/null 2>&1
    kill $ADBD 2>/dev/null
    wait $ADBD 2>/dev/null
}
trap finish EXIT
for _ in $(seq 100); do grep -q 'listening port=' "$B/adbd.log" && break; sleep 0.1; done
PORT=$(sed -n 's/^listening port=//p' "$B/adbd.log")
[ -n "$PORT" ] || { echo "adbd did not start"; cat "$B/adbd.log"; exit 1; }

own start-server >/dev/null 2>&1
own connect 127.0.0.1:$PORT >/dev/null
S=127.0.0.1:$PORT
a() { own -s $S "$@"; }
FAILED=0
check() { # NAME EXPECTED-PATTERN COMMAND...: the pattern (grep -E) is in what the command says
    local name=$1 want=$2 said
    shift 2
    said=$("$@" 2>&1)
    if grep -qE -- "$want" <<<"$said"; then echo "ok   $name"; else echo "FAIL $name"; head -20 <<<"$said" | sed 's/^/     /'; FAILED=1; fi
}
status() { # NAME CODE COMMAND...
    local name=$1 want=$2 got
    shift 2
    "$@" >/dev/null 2>&1; got=$?
    if [ $got = $want ]; then echo "ok   $name"; else echo "FAIL $name: exit $got, not $want"; FAILED=1; fi
}

check "the device is there" "^device$" a get-state
check "features" "shell_v2" a features
check "getprop" "^37$" a shell getprop ro.build.version.sdk
check "getprop lists" "\[ro.product.model\]: \[CapDroid\]" a shell getprop
check "wm size" "Physical size: 1080x2400" a shell wm size
status "exit codes" 7 a shell exit 7
status "exit codes of an unknown command" 127 a shell nosuchthing
check "syntax" "^b 1$" a shell "false && echo a || echo b \$?"
check "shell v1" "^hello$" a shell -x echo hello
check "exec-out" "^hello$" a exec-out echo hello
check "stdin" "^from the mac$" bash -c "echo 'from the mac' | HOME='$B/home' '$ADB' -P 5139 -s $S shell cat"
check "a shell to type in" "^typed$" bash -c "printf 'echo typed\nexit\n' | HOME='$B/home' '$ADB' -P 5139 -s $S shell"

check "adb install" "Success" a install "$APK"
check "pm list packages" "^package:$APP$" a shell pm list packages
check "pm path" "^package:/data/app/$APP-[0-9a-f]*/base.apk$" a shell pm path $APP
check "adb install again, pushed" "Success" a install --no-streaming -r "$APK"

printf 'one\ntwo\n' >"$B/file"
check "adb push" "1 file pushed" a push "$B/file" /data/local/tmp/file
check "cat" "^two$" a shell cat /data/local/tmp/file
a pull /data/local/tmp/file "$B/back" >/dev/null 2>&1
check "adb pull" "^same$" bash -c "cmp '$B/file' '$B/back' && echo same"
check "push into a folder of the card" "1 file pushed" a push "$B/file" /sdcard/
check "ls -l" "-rw.* 8 .* file$" a shell ls -l /sdcard
check "adb ls" "0*8 [0-9a-f]+ file$" a ls /sdcard
check "stat" "^8 regular file$" a shell "stat -c '%s %F' /storage/emulated/0/file"
check "redirect, mv, cp, rm" "^x y$" a shell "cd /data/local/tmp && echo x y > f && mv f g && cp g h && rm g && cat h && rm h file"
check "nothing outside the phone" "No such file" a shell cat /etc/passwd
check "nor by dots" "No such file" a shell cat /sdcard/../../../etc/passwd
check "a push outside is refused" "cannot create|failed|error" a push "$B/file" /system/x

check "am start" "Status: ok" a shell am start -W -n $APP/.First
check "pidof" "^[0-9]+$" a shell pidof $APP
check "WebView is a system app" "^package:com.android.webview$" a shell pm list packages -s
check "WebView cannot be uninstalled" "Failure \[DELETE_FAILED_INTERNAL_ERROR" a shell pm uninstall com.android.webview
check "which leaves the app running" "^[0-9]+$" a shell pidof $APP
check "ps" "$APP" a shell ps -A
check "uiautomator dump" "UI hierchary dumped to:" a shell uiautomator dump
check "dumpsys" "$APP" a shell dumpsys activity activities
check "am start of another screen" "Starting: Intent" a shell am start -n $APP/.Second
check "  which is then on top" "Hist #1: .*Second" a shell dumpsys activity activities
check "am start of the first screen only brings the app back" "brought to the front" a shell am start -n $APP/.First
check "a broadcast" "Broadcast completed: result=0" a shell am broadcast -a x.y
check "input" "^0$" a shell "input tap 500 500; input keyevent KEYCODE_BACK; echo \$?"
a exec-out screencap -p >"$B/screen.png"
check "screencap" "PNG image data, 1080 x 2400" file "$B/screen.png"
check "settings of a phone at rest" "^0.5$" a shell "am force-stop $APP; settings put global x 0.5 && settings get global x"
check "the log is kept" "$APP|capdroid" a logcat -d
check "logcat of one tag" " I capdroid: " a logcat -d -s capdroid:I
check "logcat -t" "^2$" bash -c "HOME='$B/home' '$ADB' -P 5139 -s $S logcat -d -v raw -t 2 | wc -l | tr -d ' '"
check "the engine's own logcat" "I/capdroid" "$ENGINE" logcat --instance $APP -v brief capdroid:I '*:S'
check "am force-stop" "^1$" a shell "am force-stop $APP; pidof $APP; echo \$?"
check "pm clear" "Success" a shell pm clear $APP
check "adb uninstall" "Success" a uninstall $APP
check "it is gone" "^1$" a shell "pm path $APP; echo \$?"
status "adbd still runs" 0 kill -0 $ADBD

if [ $FAILED = 0 ] && [ -z "${KEEP:-}" ]; then
    trap - EXIT; finish; rm -rf "$B"
else
    echo "logs: $B"
fi
exit $FAILED
