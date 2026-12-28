# CapDroid Independent Runtime Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship a self-contained, Apple Silicon-native CapDroid that runs Android APKs without Google's Android CLI, apksim binaries, runtime files, proprietary framework extensions, or downloads at runtime.

**Architecture:** Preserve the existing phone UI, ADB server, launcher and multi-app orchestration while replacing their engine boundary. Port pinned, publicly licensed AOSP ART and Android framework/native components to Darwin and own the process engine, service implementations, platform adaptation and ELF loading in Rust. Evaluate a Rust-native DEX execution engine independently against AOSP ART; replace ART components only when correctness, compatibility and performance are demonstrated.

**Tech Stack:** Rust/Cargo (Apple Silicon), AOSP ART (C++/AArch64 assembly), Clang/CMake or a reproducible generated native build, AOSP libcore/framework, JNI/JVMTI, Swift/AppKit/Metal/IOSurface, existing Python launcher and Java bridge, SDK tooling only for build/test inputs, not runtime.

---

## Recovery checkpoint (December 27, 2026)

The interrupted session's source-only checkpoint has been restored into the
CapDroid working tree (`engine/`, `bridge/test/engine/`, `capdroid`, and
`.gitignore`). Existing untracked video assets were not touched. Nothing
was committed, pushed, installed, or enabled by default.

Fresh verification in the actual workspace:

- Rust native CLI: 2 tests passed; release executable is Mach-O arm64.
- Python backend dispatch: 7 tests passed; metadata audit: 5 tests passed.
- DEX lab: 4 tests passed, including a real D8-generated Java fixture executed
  by the original bounded Rust integer interpreter.
- ART leaf: 31 candidate upstream tests passed in each of the static and dynamic
  configurations (62 executions). The resulting leaf dylib is native arm64.
  It is not libart or a complete DEX loader/VM.
- Native `doctor` and `raw -- version` report `capdroid-engine 0.1.0`.
- The full-runtime syntax probe deliberately remains failing: generated
  `com_android_art_flags.h` / `com_android_art_rw_flags.h` are missing and
  the mark-compact GC depends on Linux userfaultfd. Four translation units
  cleared syntax checks only. Remote AOSP access again failed DNS resolution.

**Next action:** obtain authenticated, release-compatible public AOSP source
and generation tools/inputs for aconfig and native libcore flags; then build
the full ART base and DEX libraries. Follow the dependency DAG in
`engine/art/README.md`. Do not bypass the flag generation or GC adaptation
with fabricated headers or stubs. REA provider installation remains blocked
by network access; no REA decompilation has been completed. Native APK/phone
operations remain intentionally gated. Preserve legacy behavior until the
independent runtime passes the planned gates.

## ART checkpoint 2 (December 27, 2026, after recovery)

- Added `engine/art/verify-darwin-ziparchive.sh`: all regular upstream ZIP
  sources successfully built natively, with 77 upstream tests passing (one
  huge-file test intentionally skipped). The dynamically linked client
  extracts real D8-generated DEX entries and rejects a truncated archive.
- Added `engine/art/verify-darwin-dexfile.sh` and its build driver: 55 upstream
  or upstream-generated translation units compiled. A separate native client
  invokes actual ART DEX-file loading + structural verification on raw DEX and
  compressed/stored multidex ZIP, and rejects two deliberately invalid files.
- Local build outputs and rerunnable fixtures are retained under
  `engine/target/art-checkpoint/` (git ignored). No Google runtime binary is
  a build or link dependency. The local source pins still require remote
  authenticity validation.
- Task 2 now has a genuine source-based archive/DEX file checkpoint; full
  libartbase flags, JNI, boot classpath, runtime GC and Darwin signal/assembly
  port are still open. The ART runtime and APK success gates are **not** met.
- AOSP access still fails DNS resolution; the next dependency is authentic,
  release-matched aconfig/libcore generator inputs. No guessed flag stubs.
  See `engine/art/README.md` for commands, coverage and limitations.

## Active goal checkpoint 3 (December 27, 2026)

The user has made the full independent runtime, CapDroid integration and all
app/security/regression test gates the ongoing goal. The current source-based
DEX component is not completion of that goal.

