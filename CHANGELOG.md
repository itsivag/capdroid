# Changelog

## 2.0.0, 2 January 2027

CapDroid.app 2.0.0, its window still 1.19.

CapDroid now runs apps on an engine of its own. Up to 1.22.7 it used Google's apksim.

**New**

- **CapDroid's own engine.** A host written in Rust starts each app in a process of its own, with Android 17's runtime and framework, built for
  macOS from the Android Open Source Project. See [The engine](README.md#the-engine).
- **Nothing from Google to install.** The Android CLI is not needed any more, and the first start no longer downloads apksim.
- Chromium's WebView is part of the download. The engine also runs OpenGL apps, media sessions, and services that an app puts in processes
  of their own.
- `adb shell monkey -p PACKAGE 1` opens the app on the phone, as `am start` does.
- `capdroid doctor` shows the version of the engine. `engine/benchmarks/run.sh` measures start, touch, scrolling, screenshots and idle apps.
  The README has the [results from one Mac](README.md#measurements).

**Speed and memory**

Measured with a small test app on a MacBook Air (M4, 16 GB). Larger apps take longer and need more.

- **Start:** 0.13 s to the app's first finished picture, once it is installed. An app's code is checked and prepared when it is installed.
- **Touch:** 12.6 ms from a touch to the picture that shows it (median, at 60 Hz).
- **Scrolling:** 60 pictures a second in three of four runs, 58.5 in the other.
- **Memory:** 35 MB for the test app, 58 MB for the home screen, and 47 MB for the phone's window right after opening. Apps share Android's
  prepared code, and give back the memory for drawing while nothing moves.
- Pictures go to the window without being copied in full, and a phone where nothing happens sleeps instead of looking for changes.

**Changed**

- CapDroid needs **macOS 14.4** or newer. Before, it was 14.0.
- The download is about 190 MB instead of 6, as the engine and WebView are in it. CapDroid takes about 600 MB in Applications.
- The download has the notices of all projects that the engine is built from, in `engine/NOTICES`.
- Building CapDroid from source now includes building the engine, which needs more tools and disk space. See
  [the engine's README](engine/README.md#building).

**Known limits**

- The engine is new and experimental. Many apps do not work on it yet, and some that ran on apksim may not. Please
  [report them](https://github.com/itsivag/capdroid/issues).
- There is no on-screen keyboard. Type on your Mac's.

**Updating**

- In 1.22.7, choose **Update to 2.0.0** in the menu bar icon's menu. Apps and data stay. Older versions: install this one over them by hand.

## 26 December 2026

CapDroid.app 1.22, its window still 1.19.

**New**

- CapDroid can update itself. When GitHub has a newer version, the menu bar icon's menu shows "Update to …". One click downloads and checks it,
  closes the phone and opens the new version. It looks once a day; "Check for Updates Daily" turns that off.
- Debuggers work with apps in the phone, over its adb device. An app whose manifest says `android:debuggable="true"` can be attached
  to while it runs, or started to wait for a debugger with `am start -D`. See [Debuggers](docs/guide.md#debuggers).
- `capdroid inspect`, a layout inspector: the app on screen with its view tree and the properties of each view, in your browser.
  `-o FILE.html` saves it as a page that works offline. Also as **Device > Inspect Layout** in the phone's window.
- The phone appears in Android Studio's Running Devices window, where you can see and use it.
- Android Studio's own Layout Inspector works with debuggable apps in the phone, for views and Compose, both in Running Devices and in its
  own window, and counts recompositions. See [Layout inspector](docs/guide.md#android-studios-layout-inspector).
- `adb shell uiautomator dump` and `adb exec-out screencap -p` work, so scripts and AI agents that drive a phone over adb can see its screen.

**Fixed**

- Apps could end with `SIGBUS` at `0x7000000104`, a fault in apksim's build of Android's runtime. A debugger ran into it on every
  "step out".

## 25 December 2026

CapDroid.app 1.22, its window still 1.19.

**New**

- `capdroid doctor` shows the version of the Android CLI, and says so when it is newer than the last one CapDroid was tested with.
- For developers: `bridge/test/cli/check.py` tells whether CapDroid works with the newest Android CLI. See `docs/development.md`.

**Fixed**

- When the phone crashed while it started, CapDroid showed only the size of the screen as the reason. Now it shows the crash itself, from
  the phone's log or from macOS's own crash report. Show Log has the end of the phone's log and the versions of macOS and the Android CLI,
  ready to put in an issue: home folders are left out.
- Ending `capdroid home` from outside, with `kill` or by closing its terminal window, left its apps and helpers running. Now everything ends
  with it, as with Ctrl-C, and a recording is saved.
- The releases 1.22.1 and 1.22.2 were each signed with a key of their own, so that a phone from another version did not start with them
  (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). From 1.22.3 on, all have the same key.
- In CapDroid from the disk image, Android refused to load two of CapDroid's libraries, as their files were writable
  (`Attempt to load writable file`). So apps that use Vulkan, or the camera from their own native code, could fail to start or crash.
- Scrolling is smoother, most of all on web pages. apksim threw away pictures that an app had finished a little late. Measured with the
  Wikipedia app on an M4 Mac with a 60 Hz display: a long article went from about 38 to 60 pictures a second, its home feed from 56 to 58.
- Reddit ended at each start. apksim starts an app's content providers in the wrong order, and Reddit's waited for each other. They now start in
  Android's order.

## 24 December 2026, tenth release

CapDroid.app 1.22, its window still 1.19.

**New**

- **A disk image to share:** `./make-dmg.sh` builds `out/CapDroid-1.22.dmg`, with a note about the first start. The README has a section on
  installing it.
- If the Android CLI or Apple's command line tools are missing, or macOS blocks a part of CapDroid, the menu bar app now says so and
  helps to fix it.

## 24 December 2026, ninth release

CapDroid.app 1.21, its window 1.19.

**Fixed**

- A screen recording of more than five seconds could end with "The recording could not be saved", and only its first five seconds were kept.
  This happened when little moved on the screen.

## 24 December 2026, eighth release

CapDroid.app 1.20, its window 1.18.

**New**

- **Screen recorder:** the round button beside the phone, or Device > Record Screen (Shift+Cmd+R), records the phone's screen as an MP4.
  It is saved where your screenshots go. There is no sound yet. Closing the phone while it records saves the video too.

**Changed**

- The buttons beside the phone are now at its lower right.

**Fixed**

- File > New Window right after closing a phone could open the next number instead of the phone you closed.

## 24 December 2026, seventh release

CapDroid.app 1.19, its window 1.17.

**New**

- **Buttons beside the phone:** Back, Home, Recent Apps and Take Screenshot, on the right. The screenshot button is no longer in the
  title bar.
- **More than one phone:** File > New Window (Cmd+N), or `capdroid new`, opens another phone with its own apps, data and settings.
  `capdroid --phone 2 …` sends a command to the second one.
- The icon is now green, like Android's mascot. The cap is still blue.

**Fixed**

- Home did nothing while Recent Apps was open. This was also so in the menu.
- A phone closed right after it opened could leave its adb helper running.

## 24 December 2026, sixth release

CapDroid.app 1.18, its window 1.16, launcher 2.7.

**Now called CapDroid**

- New name and icon. The command is `capdroid`, the device in adb and Android Studio is `capdroid`, and the menu bar app is `CapDroid.app`.
- Your apps and data stay where they are, in `~/.apkbox`.
- The title bar always shows. The option for it is gone.
- CapDroid now has a licence (Apache 2.0), credits, and a note on how it uses apksim.

**Less memory**

| | Before | Now |
|---|---|---|
| Home screen, microG on | 1,075 MB | 300 MB |
| One app open (Gallery) | 1,385 MB | 505 MB |
| Five apps open, one with Play services | 2,780 MB | 1,870 MB |

- The `android` command no longer waits next to every app.
- microG runs only while an app uses Play services, and for 2 minutes after. With push messages on, it still runs all the time.
- Up to 4 apps stay in the background. The phone ends the others, and they come back where you were. `capdroid background N` changes the number.
- An app's program code is read from a file in `~/.apkbox/code`, so that macOS can drop it from memory.
- The home screen gives back its graphics memory at rest, and only the skin on show is loaded.
- `capdroid memory` shows what each part of the phone uses.

**New**

- **Desktop:** Device > Screen Size > Desktop, with app windows, a taskbar, and a launcher made for it.
- **Shortcuts and widgets** on the home screen. Touch and hold an app, or an empty place.

**Fixed**

- An app that asks for a file right after it starts always finds what it kept, and no longer what it was given only for last time.

## 24 December 2026, fifth release

**New**

- **Permissions:** newly installed apps ask as on Android. Apps you already had keep theirs. `apkbox permissions APP [grant|revoke PERMISSION]`
- **Settings app** on the phone: apps, permissions, notifications, storage, display, location, language.
- **Video:** H.264 and H.265 play, with previews. VP9, AV1, HLS and recording do not work.
- **Tasks:** an app can have several, as on Android.
- **Isolated services** run in a process of their own.
- The Pixel Tablet's frame is black. Android Studio has it only in white.

**Fixed**

- On the home screen, the icons of notifications no longer overlap the clock.
- An app that asks for another app right after it starts no longer fails when the Mac is busy.
- Resizing the window is smooth. At a corner it used to jump back and forth, most with the Pixel 10 Pro Fold. Turning the phone and choosing
  another screen size are animated.
- `apkbox tap` finds buttons by their description, such as icons without text.
- The screen no longer sticks out of the rounded corners of the Pixel 10, 10 Pro and 10 Pro XL.

## 24 December 2026, fourth release

Apkbox.app 1.14, Apkbox Home.app 1.16.

- Google's Pixel skins from Android Studio, by name: `apkbox skin pixel_10_pro_xl pixel_10_pro_fold pixel_tablet`. The side buttons of the Pixel 10 models work.
- Skins that are drawn lying on their side, such as the Pixel Tablet's, work.
- A camera in the screen's corner no longer covers the clock or the battery.

## 24 December 2026, third release

Apkbox.app 1.13, Apkbox Home.app 1.15.

- The title bar has only the screenshot button. Rotate and Screen Size are in the Device menu, Hide Skin in the View menu.

## 24 December 2026, second release

Apkbox.app 1.12, Apkbox Home.app 1.14, launcher 2.5.

**New**

- **Fingerprint:** apps can ask for one; press the sensor in the prompt. Touch ID is not used. `apkbox fingerprint on|off`
- **Files:** Android's file picker, and Download and Documents folders shared by all apps, in `~/.apkbox/files`. `apkbox files`, `apkbox files add FILE…`
- **Picture-in-picture:** a small picture to drag, with buttons.
- **Language, text size and location** for the whole phone, at once also in open apps. `apkbox language`, `apkbox textsize`, `apkbox location`
- **System events:** apps hear that the phone has started, and of changes of time, time zone, language, battery and power.
- **Speech:** apps speak with the Mac's voices.
- **Camera:** the old `android.hardware.Camera` works, zoom up to 8×, and previews fill their area without being stretched.
- **Screen edges:** apps know where the camera hole is and can keep side areas free of the back gesture. The three buttons move to the right on a turned phone.
- Apps on the phone find each other's network services (NSD).

**Fixed**

- Apps that ask for autofill, text classification, addresses for a location, battery details or translation no longer wait 5 to 60 seconds.
- Alarms that one app sets for another arrive, also when either is closed.
- Apps whose C++ code asks for a camera no longer crash; they find none.
- Dialogs move along when the system bars hide.

## 24 December 2026, first release

Apkbox.app 1.11, Apkbox Home.app 1.13.

- **Browser:** no more certificate warnings for sites that a company network re-signs. The phone has its own certificate for that; nothing of the Mac's is copied. `apkbox cert own on|off`
- **Fixed:** once an app had shown a web page, any null pointer error ended the app, even one that the app handles.
- **Fixed:** such an error on a background thread could freeze web pages for good.
- **Fixed:** apps could start before apkbox had put its parts in place.
