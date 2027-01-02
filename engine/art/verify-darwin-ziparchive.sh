#!/usr/bin/env bash
# Build the actual upstream ZIP support dependency of ART on native Darwin.
# No downloads, installed reference runtime, or writes to the source tree.
set -euo pipefail
[[ $# -eq 1 ]] || { echo "usage: $0 AOSP_SOURCE_ROOT" >&2; exit 2; }
[[ $(uname -s) == Darwin && $(uname -m) == arm64 ]] || { echo "Darwin arm64 required" >&2; exit 2; }
here=$(cd "$(dirname "$0")" && pwd -P)
src=$(cd "$1" && pwd -P)
for repo in system/libziparchive system/libbase system/logging system/core external/fmtlib external/googletest; do
  pin=$(awk -F '\t' -v r="$repo" '$1 == r {print $2}' "$here/source-lock.tsv")
  [[ "$pin" =~ ^[0-9a-f]{40}$ ]] || { echo "missing pin: $repo" >&2; exit 2; }
  dir=$(cd "$src/$repo" && pwd -P)
  root=$(git -C "$dir" rev-parse --show-toplevel)
  [[ $(cd "$root" && pwd -P) == "$dir" && $(git -C "$dir" rev-parse HEAD) == "$pin" ]] ||
    { echo "wrong checkout: $repo" >&2; exit 2; }
  [[ -z $(GIT_OPTIONAL_LOCKS=0 git -C "$dir" status --porcelain --untracked-files=all) ]] ||
    { echo "dirty checkout: $repo" >&2; exit 2; }
  echo "SOURCE $repo $pin"
done
out=$(mktemp -d "${TMPDIR:-/tmp}/capdroid-ziparchive.XXXXXXXX")
[[ "$out/" != "$src/"* ]] || { echo "build output cannot be within source root" >&2; exit 2; }
echo "Build output: $out"
cxx=$(xcrun --find clang++)
sdk=$(xcrun --show-sdk-path)
g="$src/external/googletest/googletest"
flags=(-arch arm64 -isysroot "$sdk" -std=c++23 -O1 -g -pthread
  -DZLIB_CONST -DINCFS_SUPPORT_DISABLED=1 -D_FILE_OFFSET_BITS=64
  -DLIBLOG_LOG_TAG=1006 -DSNET_EVENT_LOG_TAG=1397638484 -DANDROID_DEBUGGABLE=0
  -I "$src/system/libbase/include" -I "$src/system/logging/liblog/include"
  -I "$src/system/core/libcutils/include" -I "$src/external/fmtlib/include"
  -I "$g/include" -I "$g" -I "$src/system/libziparchive/include"
  -I "$src/system/libziparchive/incfs_support/include")
sources=()
# Upstream libbase/liblog subset needed by this library, plus upstream fmt.
for f in logging strings stringprintf threads posix_strerror_r file mapped_file errors_unix; do
  sources+=("system/libbase/$f.cpp")
done
for f in logger_write properties; do sources+=("system/logging/liblog/$f.cpp"); done
# All five regular libziparchive sources selected by upstream Android.bp.
for f in zip_archive.cc zip_archive_stream_entry.cc zip_cd_entry_map.cc zip_error.cpp zip_writer.cc; do
  sources+=("system/libziparchive/$f")
done
sources+=("external/fmtlib/src/format.cc")
objects=()
for f in "${sources[@]}"; do
  o="$out/$(basename "$f").o"
  "$cxx" "${flags[@]}" -c "$src/$f" -o "$o"
  objects+=("$o")
done
lib="$out/libcapdroid-ziparchive.dylib"
"$cxx" "${flags[@]}" -dynamiclib -Wl,-install_name,@rpath/libcapdroid-ziparchive.dylib "${objects[@]}" -lz -o "$lib"
file "$lib" | tee "$out/library.file.txt"
[[ $(lipo -archs "$lib") == arm64 ]]
otool -L "$lib" | tee "$out/library.dependencies.txt"
otool -L "$lib" | awk '
  NR==1 {next}
  $1 == "@rpath/libcapdroid-ziparchive.dylib" || $1 == "/usr/lib/libz.1.dylib" || $1 == "/usr/lib/libc++.1.dylib" || $1 == "/usr/lib/libSystem.B.dylib" {next}
  {print "Unexpected dependency:", $1 > "/dev/stderr"; bad=1}
  END {exit bad}'
# Upstream tests use lseek64, but Darwin's lseek is already 64-bit.
printf '#include <sys/types.h>\nstatic_assert(sizeof(off_t) == 8);\n' | "$cxx" "${flags[@]}" -x c++ -fsyntax-only -
test_objects=()
for f in "$src/system/libziparchive/"{entry_name_utils_test.cc,zip_archive_test.cc,zip_writer_test.cc} "$g/src/"{gtest-all.cc,gtest_main.cc}; do
  o="$out/test-$(basename "$f").o"
  "$cxx" "${flags[@]}" -Dlseek64=lseek -c "$f" -o "$o"
  test_objects+=("$o")
done
# Upstream tests exercise internal hidden symbols, so link objects directly.
"$cxx" "${flags[@]}" "${test_objects[@]}" "${objects[@]}" -lz -o "$out/ziparchive-tests"
ln -s "$src/system/libziparchive/testdata" "$out/testdata"
# Skip the upstream huge-file extraction fixture (multi-GB write), not relevant to this bounded checkpoint.
"$out/ziparchive-tests" --gtest_filter=-ziparchive.ExtractHugeFileOn32Bit --gtest_output="xml:$out/gtest.xml" | tee "$out/tests.txt"

# Generate an owned DEX fixture with the existing build-time SDK and JDK.
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
D8="${D8:-$SDK/build-tools/36.0.0/d8}"
JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home)}"
export JAVA_HOME
[[ -x "$D8" && -x "$JAVA_HOME/bin/javac" ]] || { echo "D8 and JDK are required for the fixture" >&2; exit 2; }
mkdir "$out/classes" "$out/dex"
"$JAVA_HOME/bin/javac" --release 8 -d "$out/classes" "$here/../crates/dex-lab/tests/fixtures/Probe.java"
"$D8" --min-api 21 --output "$out/dex" "$out/classes/Probe.class"
python3 - "$out" <<'PY'
from pathlib import Path
from zipfile import ZipFile, ZIP_STORED, ZIP_DEFLATED
import sys
out = Path(sys.argv[1])
data = (out / 'dex/classes.dex').read_bytes()
with ZipFile(out / 'fixture.zip', 'w') as z:
    z.writestr('classes.dex', data, compress_type=ZIP_STORED)
    z.writestr('classes2.dex', data, compress_type=ZIP_DEFLATED)
(out / 'truncated.zip').write_bytes((out / 'fixture.zip').read_bytes()[:20])
PY
"$cxx" "${flags[@]}" "$here/tests/ziparchive_dex.cc" "$lib" -Wl,-rpath,@loader_path -o "$out/ziparchive-dex-test"
[[ $(lipo -archs "$out/ziparchive-dex-test") == arm64 ]]
otool -L "$out/ziparchive-dex-test" | tee "$out/smoke.dependencies.txt"
otool -L "$out/ziparchive-dex-test" | grep -F '@rpath/libcapdroid-ziparchive.dylib'
"$out/ziparchive-dex-test" "$out/dex/classes.dex" "$out/fixture.zip" "$out/truncated.zip" | tee "$out/smoke.txt"
shasum -a 256 "$lib" > "$out/library.sha256"
echo "Verified archive dependency only; no ART DEX loading/verification or execution claimed."
