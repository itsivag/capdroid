#!/usr/bin/env python3
"""Compares two engines: compare.py ENGINE OTHER [ROUNDS] -- start|scroll|touch|screenshot|idle [...]

Runs run.sh with one and the other in turn, as a Mac does not run equally fast all the time, and prints for every number the median of
all rounds and, in brackets, the least and the most. A difference within the brackets is none. ENGINE is a capdroid-engine, and a comma and
the bridge.dylib that belongs to it if that is not this folder's."""
import json, os, statistics, subprocess, sys
from pathlib import Path

HERE = Path(__file__).resolve().parent


def numbers(value, name=""):
    if isinstance(value, dict):
        for key, each in value.items():
            yield from numbers(each, f"{name} {key}".strip())
    elif isinstance(value, list):
        seen = {}
        for i, each in enumerate(value):
            how = each.get("how", i) if isinstance(each, dict) else i
            seen[how] = seen.get(how, 0) + 1
            yield from numbers(each, f"{name} {how}{seen[how] if seen[how] > 1 else ''}")
    elif isinstance(value, (int, float)):
        yield name, value


split = sys.argv.index("--")
engines, rounds = sys.argv[1:3], int(sys.argv[3]) if split > 3 else 3
other = subprocess.run(["pgrep", "-fl", r"test/.*run\.sh|dex2oat|rustc"], capture_output=True, text=True).stdout.strip()
if other:
    print(f"also running, which can spoil the numbers:\n{other}", file=sys.stderr)
found = [{}, {}]
for n in range(rounds):
    for which in (0, 1) if n % 2 == 0 else (1, 0):
        engine, _, bridge = engines[which].partition(",")
        more = {"CAPDROID_ENGINE": engine, **({"BRIDGE": bridge} if bridge else {})}
        done = subprocess.run([str(HERE / "run.sh"), *sys.argv[split + 1:]], env={**os.environ, **more}, capture_output=True, text=True)
        if done.returncode:
            sys.exit(done.stdout + done.stderr)
        sys.stderr.write(done.stderr)
        for name, value in numbers(json.loads(done.stdout.splitlines()[-1])):
            found[which].setdefault(name, []).append(value)
text = lambda v: f"{round(statistics.median(v), 2)} [{min(v)}–{max(v)}]" if v else "-"
for name in dict.fromkeys([*found[0], *found[1]]):
    print(f"{name:42} {text(found[0].get(name, [])):28} {text(found[1].get(name, []))}")
