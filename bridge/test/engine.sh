# Shared by the bridge tests. Resolves CapDroid's engine and keeps their sandboxes out of ~/.apksim.
# Source this after B is the test's temporary folder.
_capdroid_test_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
if [ -z "${CAPDROID_ENGINE:-}" ]; then
  CAPDROID_ENGINE="$_capdroid_test_root/engine/build/out/home/bin/capdroid-engine"
fi
if [ ! -x "$CAPDROID_ENGINE" ]; then
  echo "capdroid-engine is missing: $CAPDROID_ENGINE" >&2
  echo "Build it with engine/build.sh, or set CAPDROID_ENGINE." >&2
  exit 1
fi
export CAPDROID_ENGINE
# A test that has already made its folder keeps the sandboxes there. Others set DROIDSIM_ROOT themselves.
if [ -z "${DROIDSIM_ROOT:-}" ] && [ -n "${B:-}" ]; then
  export DROIDSIM_ROOT="$B/runs"
fi
if [ -n "${DROIDSIM_ROOT:-}" ]; then
  mkdir -p "$DROIDSIM_ROOT/run"
fi
unset ANDROID_CLI_APKSIM || true
