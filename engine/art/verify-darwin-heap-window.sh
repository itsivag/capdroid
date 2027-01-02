#!/usr/bin/env bash
# Original, isolated high-address reference-layout experiment. No AOSP runtime
# is linked; no fixed mappings, JIT, security-control or linker-layout changes.
set -euo pipefail
[[ $# == 0 ]] || { echo "usage: $0" >&2; exit 2; }
[[ $(uname -s) == Darwin && $(uname -m) == arm64 ]] ||
  { echo "Darwin arm64 required" >&2; exit 2; }
here=$(cd "$(dirname "$0")" && pwd -P)
src="$here/experiments/heap-window"
out=$(mktemp -d "${TMPDIR:-/tmp}/capdroid-heap-window.XXXXXXXX")
echo "Build output: $out"
cxx=$(xcrun --find clang++)
sdk=$(xcrun --show-sdk-path)
"$cxx" -arch arm64 -isysroot "$sdk" -std=c++23 -O2 -g -Wall -Wextra -Werror \
  "$src/heap_window.cc" "$src/heap_window_test.cc" "$src/decode_arm64.S" -o "$out/heap-window-test"
file "$out/heap-window-test" | tee "$out/file.txt"
[[ $(lipo -archs "$out/heap-window-test") == arm64 ]]
otool -L "$out/heap-window-test" | tee "$out/dependencies.txt"
otool -l "$out/heap-window-test" | awk '/segname __PAGEZERO/{p=1} p{print;if(/vmsize/)exit}' | tee "$out/pagezero.txt"
grep -q '0x0000000100000000' "$out/pagezero.txt"
"$out/heap-window-test" | tee "$out/tests.txt"
echo "Verified experimental reference encoding only; no managed VM or heap/GC integration."
