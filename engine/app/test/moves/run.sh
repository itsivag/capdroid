#!/bin/bash
# One position of the finger for each picture, whatever the pace of its events. Needs no engine. Exits 1 if a check fails.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21)}"
B="$(mktemp -d)"; trap 'rm -rf "${B:?}"' EXIT
"$JAVA_HOME/bin/javac" -d "$B" ../../java/capdroid/engine/Moves.java Check.java
"$JAVA_HOME/bin/java" -cp "$B" capdroid.engine.Check