- 100 unchanged upstream DEX tests from ten runtime-independent units passed
  (three CommonArtTest units remain out of scope until runtime/test
  infrastructure exists).
- Actual Darwin bug found and fixed: ART assumed 4 KiB pages on non-Linux
  hosts; this Mac has 16 KiB pages. A hash-checked patch applied in a temporary
  VFS overlay now uses sysconf on Darwin. Real anonymous and file-backed
  mappings passed, along with the 100 DEX tests and DEX smoke checks.
- An actual low-4-GiB prerequisite probe returns exit 3. Default Mach-O
  __PAGEZERO spans the entire low 4 GiB range, and ART rejects an mmap
  that lands above the requested low address. The existing 32-bit absolute
  reference representation is therefore a runtime architectural blocker.
  An exploratory reduced-pagezero test process was killed and is not a
  viable demonstrated solution. Do not bypass platform protections.
- Next runtime work: authenticate/get missing release-matched flag and
  libcore inputs, and design a validated platform-compliant managed heap
  and compressed-reference representation. All app and full-runtime gates
  remain open. Both AOSP and GitHub hostname resolution failed again.
- CapDroid defaults remain unchanged. Do not run legacy backend test suites
  and count their results as independent engine parity.

## 1. Evidence and scope

Read-only audit on December 27, 2026, at CapDroid `main` commit `3c17a96` (local release tag `v1.22.7`, commit `b83441d`).

- Existing pack: `~/.android/cli/packs/1.1.17205650/apksim/lib/apksim/`.
- `host/lib64/libart.so` is a symlink to `libart.dylib`; the latter is a 15 MB arm64 Mach-O shared library. The new Mac runtime should build `libart.dylib` and supply its `.so` alias as needed. Android guest .so libraries are ELF, not Mach-O, and need a real loader/ABI adaptation layer.
- Whole pack: approximately 589 MB: 113 MB host components, 258 MB sysroot, 216 MB WebView. The engine links native-loader, property and libc compatibility libraries. ART separately requires ART base/palette, DEX, JNI/native loader, signal chain, logging, profiling, compression and C++ runtime libraries.
- The sysroot also provides framework jars, framework resources, libcore, ICU/conscrypt, and a simulator-specific bootstrap jar. Those are separate deliverables to replace from source.
- The project records 2,264 lines of internal names in `bridge/test/cli/names.txt`. This is a starting compatibility inventory, not proof of a stable public ABI. About 50 bridge source files contain apksim-related text; do not mistake a string count for a count of hard dependencies.
- `capdroid:63` constructs the Android CLI invocation. `command`, `environment`, `call`, `Run`, phone-specific environment, profile lookup, package installation, `running()` and certificate discovery are separate coupling points. `screen/link.swift` connects directly to the per-app control socket. `bridge/loader.c` injects the bridge and relies on engine/ART internals; `bridge/deopt.c` patches an old ART bug in the foreign runtime and must not be carried into the new runtime blindly. `bridge/src/dev/apkbox/bridge/Hidden.java`, `Screen.java` and `Bridge.java` depend on simulator-specific classes or lifecycle behavior. `menubar/`, `make-mac-app.sh`, `make-dmg.sh` and release workflows must package and discover the new runtime.
- Rust 1.94, Cargo and Apple Clang 21 are present. REA and a Ghidra CLI were not found on PATH. The local disk had about 34 GiB available; do not attempt a full AOSP checkout/build on this Mac. AOSP's documented full build environment is Linux. Use a targeted source build, and separate Linux source-build CI/worker only if approved.
- Claude left targeted AOSP source in `/private/tmp/claude-501/s/083638533103/scratchpad/art/src/`, including ART checkout `b753cf97923c3695338d21466fa14c57b480a59a` from `android.googlesource.com/platform/art`. The scratch directory contains additional material from prior investigations; treat it as private and untrusted input, not a redistributable vendor tree. Verify each public-source revision, license and cleanliness separately before reuse. No finished ART build has been verified.

### Source and REA policy

