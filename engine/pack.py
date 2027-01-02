#!/usr/bin/env python3
"""Copy the finished engine to a folder that needs nothing from the build: pack.py FOLDER [FINAL PLACE]

The boot image names the place of its jars, and Android's runtime does not use it anywhere else. So it is made for the
place where the folder ends up, for example /Applications/CapDroid.app/Contents/Resources/engine."""
import importlib.util
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
BUILD = Path(os.environ.get("CAPDROID_ENGINE_BUILD", HERE / "build"))
HOME = BUILD / "out/home"


def build_layout():
    spec = importlib.util.spec_from_file_location("app_build", HERE / "app/build.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def main():
    to = Path(sys.argv[1]).absolute()
    place = Path(sys.argv[2] if len(sys.argv) > 2 else to)
    if to.exists():
        raise SystemExit(f"pack.py: {to} is there already")
    build = build_layout()
    for name in build.WEBVIEW:
        if not (HOME / "webview" / name).is_file():
            raise SystemExit(f"pack.py: {HOME / 'webview' / name} is missing; run app/build.py again")
    shutil.copytree(HOME, to, ignore=lambda folder, names: ["boot"] if Path(folder) == HOME else [])
    build.system_libraries(to / "system/lib64")
    for library in (BUILD / "out").glob("*.so"):    # dalvikvm looks for them next to itself
        if "arttest" not in library.name and "tiagent" not in library.name:
            shutil.copy(library, to / "bin" / library.name)
    (to / "boot/arm64").mkdir(parents=True)
    names = [f"framework/{name}.jar" for name in build.BOOT]
    with tempfile.TemporaryDirectory() as work:
        env = {**os.environ, "ANDROID_ROOT": str(to / "system"), "ANDROID_DATA": work, "ANDROID_ART_ROOT": str(to / "art"),
               "ANDROID_I18N_ROOT": str(to / "i18n"), "ANDROID_TZDATA_ROOT": str(to / "tzdata"), "ANDROID_LOG_TAGS": "*:w", "TMPDIR": work}
        subprocess.run([to / "bin/dex2oat", "--runtime-arg", "-Xms64m", "--runtime-arg", "-Xmx2g", *(f"--dex-file={to / n}" for n in names),
                        *(f"--dex-location={place / n}" for n in names), f"--image={to}/boot/arm64/boot.art", f"--oat-file={to}/boot/arm64/boot.oat",
                        "--base=0x7070000000", "--instruction-set=arm64", f"--android-root={to / 'system'}", "--compiler-filter=speed",
                        "--generate-build-id", "--no-watch-dog", "--instruction-set-variant=cortex-a76", f"-j{os.environ.get('JOBS', 6)}"], env=env, check=True)
        build.finish_image(to, place, env)
    print(f"packed {to}")


main()
