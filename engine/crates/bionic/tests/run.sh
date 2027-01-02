#!/bin/bash
# Builds test libraries with Android's NDK, for API 26 and 35, and runs them: run.sh [FILE...]
# A test that does not end is stopped after a minute.
# The line "// flags: ..." in a test adds to the compiler's flags.
cd "$(dirname "$0")"; out=${OUT:-/tmp/capdroid-bionic}; mkdir -p "$out"
ndk=$(ls -d "${ANDROID_HOME:-$HOME/Library/Android/sdk}"/ndk/* | sort -V | tail -1)
bin=$ndk/toolchains/llvm/prebuilt/darwin-x86_64/bin
CARGO_TARGET_DIR=$out/cargo cargo build --quiet --release --offline --manifest-path ../Cargo.toml --example guest || exit 1
bad=0
for api in 26 35; do
  d=$out/$api; mkdir -p "$d"
  cp "$ndk"/toolchains/llvm/prebuilt/darwin-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so "$d"
  for f in ${@:-*.c *.cc}; do
    n=${f%.*}; cc=$bin/aarch64-linux-android$api-clang
    flags=$(sed -n 's|^// flags: ||p' "$f")
    [ "${f##*.}" = cc ] && cc="$cc++ -std=c++20"
    $cc -O2 -fPIC -shared -o "$d/lib$n.so" "$f" -llog $flags || { echo "FAIL $api $n (compile)"; bad=1; continue; }
    CAPDROID_TEST_DIR=$d perl -e 'alarm 60; exec @ARGV' "$out/cargo/release/examples/guest" "$d/lib$n.so" > "$d/$n.txt" 2> "$d/$n.err"
    code=$?
    if [ $code = 0 ]; then echo "ok   $api $n"; else echo "FAIL $api $n: $code"; bad=1; tail -n 15 "$d/$n.txt"; tail -n 15 "$d/$n.err"; fi
  done
done
exit $bad