- Use the public upstream source and documented interfaces, preserve component-specific licenses/NOTICE files, pin revisions, and record hashes for every packaged artifact.
- The user's requested REA target is `host/lib64/libart.dylib` (canonical target of `libart.so`). REA supports local native analysis with a suitable provider such as Ghidra. It is not a source-code recovery compiler. Native analysis can provide evidence about a specific function/ABI, not a maintainable reconstruction of the entire C++ runtime.
- The Android SDK agreement §3.4 restricts decompilation/reverse engineering, with third-party-license exceptions, and §3.5 recognizes open-source licensing. The pack contains simulator-specific modifications and its visible license folder alone does not establish authorization for the adapted library. Before REA analysis of that binary, determine the license of the exact artifact and obtain confirmation of applicable authorization. Do not copy Google's private implementation or include decompiler output in the open-source implementation. If authority cannot be established, analyze a self-built, licensed AOSP Mach-O library with REA instead and base the implementation on public source.
- `https://github.com/morluto/rea`, `https://rea.tools/guides/native/`, `https://developer.android.com/studio/terms`, `https://source.android.com/docs/core/runtime`, `https://android.googlesource.com/platform/art/`, `https://source.android.com/docs/setup/start/requirements`.
- `aglose/apksim` is a separate Apache-2.0 project that translates DEX into JVM bytecode and runs HotSpot. Evaluate its platform/ELF-loading ideas under their licenses but do not adopt the JVM as a hidden substitute for our own ART path. Source: `https://github.com/aglose/apksim`.

## 2. Target component map

| Component / proposed path | Ownership | Replacement and interface |
|---|---|---|
| `engine/Cargo.toml`, `engine/crates/engine-cli/` | Rust | `capdroid-engine` entry point; explicit versioned command boundary; no Android CLI subprocess in native mode. |
| `engine/crates/engine-supervisor/` | Rust | One native process per app, per-device sandbox roots, install/update/uninstall, process state, bounded shutdown, logs, instance registry. |
| `engine/crates/engine-protocol/` | Rust | Unix socket messages, size limits, versioned payloads, capability reporting, input, screenshot and view-tree requests. Preserve CapDroid client contract during transition. |
| `engine/art/` | AOSP C++/ASM + Rust FFI | Darwin arm64 port built from pinned source, boot classpath and JNI entry points; interpreter, verifier, GC, exceptions, threads, JIT/AOT, JDWP/JVMTI. |
| `engine/crates/dex-lab/` | Rust experimental | Verified DEX reader/interpreter and compiler experiments, separate from production; explicit unsupported opcode errors. |
| `engine/crates/android-abi/` | Rust + narrowly scoped C/ASM | ELF64 arm64 loader, relocations, guest TLS, constructor/destructor semantics, native library discovery, guest bionic compatibility, ABI-safe shims. |
| `engine/framework/` | AOSP Java/C++ + Rust platform services | Build dex-bearing core jars and framework resources; own bootstrap and implement service providers using documented AOSP interfaces. |
| `engine/crates/engine-services/` | Rust + Java/JNI | System properties, service registry, Binder transport, package/activity/window management, settings, alarms, permissions, app identity and persistent data. |
| `engine/crates/engine-display/` | Rust + Swift/ObjC/C++ where needed | Android rendering (HWUI/Skia and EGL/GLES/Vulkan support via licensed backend), Metal/IOSurface frame exchange, vsync and input. |
| `engine/crates/engine-media/` | Rust + macOS framework bindings | CoreAudio, VideoToolbox, camera/sensor adapters, media native APIs, no automatic camera/mic access. |
| `engine/webview/` | Open-source Chromium/WebView port | Reproducible compatible Android WebView provider and its dependencies. Do not substitute WKWebView and call it Android WebView. |
| `engine/tests/` and `engine/benchmarks/` | Rust/Python/Test APKs | Contract, runtime, ABI, security, feature parity and performance harnesses. |
| `capdroid`, `bridge/`, `screen/`, `menubar/`, build scripts | Existing code + explicit adapters | Retain working functionality. Remove Google-specific hooks and paths from the independent backend. Keep reference engine opt-in only until migration is complete. |

