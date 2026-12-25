#!/bin/bash
# Tests check.py itself, with two small made-up versions of apksim and of Google's server. Needs neither the Android CLI nor a phone.
# Exits 1 if a check fails.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"; BT="$SDK/build-tools/36.0.0"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "/Applications/Android Studio.app/Contents/jbr/Contents/Home")}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
B="$(mktemp -d "${TMPDIR:-/tmp}/apkbox-cli.XXXXXX")"
trap 'rm -rf "${B:?}"' EXIT
pack() ( # NAME, with its Java code from standard input
  at="$B/$1/sysroot/system/framework"; mkdir -p "$at" "$B/$1.d" "$B/$1/host/bin" "$B/$1/sysroot/apex/com.android.conscrypt/cacerts"
  touch "$B/$1/host/bin/apksim_engine"
  cat > "$B/$1.d/Sim.java"; javac -nowarn -Xlint:-options --release 11 -d "$B/$1.d" "$B/$1.d/Sim.java"
  "$BT/d8" --min-api 34 --lib "$SDK/platforms/android-36/android.jar" --output "$at/sim.jar" $(find "$B/$1.d" -name '*.class')
)
pack old <<'J' & pack new <<'J' & wait
package com.droidsim;
class Base { static Object current() { return null; } }
class Tasks extends Base { int count; void start(String name, int flags) {} Found find() { return null; } void unused() {} }
class Found { String label; }
class Bars { boolean shown; }
J
package com.droidsim;
class Base { static Object current() { return null; } }
class Tasks extends Base { long count; void start(String name) {} void start(String name, long flags) {} Found find() { return null; } }
class Found { String title; }
J
mkdir -p "$B/bridge/src"
cat > "$B/bridge/src/Uses.java" <<'J'
class Uses {
    // "unused" is only in a comment
    char quote = '"';
    Object tasks = Hidden.type("com.droidsim.Tasks"), bars = Hidden.get(Hidden.type("com.droidsim.Bars"), "shown", null);
    Object it = Hidden.run(Hidden.run(tasks, "current"), "start", "com.example", 1), label = Hidden.get(Hidden.run(tasks, "find"), "label", it);
    int count = (Integer) Hidden.get(tasks, "count", it);
}
J
python3 -B test.py "$B"
