#!/usr/bin/env bash
# Compile pinned, locally clean AOSP-origin candidate source using native local tools.
# No network or writes to the caller's source tree are performed.
set -euo pipefail

if [[ $# -lt 1 || $# -gt 2 ]]; then
  echo "usage: $0 AOSP_SOURCE_ROOT [NEW_BUILD_DIRECTORY]" >&2
  exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
src=$(cd "$1" && pwd -P)
if [[ $(uname -s) != Darwin || $(uname -m) != arm64 ]]; then
  echo "This verification must run on Darwin arm64." >&2
  exit 2
fi
while IFS=$'\t' read -r repo pin used; do
  [[ "$repo" == \#* || -z "$repo" || "$used" != 1 ]] && continue
  actual=$(git -C "$src/$repo" rev-parse HEAD)
  [[ "$actual" == "$pin" ]] || {
    echo "Wrong source revision for $repo: $actual expected $pin" >&2; exit 1;
  }
  if [[ -n $(GIT_OPTIONAL_LOCKS=0 git -C "$src/$repo" status --porcelain --untracked-files=all) ]]; then
    echo "Require a clean source checkout: $repo" >&2; exit 1
  fi
  printf 'SOURCE %s %s\n' "$repo" "$actual"
done < "$here/source-lock.tsv"

if [[ $# -eq 2 ]]; then
  parent=$(cd "$(dirname "$2")" && pwd -P)
  out="$parent/$(basename "$2")"
  if [[ "$out/" == "$src/"* ]]; then
    echo "Build directory must not be inside source tree" >&2
    exit 2
  fi
  mkdir "$out"
else
  out=$(mktemp -d "${TMPDIR:-/tmp}/capdroid-art-leaf.XXXXXXXX")
fi
echo "Build output: $out"

cxx=$(xcrun --find clang++)
ar=$(xcrun --find ar)
sdk=$(xcrun --show-sdk-path)
"$cxx" --version
g="$src/external/googletest/googletest"
flags=( -arch arm64 -isysroot "$sdk" -std=c++20 -O1 -g -pthread
  -I "$src/art/libartbase" -I "$src/art/libdexfile"
  -I "$src/system/libbase/include" -I "$src/system/logging/liblog/include"
  -I "$src/system/core/libcutils/include" -I "$src/external/fmtlib/include"
  -I "$g/include" -I "$g"
  -DLIBLOG_LOG_TAG=1006 -DSNET_EVENT_LOG_TAG=1397638484 -DANDROID_DEBUGGABLE=0 )

# Build a real ART leaf archive, not something named libart or libdexfile.
art_objects=()
for name in utf descriptors_names primitive; do
  obj="$out/art-$name.o"
  "$cxx" "${flags[@]}" -c "$src/art/libdexfile/dex/$name.cc" -o "$obj"
  art_objects+=("$obj")
done
"$ar" rcs "$out/libcapdroid-art-dex-leaf.a" "${art_objects[@]}"

# These are upstream libbase and liblog implementations, not replacement stubs.
# Only the subset needed for these three ART translation units is linked.
support_objects=()
for name in logging strings stringprintf threads posix_strerror_r; do
  obj="$out/base-$name.o"
  "$cxx" "${flags[@]}" -c "$src/system/libbase/$name.cpp" -o "$obj"
  support_objects+=("$obj")
done
for name in logger_write properties; do
  obj="$out/log-$name.o"
  "$cxx" "${flags[@]}" -c "$src/system/logging/liblog/$name.cpp" -o "$obj"
  support_objects+=("$obj")
done

test_objects=()
for name in utf descriptors_names primitive; do
  obj="$out/art-$name-test.o"
  "$cxx" "${flags[@]}" -c "$src/art/libdexfile/dex/${name}_test.cc" -o "$obj"
  test_objects+=("$obj")
done
for name in gtest-all gtest_main; do
  obj="$out/$name.o"
  "$cxx" "${flags[@]}" -c "$g/src/$name.cc" -o "$obj"
  test_objects+=("$obj")
done

# Link the leaf archive against real pinned support implementations, then link a
# genuine Mach-O dylib with those same ART and support objects. The latter is not
# a libdexfile ABI claim: it only exports the tested leaf subset's C++ symbols.
"$cxx" "${flags[@]}" "${test_objects[@]}" "$out/libcapdroid-art-dex-leaf.a" \
  "${support_objects[@]}" -o "$out/art-dex-leaf-test"
"$cxx" "${flags[@]}" -dynamiclib -Wl,-install_name,@rpath/libcapdroid-art-dex-leaf.dylib \
  "${art_objects[@]}" "${support_objects[@]}" -o "$out/libcapdroid-art-dex-leaf.dylib"
"$cxx" "${flags[@]}" "${test_objects[@]}" "$out/libcapdroid-art-dex-leaf.dylib" \
  -Wl,-rpath,@loader_path -o "$out/art-dex-leaf-dynamic-test"

# Refuse non-native architecture or a failed test. Persist raw tool/test evidence.
for name in libcapdroid-art-dex-leaf.a art-dex-leaf-test libcapdroid-art-dex-leaf.dylib art-dex-leaf-dynamic-test; do
  file "$out/$name" | tee "$out/$name.file.txt"
  lipo -archs "$out/$name" | tee "$out/$name.archs.txt"
  [[ $(cat "$out/$name.archs.txt") == arm64 ]]
  if [[ "$name" != *.a ]]; then
    otool -L "$out/$name" | tee "$out/$name.dependencies.txt"
  fi
done
# The dylib's only expected linked dependencies are macOS system libraries.
# otool lists the dylib's install name alongside dependency paths.
otool -L "$out/libcapdroid-art-dex-leaf.dylib" | awk '
  NR==1 { next }
  $1 == "@rpath/libcapdroid-art-dex-leaf.dylib" { next }
  $1 == "/usr/lib/libc++.1.dylib" { next }
  $1 == "/usr/lib/libSystem.B.dylib" { next }
  { print "Unexpected dynamic dependency:", $1 > "/dev/stderr"; unexpected=1 }
  END { exit unexpected }'
otool -L "$out/art-dex-leaf-dynamic-test" | grep -F '@rpath/libcapdroid-art-dex-leaf.dylib'
nm -gU "$out/libcapdroid-art-dex-leaf.dylib" > "$out/dylib-exported-symbols.txt"
"$ar" -t "$out/libcapdroid-art-dex-leaf.a" | tee "$out/archive-members.txt"
"$out/art-dex-leaf-test" --gtest_output="xml:$out/gtest.xml" | tee "$out/test-results.txt"
# Tests are linked against the dylib, not the static ART objects. Successful
# execution verifies that its exported C++ functions are usable by a native client.
"$out/art-dex-leaf-dynamic-test" --gtest_output="xml:$out/gtest-dynamic.xml" \
  | tee "$out/test-results-dynamic.txt"
echo "Verified upstream ART leaf code only; runtime/DEX execution not established."