No VM, no Rosetta, no synthetic implementations reporting success without performing the requested operation. Unsupported APIs fail explicitly. The initial supported host is macOS 14+ arm64 and initial guest ABI is arm64-v8a. Preserve the former version's API behavior with a pinned AOSP version; confirm that version from public source and test fixtures before committing to its full API surface.

## 3. Implementation slices

This is a program of work, not a single patch. The first two tasks are executable, bounded slices; the other stages are separate design/build/test plans expanded using the evidence from their predecessors. Do not jump to later gates or substitute a toy VM for ART. A passing CLI contract is not a working Android runtime.

### Task 0: Audit, provenance and REA validation

**Files:** Create `engine/docs/source-provenance.md`, `engine/docs/engine-contract.md`, `engine/tools/audit_pack.py`, `engine/tests/test_audit_pack.py` during implementation. Private outputs belong outside the repository. No inherited Claude logs included.

- [ ] Verify disk, toolchain and scratch-source integrity (`df -h .`, `rustc --version`, `cargo --version`, `clang --version`, and `git -C <verified-public-source-root> status --short`). Record pinned commit hashes and per-component license, not a copied binary inventory of implementation details.
- [ ] Run a read-only local metadata check for the installed ART symlink and its native dependency closure. Expected: canonical Mach-O library, arm64 architecture; no modified installed files. Use `file`, `readlink`, `otool -L`, `du -sh` and file names; no disassembly necessary for this audit.
- [ ] Obtain separate approval for any installation/download, confirming source, version, size, and destination. Pin an exact REA package version rather than executing an unreviewed latest package. Official REA setup: `npx rea-agents setup`; choose the supported provider, review setup changes, and run the provider/REA readiness checks.
- [ ] Once REA is installed, use a small owned native fixture for validation. Compile it using `clang -arch arm64 -O0 -g -o fixture fixture.c`. Fixture body: `int capdroid_probe(int x) { return x * 2 + 1; } int main(void) { return capdroid_probe(4) != 9; }`. Fixture must exit 0. With a configured Ghidra provider, the documented REA `function` command is `npx -y rea-agents@<approved-pinned-version> function /absolute/path/to/fixture capdroid_probe --provider ghidra --json`. Confirm actual command syntax via the pinned package's help. Verify recovered behavior against the source, not the pseudocode as source.
- [ ] Gate target analysis on the exact binary's license/authorization. If permitted, run a bounded local REA session on `libart.dylib`, inventory functions and inspect selected ABI questions using the provider; keep results private and separate from implementation. Otherwise use a self-built open-source ART library. No claim of decompilation success without observed output. No copying decompiled implementations into the repository.
- [ ] Freeze the existing engine contract from CapDroid-owned call sites (`rg -n 'call\("|command\(\["|DROIDSIM_ROOT|control.sock' capdroid bridge screen menubar`). Enumerate `version`, `profiles`, `instances`, `install`, `path`, `run`, `reset`, `ctl`, `input`, `screenshot`, `dumpsys`, process lifecycle, `OK length`/`ERR reason` socket framing, and bridge Java/native integration. Capture fixtures from owned test APKs only. Do not use personal phone data. Document all expected exit codes, output forms and timeouts.
- [ ] Exit gate: provenance log, verified REA status or documented licensing/tool blocker, command matrix, and approved limited runtime build prerequisites. No code copied from Google pack.

### Task 1: A real native engine boundary, without claiming APK support

**Files:** Create `engine/Cargo.toml`, `engine/src/main.rs`, `engine/tests/cli.rs`. Create `bridge/test/engine/test_dispatch.py`; modify `capdroid` at `command()` and `environment()`, packaging later. Keep current release behavior intact unless native mode is explicitly selected.

- [ ] Write the first failing CLI integration tests. In `engine/tests/cli.rs`:

```rust
use std::process::Command;
fn engine(args: &[&str]) -> std::process::Output {
    Command::new(env!("CARGO_BIN_EXE_capdroid-engine"))
        .args(args).output().unwrap()
}
#[test]
fn version_is_ours() {
    let out = engine(&["version"]);
    assert!(out.status.success());
    assert!(String::from_utf8(out.stdout).unwrap().starts_with("capdroid-engine "));
}
#[test]
fn unsupported_run_fails_honestly() {
    let out = engine(&["run", "sample.apk"]);
    assert_eq!(out.status.code(), Some(2));
    assert!(String::from_utf8(out.stderr).unwrap().contains("unsupported"));
}
```

