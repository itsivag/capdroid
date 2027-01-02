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
LOCAL = ["gboard"]  # may be in a build for this Mac alone, and is not ours to give away
sys.path.insert(0, str(HERE))
import notices  # noqa: E402


def build_layout():
    spec = importlib.util.spec_from_file_location("app_build", HERE / "app/build.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def anonymous(program):
    """Takes the folders of the Mac that built it out of a program or library: what only a debugger reads, and in the names of source files, where the
    new name is as long as the old one."""
    subprocess.run(["strip", "-S", program], check=True, stderr=subprocess.DEVNULL)     # it warns about the signature, which is made anew
    data = program.read_bytes()
    for folder, name in ((BUILD.resolve(), b"/engine"), (Path.home(), b"/home")):
        old = bytes(folder)
        data = data.replace(old, name.ljust(len(old), b"/"))
    program.write_bytes(data)
    subprocess.run(["codesign", "--force", "--sign", "-", program], check=True, capture_output=True)


def without_32_bit(apk):
    """WebView brings a library for 32-bit phones, a third of its size, which no Mac with Apple silicon can run."""
    tools = Path(os.environ.get("ANDROID_HOME", Path.home() / "Library/Android/sdk")) / "build-tools/36.0.0"
    with tempfile.TemporaryDirectory() as work:
        small, aligned = Path(work) / "small.apk", Path(work) / "aligned.apk"
        shutil.copy(apk, small)
        subprocess.run(["zip", "-q", "-d", small, "lib/armeabi-v7a/*"], check=True)
        subprocess.run([tools / "zipalign", "-P", "16", "4", small, aligned], check=True)
        subprocess.run([tools / "apksigner", "sign", "--v4-signing-enabled", "false", "--ks", HERE.parent / "launcher/debug.keystore", "--ks-pass", "pass:android",
                        "--out", apk, aligned], check=True)


def main():
    to = Path(sys.argv[1]).absolute()
    place = Path(sys.argv[2] if len(sys.argv) > 2 else to)
    if to.exists():
        raise SystemExit(f"pack.py: {to} is there already")
    build = build_layout()
    for name in build.WEBVIEW:
        if not (HOME / "webview" / name).is_file():
            raise SystemExit(f"pack.py: {HOME / 'webview' / name} is missing; run app/build.py again")
    shutil.copytree(HOME, to, ignore=lambda folder, names: ["boot", *LOCAL] if Path(folder) == HOME else [])
    notices.write(to / "NOTICES", BUILD / "src")
    build.system_libraries(to / "system/lib64")
    for library in (BUILD / "out").glob("*.so"):    # dalvikvm looks for them next to itself
        if "arttest" not in library.name and "tiagent" not in library.name:
            shutil.copy(library, to / "bin" / library.name)
    for name in ("libjdwp", "libnpt", "libdt_socket"):      # for debuggers, see bridge/debugger.py
        shutil.copy(BUILD / f"out/{name}.dylib", to / "bin")
    for program in [*(to / "bin").iterdir(), *(to / "lib").iterdir()]:
        anonymous(program)
    without_32_bit(to / "webview/webview.apk")
    shutil.rmtree(to / "system/framework")      # a link in the build too
    (to / "system/framework").symlink_to("../framework")
    (to / "boot/arm64").mkdir(parents=True)
    names = [f"framework/{name}.jar" for name in build.BOOT]
    with tempfile.TemporaryDirectory() as work:
        env = {**os.environ, "ANDROID_ROOT": str(to / "system"), "ANDROID_DATA": work, "ANDROID_ART_ROOT": str(to / "art"),
               "ANDROID_I18N_ROOT": str(to / "i18n"), "ANDROID_TZDATA_ROOT": str(to / "tzdata"), "ANDROID_LOG_TAGS": "*:w", "TMPDIR": work}
        subprocess.run([to / "bin/dex2oat", "--runtime-arg", "-Xms64m", "--runtime-arg", "-Xmx2g", *(f"--dex-file={to / n}" for n in names),
                        *(f"--dex-location={place / n}" for n in names), f"--image={to}/boot/arm64/boot.art", f"--oat-file={to}/boot/arm64/boot.oat",
                        "--base=0x7070000000", "--instruction-set=arm64", f"--android-root={to / 'system'}", "--compiler-filter=speed",
                        "--generate-build-id", "--avoid-storing-invocation", "--no-watch-dog", "--instruction-set-variant=cortex-a76", f"-j{os.environ.get('JOBS', 6)}"], env=env, check=True)
        build.finish_image(to, place, env)
    print(f"packed {to}")


main()
