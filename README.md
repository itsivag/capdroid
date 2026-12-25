<img src="icon/CapDroid.png" width="128" alt="CapDroid: a blue baseball cap on Android green">

# CapDroid

**A tiny Android phone that lives in your Mac. It wears a cap. It does not need an emulator.**

Drop an APK on it and the app moves in: with a home screen, neighbours to share things with, notifications to ignore, and
a back gesture that goes back. Poke it with the mouse, the command line or `adb`. It has no feelings, but it does have a
lifecycle.

Under the cap sits **apksim**, a hidden, experimental feature of Google's
[Android CLI](https://developer.android.com/tools/agents/android-cli) that runs one Android app as an ordinary process on
your computer. One lonely app, no home, no friends. CapDroid builds the rest of the phone around it. It contains no Google code and
is not made by Google. (The cap is ours.)

> **Unofficial and experimental.** CapDroid depends on a part of the Android CLI that Google hides and does not document. Any update of
> the CLI can break it. Read [the small print](#the-small-print) before you build anything important on top of it.

- [Install](#install)
- [Videos](#videos)
- [Quick start](#quick-start)
- [Compared with apksim](#compared-with-apksim)
- [Using the phone](#using-the-phone)
- [More than one phone](#more-than-one-phone)
- [Installing and removing apps](#installing-and-removing-apps)
- [Links, broadcasts and adb](#links-broadcasts-and-adb)
- [microG](#microg)
- [Browser](#browser)
- [Camera](#camera)
- [Photos and gallery](#photos-and-gallery)
- [Files](#files)
- [Permissions and Settings](#permissions-and-settings)
- [Language, text size and location](#language-text-size-and-location)
- [Fingerprint and speech](#fingerprint-and-speech)
- [Added certificates](#added-certificates)
- [Memory](#memory)
- [Commands](#commands)
- [How it works](#how-it-works)
- [Building](#building)
- [Limits](#limits)
- [The small print](#the-small-print)
- [Credits](#credits)
- [Licence](#licence)

## Install

*One drag, one stern look from macOS.*

You need an Apple silicon Mac with macOS 14 or newer, Google's free
[Android CLI](https://developer.android.com/tools/agents/android-cli/download), and Apple's command line tools for Python (macOS offers
to install them).

1. Download `CapDroid-….dmg` from this project's Releases page on GitHub, open it and drag CapDroid to Applications.
2. Open CapDroid. macOS says that it cannot check the app, because CapDroid is not registered with Apple. Close the message.
3. Open System Settings > Privacy & Security, scroll down and click **Open Anyway**. Then click **Open**.

macOS asks this once for each version. Only do it for a copy from this project's own page; the release notes should give its SHA-256, which
`shasum -a 256 CapDroid-….dmg` shows too.

A cap appears in the menu bar and the phone opens. The first time takes a few minutes, because it downloads apksim, microG (113 MB), and a
browser, camera and gallery (49 MB).

For the `capdroid` command in a terminal, make a link to the one in the app:

```bash
mkdir -p ~/.local/bin && ln -s /Applications/CapDroid.app/Contents/Resources/capdroid ~/.local/bin/capdroid
```

If your terminal does not find it, add `~/.local/bin` to your `PATH`.

**Remove it:** click the cap, choose Quit CapDroid, and move the app to the Trash. Your phone's apps and data are in `~/.apkbox` and
`~/.apksim`.

## Videos

*Four short films. No sound, so they are safe in meetings.*

<table>
<tr><td width="50%"><a href="videos/1-meet-capdroid.mp4"><img src="videos/1-meet-capdroid.jpg" width="400" alt="Video: Meet CapDroid"></a><br><b><a href="videos/1-meet-capdroid.mp4">Meet CapDroid</a></b> (52 s)<br>Install and launch apps with <code>adb</code></td><td width="50%"><a href="videos/2-four-phones.mp4"><img src="videos/2-four-phones.jpg" width="400" alt="Video: Four phones, one Mac"></a><br><b><a href="videos/2-four-phones.mp4">Four phones, one Mac</a></b> (44 s)<br>Several phones at once, and the memory they use</td></tr>
<tr><td><a href="videos/3-every-size.mp4"><img src="videos/3-every-size.jpg" width="400" alt="Video: One phone, every size"></a><br><b><a href="videos/3-every-size.mp4">One phone, every size</a></b> (36 s)<br>Phone, foldable, tablet and desktop layouts</td><td><a href="videos/4-apps-talk.mp4"><img src="videos/4-apps-talk.jpg" width="400" alt="Video: Apps that talk to each other"></a><br><b><a href="videos/4-apps-talk.mp4">Apps that talk to each other</a></b> (51 s)<br>Sharing, Binder, deep links, broadcasts, inline replies</td></tr>
</table>

## Quick start

*From the source code: bare-headed to capped in a few commands.*

You need the Android CLI, Python 3.9 or newer (macOS's own is fine), and an Apple silicon Mac with macOS 14 or newer. The repository
holds only source code, so build the parts first; [Building](#building) says what that takes. If you would rather not, [install](#install) the
finished app.

On x86_64 Linux, the commands that run and test single apps should work, but the phone window does not; Linux is not tested.

```bash
git clone https://github.com/itsivag/capdroid.git && cd capdroid
launcher/build.sh && bridge/build.sh && screen/build.sh && ./make-mac-app.sh
```

Then:

```bash
./capdroid doctor          # check the setup; downloads apksim on first use
./capdroid add app.apk     # put an app on the home screen; or drop the file on the phone
./capdroid home            # open the phone; the first time, this also downloads microG (113 MB), and a browser, camera and gallery (49 MB)
```

Allergic to terminals? Open **menubar/CapDroid.app**. It hangs a cap in the menu bar that opens, shows and closes the phone, and can start
when you log in.

To use `capdroid` from anywhere, copy `capdroid`, `launcher.apk` and the `CapDroid.app` next to them (the phone's window, not the one in
`menubar/`) together into a folder on your `PATH`.

## Compared with apksim

apksim describes itself as "No home screen, no system UI: just the app". We read that as a to-do list:

| | apksim | CapDroid |
|---|---|---|
| **What you see** | One app in a window of its own | A phone with a home screen; apps open in the same window |
| **While an app starts** | No splash screen | Its own splash screen, as on Android 12 and later |
| **Status and navigation bar** | Fixed strips over the app, without a clock; hiding them or changing their icons does nothing | Apps draw behind them, choose dark or light icons, hide them, and bring them back with a swipe |
| **Volume** | The keys change it, and nothing shows it | A panel as on Android; all apps share one volume |
| **Several apps** | Separate processes that don't know about each other | Recent apps, and gestures to switch between them |
| **Opening another app's screen** | No; an app can only start its own | Yes, with results |
| **Shortcuts and widgets** | None | [On the home screen](#using-the-phone) |
| **Desktop** | None | A [screen size](#using-the-phone) with app windows and a taskbar |
| **Share sheet, "Open with"** | None; a share goes straight to the app itself if it can take it | Yes, with all installed apps that can take it |
| **Links the app doesn't take** | `http`, `https`, `mailto` and `geo` open on the Mac | Open in the phone's app that takes them; other `http` and `https` links open in the phone's [browser](#browser) |
| **Services, providers and broadcasts of other apps** | No | Yes; a closed app starts for it |
| **Installing apps** | By command | Also by dropping files on the window, from the Finder, and from [apps on the phone](#installing-and-removing-apps); the phone asks first |
| **Going to the background** | Never; the app is always in front | Paused and stopped on Home, Recents, app switch and screen off |
| **After the last screen closes** | The process ends | It stays for a while, as on Android |
| **Many apps open** | Each one stays in memory | Up to 4 in the background; the others end and [come back where you were](#memory) |
| **Alarms and jobs** | While the app runs | Also wake closed apps, while the phone is open |
| **Notifications** | As Mac notifications, if asked for (`--desktop-notifications`) | A tray and pop-ups, with buttons, replies and progress; they stay when the app closes |
| **Google Play services** | None | A free replacement, [microG](#microg), on by default |
| **Browser** | None | [FOSS Browser](#browser), on by default |
| **Camera** | None | The Mac's, or a picture, for all apps that use Android's camera from Java or Kotlin; a [camera app](#camera) |
| **Photos** | Every app has its own folders, and the shared list of photos is always empty | [One folder for all apps](#photos-and-gallery), a gallery, and choosing a photo in other apps |
| **Files** | Every app has its own folders, and there is no file picker | [Shared Download and Documents](#files), and Android's file picker |
| **Permissions** | All granted, nothing asks | [Android's questions](#permissions-and-settings), and a Settings app |
| **Video** | Not decoded | H.264 and H.265 play, with previews |
| **Fingerprint** | Says there is a sensor, but the prompt never answers | [A sensor to press](#fingerprint-and-speech) |
| **Language, text size, location** | Fixed for each app when it starts | [Change for the whole phone at once](#language-text-size-and-location) |
| **News from the system** | None | Apps hear that the phone has started, and of the time, time zone, language, battery and power |
| **Picture-in-picture** | None | A small picture that you can drag |
| **Speech** | None | Apps speak with the Mac's voices |
| **Null pointer errors** | End the app once it has shown a web page, even if it handles them | Handled as on Android |
| **Time zone** | Always UTC, except in an app's own C or C++ code | The Mac's |
| **Vulkan** | Missing; apps built with it do not start | There, but finds no graphics chip, so that apps can turn to OpenGL |
| **Added certificates** | None | [Yes](#added-certificates), separate from the Mac's |
| **adb** | Yes, by running its `adbd` command | Built in while the phone is open; also links, intents with extras and `am broadcast` |
| **Finding things on screen** | View tree as JSON; taps by coordinates | Also taps by text, description or id |
| **Checking many APKs** | One at a time | `smoke`: many APKs on several device types, with screenshots and a report |
| **Device types** | Phone, small phone, foldable, tablet, TV, watch, car | All of those with `run`, `start` and `smoke`; phone and tablet sizes in the phone window |
| **Smoothness** | Draws straight to its window | The phone window shows each picture the app draws, up to 120 a second if the Mac's display does |
| **Java debugger** | `--debug` | With `capdroid run app.apk -- --debug`; not in the phone window |

**Use apksim, or `capdroid run`,** for one app by itself, for games, or to attach a debugger.
**Use the phone** when it matters how an app behaves among others: sharing, links, notifications, being sent to the
background, or work it does while closed.

Everything apksim can do is still there: `./capdroid raw -- …` passes a command straight to it, and options after `--` in
`run` and `start` go to it too.

Both use the same Android runtime, so an app that fails in apksim because something is missing there usually fails in CapDroid as
well. An app that needs Vulkan and cannot do with OpenGL is one example.

## Using the phone

If you have held a phone in the last ten years, you are fully trained.

**Gestures** work as on Android. Drag with the mouse, or with two fingers on the trackpad:

| To | Do this |
|---|---|
| Go home | Swipe up from the bottom edge |
| See recent apps | Swipe up from the bottom edge and hold |
| Switch to the last app | Swipe along the bottom edge |
| Go back | Swipe in from the left or right edge, press Esc, or right-click |
| Open notifications | Swipe down from the status bar |
| See all apps, or search | Swipe up on the home screen |
| Close an app | Swipe it up in recent apps, or swipe to the end for Clear all |
| Move an icon, uninstall an app, change the wallpaper | Press and hold it |

Pinch works too. Prefer buttons? Back, Home and Recent Apps are beside the phone, at the lower right. View > Show Navigation Buttons brings back the three buttons on the screen; apps that are open follow once they are reopened. Every
command is also in the menu bar, with a short guide under Help.

**Status and navigation bar.** The app in front decides about them, as on Android: whether it draws behind them (always, if it
targets Android 15 or later), their colours in older apps, dark or light icons, and whether they show. In an app that hides them, the first
swipe from the edge brings them back, and the next one does what the table says. The handle turns dark or light by what is
behind it.

**Volume.** The keys on the skin and Device > Volume Up/Down show Android's panel. Drag it, or click its symbol to mute. The volume
is the same in all apps and is kept. An app can take the keys for itself.

**Picture-in-picture.** Drag the small picture, click it to open the app, or point at it for its buttons. There is one at a time, and
screenshots leave it out.

**Typing and copying.** Type on your keyboard. Cut and Copy put the text selected in an app on the Mac's clipboard (not
from password fields), and Paste types it.

**Notifications** are in a tray, also over an app. Click one to open it, swipe it away, or use its buttons and reply.
Important ones pop up for a few seconds. Quick settings are at the top of the tray: dark theme, rotate, screen size, and
volume with a second pull.

**Closed apps** run as on Android. An app starts for a moment, without a screen, when an alarm or job is due, you reply to
its notification, or another app needs it. It ends after about 30 seconds with nothing to do. Its jobs run at most every 15
minutes. Closing the window closes everything, like switching a phone off: waiting alarms, jobs and notifications are gone.

**Shortcuts and widgets.** Touch and hold an app to see its shortcuts. Apps can ask to add a shortcut or a widget to the home screen;
you confirm it first. For widgets, touch and hold an empty place on the home screen and choose *Widgets*, then tap one and *Add*,
or drag it to its place. Touch and hold a widget to move, resize or remove it. Widgets stay when you reopen the phone.

**Splash screens** follow Android 12 and later. The icon grows into a screen with the splash colour, icon (moving ones too) and
branding picture of the app's theme, by day and by night, and opens up from the top once the app has drawn. It shows the theme
of the app's first screen, also if a link opens another one. An app that still runs comes back without a splash. An exit animation that the app
makes itself (`setOnExitAnimationListener`) does not run. With Reduce Motion on in macOS, it only fades.

**Skins and screen sizes.**

```bash
./capdroid skin FOLDER                    # a standard Android emulator skin (a folder with a layout file)
./capdroid skin PHONE TABLET1 TABLET2     # several, to choose from
./capdroid skin pixel_10_pro_xl pixel_10_pro_fold pixel_tablet   # Google's, which come with Android Studio
./capdroid skin none                      # a plain window
```

- Switch sizes with Device > Screen Size (Cmd+1, Cmd+2, Cmd+3). The apps' screen changes
  with the skin: 720 pixels (411 dp) wide for a phone, 1260 pixels (720 dp) on the short side for a foldable or tablet,
  always at 280 dpi. Many apps restart their current screen then.
- The camera beside the phone, or Device > Take Screenshot (Cmd+S), saves the phone's screen without its frame, clock and
  handle, as a PNG where the Mac saves its own screenshots. Click the small picture that appears to see the file.
- The round button below it, or Device > Record Screen (Shift+Cmd+R), records the phone's screen as an MP4 in the same place. Click it
  again to stop. The title bar shows how long you have been recording. The video has the clock and Recent Apps in it, but no frame and no
  sound. If you turn the phone or change its size meanwhile, the video keeps its size and the screen is fitted into it.
- The power and volume buttons on the skin work, also on the Pixel 10 models. The Pixel Tablet's skin has none; use the Device menu. Hide Skin (Option+Cmd+S) leaves only the screen.
- The background around the phone is left out if the skin has an `outline` file. CapDroid adds one for the Galaxy S26 Ultra,
  Z Fold8 Ultra main screen, Tab S12+ and Tab S12 Ultra.

**Desktop.** Device > Screen Size > Desktop turns the phone into an Android desktop. Apps open in windows. Drag a window by its bar,
resize it at an edge or corner, drag it to a side for half the screen, or to the top to fill it. The taskbar has all apps, pinned
apps and running apps. Click the clock for notifications and quick settings. Right-click an icon for its menu. Desktop is always
in the menu, also without skins. `./capdroid skin desktop` uses no skins and lists the desktop first.

**The window** is a normal Mac window: snap, tile, zoom, go full screen, or resize from any edge, which only scales the
picture. Drag it by its title bar or by the phone's frame. The buttons on the right come along in every size. If macOS does not minimize it (seen with Stage Manager on), Minimize hides it.

## More than one phone

Every cap deserves company.

File > New Window (Cmd+N) opens another phone in a window of its own. It is a separate phone, not a second view of the first one: it starts
with the first one's settings but none of the apps you added, and has its own data, photos, files and adb address. Its title says *Phone 2*. An app can be open on
both at once, for example with two accounts.

A phone keeps its apps when you close it, and New Window opens the lowest number that is not open. Up to nine can be open; each uses
memory of its own, about as much as the first. Commands go to the first phone unless you say otherwise:

```bash
./capdroid new                      # the same as File > New Window
./capdroid --phone 2 add app.apk    # any command, for the second phone
```

The menu bar icon and the Finder's Open With use the first phone. Quit CapDroid in the menu bar closes all phones that were opened from the app. To erase the
second phone, close it and delete the folders `~/.apkbox/2` and `~/.apksim/2`.

## Installing and removing apps

Moving in is easy. Moving out is a long press.

**From the Mac.** Drop APKs on the phone, or choose them with File > Install App… (Cmd+O). They are installed at once. From the
Finder, use Open With > CapDroid; the phone opens if needed and asks first. It takes `.apk`, `.apks`, `.xapk` and
`.apkm` files, and all the APKs that make up one app together.

**From an app on the phone.** App stores that use Android's `PackageInstaller`, apps that update themselves, and apps that
open an APK all work. The phone always asks, on a sheet with the app's name, version and permissions. The app that asks
must be in front and must have the permission `REQUEST_INSTALL_PACKAGES`, or `REQUEST_DELETE_PACKAGES` to remove an app.

**Uninstall.** Press and hold an app's icon. This also deletes its data and saved files.

```bash
./capdroid add app.apk             # without asking; several files at once are fine
./capdroid remove com.example.app  # asks here, or not at all with --yes
```

An update keeps the app's data, and closes the app first if it is open. An older version, or one with another signature,
is refused as on Android: uninstall the installed app first.

There are no silent installs or automatic updates, a session installs one app, and `.obb` files inside an `.xapk` are left out.

## Links, broadcasts and adb

For those who prefer to talk to their phone in commands. It listens better that way, too.

Open a link in the app that takes it:

```bash
./capdroid open-link https://example.com/page
./capdroid open-link myapp://item/7 --package com.example.app
```

While it is open, the phone is an adb device named `capdroid`. `capdroid home` prints its address, normally
`capdroid.localhost:5584` (the next free port if that one is taken). `capdroid home --no-adb` turns this off.

```bash
export ANDROID_SERIAL=capdroid.localhost:5584
adb install app.apk                                                             # goes on the home screen
adb shell am start -n PACKAGE/ACTIVITY --es NAME VALUE                          # opens in the window
adb shell am start -a android.intent.action.VIEW -d https://example.com/page    # a deep link
adb shell am broadcast -a ACTION -n PACKAGE/RECEIVER                            # prints the receiver's result
adb shell am force-stop PACKAGE                                                 # until you open it again
adb shell input tap X Y                                                         # goes to the app on screen
```

As on Android, a receiver or screen has to be exported, a broadcast that names no app reaches only apps that are running,
and `BOOT_COMPLETED` and other system broadcasts are refused.

`screencap`, `uiautomator`, `pidof`, `ps`, `run-as`, pipes in `adb shell` and debuggers do not work, because apksim's adb
support does not have them. For screenshots, use the camera beside the phone or `./capdroid shot`.

## microG

*Play services, minus the Play.*

Many apps need Google Play services, which apksim does not have. [microG](https://microg.org) is a free replacement, and is on by default.

The first time the phone opens, it downloads microG (113 MB, from the microG project's releases on GitHub) and checks it.
You can use the phone meanwhile; apps that need Play services work once that is done. microG starts with the first app that
uses Play services and ends 2 minutes after the last one. With push messages on, it runs all the time. While it runs, it takes about 400 MB of memory.

```bash
./capdroid microg off    # do without it; before the first start, this also avoids the download
./capdroid microg on
```

Use microG in the menu bar icon's menu does the same. A change applies the next time the phone opens.

- Location, the advertising ID and the install referrer work. Apps that refuse to start without Play services open.
- Google sign-in and maps have not been tried. Purchases do not work.
- Push messages are off, because they register the phone with Google. `./capdroid microg --push on` allows them (not tried).
- It is for the phone, not for `run`, `start` or `smoke`.

## Browser

Every phone needs a place to open forty tabs.

The phone comes with [FOSS Browser](https://codeberg.org/Gaukler_Faun/FOSS_Browser) 25.2, a free, open source browser. The
first time the phone opens, it downloads it (4 MB, from F-Droid) and checks it. It is an ordinary app: you can close it in recent
apps, share to it, or uninstall it, and then it does not come back.

Web links that no other app takes open in it. Without it, they open in the Mac's browser.

```bash
./capdroid browser off     # hide it and keep its data; before the first start, this also avoids the download
./capdroid browser on
```

- Before a page without encryption (`http`), it asks whether to try `https`. You can turn that off in its settings.
- Downloads go to the browser's own Download folder: `~/.apksim/run/de.baumann.browser/sdcard/Download`.
- "Choose file" on a page offers the gallery, the camera and the file picker.
- Pages that need WebGL do not work, because apksim turns it off.

## Camera

Your Mac's camera, now also a phone camera. Smile.

Apps on the phone see through the Mac's camera. The phone also comes with a camera app,
[Fossify Camera](https://github.com/FossifyOrg/Camera) 1.5.0 (GPL-3.0, 9 MB, from F-Droid). Other apps can use it to take a photo.

```bash
./capdroid camera mac         # the Mac's camera (the default)
./capdroid camera photo.jpg   # a picture instead, to test with
./capdroid camera off         # no camera, and no camera app
```

The Mac's camera is on only while the app in front uses it. It goes off when you go home, switch apps, turn the screen off, minimize or
close the window, or the app ends. macOS asks once whether CapDroid may use the camera, and shows its green light. Without that
permission, apps see a test pattern. To change your mind, open System Settings > Privacy & Security > Camera.

- Apps find a back and a front camera. Both are the Mac's; the front one's preview is mirrored, as on a phone.
- Preview, photos and frames for analysis (QR codes) work. Zoom works up to 8×. There is no flash and no video.
- `camera2`, CameraX and the old `android.hardware.Camera` work. An app's C++ code (NDK) finds no camera.

## Photos and gallery

One shoebox for all photos, and every app has to knock first.

All apps share the photos in `~/.apkbox/photos`. Drop pictures into its folders `DCIM`, `Pictures` and `Movies` in the Finder, and apps
see them.

```bash
./capdroid photos                 # opens the folder
./capdroid photos add FILE…       # copies pictures onto the phone; HEIC becomes JPEG
./capdroid gallery off            # hide the gallery and keep its settings
./capdroid gallery on
```

The gallery is [Fossify Gallery](https://github.com/FossifyOrg/Gallery) 1.14.3 (GPL-3.0, 36 MB, from F-Droid). It also opens when another
app asks for a photo.

- As on Android, an app without permission for photos sees only its own and those you choose for it, and has to ask before it changes
  another app's photo.
- Videos (H.264 and H.265 in MP4 or MOV) play, with previews. VP9, AV1 and HLS do not, and apps cannot record video themselves. To record the phone's screen, use the round button beside it.
- HEIC pictures that you put there in the Finder do not open.
- If an app already had files of its own in such a folder, it keeps that folder to itself. Nothing is moved.
- The gallery's setting "Show hidden items" is on, because the folder is inside `.apkbox`.

## Files

Two folders. You will still lose that PDF.

All apps share the folders Download and Documents, which are in `~/.apkbox/files` on the Mac. Apps open and save there with Android's
file picker, and see no other folder of the Mac.

```bash
./capdroid files                  # open the folder in the Finder
./capdroid files add FILE…        # copy files into Download
```

An app that already has files in its own Download or Documents keeps them there.

## Permissions and Settings

"Allow this calculator to access your camera?" Yes, we have that here as well.

Newly installed apps ask for permissions as on Android. Apps you already had keep theirs. Change them in the Settings app on the phone, or here:

```bash
./capdroid permissions APP                        # what an app may do
./capdroid permissions APP revoke CAMERA          # or grant
```

Settings also has notifications, storage, display, location, language and the fingerprint sensor. Special access, such as drawing over other
apps, is allowed at first, unlike on Android.

## Language, text size and location

Be in Paris by lunchtime. The jet lag is simulated by whatever your app does with the new language.

These change for the whole phone at once, also in apps that are open:

```bash
./capdroid language de-DE
./capdroid textsize 1.3           # 0.85 to 2
./capdroid location 48.85,2.35    # or on, off
```

Without a value, each shows the current one.

## Fingerprint and speech

A finger it accepts from anybody, and a voice it borrowed from the Mac.

When an app asks for a fingerprint, press the sensor in the prompt. It is a stand-in for testing: Touch ID is not used, and anyone at the Mac
can press it. `./capdroid fingerprint off` removes the sensor; reopen the phone afterwards.

Apps speak with the Mac's voices. There is no dictation. Apps find each other's network services (NSD) within the phone, not those in
your network.

## Added certificates

The phone has its own list of certificate authorities, separate from the Mac's, like an emulator. Nothing of the Mac's list is
copied to it.

Some company networks re-sign websites with an authority of their own. The Mac knows it, the phone does not, and the browser would
show a warning for most sites. So the phone has **an authority of its own**, which CapDroid makes at the first use:

- If the phone can check a site itself, the browser talks to that site directly, and CapDroid only passes the bytes on.
- If only macOS trusts it, because the network re-signed it, CapDroid signs it again with the phone's authority.
- If neither trusts it, the browser shows its warning, as it should.

Only the phone's browser knows this authority. Its key is in `~/.apkbox/authority`, readable by you alone, and never leaves the Mac.
For re-signed sites CapDroid sees what the browser sends, inside the Mac, as the network's filter does already. The connections still go through
that filter. `./capdroid cert own off` switches this off, and `on` switches it on again.

You can also add an authority yourself, for the browser and other apps:

```bash
./capdroid cert add file.pem    # from a file (PEM or DER)
./capdroid cert add --mac       # the ones this Mac's administrator added; asks before copying each
./capdroid cert                 # the ones that were added
./capdroid cert remove NAME
```

As on Android, the browser trusts them, and so do apps that accept added certificates in their network security
configuration. Other apps keep to the built-in list. Whoever holds an authority's key can read what these apps send, so add
only one you trust. Apps that are open notice a change the next time they start. `run`, `start` and `smoke` do not use them.

## Memory

CapDroid used to be a hungry little thing. It went on a diet: about 300 MB on the home screen, down from more than 1 GB.

```bash
./capdroid memory         # what each part of the open phone uses
./capdroid background 6   # keep up to 6 apps in the background (4 at first); 0 for no limit
```

- With more apps in the background than that, or when macOS is short of memory, the phone ends the one you have not used for the longest.
  It stays in recent apps and comes back where you were, as on Android. Apps that play sound, do a job, or show in
  picture-in-picture or in a window of the desktop keep running.
- An app's unpacked program code is kept in `~/.apkbox/code`, so that macOS can drop it from memory and read it again. A large app
  takes a few hundred MB there. Files that were not used for two weeks are removed.
- Each change of the screen size leaves some memory behind in apksim until the phone is reopened, 30 to 50 MB.

## Commands

Everything a finger can do, for people without a free hand.

```bash
./capdroid run app.apk                 # open one app in apksim's own window
./capdroid start app.apk -p tablet     # run one in the background, then:
./capdroid tree                        #   what is on screen
./capdroid tap "Sign in"               #   by text, description, id, or X,Y
./capdroid type "hello"
./capdroid key BACK
./capdroid shot screen.png
./capdroid log MyTag:I '*:S'
./capdroid stop
./capdroid ps                          # what is running
./capdroid smoke a.apk b.apk -p phone,foldable,tv -o report
./capdroid raw -- --help               # everything apksim can do
```

`smoke` starts every APK with empty data on every device type you list (default: phone and tablet), saves a screenshot, a log and `report.json`, and exits 1 if
an app crashes, hangs or fails to start.

`run` and `start` keep an app's data in `~/.apksim/run/apkbox-<apk name>`; `--fresh` wipes it. The phone's own settings
are in `~/.apkbox`. `./capdroid COMMAND --help` lists the options of a command.

## How it works

*Lift the cap and look inside.*

apksim runs one app per process, so every app on the phone is an apksim process without a window.

| Part | What it does |
|---|---|
| `capdroid` | One Python file without dependencies. Starts and stops the apps, wakes closed ones, and is the adb device. |
| `launcher/` | The home screen, notification tray and quick settings: an ordinary Android app, `launcher.apk`. |
| `screen/` | The phone's window, `CapDroid.app`: shows the app in front, and draws splash screens, gestures, recent apps, pop-ups and skins. |
| `bridge/` | A small library loaded into every app: touches and pictures for the window, lifecycle, notifications, and Binder calls, screens and broadcasts between apps. See [bridge/README.md](bridge/README.md). |
| `menubar/`, `icon/` | The menu bar app, `menubar/CapDroid.app`, which carries all of the above, and the cap. |
| `testapp/` | A small demo app. |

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

On GitHub, every push to `main` that changes more than texts, videos or the demo does all this and publishes the disk image as a release
(`.github/workflows/release.yml`). The version is the one in `make-mac-app.sh` and the number of the run, for example 1.22.7.

`icon/build.sh` compiles `icon/AppIcon.icon`; open that in Icon Composer to try on another cap. The tests start their own apps and leave your phone
alone; run them after an update of the Android CLI:

```bash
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
bridge/test/bars/run.sh     # status bar, navigation bar and volume, for older and newer apps
```

## Limits

It is a phone in a cap, not a miracle.

- apksim is experimental and hidden, so an update of the Android CLI can change or remove it. CapDroid was tested on macOS
  with Android CLI 1.1.17205650. The bridge depends on apksim's internals the most.
- `BOOT_COMPLETED` starts only apps that you have opened before. `adb shell date` is always in UTC.
- Recent apps shows one card for each app, also for one with several tasks.
- In picture-in-picture, an app that opens another of its screens ends the small picture.
- An App Link opens the app that names its website; nobody asks the website whether that app may.
- Apps are not walled off from each other or from your Mac account as on a real phone. Install only APKs you trust.

**Why does it still say `apkbox` in places?** That was its name before it got the cap. Your apps and data stay in `~/.apkbox`,
and the packages are still called `dev.apkbox…`, so that nothing you have gets lost.

[bridge/README.md](bridge/README.md) lists the finer differences from Android.

## The small print

*The part without jokes.*

**CapDroid is not a Google product.** Google does not make, endorse or support it. Please do not report its bugs to Google.

**It uses apksim in a way Google did not plan for.** apksim is a hidden, undocumented feature of the Android CLI:

- CapDroid starts it with the `android` command, but has to turn it on with a hidden setting, `ANDROID_CLI_APKSIM=1`.
- `android` leaves a helper waiting next to every app. To save memory, CapDroid ends that helper after a few seconds; the app runs on.
- CapDroid loads a library of its own into the apps that apksim runs, and changes some of apksim's behaviour in memory. It changes no
  file of Google's.
- CapDroid does not contain or pass on apksim. The Android CLI downloads it from Google onto your Mac.

**It can stop working at any time.** Google can change or remove apksim in any update. The version tested is listed under [Limits](#limits).

**Google's terms are yours to check.** When we looked, in December 2026, neither the Android CLI's page nor its download page named terms for
it, and neither mentioned apksim. Google's [Android SDK terms](https://developer.android.com/studio/terms) may apply. Among other things, they
restrict modifying and reverse engineering the SDK (3.4), and what it may be used for (3.1 and 3.2). We do not know how Google sees a
project like this one, and this is not legal advice. If it matters for your work, ask someone who can give it.

**Do not use it** as the only test before a release, or for anything secret. It is not a certified Android device, and its apps are less
separated from each other and from your Mac than on a phone.

Android is a trademark of Google LLC.

## Credits

A cap is nothing without a head. These projects do a great deal of the work. CapDroid does not include them: it downloads them, unchanged,
when the phone first opens, and each keeps its own licence.

| Project | By | Licence | What it does here |
|---|---|---|---|
| [microG](https://github.com/microg/GmsCore) (services and Companion) | microG Project Team | Apache 2.0 | Stands in for Google Play services |
| [FOSS Browser](https://codeberg.org/Gaukler_Faun/FOSS_Browser) | Gaukler Faun | GPL 3.0 or later | The browser |
| [Fossify Camera](https://github.com/FossifyOrg/Camera) | Fossify | GPL 3.0 | The camera |
| [Fossify Gallery](https://github.com/FossifyOrg/Gallery) | Fossify | GPL 3.0 | The gallery |

The browser, camera and gallery come from [F-Droid](https://f-droid.org), microG from its own releases on GitHub. They are not
connected with CapDroid, so please report problems here first.

apksim and the Android CLI are Google's. The phone frames are not included either; they come from the skins you choose.

## Licence

CapDroid's own code and icon are under the [Apache License 2.0](LICENSE): use it, change it and share it, also commercially. Keep the licence
and the [notice](NOTICE), and say what you changed. It comes without any warranty. The licence covers neither Google's software nor the projects above.
