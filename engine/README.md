# CapDroid's engine (experimental)

A host written in Rust, with Android 17's own runtime (ART) and framework, built from the Android Open Source Project for Apple silicon Macs.
`./capdroid` runs Android apps only with this engine.
If the engine is missing or fails, `capdroid` reports that and does not fall back to Google's apksim.

`capdroid` uses the first of these:

1. The executable that `CAPDROID_ENGINE` names.
2. `engine/bin/capdroid-engine`, where `pack.py` puts it inside the Mac app.
3. `engine/build/out/home/bin/capdroid-engine`, which `app/build.py` builds in a checkout. `CAPDROID_ENGINE_BUILD` can name another build folder.

## Building

The AOSP sources go in `engine/build/src`. `engine/source-lock.tsv` pins every repository, its commit, and its upstream URL.
`engine/art/source-lock.tsv` is the older ART subset of that list.

Building needs the Xcode command line tools, Rust, JDK 21, Python 3.10 or newer, and the Android SDK with `platforms;android-37.0` and build-tools. macOS's own `python3` is 3.9 and cannot run AOSP's mterp generator.
From a clean checkout:

```sh
engine/build.sh
./capdroid doctor
```

`engine/build.sh` fetches the pinned sources, applies `engine/art/patch.py`, prepares ICU data, time zones and ART's public libraries,
then builds the runtime, the framework and `engine/build/out/home`. `CAPDROID_ENGINE_BUILD` or the first argument can name another
build folder. The source tree is about 12 GB and the finished engine about 1.5 GB.

Every engine carries Chromium's WebView. `engine/app/build.py` calls `engine/app/webview.py`, which
pins AOSP `com.android.webview` 145.0.7632.218 for arm64 and fetches it when `BUILD/webview/webview.apk`
is missing or has the wrong checksum. `libwebviewchromium_plat_support.so` is built from AOSP
`frameworks/base`, not downloaded. Gboard and other Google proprietary packages are not part of the
build or the release.

`./make-mac-app.sh` packs this build into the menu bar app with `pack.py`.

## Tests

```sh
cargo test --offline --manifest-path engine/Cargo.toml
python3 -B -m unittest discover -s bridge/test/engine -p 'test_*.py'
ENGINE="$PWD/engine/build/out/home/bin/capdroid-engine" engine/app/test/run.sh
```

## What is in here

| Folder | What it has |
|---|---|
| `src/` | `capdroid-engine`, the host, in Rust: installs apps, becomes the process of an app, keeps the log, and is the engine's end of adb. |
| `crates/` | What stands between Android's code and macOS: the loader and C library for apps' native code (`bionic`), Linux's system calls (`linux`), Android's paths (`paths`), and the compositor (`surface`). `dex-lab` is an early experiment that the engine does not use. |
| `art/` | Patches and the build of ART, Android's runtime, for macOS. |
| `framework/` | The build of Android's framework and its native libraries. |
| `app/` | The services that an app expects of Android's system (`java/`), and the build of the finished engine. |
| `benchmarks/` | Start, touch, scrolling, screenshots and idle apps, see [Benchmarks](../docs/development.md#benchmarks). |
| `docs/` | Where the sources come from, and what CapDroid expects of an engine. |

The engine is experimental. What is known to be missing is in the guide's [limits](../docs/guide.md#limits). `art/README.md`,
`docs/source-provenance.md` and the plans in `docs/superpowers/plans` were written along the way and describe earlier stages.

## Bundled WebView

Every engine carries Chromium's WebView (`com.android.webview`), the public AOSP
prebuilt for arm64. `app/webview.py` pins its commit and SHA-256 and fetches it
to `build/webview/webview.apk`; `app/build.py` does this on its own, and
`pack.py` refuses to package an engine without it. The engine puts it into every
instance as a system app, so it cannot be uninstalled, replaced or disabled.
MicroG's Google sign-in needs it.
