# Development

## How it works

CapDroid's own engine runs one app per process, so every app on the phone is an engine process without a window.

| Part | What it does |
|---|---|
| `capdroid` | One Python file without dependencies. Starts and stops the apps, wakes closed ones, and is the adb device. |
| `engine/` | CapDroid's engine: Android's runtime and framework, built from AOSP for Apple silicon, and the `capdroid-engine` command, a host written in Rust. See [engine/README.md](../engine/README.md). |
| `launcher/` | The home screen, notification tray and quick settings: an ordinary Android app, `launcher.apk`. |
| `screen/` | The phone's window, `CapDroid.app`: shows the app in front, and draws splash screens, gestures, recent apps, pop-ups and skins. |
| `bridge/` | A small library loaded into every app: touches and pictures for the window, lifecycle, notifications, and Binder calls, screens and broadcasts between apps. See [bridge/README.md](../bridge/README.md). |
| `menubar/`, `icon/` | The menu bar app, `menubar/CapDroid.app`, which carries all of the above, and the cap. |
| `testapp/` | A small demo app. |
| `site/` | The website: one page, without a build step. `python3 -m http.server -d site` shows it; `.github/workflows/pages.yml` publishes it. |

## Building

First [build the engine](../engine/README.md#building) with `engine/build.sh`. `./capdroid` then finds it in `engine/build/out/home`, or where `CAPDROID_ENGINE` says.
Without an engine, `capdroid` stops and says so. That build always packs WebView through `engine/app/webview.py`. Gboard is not part of it.

In a fresh clone, run these in this order; after a change, only what applies. It takes the Android SDK (platform 36,
build-tools 36.0.0 and an NDK), a JDK (Android Studio's is found by itself) and Xcode's command line tools. The engine needs more, see there.

```bash
launcher/build.sh      # the home screen
bridge/build.sh        # the library; screen/build.sh puts it into CapDroid.app
screen/build.sh        # the window
./make-mac-app.sh      # the menu bar app, with a copy of all of the above and the engine
./make-dmg.sh          # out/CapDroid-VERSION.dmg, to publish; it runs make-mac-app.sh first
```

On GitHub, `gh workflow run release.yml` does all this with the `main` branch and publishes the disk image as a release
(`.github/workflows/release.yml`). A push does not publish anything. The version is the one in `make-mac-app.sh` and the number of the run, for example 2.0.8.

The engine source tree is about 12 GB. A standard GitHub macOS runner has 14 GB of disk, which is not enough for a cold fetch and
build. GitHub's cache is 10 GB, so it cannot hold that source tree either. The release workflow therefore builds the engine only
when the runner has at least 20 GB free. Otherwise it stops and says so. A release from GitHub needs a runner with more disk, or a
build folder already prepared on that machine.
Version 2.0.0 was built on a Mac, with `CAPDROID_VERSION=2.0.0 ./make-dmg.sh`. The build also needs Python 3.10 or newer.

`icon/build.sh` compiles `icon/AppIcon.icon`; open it in Icon Composer to change the icon.

## Testing

The tests start their own apps and leave your phone alone. Every phone test uses CapDroid's engine: `CAPDROID_ENGINE`, or
`engine/build/out/home/bin/capdroid-engine`. `bridge/test/engine.sh` fails if that executable is missing. Each suite sets
`DROIDSIM_ROOT` to its own folder, so it does not touch `~/.apksim` or a phone that is already open.

```bash
python3 -B -m unittest discover -s bridge/test/engine  # which engine capdroid uses, and microG's settings
ENGINE="$PWD/engine/build/out/home/bin/capdroid-engine" engine/app/test/run.sh  # the engine by itself
bridge/test/run.sh          # Binder calls between two apps
bridge/test/life/run.sh     # background, return, process death
bridge/test/later/run.sh    # alarms, jobs and notifications of a closed app
bridge/test/apps/run.sh     # screens, sharing, links and broadcasts between three apps
bridge/test/install/run.sh  # installing and removing apps, on four phones without a window
bridge/test/touch/run.sh    # touches and pictures between an app and the window
bridge/test/camera/run.sh   # preview, photos and rotation, with a picture as the camera
bridge/test/photos/run.sh   # photos shared by four apps
bridge/test/vulkan/run.sh   # what an app finds that asks for Vulkan
bridge/test/zone/run.sh     # the time zone in Java, ICU and native code
bridge/test/permissions/run.sh  # permission questions and checks
bridge/test/settings/run.sh # the Settings app
bridge/test/video/run.sh    # playing and reading videos
bridge/test/tasks/run.sh    # several tasks in one app
bridge/test/sides/run.sh    # isolated services
bridge/test/finger/run.sh   # fingerprint prompt and keys
bridge/test/files/run.sh    # the file picker, Download and Documents
bridge/test/system/run.sh   # language, location, news from the system, alarms
bridge/test/edges/run.sh    # camera hole, side areas, three buttons on a turned phone
bridge/test/pip/run.sh      # picture-in-picture
bridge/test/speech/run.sh   # the Mac's voices
bridge/test/faults/run.sh   # null pointers and scripts in web pages
bridge/test/relay/run.sh    # the phone's own certificate
bridge/test/resize/run.sh   # the window's size while an edge or corner is dragged
bridge/test/home/run.sh     # shortcuts and widgets
bridge/test/desktop/run.sh  # windows, taskbar and mouse on the desktop
bridge/test/phones/run.sh   # the buttons beside the phone, recording, and a second phone
bridge/test/ending/run.sh   # nothing stays when a phone is ended from outside
bridge/test/crash/run.sh    # what CapDroid says when the phone crashes while it starts
bridge/test/debugger/run.sh # debuggers over adb
bridge/test/inspect/run.sh  # capdroid inspect: views, their properties, and the page and its server
bridge/test/studio/run.sh   # Android Studio's Layout Inspector, if Studio is installed
bridge/test/mirror/run.sh   # the phone in Android Studio's Running Devices; Studio is not needed
bridge/test/bars/run.sh     # status bar, navigation bar and volume, for older and newer apps
bridge/test/update/run.sh   # updates of the Mac app, with made-up releases; "run.sh github" also tries the real one
bridge/test/uiautomator/run.sh  # adb's uiautomator dump and screencap
```

### Test results

On 2 January 2027, at commit `b0506ae`, on a MacBook Air (M4, 16 GB) with macOS 26.6.2:

- All 50 suites of the bridge that were run passed. microG's suite was not run, as something it needs was missing.
- Of the tests that come with Android's runtime, 891 passed and 1 failed (`674-hiddenapi`, which failed before, too). Another 208 could not be
  built on this Mac.

### Benchmarks

`engine/benchmarks/run.sh` builds a small test app and measures the engine with it, apart from any phone that is open. Measure one thing at a
time, on a Mac that is otherwise quiet. The [README](../README.md#measurements) has the latest results.

```bash
engine/benchmarks/run.sh start          # to the first finished picture
engine/benchmarks/run.sh touch          # from a touch to the picture that shows it
engine/benchmarks/run.sh scroll list    # pictures a second while a finger drags and flings
HZ=120 engine/benchmarks/run.sh touch   # with another refresh rate
```
