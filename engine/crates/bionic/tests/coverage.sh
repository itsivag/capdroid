#!/bin/bash
# Which of the functions and variables that the NDK's libc, libm and libdl offer (API 35) are here, and which are left out.
cd "$(dirname "$0")"; out=${OUT:-/tmp/capdroid-bionic}; mkdir -p "$out"
ndk=$(ls -d "${ANDROID_HOME:-$HOME/Library/Android/sdk}"/ndk/* | sort -V | tail -1)
tools=$ndk/toolchains/llvm/prebuilt/darwin-x86_64
CARGO_TARGET_DIR=$out/cargo cargo build --quiet --release --offline --manifest-path ../Cargo.toml --example guest || exit 1
for l in c m dl; do
  "$tools/bin/llvm-nm" -D --defined-only "$tools/sysroot/usr/lib/aarch64-linux-android/35/lib$l.so" | awk '{print $3}' | sed 's/@.*//' | sort -u > "$out/lib$l.names"
  "$out/cargo/release/examples/guest" --missing < "$out/lib$l.names" > "$out/lib$l.missing"
  echo "lib$l.so: $(($(wc -l < "$out/lib$l.names") - $(wc -l < "$out/lib$l.missing"))) of $(($(wc -l < "$out/lib$l.names"))) found. Left out:"
  tr '\n' ' ' < "$out/lib$l.missing" | fold -s -w 130; echo
done