- [ ] Create minimal manifest `engine/Cargo.toml` and run `cargo test --manifest-path engine/Cargo.toml`. It should fail while the CLI implementation is absent.

```toml
[package]
name = "capdroid-engine"
version = "0.1.0"
edition = "2024"
```

- [ ] Implement only the supported command in `engine/src/main.rs`:

```rust
use std::{env, process::ExitCode};
fn main() -> ExitCode {
    let mut args = env::args().skip(1);
    match (args.next().as_deref(), args.next()) {
        (Some("version"), None) => {
            println!("capdroid-engine {}", env!("CARGO_PKG_VERSION"));
            ExitCode::SUCCESS
        }
        _ => {
            eprintln!("unsupported engine command at this milestone");
            ExitCode::from(2)
        }
    }
}
```

- [ ] Run `cargo test --manifest-path engine/Cargo.toml` (both tests pass), `cargo build --release --manifest-path engine/Cargo.toml`, and `file engine/target/release/capdroid-engine` (ARM64 Mach-O). Ignore `engine/target/` in `.gitignore` before committing. Do not install the binary globally.
- [ ] Add failing dispatcher tests in `bridge/test/engine/test_dispatch.py`. Run `python3 -m unittest discover -s bridge/test/engine -p 'test_*.py'` (native dispatch fails against unmodified `capdroid`).

```python
import os
from pathlib import Path
import runpy
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[3]

class Dispatch(unittest.TestCase):
    def load(self):
        return runpy.run_path(str(ROOT / 'capdroid'))

    def test_native_uses_only_our_engine(self):
        binary = '/tmp/capdroid-test-engine'
        with patch.dict(os.environ, {'CAPDROID_ENGINE': binary,
                                    'APKBOX_ANDROID': '/does/not/exist'}, clear=False):
            module = self.load()
            self.assertEqual(module['command'](['version']), [binary, 'version'])
            self.assertNotIn('ANDROID_CLI_APKSIM', module['environment']())

    def test_legacy_selection_remains_explicit_in_reference_tests(self):
        with patch.dict(os.environ, {'CAPDROID_ENGINE': '',
                                    'APKBOX_ANDROID': '/tmp/reference-android'}, clear=False):
            module = self.load()
            self.assertEqual(module['command'](['version']),
                             ['/tmp/reference-android', 'apksim', '--', 'version'])
            self.assertEqual(module['environment']()['ANDROID_CLI_APKSIM'], '1')
```

- [ ] Implement native dispatch at the start of `command(args)` before looking for Android CLI:

```python
    native = os.environ.get("CAPDROID_ENGINE")
    if native:
        return [native, *map(str, args)]
```

  Replace `environment()` with:

```python
def environment():
    if os.environ.get("CAPDROID_ENGINE"):
        return {k: v for k, v in os.environ.items() if k != "ANDROID_CLI_APKSIM"}
    return {**os.environ, "ANDROID_CLI_APKSIM": "1"}
```

- [ ] Run both dispatcher tests and Cargo tests; check `CAPDROID_ENGINE="$PWD/engine/target/release/capdroid-engine" ./capdroid raw -- version` prints the CapDroid engine version. Do not enable native full-phone launch until the supervisor and runtime gates pass. `Run.watch()` still assumes a foreign helper and must be replaced before launching apps with this backend.
- [ ] Commit only these changes locally after confirming with the user, with no publish or install. Native mode must not invoke the legacy engine if the new binary is missing or exits nonzero.

### Task 2: Port and build genuine ART on macOS arm64 (critical path)

**Files:** `engine/art/source.lock`, `engine/art/patches/`, `engine/art/CMakeLists.txt` (or generated equivalent), `engine/art/build.sh`, `engine/art/tests/`, `engine/crates/art-host/`.

