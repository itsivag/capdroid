<div align="center">

<img src="icon/CapDroid.png" width="128" alt="CapDroid icon">

# CapDroid

**Run Android apps on your Mac in a phone window, without an emulator.**

[![Release](https://img.shields.io/github/v/release/itsivag/capdroid)](https://github.com/itsivag/capdroid/releases/latest)
[![Licence](https://img.shields.io/github/license/itsivag/capdroid)](LICENSE)
![Platform](https://img.shields.io/badge/platform-macOS%2014%2B%20(Apple%20silicon)-lightgrey)

[Website](https://capdroid.xyz/) · [Download](https://github.com/itsivag/capdroid/releases/latest) · [User guide](docs/guide.md) · [Changelog](CHANGELOG.md) · [Report a bug](https://github.com/itsivag/capdroid/issues)

<img src="videos/2-four-phones.jpg" width="800" alt="Four CapDroid phones running side by side on a Mac">

</div>

CapDroid is a small Android phone for macOS. It is built on the `apksim` command in Google's
[Android CLI](https://developer.android.com/tools/agents/android-cli), a hidden, experimental feature that runs a single Android app as
a Mac process. CapDroid adds the rest of the phone: a home screen, recent apps, notifications, sharing between apps, and an adb connection.

**Two programs are called apksim.** The open source project [aglose/apksim](https://github.com/aglose/apksim) is a separate program with
the same name, and CapDroid does not use it. Everywhere else on this page and in the guide, "apksim" means
Google's command.

**How is it different from an AVD?** An Android Virtual Device boots a complete Android system in a virtual machine. CapDroid has no
virtual machine and no system image: each app is an ordinary Mac process.

| | AVD (Android Emulator) | CapDroid |
|---|---|---|
| **Runs** | A full Android system in a virtual machine | Each app as its own macOS process |
| **Setup** | A system image for each Android version | No system image; apksim comes through the Android CLI |
| **Memory** | A set amount of RAM for the whole virtual device | About 300 to 420 MB on the home screen, plus what each open app uses |
| **Android version** | The one you choose | Only the one that apksim comes with |
| **Google Play services** | Google's own, in images that include them | [microG](https://microg.org), a free replacement |
| **`screencap`, `uiautomator dump`** | Yes | Yes, for the app on screen |
| **Debugger** | Yes | Java and Kotlin, for [debuggable apps](docs/guide.md#debuggers) |
| **Android Studio's Layout Inspector** | Yes | Yes, for [debuggable apps](docs/guide.md#android-studios-layout-inspector) |
| **Best for** | Final testing, debugging, older Android versions | Trying apps quickly, and how they work together |

**What does it add to Google's apksim?** Google's `apksim` command shows one app in a window of its own. CapDroid adds:

- a home screen, recent apps, gestures, notifications, widgets and a Settings app
- several apps in one phone, which can share, open each other's screens, and use each other's services and broadcasts
- an app lifecycle as on Android: apps go to the background, are ended and restored, and wake for alarms and jobs
- permission questions, a file picker, and photos and files that all apps share
- microG, a browser, a camera and a gallery
- H.264 and H.265 video, picture-in-picture and splash screens
- Android Studio's debugger and Layout Inspector, and a layout inspector in your browser
- several phones at once, and tablet and desktop sizes

See the [full comparison with Google's apksim](docs/guide.md#compared-with-apksim).

> [!WARNING]
> CapDroid is unofficial and experimental. It depends on an undocumented part of the Android CLI, and any update of the CLI can break it.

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
- Google's [Android CLI](https://developer.android.com/tools/agents/android-cli/download). CapDroid is tested with version 1.1.17205650; older 1.0 versions do not have apksim, so run `android update` first.
- Python 3.9 or newer. The one in Apple's command line tools is fine (`xcode-select --install`).

### Install

1. Download the DMG from the [latest release](https://github.com/itsivag/capdroid/releases/latest), open it and drag CapDroid to Applications.
2. Open CapDroid. macOS blocks it, because the app is not notarized by Apple. Click **Done**, not **Move to Trash**.
3. Go to **System Settings > Privacy & Security**, scroll down to **Security** and click **Open Anyway**.
   macOS warns you once more and asks for your Mac's password.

   <img src="docs/open-anyway.png" width="482" alt="The Security section of System Settings. It says that CapDroid was blocked to protect your Mac, with an Open Anyway button beside it.">

If the button is not there, open CapDroid once more and look again; macOS shows it only for about an hour.

macOS asks this once for each version that you download yourself. The release notes list the SHA-256 of the DMG, so you can check your download first with
`shasum -a 256`.

The first start takes a few minutes. It downloads apksim, microG, and a browser, camera and gallery app (about 160 MB, plus apksim).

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

You need the Android SDK (platform 36, build-tools 36.0.0 and an NDK), a JDK and Xcode's command line tools.

```bash
git clone https://github.com/itsivag/capdroid.git
cd capdroid
launcher/build.sh && bridge/build.sh && screen/build.sh && ./make-mac-app.sh
open menubar/CapDroid.app
```

See [Development](docs/development.md) for how CapDroid works, what each folder contains and how to run the tests.

## Limitations

- An app that fails in apksim because something is missing there usually fails in CapDroid too, for example one that needs Vulkan.
- UiAutomator test servers and most uses of `run-as` do not work over adb. Debuggers work only with Java and Kotlin code of debuggable apps.
- Apps are less separated from each other and from your Mac than on a real phone. Only install APKs you trust.
- CapDroid is not a certified Android device. Do not use it as the only test before a release, or for anything secret.
- On x86_64 Linux, the commands that run and test single apps should work, but the phone window does not. Linux is not tested.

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

- It contains no Google code. The Android CLI downloads apksim from Google to your Mac.
- It turns on apksim with a hidden setting (`ANDROID_CLI_APKSIM=1`), loads its own library into the apps that apksim runs, and changes some
  of apksim's behaviour in memory. It changes none of Google's files. To save memory, it ends the helper process that the CLI leaves
  waiting next to each app.
- Google's [Android SDK terms](https://developer.android.com/studio/terms) may apply. Among other things, they restrict modifying and
  reverse engineering the SDK. Check for yourself whether your use is allowed; this is not legal advice.

Android is a trademark of Google LLC.

## Licence

[Apache License 2.0](LICENSE). See also [NOTICE](NOTICE).
