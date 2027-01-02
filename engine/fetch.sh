#!/bin/bash
# Fetch the AOSP sources this engine builds from, at the commits in source-lock.tsv, then patch them
# and prepare the runtime data that used to be copied by hand.
#   fetch.sh [BUILD]     BUILD defaults to engine/build, or CAPDROID_ENGINE_BUILD
set -euo pipefail
cd "$(dirname "$0")/.."
BUILD="${1:-${CAPDROID_ENGINE_BUILD:-engine/build}}"
SRC="$BUILD/src"
LOCK="engine/source-lock.tsv"
JOBS="${JOBS:-8}"
mkdir -p "$SRC"

fetch_one() {
  local path=$1 commit=$2 url=$3
  local dest="$SRC/$path"
  if [ -d "$dest/.git" ] && [ "$(git -C "$dest" rev-parse HEAD 2>/dev/null || true)" = "$commit" ]; then
    return 0
  fi
  rm -rf "$dest"
  mkdir -p "$(dirname "$dest")"
  if [ "$path" = "external/chromium-webview" ]; then
    # The prebuilt WebView is one version folder. A full clone of this repository is several gigabytes.
    # app/webview.py copies the APK from this checkout when the checksum matches, and fetches it otherwise.
    git clone --quiet --depth 1 --filter=blob:none --sparse "$url" "$dest" </dev/null
    git -C "$dest" fetch --quiet --depth 1 origin "$commit" </dev/null
    git -C "$dest" checkout --quiet --detach "$commit" </dev/null
    git -C "$dest" sparse-checkout set 145.0.7632.218/arm64 </dev/null
  else
    git clone --quiet --depth 1 --no-checkout "$url" "$dest" </dev/null
    git -C "$dest" fetch --quiet --depth 1 origin "$commit" </dev/null
    git -C "$dest" checkout --quiet --detach "$commit" </dev/null
  fi
  local got
  got=$(git -C "$dest" rev-parse HEAD)
  [ "$got" = "$commit" ] || { echo "fetch.sh: $path is $got, not $commit" >&2; return 1; }
}

fail=0
running=0
while IFS=$'\t' read -r path commit url; do
  case "$path" in ''|\#*) continue ;; esac
  fetch_one "$path" "$commit" "$url" &
  running=$((running + 1))
  if [ "$running" -ge "$JOBS" ]; then
    wait || fail=1
    running=0
  fi
done < "$LOCK"
wait || fail=1
[ "$fail" = 0 ] || { echo "fetch.sh: a source checkout failed" >&2; exit 1; }

PYTHON=python3
for candidate in python3.13 python3.12 python3.11 python3; do
  if command -v "$candidate" >/dev/null && "$candidate" -c 'import sys; raise SystemExit(sys.version_info < (3, 10))'; then
    PYTHON=$candidate
    break
  fi
done
"$PYTHON" -B engine/art/patch.py "$SRC"
"$PYTHON" -B engine/prepare.py "$SRC" "$BUILD"
echo "fetched $SRC"
