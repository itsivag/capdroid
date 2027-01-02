# User guide

The commands below use `capdroid` from your `PATH`; see [Command line](../README.md#command-line). In a source checkout, use `./capdroid`.

- [Using the phone](#using-the-phone)
- [More than one phone](#more-than-one-phone)
- [Installing and removing apps](#installing-and-removing-apps)
- [Links, broadcasts and adb](#links-broadcasts-and-adb)
- [microG](#microg)
- [Browser](#browser)
- [Camera](#camera)
- [Microphone](#microphone)
- [Photos and gallery](#photos-and-gallery)
- [Files](#files)
- [Permissions and Settings](#permissions-and-settings)
- [Language, text size and location](#language-text-size-and-location)
- [Fingerprint and speech](#fingerprint-and-speech)
- [Added certificates](#added-certificates)
- [Memory](#memory)
- [Updates](#updates)
- [Commands](#commands)
- [Compared with apksim](#compared-with-apksim)
- [Limits](#limits)

## Using the phone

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
capdroid skin FOLDER                    # a standard Android emulator skin (a folder with a layout file)
capdroid skin PHONE TABLET1 TABLET2     # several, to choose from
capdroid skin pixel_10_pro_xl pixel_10_pro_fold pixel_tablet   # Google's, which come with Android Studio
capdroid skin none                      # a plain window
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
in the menu, also without skins. `capdroid skin desktop` uses no skins and lists the desktop first.

**The window** is a normal Mac window: snap, tile, zoom, go full screen, or resize from any edge, which only scales the
picture. Drag it by its title bar or by the phone's frame. The buttons on the right come along in every size. If macOS does not minimize it (seen with Stage Manager on), Minimize hides it.

## More than one phone

File > New Window (Cmd+N) opens another phone in a window of its own. It is a separate phone, not a second view of the first one: it starts
with the first one's settings but none of the apps you added, and has its own data, photos, files and adb address. Its title says *Phone 2*. An app can be open on
both at once, for example with two accounts.

A phone keeps its apps when you close it, and New Window opens the lowest number that is not open. Up to nine can be open; each uses
memory of its own, about as much as the first. Commands go to the first phone unless you say otherwise:

```bash
capdroid new                      # the same as File > New Window
capdroid --phone 2 add app.apk    # any command, for the second phone
```

The menu bar icon and the Finder's Open With use the first phone. Quit CapDroid in the menu bar closes all phones that were opened from the app. To erase the
second phone, close it and delete the folders `~/.apkbox/2` and `~/.apksim/2`.

## Installing and removing apps

**From the Mac.** Drop APKs on the phone, or choose them with File > Install App… (Cmd+O). They are installed at once. From the
Finder, use Open With > CapDroid; the phone opens if needed and asks first. It takes `.apk`, `.apks`, `.xapk` and
`.apkm` files, and all the APKs that make up one app together.

**From an app on the phone.** App stores that use Android's `PackageInstaller`, apps that update themselves, and apps that
open an APK all work. The phone always asks, on a sheet with the app's name, version and permissions. The app that asks
must be in front and must have the permission `REQUEST_INSTALL_PACKAGES`, or `REQUEST_DELETE_PACKAGES` to remove an app.

**Uninstall.** Press and hold an app's icon. This also deletes its data and saved files.

```bash
capdroid add app.apk             # without asking; several files at once are fine
capdroid remove com.example.app  # asks here, or not at all with --yes
```

An update keeps the app's data, and closes the app first if it is open. An older version, or one with another signature,
is refused as on Android: uninstall the installed app first.

There are no silent installs or automatic updates, a session installs one app, and `.obb` files inside an `.xapk` are left out.

## Links, broadcasts and adb

Open a link in the app that takes it:

```bash
capdroid open-link https://example.com/page
capdroid open-link myapp://item/7 --package com.example.app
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
adb shell uiautomator dump && adb pull /sdcard/window_dump.xml                  # what is on screen, as XML
adb exec-out screencap -p > screen.png                                          # a picture of it
```

As on Android, a receiver or screen has to be exported, a broadcast that names no app reaches only apps that are running,
and `BOOT_COMPLETED` and other system broadcasts are refused.

With `uiautomator dump` and `screencap`, scripts and AI agents can see the screen and then use `input`:

- Both show the app on screen, or the home screen. The status and navigation bars, the notification tray's and the window's own
  drawings, and on the desktop the other windows are not in them.
- The XML is Android's, with views, web pages and Compose screens. Positions are those that `input tap` takes. Passwords show as dots.
- `uiautomator dump [--compressed] [--windows] [FILE]`: `FILE` is in `/sdcard` or `/data/local/tmp`, or `/dev/tty` to print it.
  `dump FILE && cat FILE` works too, but no other shell syntax.
- `screencap -p [FILE]`: PNG only. A window that an app keeps out of screenshots comes out black (`capdroid shot` still shows it).

`uiautomator events` and `runtest`, test tools that install a UiAutomator server on the phone, and pipes in `adb shell` do not work,
because apksim's adb support does not have them.

### Debuggers

A Java debugger can attach to an app in the phone, if the app's manifest says `android:debuggable="true"`, as debug builds do.
Choose the `capdroid` device in your tool, or connect by hand:

```bash
adb shell am start -n PACKAGE/ACTIVITY
adb forward tcp:8700 "jdwp:$(adb shell pidof PACKAGE)"
jdb -attach localhost:8700
```

To stop in the code that runs as the app starts, use `adb shell am start -D -n PACKAGE/ACTIVITY`, or
`adb shell am set-debug-app -w PACKAGE` before you open the app. It then waits until a debugger is there, and goes on once
the debugger has been quiet for a moment, as on a phone.

- An app runs at full speed until a debugger first attaches. From then until it is closed, its Java code is several times slower.
- A paused app is not ended for not responding, and `am force-stop` or closing it works as usual.
- Also answered for debuggers: `pidof`, `ps`, `adb jdwp`, and `run-as PACKAGE true` (other uses of `run-as` are not).
- Only Java and Kotlin code: native code, and the processes that an app starts besides its main one, cannot be debugged.
- Tested with `jdb` and with CapDroid's tests. In Android Studio, attaching to a running app, breakpoints, values and resuming have been
  tried; stepping and its Run and Debug buttons have not.

## Layout inspector

```bash
capdroid inspect                  # the app on screen, in your browser
capdroid inspect -o screen.html   # one snapshot as a page that works offline, to attach to an issue
```

The page shows the app's views as a tree, the picture with their outlines, and the properties of each view. Point at the picture
to see which view is there and click to choose it; clicking again goes to the view beneath. The arrow keys move through the tree.
Lengths are in dp or px. **Refresh** takes a new snapshot, and **Live** takes one about every second while you look at the page.
`-i` chooses another running app, and **Device > Inspect Layout** in the phone's window does the same as the command.

It shows what Compose tells screen readers: each element's text, state and test tag. For an app started with `capdroid start` or
`capdroid run`, without the phone, it shows only the basics, without padding, colours or text sizes.

The page comes from your Mac only, at an address with a random key, and ends with Ctrl-C or when the app closes. A saved page
holds a picture of the app and all its texts, so look at it before you share it.

### Android Studio's Layout Inspector

It works too, for apps whose manifest says `android:debuggable="true"`, as debug builds do. It shows views and Compose, with their
attributes, and follows the app as it changes.

1. Open your app in the phone.
2. In Android Studio, choose **View > Tool Windows > Running Devices**, then **+** and the `capdroid` device. The first time, Studio asks
   before it mirrors the screen.
3. Turn on the Layout Inspector with the button at the right end of the toolbar above the picture.

The outlines are drawn on the phone's live screen. You can use the phone there too: tap, drag, scroll, type, go back or home, change the
volume and turn it. It also works with `capdroid home --headless`, and next to the phone's own window.

If you would rather have the inspector in its own window, search for "Layout Inspector" in Studio's settings, turn off **Enable embedded
Layout Inspector**, and choose **Tools > Layout Inspector**.

- Compose needs version 1.11 or newer: Studio itself does not inspect older ones on this Android version, and says so.
- Recompositions and skips are counted from the moment the inspector is on, and the parts that recompose light up.
- Only an app's main process can be inspected, and only one Android Studio can inspect at a time.
- While Android Studio is open, it is connected to each debuggable app. To attach another debugger, such as `jdb`, close it first.
- Running Devices shows the app without the status and navigation bars, and secure windows black. It has no sound and no shared clipboard,
  pinching does not work, and Studio's panel for device settings is refused. The desktop mode is not mirrored.
- Mirroring costs about a quarter of one processor core while something moves, and nothing while the screen stands still.
- Tested with Android Studio Quail 1 (2026.1.1). Another version may need changes in CapDroid.

## microG

Many apps need Google Play services, which apksim does not have. [microG](https://microg.org) is a free replacement, and is on by default.

The first time the phone opens, it downloads microG (113 MB, from the microG project's releases on GitHub) and checks it.
You can use the phone meanwhile; apps that need Play services work once that is done. microG starts with the first app that
uses Play services and ends 2 minutes after the last one. With push messages on, it runs all the time. While it runs, it takes about 400 MB of memory.

```bash
capdroid microg off    # do without it; before the first start, this also avoids the download
capdroid microg on
```

Use microG in the menu bar icon's menu does the same. A change applies the next time the phone opens.

- Location, the advertising ID and the install referrer work. Apps that refuse to start without Play services open.
- Google sign-in and maps have not been tried. Purchases do not work.
- Push messages are off, because they register the phone with Google. `capdroid microg --push on` allows them (not tried).
- It is for the phone, not for `run`, `start` or `smoke`.

## Browser

The phone comes with [FOSS Browser](https://codeberg.org/Gaukler_Faun/FOSS_Browser) 25.2, a free, open source browser. The
first time the phone opens, it downloads it (4 MB, from F-Droid) and checks it. It is an ordinary app: you can close it in recent
apps, share to it, or uninstall it, and then it does not come back.

Web links that no other app takes open in it. Without it, they open in the Mac's browser.

```bash
capdroid browser off     # hide it and keep its data; before the first start, this also avoids the download
capdroid browser on
```

- Before a page without encryption (`http`), it asks whether to try `https`. You can turn that off in its settings.
- Downloads go to the browser's own Download folder: `~/.apksim/run/de.baumann.browser/sdcard/Download`.
- "Choose file" on a page offers the gallery, the camera and the file picker.
- Pages that need WebGL do not work, because apksim turns it off.

## Camera

Apps on the phone see through the Mac's camera. The phone also comes with a camera app,
[Fossify Camera](https://github.com/FossifyOrg/Camera) 1.5.0 (GPL-3.0, 9 MB, from F-Droid). Other apps can use it to take a photo.

```bash
capdroid camera mac         # the Mac's camera (the default)
capdroid camera photo.jpg   # a picture instead, to test with
capdroid camera off         # no camera, and no camera app
```

The Mac's camera is on only while the app in front uses it. It goes off when you go home, switch apps, turn the screen off, minimize or
close the window, or the app ends. macOS asks once whether CapDroid may use the camera, and shows its green light. Without that
permission, apps see a test pattern. To change your mind, open System Settings > Privacy & Security > Camera.

- Apps find a back and a front camera. Both are the Mac's; the front one's preview is mirrored, as on a phone.
- Preview, photos and frames for analysis (QR codes) work. Zoom works up to 8×. There is no flash and no video.
- `camera2`, CameraX and the old `android.hardware.Camera` work. An app's C++ code (NDK) finds no camera.

## Microphone

Apps on the phone record from the Mac's microphone, the one that is chosen in System Settings > Sound. Two permissions are needed: the app
asks for its own, as on Android, and the first time an app records, macOS asks whether CapDroid may use the microphone. The app waits
until you answer that.

- If macOS does not allow it, apps record silence and get no error. To change your mind, open System Settings > Privacy & Security >
  Microphone. macOS also mutes a MacBook's own microphone while its lid is closed.
- If you start the phone in a terminal, macOS asks for the terminal instead of CapDroid.
- As on Android, an app that is not on the screen records silence, unless it has a foreground service for the microphone.
- `AudioRecord` and AAudio work.

## Photos and gallery

All apps share the photos in `~/.apkbox/photos`. Drop pictures into its folders `DCIM`, `Pictures` and `Movies` in the Finder, and apps
see them.

```bash
capdroid photos                 # opens the folder
capdroid photos add FILE…       # copies pictures onto the phone; HEIC becomes JPEG
capdroid gallery off            # hide the gallery and keep its settings
capdroid gallery on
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

All apps share the folders Download and Documents, which are in `~/.apkbox/files` on the Mac. Apps open and save there with Android's
file picker, and see no other folder of the Mac.

```bash
capdroid files                  # open the folder in the Finder
capdroid files add FILE…        # copy files into Download
```

An app that already has files in its own Download or Documents keeps them there.

## Permissions and Settings

Newly installed apps ask for permissions as on Android. Apps you already had keep theirs. Change them in the Settings app on the phone, or here:

```bash
capdroid permissions APP                        # what an app may do
capdroid permissions APP revoke CAMERA          # or grant
```

Settings also has notifications, storage, display, location, language and the fingerprint sensor. Special access, such as drawing over other
apps, is allowed at first, unlike on Android.

## Language, text size and location

These change for the whole phone at once, also in apps that are open:

```bash
capdroid language de-DE
capdroid textsize 1.3           # 0.85 to 2
capdroid location 48.85,2.35    # or on, off
```

Without a value, each shows the current one.

## Fingerprint and speech

When an app asks for a fingerprint, press the sensor in the prompt. It is a stand-in for testing: Touch ID is not used, and anyone at the Mac
can press it. `capdroid fingerprint off` removes the sensor; reopen the phone afterwards.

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
that filter. `capdroid cert own off` switches this off, and `on` switches it on again.

You can also add an authority yourself, for the browser and other apps:

```bash
capdroid cert add file.pem    # from a file (PEM or DER)
capdroid cert add --mac       # the ones this Mac's administrator added; asks before copying each
capdroid cert                 # the ones that were added
capdroid cert remove NAME
```

As on Android, the browser trusts them, and so do apps that accept added certificates in their network security
configuration. Other apps keep to the built-in list. Whoever holds an authority's key can read what these apps send, so add
only one you trust. Apps that are open notice a change the next time they start. `run`, `start` and `smoke` do not use them.

## Memory

The phone uses about 300 to 420 MB on the home screen.

```bash
capdroid memory         # what each part of the open phone uses
capdroid background 6   # keep up to 6 apps in the background (4 at first); 0 for no limit
```

- With more apps in the background than that, or when macOS is short of memory, the phone ends the one you have not used for the longest.
  It stays in recent apps and comes back where you were, as on Android. Apps that play sound, do a job, or show in
  picture-in-picture or in a window of the desktop keep running.
- An app's unpacked program code is kept in `~/.apkbox/code`, so that macOS can drop it from memory and read it again. A large app
  takes a few hundred MB there. Files that were not used for two weeks are removed.
- Each change of the screen size leaves some memory behind in apksim until the phone is reopened, 30 to 50 MB.

## Updates

The menu bar icon's menu shows **Update to …** when GitHub has a newer release. Nothing is installed until you click it and confirm.
CapDroid then downloads the disk image, compares it with the checksum on GitHub, checks the app in it, closes all phones, puts the
new app in the place of the old one and opens it. If anything is wrong, the old one stays. Apps and data on the phone are not touched.

- **Check for Updates Daily** is on at first. While it is on, CapDroid asks `api.github.com` for the latest release once a day.
  It sends nothing about you or your Mac, but GitHub sees your IP address, as with any website.
- The checksum shows that the download is the one on GitHub. It cannot show more than that, as CapDroid is not registered with Apple.
- CapDroid has to be in a folder that you may change, such as Applications. Otherwise it offers the download page.
- macOS may ask again for the camera, the microphone and the Desktop folder, as after an update by hand.
- A CapDroid that you built yourself has no release number, so it does not look and is not replaced.

## Commands

```bash
capdroid run app.apk                 # open one app in apksim's own window
capdroid start app.apk -p tablet     # run one in the background, then:
capdroid tree                        #   what is on screen
capdroid tap "Sign in"               #   by text, description, id, or X,Y
capdroid type "hello"
capdroid key BACK
capdroid shot screen.png
capdroid inspect                     #   its views and their properties, in your browser
capdroid log MyTag:I '*:S'
capdroid stop
capdroid ps                          # what is running
capdroid smoke a.apk b.apk -p phone,foldable,tv -o report
capdroid raw -- --help               # everything apksim can do
```

`smoke` starts every APK with empty data on every device type you list (default: phone and tablet), saves a screenshot, a log and `report.json`, and exits 1 if
an app crashes, hangs or fails to start.

`run` and `start` keep an app's data in `~/.apksim/run/apkbox-<apk name>`; `--fresh` wipes it. The phone's own settings
are in `~/.apkbox`. `capdroid COMMAND --help` lists the options of a command.

## Compared with apksim

This compares CapDroid with the `apksim` command in Google's Android CLI, which CapDroid is built on. The open source project
[aglose/apksim](https://github.com/aglose/apksim) is a separate program with the same name, and is not part of this comparison. Everywhere
else in this guide, "apksim" means Google's.

Google's apksim describes itself as "No home screen, no system UI: just the app". CapDroid adds the rest:

| | Google's apksim | CapDroid |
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
| **Microphone** | The Mac's, also in the background; C++ code (AAudio) gets it even without the permission | [The Mac's](#microphone), by Android's rules |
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
| **Java debugger** | `--debug` | [Over adb](#debuggers), for debuggable apps in the phone; `--debug` with `capdroid run` |

**Use Google's apksim, or `capdroid run`,** for one app by itself, or for games.
**Use the phone** when it matters how an app behaves among others: sharing, links, notifications, being sent to the
background, or work it does while closed.

Everything apksim can do is still there: `capdroid raw -- …` passes a command straight to it, and options after `--` in
`run` and `start` go to it too.

Both use the same Android runtime, so an app that fails in apksim because something is missing there usually fails in CapDroid as
well. An app that needs Vulkan and cannot do with OpenGL is one example.

## Limits

- apksim is experimental and hidden, so an update of the Android CLI can change or remove it. CapDroid was tested on macOS
  with Android CLI 1.1.17205650. The bridge depends on apksim's internals the most.
- `BOOT_COMPLETED` starts only apps that you have opened before. `adb shell date` is always in UTC.
- Recent apps shows one card for each app, also for one with several tasks.
- In picture-in-picture, an app that opens another of its screens ends the small picture.
- An App Link opens the app that names its website; nobody asks the website whether that app may.
- Apps are not walled off from each other or from your Mac account as on a real phone. Install only APKs you trust.

**Why does it still say `apkbox` in places?** That was its name before it got the cap. Your apps and data stay in `~/.apkbox`,
and the packages are still called `dev.apkbox…`, so that nothing you have gets lost.

[bridge/README.md](../bridge/README.md) lists the finer differences from Android.
