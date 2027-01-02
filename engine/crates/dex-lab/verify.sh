#!/bin/bash
# Build an owned Java fixture into DEX and run it using the Rust experiment.
# The SDK and JDK are build inputs only. No apksim runtime is used.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
D8="${D8:-$SDK/build-tools/36.0.0/d8}"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home)}"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
test -x "$D8" || { echo "D8 not found: $D8 (provide D8 or ANDROID_HOME)" >&2; exit 1; }
WORK="$(mktemp -d "${TMPDIR:-/tmp}/capdroid-dex-fixture.XXXXXX")"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/classes" "$WORK/dex" "$WORK/home"
"$JAVA_HOME/bin/javac" --release 8 -d "$WORK/classes" "$HERE/tests/fixtures/Probe.java"
"$D8" --min-api 21 --output "$WORK/dex" "$WORK/classes/Probe.class"
test -s "$WORK/dex/classes.dex"
# Test runtime in an isolated home, with absolute tool paths and no Google runtime in PATH.
CARGO="$(command -v cargo)"
RUSTC="$(command -v rustc)"
RUSTDOC="$(command -v rustdoc)"
# Resolve rustup-managed tools before switching home.
if command -v rustup >/dev/null 2>&1; then
  CARGO="$(rustup which cargo)"
  RUSTC="$(rustup which rustc)"
  RUSTDOC="$(rustup which rustdoc)"
fi
export CAPDROID_DEX_FIXTURE="$WORK/dex/classes.dex"
export CARGO_HOME="$WORK/home/cargo" HOME="$WORK/home" CFFIXED_USER_HOME="$WORK/home"
export PATH="/usr/bin:/bin:/usr/sbin:/sbin"
export RUSTC RUSTDOC
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$WORK/target}"
"$CARGO" test --offline --manifest-path "$HERE/Cargo.toml" -- --include-ignored
