<div align="center">

<img src="icon/CapDroid.png" width="128" alt="CapDroid icon">

# CapDroid

**Run Android apps on your Mac in a phone window, without an emulator.**

[![Release](https://img.shields.io/github/v/release/itsivag/capdroid)](https://github.com/itsivag/capdroid/releases/latest)
[![Licence](https://img.shields.io/github/license/itsivag/capdroid)](LICENSE)
![Platform](https://img.shields.io/badge/platform-macOS%2014%2B%20(Apple%20silicon)-lightgrey)

[Download](https://github.com/itsivag/capdroid/releases/latest) · [User guide](docs/guide.md) · [Changelog](CHANGELOG.md) · [Report a bug](https://github.com/itsivag/capdroid/issues)

<img src="videos/2-four-phones.jpg" width="800" alt="Four CapDroid phones running side by side on a Mac">

</div>

CapDroid is a small Android phone for macOS. It is built around **apksim**, a hidden, experimental feature of Google's
[Android CLI](https://developer.android.com/tools/agents/android-cli) that runs a single Android app as a Mac process. CapDroid adds
the rest of the phone: a home screen, recent apps, notifications, sharing between apps, and an adb connection.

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
- **Automated checks**: start many APKs on several device types and get screenshots and a report

## Demos

| | |
|---|---|
| [![Meet CapDroid](videos/1-meet-capdroid.jpg)](videos/1-meet-capdroid.mp4)<br>Install and launch apps with adb | [![Four phones, one Mac](videos/2-four-phones.jpg)](videos/2-four-phones.mp4)<br>Several phones at once |
| [![One phone, every size](videos/3-every-size.jpg)](videos/3-every-size.mp4)<br>Phone, foldable, tablet and desktop | [![Apps that talk to each other](videos/4-apps-talk.jpg)](videos/4-apps-talk.mp4)<br>Sharing, deep links and broadcasts |

## Installation

### Requirements

- A Mac with Apple silicon and macOS 14 or newer
- Google's [Android CLI](https://developer.android.com/tools/agents/android-cli/download). CapDroid is tested with version 1.1.17205650; older 1.0 versions do not have apksim, so run `android update` first.
- Python 3.9 or newer. The one in Apple's command line tools is fine (`xcode-select --install`).

### Install

1. Download the DMG from the [latest release](https://github.com/itsivag/capdroid/releases/latest), open it and drag CapDroid to Applications.
2. Open CapDroid. macOS blocks it, because the app is not notarized by Apple. Close the message.
3. Go to **System Settings > Privacy & Security**, scroll down and click **Open Anyway**.

macOS asks this once for each version. The release notes list the SHA-256 of the DMG, so you can check your download first with
`shasum -a 256`.

The first start takes a few minutes. It downloads apksim, microG, and a browser, camera and gallery app (about 160 MB, plus apksim).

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
- `screencap`, `uiautomator`, `run-as` and debuggers do not work over adb.
- Apps are less separated from each other and from your Mac than on a real phone. Only install APKs you trust.
- CapDroid is not a certified Android device. Do not use it as the only test before a release, or for anything secret.
- On x86_64 Linux, the commands that run and test single apps should work, but the phone window does not. Linux is not tested.

The guide has the [full list](docs/guide.md#limits) and a [comparison with apksim](docs/guide.md#compared-with-apksim).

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
