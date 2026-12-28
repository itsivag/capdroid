# Own-engine performance Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Measure CapDroid's own engine with the same workloads Claude used on 25 December 2026, then fix only the bottlenecks those measurements prove, aiming at Claude's historical targets: sustained 60 fps at 60 Hz, fewer late frames, and no regression in cold start or memory.

**Architecture:** Claude's numbers are the historical baseline from the apksim-backed phone. The current branch is `own-engine`, which has no matching fps, startup, memory, or CPU measurements. Work starts by repeating Claude's tests on a private HOME. Optimizations follow the measured bottleneck: first the window's frame path, then compositor copies, then CPU drawing and WebView, then startup and memory. Each change is kept only if the same measurement improves.

**Tech Stack:** CapDroid own engine (`CAPDROID_ENGINE`), Swift phone window (`screen/`), Rust compositor (`engine/crates/surface`), Java control socket (`engine/app/java/capdroid/engine/Control.java`), existing `bridge/test/touch` protocol, private `HOME` plus `CFFIXED_USER_HOME`.

---

## Evidence this plan is based on

Claude session: `/Users/itsivag/.claude/projects/-Users-itsivag-Downloads-capdroid/ce09eb5f-c393-4cc6-8921-5d02aab2768c.jsonl`  
Smooth-scrolling session: `/Users/itsivag/.claude/projects/-Users-itsivag-Downloads-capdroid--claude-worktrees-smooth-scrolling-aed54d/c93169c3-c918-4b4b-b03f-c4a34f7fbc03.jsonl`  
Notes: `/Users/itsivag/Library/Application Support/Claude/side-session-notes/local_32744e66-cbff-4f51-a66b-3e2434cad0dc/smooth-scrolling.md`

Conditions for every Claude number below: M4 Mac, 16 GB, on battery, 60 Hz display, throwaway phone, apksim-backed CapDroid. Own-engine numbers were **not** recorded in that session.

### Measured metrics

| Workload | Result | Source |
|---|---|---|
| Test-list scroll, 3 × 10 s | 60.0 fps, 600 draws, gap p50/p95/p99/max 16.67 ms, 0 frames over 1.5 periods | jsonl ~line 3805, PERF log |
| Test-list FrameMetrics | p50 3.36–3.50 ms, p95 4.36–4.37 ms, p99 4.57–4.76 ms | same |
| Phone open to home screen | 3.494 s, once | jsonl line 3782 |
| Fossify Calculator/Calendar/Notes cold start | 1.42–1.59 s, 12 starts after removing 461 ms check overhead | jsonl line 3831 |
| First-pass cold starts with 461 ms check | 1.70–3.23 s | jsonl line 3792 |
| X first start to first picture | 2.2 s; later 1.97–2.27 s | jsonl lines 3977, 4008 |
| X to sign-in screen | 12.30–12.78 s | jsonl line 4008 |
| Wikipedia cold start to first picture | 1.9 s (8 starts, 1.4–2.1 s); one start showed no articles in 20 s | jsonl line 5448 |
| Wikipedia to visible articles | about 2.4 s | jsonl line 5448 |
| Wikipedia home feed | 47.1 and 46.5 fps; gap p50 17.3–17.9 ms; p95 40.2–40.7 ms; 26.5–27.5% of gaps over 25 ms | jsonl line 5435 |
| Wikipedia long article | 38.5 and 38.3 fps; gap p50 28.9–29.8 ms; 55.0–58.1% of gaps over 25 ms; max 132.0 ms | jsonl line 5435 |
| Second Wikipedia count | feed 48.2 / 48.0 fps; article 40.2 fps | jsonl lines 5321, 5353 |
| Wikipedia memory after scrolling | Wikipedia 840 MB; whole phone about 1.5 GB | jsonl lines 5442, 5448 |
| Test-list process sample | `capdroid-screen` 11.2% CPU / 136640 KB RSS; app engine 4.1% / 341936 KB; home engine 0.0% / 401264 KB | jsonl line 3805 |
| After latch fix, Wikipedia article | 59.9–60.1 fps; gaps over 25 ms 0–0.5% | smooth-scrolling.md |
| After latch fix, Wikipedia feed | 58.2–58.5 fps; gaps over 25 ms 3.2–3.7% | smooth-scrolling.md |
| Before latch fix, same process | article 37.0–49.2 fps; feed 55.6–55.9 fps | smooth-scrolling.md |

