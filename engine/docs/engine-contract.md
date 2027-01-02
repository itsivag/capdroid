# Engine boundary contract

> `capdroid` now uses only CapDroid's engine. The reference mode below and the
> Android CLI checks it mentions have been removed from `capdroid`. This audit
> is kept as a record of what the engine's callers expect.

Task 0 is a **static call-site audit** of CapDroid's own Python, Swift, Java,
C and test scripts. The installed runtime and APKs were not launched. This
records what existing consumers expect, not a complete reference-engine spec;
actual reply bytes/exit status and unsupported paths need synthetic/owned
fixture tests in later tasks. Existing docs describe a reference engine tested
with Android CLI 1.1.17205650. API level 37 appears in CapDroid's generated
profile and installer limits, but a compatible public Android branch must be
verified before committing to that target.

## Selected backend and milestone limits

| Mode | Entry point | Environment | Intended use |
| --- | --- | --- | --- |
| Existing reference mode | `android apksim -- ARGS...`, selected using `APKBOX_ANDROID` or PATH | `ANDROID_CLI_APKSIM=1` | Preserve existing behavior until migration is explicit; local reference only |
| Experimental native mode | Direct engine executable selected by `CAPDROID_ENGINE`; no Android wrapper | Remove `ANDROID_CLI_APKSIM` | Native version check and explicit unsupported failures only at initial milestone |
| Standalone final mode | Bundled owned executable and runtime | Isolated engine-specific homes/caches/assets | Requires all gates below; no pack files, Google CLI calls or runtime downloads |

Native initial milestone is not a runtime and must not invoke the old backend
if a request is unsupported. Its `version` returns 0 and a line beginning
`capdroid-engine `; unsupported operations return 2 with an explanation on
stderr. No other native operation, process launch or storage integration is
implied by the dispatcher. A path to a missing engine must fail rather than
fall back. Legacy `Run` behavior and all data-path integrations below must be
replaced before native app commands are enabled.

## Command matrix

`capdroid`'s `command()` and `environment()` build the invocation.
`call(*args, timeout=30, check=True)` closes stdin, captures stdout/stderr
as text with replacement decoding, raises on timeout and (with checking
enabled) nonzero status; error detail is the last nonempty stderr line or
stdout line. With `check=False`, the caller interprets output/status itself.
For the legacy reference, a nonzero result is failure where that caller
checks it; the full reference-engine exit-code set is not known. A native
backend should preserve useful errors and must never emit fabricated output
or report success for an unsupported operation.

| Legacy argument form (after `apksim --`) | Consumed output/effect | Observed caller deadline or expectation |
| --- | --- | --- |
| `version` | Human-readable runtime version line, printed by doctor; native uses its own name/version | Legacy doctor 600s (first-run pack fetch); native version should be immediate |
| `profiles NAME` | Text with JSON beginning at first `{`; integer `width`, `height`, `densityDpi`; local profile files are also supported | 30s default |
| `instances` | Line-oriented: first word is instance name, word `running` identifies active instance | 30s |
| `install --instance NAME APK_OR_SPLIT_FOLDER` | Install into instance; installer recognizes lines beginning `Success: `, or `Failure [INSTALL_*...` in stdout/stderr, not just status code | 120s single app, 300s bundled app, 600s installer jobs |
| `uninstall --instance NAME PACKAGE` | Actual removal of installed APK; caller checks the APK path no longer exists, diagnostic text includes `Failure` | 600s installer job; reset empty sandbox. Refuses com.android.webview, which belongs to the engine |
| `path NAME` | Path string after stripping whitespace; smoke cleanup verifies basename against its generated instance | 30s, check=False |
| `reset NAME` | Clears designated instance; smoke cleanup checks return code 0, expects at most `.lock` left | 30s or installer callback 600s |
| `run APK_OR_PACKAGE --instance NAME ...` and `APK --instance NAME ...` shorthand | Launch one app; app logs on stdout/stderr; app process eventual exit code | Foreground waits for process. Background checks windows and process state; default start wait configured by CLI, launch flags include `--profile`, `--fresh`, `--headless`; tests also use `--timeout`, `--audio null`, activity intent args after `--`, and `--no-activity` |
| `ctl NAME ping` | Exactly `pong` after stripping stdout; liveness ignores nonzero only where text matches | 10s |
| `ctl NAME windows` | JSON `{"windows":[...]}`; at least one entry with `shown` truthy and `drawsFinished > 0` indicates first frame | 10s |
| `ctl NAME dump-views` | JSON with `windows`; per-window `root`, `focused`; view nodes use `class`, `children`, `shown`, bounds [left,top,right,bottom], labels/IDs/clickability and other optional Android attributes | 30s |
| `ctl NAME quit` | Ask instance to exit; caller also checks actual process exit | 30s command; with process waits 15s then terminates and waits 10s |
| `ctl NAME night yes/no` | Change UI night state | 20s, check=False |
| `ctl NAME dumpsys audio` | Text; `state:started` means active audio | 30s, check=False |
| `ctl NAME am start -n PACKAGE/ACTIVITY` | Start requested activity in running instance | 30s, check=False |
| `input --instance NAME tap X Y`, `text TEXT`, `key KEYS...` | Deliver actual input; caller checks success | 30s |
| `screenshot NAME FILE` | Writes an image file at supplied output path; Inspector expects PNG | 30s |
| `dumpsys --instance NAME activity activities` | Activity dump text relayed by ADB shim | 30s, check=False |
| `logcat --instance NAME [-t N] [-f] FILTERS...` | Streams logs to calling terminal | Foreground command; caller may follow until stopped |
| `adbd --port PORT --headless --no-register` | ADB endpoint accepts TCP on loopback, logs `listening port=` when ready | Startup readiness within 20s; shutdown SIGINT, 10s wait then SIGKILL |
| `raw -- ARGS...` (CapDroid wrapper) | Pass any reference args straight through; return subprocess status | Foreground command. Native accepts only explicitly implemented commands |

