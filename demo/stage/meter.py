#!/usr/bin/env python3
"""Live memory of the demo phones: meter.py 2 3 4 5. The figures are those of `capdroid --phone N memory`."""
import re, subprocess, sys, time
from concurrent.futures import ThreadPoolExecutor
TOOL = "/Applications/CapDroid.app/Contents/Resources/capdroid"
def total(n):
    out = subprocess.run([TOOL, "--phone", n, "memory"], capture_output=True, text=True).stdout
    found = re.search(r"(\d+) MB  Together", out)
    return int(found[1]) if found else None
once = "--once" in sys.argv; phones = [a for a in sys.argv[1:] if a.isdigit()]
with ThreadPoolExecutor(9) as pool:
    while True:
        sizes = list(pool.map(total, phones)); known = [s for s in sizes if s]
        rows = ["\033[1mcapdroid memory\033[0m", ""] + [f"Phone {n}   " + (f"{s:>5,} MB" if s else "      ·  ") for n, s in zip(phones, sizes)]
        rows += ["─" * 18, f"\033[1;32mTogether  {sum(known):>5,} MB\033[0m"]
        print(("" if once else "\033[H") + "\n".join(r + "\033[K" for r in rows) + ("" if once else "\033[J"), flush=True)
        if once: break
        time.sleep(0.5)
