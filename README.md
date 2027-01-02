<div align="center">

<img src="icon/CapDroid.png" width="128" alt="CapDroid icon">

# CapDroid

**An Android simulator for Mac. It runs Android apps without a virtual machine.**

[![Release](https://img.shields.io/github/v/release/itsivag/capdroid)](https://github.com/itsivag/capdroid/releases/latest)
[![Licence](https://img.shields.io/github/license/itsivag/capdroid)](LICENSE)
![Platform](https://img.shields.io/badge/platform-macOS%2014%2B%20(Apple%20silicon)-lightgrey)

[Website](https://capdroid.xyz/) · [Download](https://github.com/itsivag/capdroid/releases/latest) · [User guide](docs/guide.md) · [Changelog](CHANGELOG.md) · [Report a bug](https://github.com/itsivag/capdroid/issues)

<img src="videos/2-four-phones.jpg" width="800" alt="Four CapDroid phones running side by side on a Mac">

</div>

CapDroid is an Android simulator for Macs with Apple silicon. Its own engine, built from the Android Open Source Project (AOSP), runs
each Android app as a Mac process. Around the apps there is a whole phone in a window: a home screen, recent apps, notifications, sharing
between apps, and an adb connection.

**How is it different from an AVD?** An Android Virtual Device boots a complete Android system in a virtual machine. CapDroid has no
virtual machine and no system image: each app is an ordinary Mac process.

| | AVD (Android Emulator) | CapDroid |
|---|---|---|
| **Runs** | A full Android system in a virtual machine | Each app as its own macOS process |
| **Setup** | A system image for each Android version | No system image; CapDroid brings its own engine |
| **Memory** | A set amount of RAM for the whole virtual device | No fixed amount: each part and each open app uses its own ([measured](#measurements)) |
| **Android version** | The one you choose | Only the one that CapDroid's engine is built with (Android 17) |
| **Google Play services** | Google's own, in images that include them | [microG](https://microg.org), a free replacement |
| **`screencap`, `uiautomator dump`** | Yes | Yes, for the app on screen |
| **Debugger** | Yes | Java and Kotlin, for [debuggable apps](docs/guide.md#debuggers) |
| **Android Studio's Layout Inspector** | Yes | Yes, for [debuggable apps](docs/guide.md#android-studios-layout-inspector) |
| **Best for** | Final testing, debugging, older Android versions | Trying apps quickly, and how they work together |

**What does the simulated phone have?** Besides running each app, CapDroid provides:

- a home screen, recent apps, gestures, notifications, widgets and a Settings app
- several apps in one phone, which can share, open each other's screens, and use each other's services and broadcasts
- an app lifecycle as on Android: apps go to the background, are ended and restored, and wake for alarms and jobs
- permission questions, a file picker, and photos and files that all apps share
- microG, a browser, a camera and a gallery
- H.264 and H.265 video, picture-in-picture and splash screens
- Android Studio's debugger and Layout Inspector, and a layout inspector in your browser
- several phones at once, and tablet and desktop sizes

> [!WARNING]
> CapDroid is unofficial and experimental. Its engine is still in development, and many apps do not work on it yet.

> [!IMPORTANT]
> This page describes the `main` branch. The latest download, 1.22.7, is older than CapDroid's own engine: it runs apps with `apksim` from
> Google's [Android CLI](https://developer.android.com/tools/agents/android-cli/download). To use the new engine now,
> [build CapDroid from source](#building-from-source).

## The engine

Up to version 1.22.7, CapDroid used Google's apksim to run apps. Now it has an engine of its own, in [`engine/`](engine/README.md):

- **Android's own code:** ART, the runtime that runs an app's code, and Android's framework, both from the Android 17 sources of AOSP and
  built for macOS. WebView is Chromium's, as AOSP publishes it.
- **A host written in Rust:** it installs apps, starts each one in a process of its own, and answers adb.
- **No Google tools at run time:** CapDroid needs neither the Android CLI nor a system image.

### Measurements

These are results from one Mac with a small test app, not a promise for other Macs or larger apps.

| What | Result |
|---|---|
| **App start**, to the first finished picture | 0.13 s (median), once the app is installed. Installing and starting it the first time took 1.16 s. |
| **Touch**, to the picture that shows it | 12.6 ms (median) and 19.1 ms (95th percentile) at 60 Hz |
| **Scrolling a list** | 60 pictures a second at 60 Hz in three of four runs, 58.5 in the other. The app needed about 3 ms for each (median). |
| **Memory** | Test app 35 MB, home screen 58 MB, the phone's window 47 MB right after opening |

Measured on 2 January 2027 on a MacBook Air (M4, 16 GB) with macOS 26.6.2, at commit `b0506ae`. Start, touch and scrolling come from
`engine/benchmarks/run.sh start`, `touch` and `scroll list`, which count a picture when it reaches CapDroid's window. When macOS then shows
it on the display is not measured. Memory is what macOS counts for each process. The phone's helper processes and other open apps come on top.

[Development](docs/development.md#test-results) has the test results.

## Features

- **Home screen** with gestures, recent apps, notifications, quick settings, shortcuts and widgets
- **Apps work together**: share sheet, deep links, services, content providers and broadcasts
- **adb**: install apps, start activities and send broadcasts from the terminal or Android Studio
- **Several phones at once**, each with its own apps and data
- **Phone, tablet and desktop sizes**, with support for Android emulator skins
- **Google Play services replacement** through [microG](https://microg.org)
- **Mac integration**: drag and drop to install, camera, clipboard, screenshots and screen recording
- **Android Studio's debugger**: attach it to a [debuggable app](docs/guide.md#debuggers), stop at breakpoints and read the values
- **Android Studio's Layout Inspector**: [views and Compose](docs/guide.md#android-studios-layout-inspector) on the phone's live screen in
  Running Devices, with recomposition counts
- **Layout inspector without Studio**: `capdroid inspect` shows the app's views and their properties in your browser, or saves them as
  one HTML file
- **Scripts and AI agents** can see the screen over adb, with `uiautomator dump` and `screencap`
- **Built-in updates**: one click in the menu bar
- **Automated checks**: start many APKs on several device types and get screenshots and a report

## Demos

Click a preview to watch the whole video.

| | |
|---|---|
| [![Meet CapDroid](videos/previews/1-meet-capdroid.gif)](videos/1-meet-capdroid.mp4)<br>Install and launch apps with adb | [![Four phones, one Mac](videos/previews/2-four-phones.gif)](videos/2-four-phones.mp4)<br>Several phones at once |
| [![One phone, every size](videos/previews/3-every-size.gif)](videos/3-every-size.mp4)<br>Phone, foldable, tablet and desktop | [![Apps that talk to each other](videos/previews/4-apps-talk.gif)](videos/4-apps-talk.mp4)<br>Sharing, deep links and broadcasts |
| [![Android Studio's debugger](videos/previews/6-debugger.gif)](videos/6-debugger.mp4)<br>Android Studio's debugger, stopped at a breakpoint | [![Android Studio's Layout Inspector](videos/previews/7-layout-inspector.gif)](videos/7-layout-inspector.mp4)<br>Layout Inspector, counting recompositions |

microG answers apps that ask for Google Play services. Here, a demo app gets a location, an advertising ID and the install referrer from it:

<img src="videos/5-microg.jpg" width="320" alt="A demo app in a CapDroid window. Google Play services are reported as available, and the app shows a location, an advertising ID of zeros and an install referrer.">

## Installation

### Requirements

- A Mac with Apple silicon and macOS 14 or newer
- Python 3.9 or newer. The one in Apple's command line tools is fine (`xcode-select --install`).
- For the current download, 1.22.7: Google's [Android CLI](https://developer.android.com/tools/agents/android-cli/download)

### Install

1. Download the DMG from the [latest release](https://github.com/itsivag/capdroid/releases/latest), open it and drag CapDroid to Applications.
2. Open CapDroid. macOS blocks it, because the app is not notarized by Apple. Click **Done**, not **Move to Trash**.
3. Go to **System Settings > Privacy & Security**, scroll down to **Security** and click **Open Anyway**.
   macOS warns you once more and asks for your Mac's password.

   <img src="docs/open-anyway.png" width="482" alt="The Security section of System Settings. It says that CapDroid was blocked to protect your Mac, with an Open Anyway button beside it.">

If the button is not there, open CapDroid once more and look again; macOS shows it only for about an hour.

macOS asks this once for each version that you download yourself. The release notes list the SHA-256 of the DMG, so you can check your download first with
`shasum -a 256`.

The first start takes a few minutes. It downloads microG, and a browser, camera and gallery app (about 160 MB). Version 1.22.7 also downloads apksim.

### Update

When there is a new version, the menu of the cap in the menu bar shows **Update to …**. One click downloads it from this page, checks it,
closes the phone and opens the new CapDroid. Your apps and data stay. **Check for Updates…** looks at once.

CapDroid asks GitHub once a day and sends nothing about you or your Mac. To stop that, turn off **Check for Updates Daily**. Versions up to 1.22.6
cannot do this yet: install the new one over them by hand.

### Command line

To use the `capdroid` command in a terminal, link it into a folder on your `PATH`:

```bash
mkdir -p ~/.local/bin && ln -s /Applications/CapDroid.app/Contents/Resources/capdroid ~/.local/bin/capdroid
```

### Uninstall

Quit CapDroid from its menu bar icon and move it to the Trash. Apps and data on the phone are in `~/.apkbox` and `~/.apksim`; delete
these folders too if you no longer need them.

## Usage

Open CapDroid and drop an APK on the phone, or use the command line:

```bash
capdroid home                               # open the phone
capdroid add app.apk                        # install an app
capdroid open-link https://example.com      # open a link on the phone
capdroid new                                # open another phone
capdroid inspect                            # inspect the layout of the app on screen
capdroid smoke a.apk b.apk -p phone,tablet  # test APKs and write a report
```

While it is open, the phone is also an adb device:

```bash
export ANDROID_SERIAL=capdroid.localhost:5584
adb install app.apk
adb shell am start -n PACKAGE/ACTIVITY
```

The [user guide](docs/guide.md) covers everything else, including gestures, skins, permissions, certificates and all commands.

## Building from source

You need about 20 GB of free disk space, the Android SDK (platforms 36 and 37.0, build-tools 36.0.0 and an NDK), JDK 21, Rust,
Python 3.10 or newer and Xcode's command line tools. The first [build of the engine](engine/README.md#building) downloads about 12 GB of Android's sources and takes a while.

```bash
git clone https://github.com/itsivag/capdroid.git
cd capdroid
engine/build.sh
launcher/build.sh && bridge/build.sh && screen/build.sh && ./make-mac-app.sh
open menubar/CapDroid.app
```

See [Development](docs/development.md) for how CapDroid works, what each folder contains and how to run the tests.

## Limitations

- Apps that need parts of Android the engine does not have yet do not work, for example one that needs Vulkan.
- UiAutomator test servers and most uses of `run-as` do not work over adb. Debuggers work only with Java and Kotlin code of debuggable apps.
- Apps are less separated from each other and from your Mac than on a real phone. Only install APKs you trust.
- CapDroid is a simulator, not a certified Android device. Do not use it as the only test before a release, or for anything secret.
- The engine runs only on Apple silicon Macs.

The guide has the [full list](docs/guide.md#limits).

## Contributing

Bug reports and pull requests are welcome. For a bug, please [open an issue](https://github.com/itsivag/capdroid/issues) with your macOS
version, the output of `capdroid doctor`, and the steps to reproduce it. Before a pull request, run the
[tests](docs/development.md#testing) that cover your change.

## Credits

CapDroid downloads these projects, unchanged, when the phone first opens. They are not part of this repository, and each keeps its own licence.

| Project | Licence | Used for |
|---|---|---|
| [microG](https://github.com/microg/GmsCore) | Apache 2.0 | Google Play services |
| [FOSS Browser](https://codeberg.org/Gaukler_Faun/FOSS_Browser) | GPL 3.0 or later | Browser |
| [Fossify Camera](https://github.com/FossifyOrg/Camera) | GPL 3.0 | Camera |
| [Fossify Gallery](https://github.com/FossifyOrg/Gallery) | GPL 3.0 | Gallery |

## Disclaimer

CapDroid is not made, endorsed or supported by Google. Please do not report its bugs to Google.

CapDroid's engine is built from the Android Open Source Project, whose code comes mostly from Google, and carries Chromium's WebView.
[`engine/source-lock.tsv`](engine/source-lock.tsv) lists every source with its exact version. See also [NOTICE](NOTICE) and the
[notes on the sources](engine/docs/source-provenance.md).

Android is a trademark of Google LLC.

## Licence

[Apache License 2.0](LICENSE). See also [NOTICE](NOTICE).
