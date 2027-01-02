#!/usr/bin/env bash
# Native ART DEX-file source-build checkpoint. This does not build a VM or execute DEX.
# First run verify-darwin-ziparchive.sh with the same pinned AOSP source root.
set -euo pipefail
[[ $# -eq 2 ]] || { echo "usage: $0 AOSP_SOURCE_ROOT VERIFIED_ZIP_BUILD_DIRECTORY" >&2; exit 2; }
[[ $(uname -s) == Darwin && $(uname -m) == arm64 ]] || { echo "Darwin arm64 required" >&2; exit 2; }
here=$(cd "$(dirname "$0")" && pwd -P)
src=$(cd "$1" && pwd -P)
zip=$(cd "$2" && pwd -P)
for repo in art system/libbase system/logging system/core external/fmtlib external/googletest system/libziparchive libnativehelper external/tinyxml2; do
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
lib="$zip/libcapdroid-ziparchive.dylib"
[[ -f "$lib" && -f "$zip/library.sha256" && -s "$zip/dex/classes.dex" && -s "$zip/fixture.zip" ]] ||
  { echo "Run the ZIP verifier first." >&2; exit 2; }
expected=$(awk 'NR==1 {print $1}' "$zip/library.sha256")
actual=$(shasum -a 256 "$lib" | awk '{print $1}')
[[ "$expected" == "$actual" && $(lipo -archs "$lib") == arm64 ]] ||
  { echo "ZIP library digest or architecture mismatch" >&2; exit 2; }
grep -q 'Verified stored and deflated DEX extraction' "$zip/smoke.txt" ||
  { echo "ZIP smoke test result missing" >&2; exit 2; }
out=$(mktemp -d "${TMPDIR:-/tmp}/capdroid-art-dexfile.XXXXXXXX")
[[ "$out/" != "$src/"* ]] || { echo "build output cannot be within source root" >&2; exit 2; }
echo "Build output: $out"
python3 "$here/build-darwin-dexfile.py" "$src" "$out" "$zip"
cp "$zip/dex/classes.dex" "$out/valid.dex"
cp "$zip/fixture.zip" "$out/multidex.zip"
python3 - "$out" <<'PY'
from pathlib import Path
import hashlib, struct, sys, zlib
out = Path(sys.argv[1])
data = bytearray((out / 'valid.dex').read_bytes())
corrupt = bytearray(data)
corrupt[8] ^= 1
(out / 'checksum.dex').write_bytes(corrupt)
# Deliberately invalid string_ids_off with both digests repaired: this must
# fail structural verification, not merely the earlier checksum check.
struct.pack_into('<I', data, 60, len(data) + 4)
data[12:32] = hashlib.sha1(data[32:]).digest()
struct.pack_into('<I', data, 8, zlib.adler32(data[12:]) & 0xffffffff)
(out / 'invalid-structure.dex').write_bytes(data)
PY
for artifact in libcapdroid-art-dexfile.dylib dexfile-smoke dexfile-gtests memmap-smoke memmap-aperture-smoke; do
  file "$out/$artifact" | tee "$out/$artifact.file.txt"
  [[ $(lipo -archs "$out/$artifact") == arm64 ]]
  otool -L "$out/$artifact" | tee "$out/$artifact.dependencies.txt"
done
otool -L "$out/libcapdroid-art-dexfile.dylib" | awk '
  NR==1 {next}
  $1 == "@rpath/libcapdroid-art-dexfile.dylib" || $1 == "@rpath/libcapdroid-ziparchive.dylib" || $1 == "/usr/lib/libz.1.dylib" || $1 == "/usr/lib/libc++.1.dylib" || $1 == "/usr/lib/libSystem.B.dylib" {next}
  {print "Unexpected dependency:", $1 > "/dev/stderr"; bad=1}
  END {exit bad}'
grep -F '@rpath/libcapdroid-art-dexfile.dylib' "$out/dexfile-smoke.dependencies.txt"
"$out/dexfile-smoke" "$out/valid.dex" "$out/multidex.zip" "$out/checksum.dex" "$out/invalid-structure.dex" | tee "$out/smoke.txt"
grep -F 'Bad checksum' "$out/smoke.txt"
grep -F 'for string-ids' "$out/smoke.txt"
"$out/dexfile-gtests" --gtest_output="xml:$out/dexfile-gtests.xml" | tee "$out/dexfile-gtests.txt"
python3 - "$out/memmap-fixture.bin" <<'PYFIXTURE'
from pathlib import Path
import sys
data = bytearray(32768)
data[4096:4128] = bytes(i ^ 0xa5 for i in range(32))
Path(sys.argv[1]).write_bytes(data)
PYFIXTURE
"$out/memmap-smoke" "$out/memmap-fixture.bin" | tee "$out/memmap-smoke.txt"
"$out/memmap-aperture-smoke" | tee "$out/memmap-aperture-smoke.txt"

shasum -a 256 "$out/libcapdroid-art-dexfile.dylib" "$out/libcapdroid-ziparchive.dylib" > "$out/libraries.sha256"
echo "Verified actual ART DEX-file loading/structural verification. No VM, JNI, or bytecode execution yet."
