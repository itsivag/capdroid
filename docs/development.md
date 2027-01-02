# Development

## How it works

apksim runs one app per process, so every app on the phone is an apksim process without a window.

| Part | What it does |
|---|---|
| `capdroid` | One Python file without dependencies. Starts and stops the apps, wakes closed ones, and is the adb device. |
| `launcher/` | The home screen, notification tray and quick settings: an ordinary Android app, `launcher.apk`. |
| `screen/` | The phone's window, `CapDroid.app`: shows the app in front, and draws splash screens, gestures, recent apps, pop-ups and skins. |
| `bridge/` | A small library loaded into every app: touches and pictures for the window, lifecycle, notifications, and Binder calls, screens and broadcasts between apps. See [bridge/README.md](../bridge/README.md). |
| `menubar/`, `icon/` | The menu bar app, `menubar/CapDroid.app`, which carries all of the above, and the cap. |
| `testapp/` | A small demo app. |
| `site/` | The website: one page, without a build step. `python3 -m http.server -d site` shows it; `.github/workflows/pages.yml` publishes it. |

No file of apksim is changed.

## Building

In a fresh clone, run these in this order; after a change, only what applies. It takes the Android SDK (platform 36,
build-tools 36.0.0 and an NDK), a JDK (Android Studio's is found by itself) and Xcode's command line tools.

```bash
launcher/build.sh      # the home screen
bridge/build.sh        # the library; screen/build.sh puts it into CapDroid.app
screen/build.sh        # the window
./make-mac-app.sh      # the menu bar app, with a copy of all of the above
./make-dmg.sh          # out/CapDroid-VERSION.dmg, to publish; it runs make-mac-app.sh first
```

On GitHub, `gh workflow run release.yml` does all this with the `main` branch and publishes the disk image as a release
(`.github/workflows/release.yml`). A push does not publish anything. The version is the one in `make-mac-app.sh` and the number of the run, for example 1.22.7.

`icon/build.sh` compiles `icon/AppIcon.icon`; open it in Icon Composer to change the icon.

## Testing

The tests start their own apps and leave your phone
alone; run them after an update of the Android CLI:

```bash
bridge/test/run.sh          # Binder calls between two apps
bridge/test/life/run.sh     # background, return, process death
bridge/test/later/run.sh    # alarms, jobs and notifications of a closed app
bridge/test/apps/run.sh     # screens, sharing, links and broadcasts between three apps
bridge/test/install/run.sh  # installing and removing apps, on four phones without a window
bridge/test/touch/run.sh    # touches and pictures between an app and the window
bridge/test/camera/run.sh   # preview, photos and rotation, with a picture as the camera
bridge/test/microphone/run.sh   # who hears the microphone; listens to the real one, so your terminal needs the permission and the lid has to be open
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
bridge/test/cli/run.sh      # the check below, with a made-up version of apksim
```

## When Google updates the Android CLI

```bash
bridge/test/cli/check.py
```

This asks Google which Android CLI is the newest. If CapDroid was not tested with it, it asks before downloading that version (about 350 MB)
into a folder in `/tmp`, and tries it there. Your installed CLI and your phone stay as they are. It

1. looks up the names of Google's internal classes, methods and fields that the bridge uses, and lists what is gone or has changed, and
   where the bridge uses it;
2. runs four of the tests above, `run.sh`, `apps`, `life` and `install`. One that fails gets a second try.

It takes a few minutes and is not complete: a method can keep its name and do something else, and it does not try adb. So if it passes, run
`android update` and all the tests above. If they pass too, `check.py save` notes the version in `capdroid`, for `capdroid doctor`, and the
names in `bridge/test/cli/names.txt`. Change the version in `README.md` and `docs/guide.md` as well. Also run `check.py save` when the
bridge uses other names than before; `check.py installed` tells you.

`check.py installed` does the same with a copy of the version on this Mac, without a download.

On GitHub, `.github/workflows/android-cli.yml` compares only the version numbers, once a day. It fails when there is a new one.