The existing run outcome mapping is 0 = OK, 1 = crashed, 2 = could not start,
3 = not responding, 124 = timed out. Negative Unix signal and 128+signal
statuses may indicate crashes. These meanings are CapDroid's owned client
mapping (`OUTCOMES`, `outcome()`), not a complete specification of the
foreign engine. Native version 0 and unsupported 2 are the first explicit
native CLI contract. Future native results should define stable error taxonomy
without conflating a request that was never supported with a failed APK run.

## Lifecycle, profiles, disk and isolation

- `Run` currently launches the CLI as process-group leader, locates a child
  path containing `/apksim/` using macOS process APIs, observes exit via
  kqueue, kills the CLI helper once settled (5 seconds), and proxies signals.
  It polls every 50 ms until child discovery. A direct native process has
  no such child/helper; its own process/supervisor must own the lifecycle.
- `wait_until_drawn()` polls at 200 ms, checks process exit first and waits for
  an actual rendered window. `cmd_stop` checks liveness after quit, 50 × 100 ms.
  Backgrounded quiet and no-activity apps must stay running as appropriate;
  app crash, launch timeout and normal lifecycle must be distinguishable.
- Legacy data convention: `DROIDSIM_ROOT` (default `~/.apksim`) with
  `run/INSTANCE/`, `DROIDSIM_CACHE_DIR` shared as appropriate; CapDroid
  app data/settings are under `APKBOX_HOME` (default `~/.apkbox`).
  Secondary phones use numbered roots (`APKBOX_PHONE`, `APKBOX_FIRST`).
  `installed_apps()` directly enumerates
  `run/*/data/app/*/base.apk`, derives package/instance IDs from directory
  names and tracks mtime. Installer code directly checks this layout and
  removes stale code/data. Use an explicitly native registry and paths
  (or an owned compatibility adapter) before permitting native installation.
- `write_profile()` includes width/height, densityDpi, API level, locale,
  fontScale, status/navigation bars, refreshRate, sensors, camera, location
  and night mode. A profile may be name or JSON path.
- `relay_for_browser()` currently locates the most recent pack's
  `sysroot/apex/com.android.conscrypt/cacerts`. Owned and appropriately
  licensed trust roots must replace that lookup; no reference-pack fallback.
- Final native mode must not read/write legacy phone data or reference-pack
  assets, and must isolate per-phone state. Migration/import is a separate,
  explicit operation. Reject traversal, escaping symlinks and ambiguous
  instance IDs; enforce permissions, constrain IPC, and avoid unconstrained
  process-group signals. Do not expose private data to test reports.

## Control socket / display

Owned consumers `screen/link.swift`, `screen/main.swift`,
`screen/mirror/main.swift` and `bridge/inspector.py` open Unix sockets directly at
`<runtime-root>/run/INSTANCE/control.sock`. Commands are UTF-8 lines terminated
by LF. The client expects `OK LENGTH\n` followed by exactly LENGTH payload
bytes or `ERR REASON\n`; some clients reuse one connection for successive
requests but don't retain it indefinitely. A legacy comment mentions one
connection served at a time; no concurrency test was run. Swift has a 5s
receive timeout and a 4,096-byte header guard, Inspector a 10s timeout and
falls back to CLI on malformed replies or I/O error. Current Swift parsing
does not explicitly bound payload length; future native protocol must enforce
nonnegative and command-specific maximum lengths, reject malformed headers,
partial/oversized frames, and validate socket peer ownership. Do not
interpret successful framing as actual operation success.

