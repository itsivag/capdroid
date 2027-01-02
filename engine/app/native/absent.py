#!/usr/bin/env python3
"""Writes absent.inc: the native methods of these classes of Android, all of which do nothing and answer 0 (absent.cpp).

    absent.py JAR:JAR LIST        LIST: lines of "class method method…", the ones that no library has"""
import re, subprocess, sys
from pathlib import Path

# Tracing, statistics of the kernel, and other things that this phone does not have, as phones may
CLASSES = r"""com\.android\.internal\.os\.(DebugStore|KernelCpu\S*|KernelSingle\S*|KernelAllocationStats)
com\.android\.internal\.dev\.perfetto\.sdk\.\S+
com\.android\.internal\.protolog\.ProtoLogNative
com\.android\.internal\.content\.(om\.OverlayConfig|F2fsUtils)
com\.android\.internal\.security\.VerityUtils
android\.tracing\.perfetto\.\S+
android\.window\.WindowInfosListener
android\.view\.(TunnelModeEnabledListener|SurfaceControlHdrLayerInfoListener|SurfaceControlActivePictureListener|CompositionSamplingListener|MotionPredictor)
android\.os\.(GraphicsEnvironment|SELinux|VintfObject|VintfRuntimeInfo|UEventObserver|PerformanceHintManager|HidlSupport)
android\.os\.storage\.StorageManager
android\.os\.incremental\.IncrementalManager
android\.graphics\.GraphicsStatsService
android\.hardware\.OverlayProperties
android\.net\.NetworkUtils
android\.hardware\.SystemSensorManager(\$BaseEventQueue)?
android\.util\.StatsLog""".split("\n")


def main():
    jar, listing = sys.argv[1:]
    lines = []
    for line in Path(listing).read_text().splitlines():
        name, _, *methods = line.split()
        if not any(re.fullmatch(c, name) for c in CLASSES):
            continue
        said = subprocess.run(["javap", "-p", "-s", "-cp", jar, name], capture_output=True, text=True, check=True).stdout.splitlines()
        for at, text in enumerate(said):
            if (found := re.search(r"\bnative\b.*?([\w$]+)\(", text)) and found[1] in methods:
                lines.append(f'{{"{name.replace(".", "/")}", "{found[1]}", "{said[at + 1].split()[1]}"}},\n')
    (Path(__file__).parent / "absent.inc").write_text("// Written by absent.py\n" + "".join(sorted(lines)))
    print(len(lines), "methods")


main()