- [ ] Pin public ART and matching public dependencies, including libbase, liblog, libziparchive, libnativehelper, libdexfile, ART palette/signal chain, libcore, compression and supporting headers. Derive build lists from upstream build manifests. Confirm API/version coherence before fetching dependencies. Record revisions/licensing; no Google CLI path in `build.sh`.
- [ ] Build leaf libraries first, then ART base/DEX support, then runtime and JNI invocation. Produce native Mach-O libraries with checked dependency paths. Keep build source and outputs under an approved size cap; capture actual compiler diagnostics and make one dedicated Darwin portability patch at a time.
- [ ] Implement platform adaptations for Darwin signal/ucontext, Mach memory mapping and page sizes, pthread/thread state, futex-like synchronization, clocks, filesystem/proc alternatives, assembly symbols/relocations, thread-local storage and AArch64 calling conventions. Start with an interpreter-only configuration. Handle Apple JIT W^X and code-cache policies when JIT is enabled; don't disable security controls globally. Record actual port blockers.
- [ ] Build an independent public-source boot classpath (`core-oj`, `core-libart`, and matching dependencies). Generate a minimal DEX test fixture with the locally installed build tools or a licensed reproducible build tool; it must not use a Google CLI-pack jar. Use a Rust executable with a narrow audited C JNI shim to invoke `JNI_CreateJavaVM`, load an owned `Probe` DEX, call its static method and assert the result is 42. Run with empty isolated HOME, no Android CLI on PATH, no access to its runtime paths.
- [ ] Test strings/arrays, allocation, exceptions, monitor locking, multiple threads, class initialization, reflection, JNI calls and GC root survival. Use upstream ART test fixtures where feasible. A failed `dlopen` or JVM initialization is a failure, not a completed port.
- [ ] Gate: actual `libart.dylib` (and optional `libart.so` symlink), build hashes, successful DEX/JNI execution, no dependency on apksim. This gate is a working managed runtime, not APK compatibility.

### Task 3: Rust DEX runtime and compiler evaluation

**Files:** `engine/crates/dex-lab/`, `engine/benchmarks/dex/`, `engine/docs/runtime-decisions.md`.

- [ ] Implement and fuzz the Rust DEX parser from the public DEX specification. Test bounds, malformed files, multiple DEX files, descriptor/string decoding and verifier rejection of invalid control flow.
- [ ] Build a register interpreter for integer/float arithmetic, control flow and calls, then object model, exceptions, class loading, reflection, threads, synchronization, GC and JNI/JVMTI in isolated increments. Use AOSP tests and generated original fixtures; unsupported operations report a typed error. Do not claim a complete runtime after arithmetic tests.
- [ ] Build a Rust compiler experiment with ARM64 code generation, profiling and code cache. Evaluate Cranelift or another suitably licensed backend only against real workloads. Check safepoints, deoptimization, stack maps, GC roots, exceptions, debugging and Apple executable-memory constraints.
- [ ] Benchmark against the AOSP interpreter/JIT build on the same host and workload with identical correctness checks. Integrate a Rust subsystem only after passing applicable tests and showing a meaningful improvement. Maintain upstream ART as the initial independently sourced production implementation, not a Google apksim fallback. Entirely Rust ART is a separate research milestone, not a requirement for initial independence.

### Task 4: App engine, Android ABI and framework bootstrap

**Files:** `engine/crates/engine-supervisor/`, `engine/crates/engine-protocol/`, `engine/crates/android-abi/`, `engine/framework/`, existing `capdroid`, `bridge/src/dev/apkbox/bridge/`.

