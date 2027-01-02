#!/usr/bin/env bash
# Syntax-only diagnostic, not a build of ART.
# Exit 0: all syntax probes passed; 1: compiler blocker(s); 2: invalid inputs.
set -euo pipefail

precondition() {
  echo "PRECONDITION FAILED: $*" >&2
  exit 2
}

[[ $# -eq 1 ]] || precondition "usage: $0 AOSP_SOURCE_ROOT"
[[ $(uname -s) == Darwin && $(uname -m) == arm64 ]] ||
  precondition "run on native Darwin arm64"
here=$(cd "$(dirname "$0")" && pwd -P) || precondition "cannot resolve script directory"
src=$(cd "$1" && pwd -P) || precondition "source root is missing or inaccessible: $1"
lock="$here/source-lock.tsv"
[[ -r "$lock" ]] || precondition "missing source lock"
command -v git >/dev/null || precondition "git is unavailable"
command -v xcrun >/dev/null || precondition "xcrun is unavailable"
cxx=$(xcrun --find clang++) || precondition "Apple Clang is unavailable"
[[ -x "$cxx" ]] || precondition "compiler is not executable"
sdk=$(xcrun --show-sdk-path) || precondition "macOS SDK is unavailable"
[[ -d "$sdk" ]] || precondition "SDK directory is missing"

# Validate precisely those checkouts consumed by this probe. These checks verify
# local inputs against our lock, not remote authenticity of claimed AOSP origin.
for repo in art system/libbase system/logging external/fmtlib system/libziparchive \
    libnativehelper external/tinyxml2; do
  pin=$(awk -F '\t' -v repo="$repo" '$1==repo {print $2}' "$lock")
  [[ "$pin" =~ ^[0-9a-f]{40}$ ]] || precondition "missing/invalid source lock entry for $repo"
  repo_dir=$(cd "$src/$repo" && pwd -P) || precondition "missing source checkout: $repo"
  root=$(git -C "$repo_dir" rev-parse --show-toplevel) || precondition "not a Git checkout: $repo"
  [[ "$(cd "$root" && pwd -P)" == "$repo_dir" ]] ||
    precondition "not a separate checkout root: $repo"
  actual=$(git -C "$repo_dir" rev-parse HEAD) || precondition "cannot read HEAD: $repo"
  [[ "$actual" == "$pin" ]] ||
    precondition "wrong revision for $repo (expected $pin, found $actual)"
  dirty=$(GIT_OPTIONAL_LOCKS=0 git -C "$repo_dir" status --porcelain --untracked-files=all) ||
    precondition "cannot check source status: $repo"
  [[ -z "$dirty" ]] || precondition "require clean source checkout: $repo"
  printf 'SOURCE %s %s\n' "$repo" "$actual"
done

include_dirs=(
  art/libartbase art/libdexfile art/runtime art/libartpalette/include
  system/libbase/include system/logging/liblog/include external/fmtlib/include
  system/libziparchive/include libnativehelper/include_jni
  libnativehelper/header_only_include external/tinyxml2
)
sources=(
  art/libartbase/base/flags.cc art/libartbase/base/mem_map.cc
  art/libdexfile/dex/dex_file.cc art/libdexfile/dex/dex_file_loader.cc
  art/libdexfile/dex/dex_file_verifier.cc art/runtime/runtime.cc
  art/runtime/gc/collector/mark_compact.cc art/runtime/arch/arm64/fault_handler_arm64.cc
)
# Check the expected local source/header inputs (including representatives of
# each external header dependency); absent generated flags and Linux-only
# headers are intentionally compiler-probe outcomes, not preconditions.
required_files=(
  art/build/art.go art/libartbase/base/flags.h art/libartbase/base/mem_map.h
  art/libdexfile/dex/dex_file.h art/libdexfile/dex/dex_file_loader.h
  art/libdexfile/dex/dex_file_verifier.h art/runtime/runtime.h
  art/runtime/gc/collector/mark_compact.h art/runtime/arch/arm64/context_arm64.h
  art/libartpalette/include/palette/palette.h
  system/libbase/include/android-base/macros.h system/logging/liblog/include/log/log.h
  external/fmtlib/include/fmt/format.h system/libziparchive/include/ziparchive/zip_archive.h
  libnativehelper/include_jni/jni.h external/tinyxml2/tinyxml2.h
)
for file in "${sources[@]}" "${required_files[@]}"; do
  [[ -f "$src/$file" && -r "$src/$file" ]] || precondition "missing source/header: $file"
done
flags=( -arch arm64 -isysroot "$sdk" -std=c++20 -fsyntax-only -Wno-invalid-offsetof
  -ferror-limit=1 -DART_PAGE_SIZE_AGNOSTIC )
for dir in "${include_dirs[@]}"; do
  [[ -d "$src/$dir" && -r "$src/$dir" ]] || precondition "missing include directory: $dir"
  flags+=( -I "$src/$dir" )
done

# The upstream non-sanitized defaults in art/build/art.go. They are supplied
# only to let the compiler advance further in this probe, not validated for a
# working Darwin runtime.
for arch in arm arm64 riscv64 x86 x86_64; do
  flags+=("-DART_STACK_OVERFLOW_GAP_$arch=8192")
done
echo "Preconditions satisfied; starting syntax-only compiler probes."
failed=0
for source in "${sources[@]}"; do
  echo "=== $source"
  if "$cxx" "${flags[@]}" "$src/$source"; then
    echo "syntax OK (not linked or executed)"
  else
    failed=1
    echo "syntax BLOCKED"
  fi
done
exit "$failed"
