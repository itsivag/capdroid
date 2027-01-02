"""The engine a bridge test starts, and the sandbox folder that test owns."""
import os
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def engine():
    named = os.environ.get("CAPDROID_ENGINE")
    path = Path(named) if named else ROOT / "engine/build/out/home/bin/capdroid-engine"
    if not path.is_file() or not os.access(path, os.X_OK):
        raise SystemExit(f"capdroid-engine is missing: {path}\nBuild it with engine/build.sh, or set CAPDROID_ENGINE.")
    return str(path)


def runs():
    root = os.environ.get("DROIDSIM_ROOT")
    if not root:
        raise SystemExit("DROIDSIM_ROOT is not set; source bridge/test/engine.sh from the test's run.sh")
    return Path(root) / "run"