- [ ] Extend the real command boundary to own APK installation, verified manifest reading, per-phone/per-app data isolation, process spawn/termination, `instances`, `path`, and `ctl ping/quit`. Reject path traversal, corrupted APKs, invalid updates and signature mismatches. Ensure two phones cannot see the other's application directories and that closing one phone leaves the other running.
- [ ] Compile public Android framework and bootstrap resources with matching API. Rather than copying the Google simulator bootstrap, build our own app startup that creates Android's application context, classloader, resources, `Application`, providers and activity lifecycle using the source APIs. First test launches a non-UI owned APK and performs JNI/Java assertions in the process.
- [ ] Implement arm64 Android ELF loading in a controlled runtime: dynamic symbol resolution, relocations, guest TLS/initializers, exception/unwind registration, library namespaces and bionic/API compatibility. Use source builds or compliant open-source shims; test a locally built NDK JNI library calling libc, TLS, Android logging, `dlopen` and C++ exception unwinding. Reject unsupported architectures and malformed ELF before executable mapping; no general untrusted APK use until isolation/security validations pass.
- [ ] Implement system properties, Binder endpoints and package/activity/service registries using Rust + strongly typed IPC and Java glue. Reuse CapDroid-owned multi-app bridge code but replace proprietary-class dependencies rather than manufacturing private classes wholesale. Enforce app identities/permissions at each cross-process boundary. Test two APKs sharing a service, exported/non-exported denial, permission-scoped content URI, process death, alarms and notifications.
- [ ] Fix `Run` for direct engine-owned children; route all process, profile, data, certificate and ADB operations through the backend. Native mode must never access `~/.apksim`, Google-pack certs, or `android apksim`.
- [ ] Gate: first genuine APK runs through `capdroid-engine` with Java/Kotlin and NDK code, returns success only after real execution, and two independent app processes can communicate securely. UI support deliberately not claimed until Task 5.

### Task 5: UI, graphics, input and phone window

**Files:** `engine/crates/engine-display/`, `engine/framework/`, `bridge/loader.c`, `bridge/src/dev/apkbox/bridge/Screen.java`, `screen/link.swift`, `screen/direct.swift`, `screen/main.swift`.

- [ ] Port the Android rendering stack (AOSP HWUI, Skia, graphics/BufferQueue adaptation and appropriate open-source EGL/GLES/Vulkan support). Implement native display transport with IOSurface/shared memory, direct touch and vsync. Start with a real Android View app; verify pixels from its actual rendering, not a native mock. Preserve rotation, density and profile semantics.
- [ ] Launch an actual Compose app and check text/image rendering, scrolling/input, keyboard, accessibility, resize, popups, system bars and basic animation. Use the local CapDroid launcher APK as the next UI target and retain the Swift phone window.
- [ ] Integrate existing cross-app foreground switching, recent apps, screenshots, recording, `uiautomator dump`, and existing `inspect`. Test 60 Hz frame timing and screenshot contents; input coordinates align at portrait/landscape, tablet and desktop sizes.
- [ ] Gate: launcher and a real View app and Compose APK work in the actual CapDroid window, passing `touch`, `resize`, `home`, `phones`, `bars`, `desktop` and `uiautomator` equivalents on native backend. No claims about GPU-heavy apps before GPU tests pass.

### Task 6: Parity for remaining services, media, WebView and debugging

**Files:** `engine/crates/engine-services/`, `engine/crates/engine-media/`, `engine/webview/`, `bridge/debugger.py`, `bridge/mirror.py`, `bridge/studio.py`, `bridge/src/dev/apkbox/bridge/Studio.java`, native bridge and related test suites.

- [ ] Restore system APIs incrementally: shared files/photos, permission prompts, settings, media, camera (test fixture only), location/sensors, jobs/alarms, notifications, widgets, task/activity results, PiP, audio, biometrics and network/certificate handling. Test cross-app permission denials and keep default camera/mic access disabled.
- [ ] Build and license a matching independent Android WebView provider; verify JS, navigation, layout, accessibility and safe network behavior. Preserve the existing network policy. MicroG/other bundled apps must come from authorized open-source release inputs; do not include Google Play proprietary binaries. Verify that background microG and its clients work in separate processes with its documented identity rules.
- [ ] Build a compatible JDWP/JVMTI path from source; verify actual Android Studio debugger breakpoints, stepping (including the former deoptimization failure), variable reads, Running Devices, embedded Layout Inspector and Compose recomposition counters using a debuggable test app. Do not install/change the user's Android Studio or projects without approval.
- [ ] Gate: relevant native-backend `camera`, `video`, `photos`, `files`, `permissions`, `settings`, `microg`, `pip`, `debugger`, `mirror`, `inspect`, `studio`, `uiautomator` suites and manually witnessed Studio flows pass. Unimplemented services stay clearly identified; a user-visible prerequisite cannot be silently delegated to Google apksim.

### Task 7: Benchmark, harden and release independently

