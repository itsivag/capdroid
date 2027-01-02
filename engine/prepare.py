#!/usr/bin/env python3
"""Puts the runtime data the engine reads beside the sources: ICU, time zones, and ART's public libraries.

WebView is fetched by engine/app/webview.py when app/build.py packs the engine.

    prepare.py SOURCE BUILD

BUILD/run is what app/build.py links into OUT/home. The ICU data file is built from AOSP's ICU sources
on this Mac, because the tree only ships a stub."""
import os, shutil, subprocess, sys
from pathlib import Path

SRC, BUILD = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve()
RUN = BUILD / "run"
ICU_SRC = SRC / "external/icu/icu4c/source"
ICU_BUILD = BUILD / "icu-host"
DATA = "icudt78l.dat"


def run(*command, cwd=None):
    done = subprocess.run([str(c) for c in command], cwd=cwd, capture_output=True, text=True)
    if done.returncode:
        raise SystemExit(f"prepare.py: {Path(str(command[0])).name} failed:\n" + (done.stdout + done.stderr)[-4000:])
    return done.stdout


def icu_data():
    dest = RUN / "i18n/etc/icu" / DATA
    if dest.is_file() and dest.stat().st_size > 1_000_000:
        return dest
    if not (ICU_SRC / "runConfigureICU").is_file():
        raise SystemExit(f"prepare.py: ICU sources are missing at {ICU_SRC}")
    ICU_BUILD.mkdir(parents=True, exist_ok=True)
    if not (ICU_BUILD / "Makefile").is_file():
        run(ICU_SRC / "runConfigureICU", "MacOSX", "--disable-samples", "--disable-tests", "--disable-extras", "--disable-icuio",
            cwd=ICU_BUILD)
    jobs = os.environ.get("JOBS", "4")
    run("make", f"-j{jobs}", cwd=ICU_BUILD)
    made = ICU_BUILD / "data/out/tmp" / DATA
    if not made.is_file():
        found = list(ICU_BUILD.rglob(DATA))
        if not found:
            raise SystemExit(f"prepare.py: the host ICU build did not produce {DATA}")
        made = found[0]
    dest.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy(made, dest)
    return dest


def timezones():
    # Android 17's ICU looks for format version 10. This tree publishes the current files beside versioned/8 and 9.
    tz = SRC / "system/timezone/output_data"
    top = RUN / "tzdata/etc/tz"
    versioned = top / "versioned/10"
    (versioned / "icu").mkdir(parents=True, exist_ok=True)
    for name in ("tzdata", "tz_version"):
        source = tz / ("iana" if name == "tzdata" else "version") / name
        shutil.copy(source, top / name)
        shutil.copy(source, versioned / name)
    for name in ("tzlookup.xml", "telephonylookup.xml"):
        shutil.copy(tz / "android" / name, versioned / name)
    for item in (tz / "icu_overlay").glob("*.res"):
        shutil.copy(item, versioned / "icu" / item.name)


def public_libraries():
    dest = RUN / "art/etc/public.libraries.txt"
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_text("libc.so\nlibc++.so\nlibdl.so\nlibm.so\nlibnativehelper.so\n")


def main():
    public_libraries()
    timezones()
    icu_data()
    print(f"prepared {RUN}")


if __name__ == "__main__":
    main()