Required payloads/control calls:

| Request | Owned client expectation |
| --- | --- |
| `ping` | liveness text; CLI expects pong |
| `dump-views`, `windows` | JSON forms from table above; selection used by clipboard code includes focused view and UTF-16 selection range |
| `display` | JSON integer width, height, rotation (degrees) |
| `vsync` | Text with `delivered=` counter token; used to decide when a new frame needs polling |
| `screenshot` | Raw PNG bytes representing actual app frame |
| `resize WIDTH HEIGHT`, `rotate 0/90` | Mutate real display geometry/orientation; caller subsequently verifies actual display/frame |
| `input ime` | JSON with `editorInputType` hex string; password selection excluded |
| `input …` | Deliver touch, movement, scroll, key and text; screen sends JSON-encoded text and combines drag/scroll updates |

The higher-performance owned path `screen/direct.swift` communicates via the
bridge's `<bus>/INSTANCE.screen` socket and IOSurface frame sharing, including
timestamped touches, overlays/gesture exclusions and volume events. Engineers
must implement an equivalent owned producer and verify direct and fallback
paths, not fabricate frames or leave users with a hidden blank screen.

## Bridge, ADB and packaging obligations

- `bridge/loader.c` loads via `DYLD_INSERT_LIBRARIES` in reference mode,
  attaches using `JNI_GetCreatedJavaVMs`, starts `bridge.jar` and relies on
  foreign engine symbols/lifecycle. `bridge/deopt.c` contains a reference
  ART correction; do not copy that patch into an independently sourced ART
  build without upstream-source evidence and tests. The native engine should
  own explicit startup/FFI access rather than depending on foreign symbol
  layouts or interception.
- `bridge/src/dev/apkbox/bridge/Bridge.java`, `Hidden.java`, `Screen.java`
  and many peers reflect on simulator-specific classes/hidden framework
  behavior. Replace those dependencies with documented Android or explicitly
  owned service APIs. Use upstream Android service implementations where
  possible rather than reverse reconstructing proprietary framework
  extensions.
- The bus, installer, permissions, lifecycle, activities/tasks, pending intents,
  cross-process Binder relay, shared files/photos, camera/media, input and
  render behavior are CapDroid-owned integration requirements (see
  `bridge/README.md`). The bus path must remain short enough for macOS Unix
  sockets; use authenticated per-user peer access and per-instance isolation.
- Existing `AdbDevice` relays a loopback endpoint and overrides selected
  shell/adb behavior, including device serial, forward, input, UIAutomator and
  debugging integration. Native `adbd` plus host integration needs actual
  ADB handshake/stream, shell/install/debugger, permissions and UI tests;
  never report fabricated successful ADB replies.
- `screen/`, `menubar/`, `make-mac-app.sh`, `make-dmg.sh`, release packaging
  and signing must discover/package the owned engine and all licensed runtime
  inputs. Build/test SDK tools are not runtime dependencies. First-run
  microG/bundled APK downloads and pack-fetch behavior must be explicitly
  addressed to meet standalone/no network-at-runtime goals.

## Verification and unknowns

`bridge/test/cli/run.sh` and `test.py` already test the compatibility checker
with hand-built APK/DEX fixtures and no Android CLI/phone. The other owned
test scripts exercise real apps but often directly launch `android apksim`
and clean legacy paths. Do not run those tests against a real personal phone
or silently treat their output as native-engine coverage. Convert them to
isolated HOME and backend fixtures; run parallel tests only when sandboxes,
ports and bus files are separate. Audit at least install, path, instances,
profiles, process lifecycle, control framing/error cases, frame/input, ADB,
and the bridge feature suites with owned synthetic apps. Distinguish expected
legacy behavior inferred from source from actual captured reference replies.

No reference APK, runtime output fixture, process readiness check, engine
socket or live app was exercised in Task 0. Command matrix semantics are
observed client requirements and must be expanded with owned fixtures;
actual complete legacy exit codes, runtime profile list, socket quirks,
private engine ABI and dynamically loaded dependencies remain unknown.
The standalone release gate is public-source ART + boot classpath, DEX/JNI,
Android resource/framework and ABI services, rendering/input, package
management, media/other documented feature support and independent clean-host
verification without any reference backend installed. A passing version
command and metadata audit alone prove none of those.