**Files:** `engine/benchmarks/`, `engine/tests/`, `make-mac-app.sh`, `make-dmg.sh`, `menubar/main.swift`, `screen/build.sh`, `.github/workflows/release.yml`, `docs/development.md`, `README.md`, `CHANGELOG.md`, `NOTICE`.

- [ ] Establish a same-machine baseline before removing the reference runtime using only approved apps; repeat warm/cold trials with interleaved runs, identical test profiles, fixed screen size, display refresh and power conditions; report medians, p95 and failures. Measure install, cold/warm first real frame, physical memory footprint (including helpers), CPU/scheduling, frame gaps/jank, GC pause throughput, IPC latency and runtime correctness, not just language microbenchmarks.
- [ ] Performance targets (targets, not results): no regression to baseline on approved app workloads, aim for at least 20% improvement in median cold start or aggregate memory, real sustained 60 fps at 60 Hz under the same scrolling workload, and reduced p95 frame gaps. Optimize using profiles and use Rust only where benchmarked improvement or safety/maintainability justifies it. Never trade away correctness or sandboxing.
- [ ] Adapt all current tests under `bridge/test/` to use a backend fixture rather than silently calling `android apksim`. Run full native suites on isolated HOME and `CFFIXED_USER_HOME`. Serialize `home` and shared phone/resource tests. For independent mode, remove the Android CLI from PATH and ensure engine data/caches do not point into its pack; verify runtime opens only licensed bundled files and intended system libraries. A macOS test worker without the Android CLI installed is the final clean-host check.
- [ ] Add macOS sandbox/security validation for untrusted APKs, ELF/DEX parser fuzzing, app data isolation, IPC permissions, signature validation, filesystem/network policy and bounded resource usage. Host processes sharing a Mac UID do not automatically provide Android-equivalent security; do not market public arbitrary app execution as safe until this gate passes.
- [ ] Package our engine, runtime, licensed framework/sysroot and WebView as a native Mac distribution. Run `./make-mac-app.sh`, `./make-dmg.sh`, verify signing and dependency closure (`otool -L` on Mach-O artifacts), license notices, reproducible input manifest and absence of Google-pack files. Use install/test in a separate test environment; never close or overwrite the user's existing phone. Provide explicit migration/rollback for personal data only after separate approval.
- [ ] Change production default to native engine only after full parity and no-Google-runtime gate. Reference backend remains a development comparison only, never an automatic fallback. Remove user-facing Android CLI requirement, obsolete loader patches and pack paths. Test installation/updates without Android CLI, with clean HOME and network disabled for already bundled runtime; include user-approved app tests and feature parity matrix.
- [ ] Obtain explicit approval before any commit-to-main, push, install or public release. Keep signing keys, Claude histories, `session/`, private APKs and scratch binaries out of the repository and distribution.

## 4. Definition of done and sequencing

| Gate | Observable proof | Complexity estimate |
|---|---|---|
| A. Inventory + engine boundary | Verified source/contract, working original Rust CLI, explicit native selection, no false APK success | Small (days), depending on REA prerequisites |
| B. ART on Darwin | Self-built Mach-O libart + independent boot classpath runs DEX/JNI; no pack dependency | High (weeks to months; unknown native build blockers) |
| C. APK + ABI | Non-UI APK with native code + two app processes and secure communication | High (weeks to months) |
| D. GUI | Real View and Compose apps and launcher in existing Mac window | High (weeks to months) |
| E. Feature parity | WebView, microG, media, background services, Android Studio debugger/inspector and full regression suite | Very high (potentially months+) |
| F. Standalone release | Clean-host installation and full supported feature tests pass; no apksim binaries, pack files, or CLI calls at runtime | Final acceptance gate |

These are relative engineering estimates, not a promised calendar schedule. Reassess after the first real ART build. A full Rust ART rewrite with production-grade verifier, collector, optimizing compiler, exceptions, JNI/JVMTI and Android framework compatibility is substantially larger than a source port, potentially a multi-year project. The Rust experiment is evidence-driven and cannot delay the independence path indefinitely.

The first execution batch should be **Task 0 + Task 1**, then the next plan is a separately bounded ART build milestone. At no point should the code claim an APK or runtime is working until a real test proves it.