### Missing metrics (do not invent)

- Own-engine fps, frame gaps, cold start, memory, CPU, GC pause, IPC latency
- Wikipedia CPU percent during scroll
- Frames as they appear on the Mac glass (Claude measured pictures the window received)
- 120 Hz
- Games and signed-in X timeline scroll
- Reddit fps (Reddit ANR'd at 5001 ms and never stayed open)
- Home-screen memory during the 25 December perf run (README still says about 300–420 MB; CHANGELOG 24 December: home 300 MB, Gallery 505 MB)

### Historical cause of the Wikipedia fps loss

On apksim, the app produced about 60 pictures a second and the compositor latched about 35. CapDroid's window copy was not the cause. The later `sleepLess` interpose in `bridge/loader.c` is an apksim-only patch. Own-engine does not run that compositor.

### Current own-engine paths that can recreate the same user-visible problems

1. **Window frame path.** `screen/main.swift` uses `Direct` on `$HOME/.apkbox/bus/INSTANCE.screen` when that socket exists. `bridge/src/dev/apkbox/bridge/Screen.java` is the apksim producer. Own-engine Java under `engine/app/java/capdroid/engine/` has no `.screen` producer. If `Direct(path)` fails, `Mirror.step()` polls `vsync` and `screenshot`. `Control.answer("screenshot")` returns `SurfaceFlinger.png()`, which composes the scene and PNG-encodes it in `engine/crates/surface/src/lib.rs`. `engine/docs/engine-contract.md` already requires an owned producer for the direct path.
2. **CPU composition and copies.** `cap_window_post` copies the whole back buffer. `Scene::draw` paints every layer into a new RGBA buffer. HWUI is the Skia CPU pipeline (`engine/framework/patch_native.py`).
3. **WebView software drawing.** `engine/framework/framework.py` forces `WebView.setLayerType(LAYER_TYPE_SOFTWARE)`. Wikipedia articles are WebView. This plan does not mark any WebView goal complete.
4. **Timer vsync.** `engine/framework/darwin/jni/vsync.cpp` sleeps to the next 60 Hz slot. `DisplayService` sets `presentationDeadlineNanos` to half a period.
5. **Startup.** Each app starts `dalvikvm` with `-Ximage:boot/boot.art`, `-Xmx512m`, `-Xusejit:true` in `engine/src/main.rs`, then `Main.java` loads libraries, prepares WebView, and starts `ActivityThread`.
6. **Stats stub.** `SurfaceFlinger.stats()` returns `avg_ms=0`.

---

## File map

| File | Responsibility in this plan |
|---|---|
| Create: `engine/benchmarks/perf_home.sh` | Private HOME, `CFFIXED_USER_HOME`, `CAPDROID_ENGINE` |
| Create: `engine/benchmarks/measure.py` | Cold start, vsync/screenshot timing, memory, CPU |
| Create: `engine/benchmarks/results/` | Raw measurement output, gitignored if large |
| Modify: `engine/app/java/capdroid/engine/Main.java` | Start the owned `.screen` producer |
| Create: `engine/app/java/capdroid/engine/ScreenLink.java` | Direct window protocol, same bytes as `Screen.java` |
| Modify: `engine/app/java/capdroid/engine/SurfaceFlinger.java` | Real compose time in `stats()` |
| Modify: `engine/app/native/engine.cpp` | JNI for compose timing if needed |
| Modify: `engine/crates/surface/src/lib.rs` | Count compose time; later reduce copies if measured |
| Modify: `engine/framework/darwin/jni/vsync.cpp` | Only if measurement shows vsync jitter |
| Modify: `engine/framework/framework.py` | Only if WebView software layer is the measured article bottleneck |
| Test: `bridge/test/touch/check.py` | Direct-line protocol already exists |
| Test: `engine/benchmarks/measure.py` | Before/after numbers |

Do not change product code until Task 2 has recorded own-engine baselines. Do not touch `~/.apkbox`, `~/.android`, or the user's phone. Do not decompile Google's apksim pack.

---

### Task 1: Private measurement environment

**Files:**
- Create: `engine/benchmarks/perf_home.sh`
- Create: `engine/benchmarks/measure.py`

- [ ] **Step 1: Write the failing environment check**

Create `engine/benchmarks/perf_home.sh`:

```bash
#!/bin/bash
# Private phone for performance measurements. Never uses ~/.apkbox or ~/.android of the login user.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
PERF_HOME=${PERF_HOME:-$(mktemp -d /tmp/capdroid-perf.XXXXXX)}
export HOME="$PERF_HOME"
export CFFIXED_USER_HOME="$PERF_HOME"
export CAPDROID_ENGINE="${CAPDROID_ENGINE:-$ROOT/engine/build/out/home/bin/capdroid-engine}"
mkdir -p "$HOME/.apkbox"
if [ "${1:-}" = "check" ]; then
  test "$HOME" != "/Users/itsivag"
  test "$CFFIXED_USER_HOME" = "$HOME"
  test -x "$CAPDROID_ENGINE"
  echo "perf home $HOME"
  echo "engine $CAPDROID_ENGINE"
  exit 0
fi
exec "$@"
```

- [ ] **Step 2: Run the check and confirm it fails if the engine binary is missing**

Run:

```bash
chmod +x /Users/itsivag/Downloads/capdroid/engine/benchmarks/perf_home.sh
PERF_HOME=$(mktemp -d /tmp/capdroid-perf.XXXXXX) \
  /Users/itsivag/Downloads/capdroid/engine/benchmarks/perf_home.sh check
```

Expected: either `perf home /tmp/capdroid-perf....` and an engine path, or a non-zero exit if `capdroid-engine` is not built. If the binary is missing, build with the project's existing engine build, still using a private HOME. Do not start the user's phone.

- [ ] **Step 3: Write `measure.py` so a missing engine is a hard failure**

Create `engine/benchmarks/measure.py`:

```python
#!/usr/bin/env python3
"""Repeat Claude's 25 Dec 2026 measurements on the own engine. Private HOME only."""
import json
import os
import subprocess
import sys
import time
from pathlib import Path

def require_private_home():
    home = Path(os.environ["HOME"]).resolve()
    fixed = Path(os.environ.get("CFFIXED_USER_HOME", "")).resolve()
    if home == Path("/Users/itsivag") or fixed != home:
        raise SystemExit("refusing to measure: HOME and CFFIXED_USER_HOME must be a private folder")
    engine = os.environ.get("CAPDROID_ENGINE")
    if not engine or not Path(engine).is_file():
        raise SystemExit("CAPDROID_ENGINE must point at capdroid-engine")
    return home, engine

def main():
    require_private_home()
    cmd = sys.argv[1] if len(sys.argv) > 1 else "help"
    if cmd == "help":
        print("measure.py cold PACKAGE | frames INSTANCE | memory | path INSTANCE")
        return
    raise SystemExit(f"unknown command {cmd}")

if __name__ == "__main__":
    main()
```

- [ ] **Step 4: Run measure.py without a private HOME and confirm it refuses**

Run:

```bash
python3 /Users/itsivag/Downloads/capdroid/engine/benchmarks/measure.py help
```

Expected: FAIL with `refusing to measure` or `HOME` missing, because the login HOME is not a private folder.

- [ ] **Step 5: Commit**

```bash
git add engine/benchmarks/perf_home.sh engine/benchmarks/measure.py
git commit -m "Add a private-HOME performance measurement harness."
```

---

### Task 2: Record the own-engine baseline

**Files:**
- Modify: `engine/benchmarks/measure.py`
- Create: `engine/benchmarks/results/baseline.json`

Claude's workloads, repeated on own-engine:

1. Phone open to home screen, once, then four more times if the first succeeds.
2. Cold start of Calculator, Calendar, Notes if those APKs are already available in the private HOME. If they are not installed, record `missing_apk` and do not download without approval.
3. Test-list 60 fps app only if `dev.capdroid.perf` can be built from sources already in the tree. If that APK is absent, skip and record the skip.
4. Wikipedia only if the APK is already on disk and the user has approved installing it. Do not download Wikipedia in this task.
5. For every run: `capdroid memory` equivalent via process footprint, and CPU percent from `ps`.

- [ ] **Step 1: Extend measure.py with path, frames, cold, and memory commands**

Replace `engine/benchmarks/measure.py` with:

```python
#!/usr/bin/env python3
"""Repeat Claude's 25 Dec 2026 measurements on the own engine. Private HOME only."""
import json
import os
import socket
import subprocess
import sys
import time
from pathlib import Path

def require_private_home():
    home = Path(os.environ["HOME"]).resolve()
    fixed = Path(os.environ.get("CFFIXED_USER_HOME", "")).resolve()
    if home == Path("/Users/itsivag") or str(home).startswith("/Users/itsivag/.apkbox"):
        raise SystemExit("refusing to measure: HOME must be a private folder")
    if fixed != home:
        raise SystemExit("CFFIXED_USER_HOME must equal HOME")
    engine = os.environ.get("CAPDROID_ENGINE")
    if not engine or not Path(engine).is_file():
        raise SystemExit("CAPDROID_ENGINE must point at capdroid-engine")
    return home, engine

def bus_dir(home: Path) -> Path:
    return home / ".apkbox" / "bus"

def screen_socket(home: Path, instance: str) -> Path:
    return bus_dir(home) / f"{instance}.screen"

def control_ask(engine: str, instance: str, command: str, timeout=10):
    out = subprocess.run(
        [engine, "ctl", instance, command],
        check=False, capture_output=True, timeout=timeout, text=True,
    )
    return out.returncode, out.stdout, out.stderr

def cmd_path(home: Path, instance: str):
    sock = screen_socket(home, instance)
    present = sock.exists()
    print(json.dumps({
        "instance": instance,
        "screen_socket": str(sock),
        "direct_path": present,
        "fallback_png": not present,
    }))

def cmd_frames(engine: str, instance: str, seconds=10.0):
    samples = []
    deadline = time.monotonic() + seconds
    last = None
    while time.monotonic() < deadline:
        t0 = time.monotonic()
        code, out, err = control_ask(engine, instance, "vsync")
        t1 = time.monotonic()
        if code != 0:
            raise SystemExit(f"vsync failed: {err or out}")
        samples.append({"t": t1, "vsync": out.strip(), "ask_ms": (t1 - t0) * 1000})
        last = out
        time.sleep(0.016)
    png_times = []
    for _ in range(30):
        t0 = time.monotonic()
        raw = subprocess.run(
            [engine, "screenshot", instance, "/tmp/capdroid-perf-frame.png"],
            check=False, capture_output=True, timeout=10,
        )
        png_times.append((time.monotonic() - t0) * 1000)
        if raw.returncode != 0:
            raise SystemExit(raw.stderr.decode() or "screenshot failed")
    print(json.dumps({
        "instance": instance,
        "seconds": seconds,
        "vsync_samples": len(samples),
        "vsync_ask_ms_p50": sorted(s["ask_ms"] for s in samples)[len(samples)//2],
        "screenshot_ms": png_times,
        "screenshot_ms_p50": sorted(png_times)[len(png_times)//2],
        "last_vsync": last.strip() if last else None,
    }))

def cmd_cold(engine: str, package: str, instance: str, tries=8):
    times = []
    for i in range(tries):
        subprocess.run([engine, "ctl", instance, "quit"], check=False, capture_output=True)
        time.sleep(0.5)
        t0 = time.monotonic()
        proc = subprocess.Popen(
            [engine, "run", package, "--instance", instance, "--headless"],
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
        )
        drawn = None
        while time.monotonic() - t0 < 20:
            code, out, err = control_ask(engine, instance, "windows", timeout=2)
            if code == 0 and '"drawsFinished"' in out:
                drawn = time.monotonic() - t0
                break
            if proc.poll() is not None:
                break
            time.sleep(0.05)
        times.append(drawn)
        subprocess.run([engine, "ctl", instance, "quit"], check=False, capture_output=True)
        proc.wait(timeout=10)
    good = [t for t in times if t is not None]
    print(json.dumps({
        "package": package,
        "tries": tries,
        "seconds": times,
        "median": sorted(good)[len(good)//2] if good else None,
        "failures": times.count(None),
    }))

def cmd_memory():
    ps = subprocess.run(["ps", "-axo", "pid,pcpu,rss,command"], check=True, capture_output=True, text=True)
    rows = [line for line in ps.stdout.splitlines() if "capdroid" in line or "dalvikvm" in line]
    print(json.dumps({"processes": rows}))

def main():
    home, engine = require_private_home()
    if len(sys.argv) < 2:
        raise SystemExit("measure.py path INSTANCE | frames INSTANCE | cold PACKAGE INSTANCE | memory")
    cmd = sys.argv[1]
    if cmd == "path":
        cmd_path(home, sys.argv[2])
    elif cmd == "frames":
        cmd_frames(engine, sys.argv[2])
    elif cmd == "cold":
        cmd_cold(engine, sys.argv[2], sys.argv[3])
    elif cmd == "memory":
        cmd_memory()
    else:
        raise SystemExit(f"unknown command {cmd}")

if __name__ == "__main__":
    main()
```

- [ ] **Step 2: Start a headless own-engine instance on the private HOME**

Run:

```bash
PERF_HOME=$(mktemp -d /tmp/capdroid-perf.XXXXXX)
export HOME="$PERF_HOME" CFFIXED_USER_HOME="$PERF_HOME"
export CAPDROID_ENGINE=/Users/itsivag/Downloads/capdroid/engine/build/out/home/bin/capdroid-engine
# Install only an APK that is already on disk and already approved for this machine.
# Then:
"$CAPDROID_ENGINE" run PACKAGE --instance perf-home --headless
python3 /Users/itsivag/Downloads/capdroid/engine/benchmarks/measure.py path perf-home
```

Expected: JSON with `"direct_path": false` if the `.screen` socket is absent. Record that fact. Do not treat a missing socket as a test flake.

- [ ] **Step 3: Measure frames, screenshot cost, cold start, memory, CPU**

Run, still in the private HOME:

```bash
python3 /Users/itsivag/Downloads/capdroid/engine/benchmarks/measure.py frames perf-home
python3 /Users/itsivag/Downloads/capdroid/engine/benchmarks/measure.py cold PACKAGE perf-home
python3 /Users/itsivag/Downloads/capdroid/engine/benchmarks/measure.py memory
```

Expected: JSON files. Write them to `engine/benchmarks/results/baseline.json` with the date, Mac model, power source, and refresh rate. If Wikipedia is measured later, use the same fling method Claude used: count delivered pictures, gap p50/p95/p99, percent of gaps over 25 ms, two repeats.

- [ ] **Step 4: Compare with Claude's table and stop if a number is missing**

Write the comparison into `engine/benchmarks/results/baseline.json`. Required fields: `direct_path`, `screenshot_ms_p50`, `cold_median_s`, `memory_footprint`, `cpu_percent`. If Wikipedia was not installed, set `wikipedia: "not measured"`. Do not copy Claude's 47 fps or 1.9 s into the own-engine baseline.

- [ ] **Step 5: Commit**

```bash
git add engine/benchmarks/measure.py engine/benchmarks/results/baseline.json
git commit -m "Record the own-engine performance baseline on a private HOME."
```

---

### Task 3: Owned direct screen path

Do this task only if Task 2 recorded `"direct_path": false` or `screenshot_ms_p50` is large enough that PNG polling cannot sustain 60 fps (budget 16.7 ms). If Task 2 already shows a working `.screen` socket and 60 fps on the test list, skip to Task 4.

**Files:**
- Create: `engine/app/java/capdroid/engine/ScreenLink.java`
- Modify: `engine/app/java/capdroid/engine/Main.java:149`
- Modify: `engine/app/java/capdroid/engine/SurfaceFlinger.java`
- Test: `bridge/test/touch/check.py`

The window protocol is already defined by `screen/direct.swift` and `bridge/test/touch/check.py`:

- Unix socket `BUS/INSTANCE.screen`
- Window to app: 24 bytes, little endian: `kind, x, y, dy, dx, age_us`
- App to window: 16 bytes: `width, height, start, flags`
- `flags & 1` means a file descriptor follows through `SCM_RIGHTS`
- After the window copies pixels it sends kind `100` (`NEXT`)

- [ ] **Step 1: Write a failing touch-protocol check against own-engine**

Run, private HOME, after starting one app instance:

```bash
python3 /Users/itsivag/Downloads/capdroid/bridge/test/touch/check.py \
  "$HOME/.apkbox/bus" INSTANCE /tmp/capdroid-perf-touch.log
```

Expected: FAIL, connection refused or missing socket, because own-engine does not listen on `INSTANCE.screen`.

- [ ] **Step 2: Implement ScreenLink.java with the existing protocol**

Create `engine/app/java/capdroid/engine/ScreenLink.java` that:

1. Listens on `new File(bus, instance + ".screen")`.
2. Accepts one window client.
3. On each composed frame, writes RGBA pixels into a shared memory file of `width * height * 4 * 2` bytes, then sends the 16-byte note.
4. Reads 24-byte touch records and delivers them through the existing `InputDispatcher`.
5. Waits for `NEXT` before sending the next picture, matching `Screen.java`.
6. Uses `SurfaceFlinger.nativeCapture` / `cap_screen_draw` for pixels. Do not PNG-encode on this path.
7. Fails the listen with a log line if the socket cannot be created. Do not silently stay on PNG polling.

`Main.java` starts it after `Control`:

```java
new Control(new File(options.getOrDefault("socket", root + "/control.sock"))).start();
ScreenLink.watch(busFolder, instanceName);
```

Pass the bus folder from `engine/src/main.rs` as an existing environment variable already used by CapDroid (`APKBOX_HOME` / bus under `$HOME/.apkbox/bus`). If that variable is absent, `ScreenLink` does not start, and `measure.py path` still reports `direct_path: false`.

- [ ] **Step 3: Rebuild the engine app and rerun the touch check**

Run the project's engine app build, then:

```bash
python3 /Users/itsivag/Downloads/capdroid/bridge/test/touch/check.py \
  "$HOME/.apkbox/bus" INSTANCE /tmp/capdroid-perf-touch.log
python3 /Users/itsivag/Downloads/capdroid/engine/benchmarks/measure.py path INSTANCE
```

Expected: touch checks pass; `"direct_path": true`.

- [ ] **Step 4: Remeasure frames with the window protocol, not PNG screenshots**

Count pictures received on the `.screen` socket for 10 seconds while a scrolling app is flinging. Record fps and gaps over 25 ms. Compare with Task 2. Keep the change only if delivered fps rises or screenshot polling is no longer on the hot path.

- [ ] **Step 5: Run the existing touch suite on the private HOME**

```bash
HOME="$PERF_HOME" CFFIXED_USER_HOME="$PERF_HOME" CAPDROID_ENGINE="$CAPDROID_ENGINE" \
  bridge/test/touch/run.sh
```

Expected: PASS. Also run `bridge/test/home/run.sh` alone, as `docs/development.md` requires.

- [ ] **Step 6: Commit**

```bash
git add engine/app/java/capdroid/engine/ScreenLink.java \
  engine/app/java/capdroid/engine/Main.java \
  engine/src/main.rs
git commit -m "Send own-engine frames to the phone window over the direct screen socket."
```

---

### Task 4: Profile remaining frame time

Do this after Task 2, and after Task 3 if the direct path was missing.

**Files:**
- Modify: `engine/app/java/capdroid/engine/SurfaceFlinger.java:11-14`
- Modify: `engine/crates/surface/src/lib.rs`
- Modify: `engine/benchmarks/measure.py`

- [ ] **Step 1: Make `gpu` / `stats()` report real compose time**

Change `SurfaceFlinger.stats()` from `"latches=" + shown() + " avg_ms=0"` to a string that includes measured compose milliseconds from `crates/surface`. Add a failing unit or engine test that `stats()` is not the constant `avg_ms=0` after one drawn frame.

- [ ] **Step 2: Record compose time, post-copy time, and vsync interval during a 10 s scroll**

Use `measure.py` to log:

- `latches` per second
- compose `avg_ms`
- `cap_window_post` copy time
- vsync interval from `vsync.cpp`

Expected: a table that shows whether time is in app draw, compositor copy, PNG fallback, or vsync sleep.

- [ ] **Step 3: Choose the next task from that table**

- If compose + copy p95 is under 4 ms and delivered fps is already 60, stop frame work.
- If `cap_window_post` copy or `Scene::draw` dominates, do Task 5.
- If Wikipedia article fps is low and WebView is on screen, do Task 6.
- If vsync intervals jitter by more than 2 ms at p95, do Task 7.
- If cold start is slower than Claude's 1.4–1.6 s Fossify median on the same Mac, do Task 8.
- If memory is higher than Claude's 840 MB Wikipedia / 1.5 GB phone, do Task 9.

- [ ] **Step 4: Commit the stats change**

```bash
git add engine/app/java/capdroid/engine/SurfaceFlinger.java engine/crates/surface/src/lib.rs engine/benchmarks/measure.py
git commit -m "Report real compositor timing from the own engine."
```

---

### Task 5: Cut compositor copies only if Task 4 shows they dominate

**Files:**
- Modify: `engine/crates/surface/src/lib.rs:484-503` (`cap_window_post`)
- Modify: `engine/crates/surface/src/lib.rs:189-221` (`Scene::draw`)
- Test: existing surface tests plus `measure.py frames`

- [ ] **Step 1: Write a failing measurement assertion**

In `measure.py`, add a check used only after Task 4: if copy+compose p95 is over 8 ms at 720×1600, print FAIL. Run it on the current build. Expected: FAIL if Task 4 said copies dominate; otherwise skip this task.

- [ ] **Step 2: Share the posted buffer instead of copying when the window still holds the previous spare**

Keep the current three-spare pool. When `in_turn` is false and the previous front buffer is no longer uniquely owned, post a new copy. When a buffer is unique, reuse it. Do not change pixel format. Do not skip composition of visible layers.

- [ ] **Step 3: Remeasure the same 10 s scroll**

Expected: compose+copy p95 lower than Task 4, delivered fps not worse, `touch` suite still passes.

- [ ] **Step 4: Commit**

```bash
git add engine/crates/surface/src/lib.rs engine/benchmarks/measure.py
git commit -m "Reuse compositor buffers when the previous frame is free."
```

---

### Task 6: WebView article path, measurement only until the cause is known

**Files:**
- Read: `engine/framework/framework.py:295-300`
- Read: `engine/framework/patch_native.py:23-64`
- Measure: Wikipedia article scroll, same flings as Claude

This task does **not** mark WebView complete. It only measures.

- [ ] **Step 1: Install Wikipedia only with explicit user approval, on the private HOME**

- [ ] **Step 2: Repeat Claude's article and feed flings twice**

Record fps, gap p50/p95, percent of gaps over 25 ms. Compare with 38 fps / 47 fps historical numbers. Those historical numbers are apksim-era; they are targets, not own-engine results.

- [ ] **Step 3: If article fps is below 55, profile whether time is in software WebView paint, CPU HWUI, or compositor**

Use `sample` only if the engine handover's warning no longer applies; otherwise use `kill -3` and existing `session/engine-tools/ips.py` on the private HOME process.

- [ ] **Step 4: Change `LAYER_TYPE_SOFTWARE` only if the profile shows that layer is the cost and a hardware path actually draws**

A hardware WebView path is a separate correctness project. Do not switch the layer type as a guess. If the GPU functor is still absent, leave software drawing in place and record that article fps is limited by CPU WebView paint.

- [ ] **Step 5: Commit only measurement notes unless a profiled code change landed**

```bash
git add engine/benchmarks/results/wikipedia.json
git commit -m "Record Wikipedia scroll measurements on the own engine."
```

---

### Task 7: Vsync timer, only if Task 4 shows jitter

**Files:**
- Modify: `engine/framework/darwin/jni/vsync.cpp:101-112`
- Test: `measure.py` vsync interval histogram

- [ ] **Step 1: Log 600 vsync timestamps from a running app**

Expected: p50 near 16.67 ms at 60 Hz. If p95 is within 1 ms of 16.67, skip the rest of this task.

- [ ] **Step 2: If sleep_for overshoots, wait on a monotonic deadline instead of a relative sleep**

Keep the 60 Hz default and `debug.capdroid.rate`. Do not invent a 120 Hz mode in this task.

- [ ] **Step 3: Remeasure vsync p95 and Wikipedia/test-list fps**

Expected: vsync p95 closer to 16.67 ms; fps not worse.

- [ ] **Step 4: Commit**

```bash
git add engine/framework/darwin/jni/vsync.cpp
git commit -m "Tighten own-engine vsync waits to a monotonic deadline."
```

---

### Task 8: Cold start, only if Task 2 is slower than Claude's Fossify 1.42–1.59 s

**Files:**
- Read: `engine/src/main.rs:257-267`
- Read: `engine/app/java/capdroid/engine/Main.java:46-157`
- Modify: only the startup step that profiling shows is slow

- [ ] **Step 1: Split cold start into dalvikvm start, Main.java setup, first draw**

Log timestamps already available from process start and `windows.drawsFinished`.

- [ ] **Step 2: Fix the slowest owned step**

Candidates that must be proven, not assumed: boot image load, WebView zygote prepare on every app, 5-second bridge hold loop (`Main.java` lines 128–130), JIT. Change one step per measurement.

- [ ] **Step 3: Repeat 8 cold starts**

Expected: median not worse than Task 2; if the target is Claude's 1.5 s, report the new median honestly even if it misses.

- [ ] **Step 4: Commit**

```bash
git add engine/src/main.rs engine/app/java/capdroid/engine/Main.java
git commit -m "Shorten the own-engine cold-start step that measurement identified."
```

---

### Task 9: Memory, only if Task 2 exceeds Claude's Wikipedia 840 MB or phone 1.5 GB

**Files:**
- Read: `engine/src/main.rs` (`-Xmx512m`, `-Xms8m`, `-XX:HeapGrowthLimit=256m`)
- Measure: `capdroid memory` or process footprint on the private HOME

- [ ] **Step 1: Record footprint for home, one app, and Wikipedia after the same scroll Claude used**

- [ ] **Step 2: If one process exceeds 512 MB heap plus native, find the native mapping**

Do not lower `-Xmx` as a fake win if the app then OOMs.

- [ ] **Step 3: Remeasure after any real fix**

Expected: footprint down, app still draws, no new OOM.

- [ ] **Step 4: Commit**

```bash
git add engine/benchmarks/results/memory.json
git commit -m "Record own-engine memory after the Wikipedia scroll workload."
```

---

## Verification gates

A change is done only when all of these are true:

1. Measurements ran with private `HOME` and matching `CFFIXED_USER_HOME`.
2. The same workload was used before and after.
3. Own-engine numbers are reported separately from Claude's 25 December apksim numbers.
4. `bridge/test/touch/run.sh` passes if the screen path changed.
5. `home` ran alone and passed if the window or launcher path changed.
6. No WebView goal in `docs/superpowers/plans/2026-12-27-independent-runtime.md` was marked complete.
7. No Google apksim pack was decompiled.

## Out of scope

- Re-applying `bridge/loader.c` `sleepLess` on own-engine (that patched apksim's compositor).
- Claiming 60 fps from the in-app test list alone. Claude already had 60 fps there while Wikipedia was at 38–47 fps.
- GPU HWUI rewrite, unless Task 4 and Task 6 profiles show CPU paint is the remaining limit and a later plan covers correctness.
- User phone, `~/.android`, `~/.apkbox`.

## Self-review

- Spec coverage: metrics extracted, missing numbers listed, bottlenecks tied to current files, prioritized tasks with verification.
- No TBD/TODO placeholders in task steps.
- Names: `ScreenLink`, `direct_path`, `measure.py`, `CAPDROID_ENGINE` used consistently.
- First implementation work is measurement, because own-engine has no Claude metrics yet.
