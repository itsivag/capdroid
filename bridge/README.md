# Bridge

Lets apps in separate apksim processes open each other's screens, share, and use each other's services, content providers
and broadcast receivers, as on Android, also when the other app is not running yet. It also adds the parts of Android's lifecycle that apksim leaves
out. `capdroid home` loads it into every app it opens. `screen/build.sh` puts the built files, `switchboard.py` and `installer.py` in
`CapDroid.app`.

```bash
bridge/build.sh       # needs the Android SDK (with an NDK, for one header) and Xcode's command line tools
bridge/test/run.sh    # two ordinary test apps, 26 checks
bridge/test/life/run.sh   # an app that goes to the background, comes back, ends and is killed, 131 checks
bridge/test/later/run.sh  # alarms, jobs and notifications of an app whose process is killed
bridge/test/apps/run.sh   # three apps that open each other, share and send broadcasts, 85 checks
bridge/test/certs/run.sh  # who trusts an authority that the user added, 4 checks
bridge/test/install/run.sh  # apps that install, update and remove others and themselves, and the sheets for it, 98 checks
bridge/test/install/alone.py V1.apk V2.apk   # installer.py by itself, with any app in two versions
bridge/test/touch/run.sh  # touches and pictures between an app and the window, 17 checks
bridge/test/bars/run.sh   # system bars and volume, for apps that target Android 14 and 16, with gestures and buttons
bridge/test/camera/run.sh   # both camera interfaces with a picture as the camera, 437 checks
bridge/test/microphone/run.sh   # who hears the Mac's microphone, 6 checks; "run.sh tone" also plays a tone and looks for it
bridge/test/photos/run.sh   # four apps that share photos, 38 checks
bridge/test/vulkan/run.sh   # an app that is linked with Vulkan, 7 checks
bridge/test/zone/run.sh     # the Mac's time zone in Java, ICU and native code, 12 checks
bridge/test/permissions/run.sh  # permission questions and checks, 45 checks
bridge/test/settings/run.sh # the Settings app on a whole phone, 36 checks
bridge/test/video/run.sh    # H.264, H.265, extractor, player and Media3, 68 checks; needs swiftc
bridge/test/tasks/run.sh    # tasks, launch modes and guests, 77 checks
bridge/test/sides/run.sh    # isolated services, 27 checks
bridge/test/finger/run.sh   # fingerprint prompt, screen lock and keys, 43 checks
bridge/test/atonce/run.sh   # services that apksim lets apps wait for, 24 checks
bridge/test/nearby/run.sh   # NSD between apps, 19 checks
bridge/test/speech/run.sh   # text to speech, 34 checks
bridge/test/files/run.sh    # file picker, downloads and documents, 96 checks
bridge/test/system/run.sh   # system events, language, location and alarms on whole phones, 78 checks
bridge/test/edges/run.sh    # cutout, gesture exclusion, side buttons and dialogs, 112 checks
bridge/test/pip/run.sh      # picture-in-picture, 47 checks
bridge/test/faults/run.sh   # memory faults with WebView, 18 checks
bridge/test/relay/run.sh    # the browser's relay, 15 checks, no network
bridge/test/home/run.sh     # shortcuts, pinned shortcuts and widgets on four phones, 106 checks
bridge/test/desktop/run.sh  # app windows, taskbar and mouse on the desktop, 57 checks
bridge/test/microg/run.sh MICROG.apk COMPANION.apk   # microG, used by an app through Google's own client library
```

To run an app with it, use the `android` command. (`capdroid` runs on macOS's own Python, and macOS removes such
library settings for its own programs.) Apps with the same `APKBOX_BUS` see each other. Keep that path short: a socket's
path can have 103 characters. Without `switchboard.py` behind `apkbox.sock` in that folder, only
running apps reach each other. `APKBOX_ALONE=1` keeps an app apart from the others, and `APKBOX_INSTANCE=NAME` lists its
notifications in `NAME.notes` in the bus folder. `APKBOX_ON_DEMAND=1` ends an app that nothing has used for
`APKBOX_REST` seconds (30), and `APKBOX_DOWNLOADS` is another folder for "Save to Downloads". `APKBOX_PHOTOS` is the folder with the
shared photos, and `APKBOX_CAMERA=off` leaves the camera out. `APKBOX_PHOTOS_LOG=1` logs what an app asks for.

```bash
ANDROID_CLI_APKSIM=1 APKBOX_BUS=~/.apkbox/bus DYLD_INSERT_LIBRARIES="$PWD/bridge/bridge.dylib" android apksim -- run app.apk
```

## How it works

- `loader.c` is loaded into apksim's process next to Google's libraries; no file of apksim changes. It waits until
  Android's runtime is up and starts `bridge.jar` before the app's own code runs.
- `Bus` is a folder with one socket per running app. Only processes of the same Mac user can connect. Every app gets a
  uid there (20000 and up), because apksim gives each app the same one.
- `Hooks` stands in front of the activity manager and package manager that apksim gives the app. What concerns another
  running app goes to that app; everything else goes to apksim as before.
- `Desk` answers in the other app: it connects to its own service and hands over the Binder object. It refuses
  components that are not exported or whose permission the caller does not ask for in its manifest.
- `Link` carries the Binder calls. A Parcel is sent as bytes, and the Binder objects in it as numbers. `Remote` stands
  for an object in the other process. Open files go along through the socket, and macOS gives the other process its own
  descriptor.
- `switchboard.py` is the phone's side, for `capdroid home`: it starts apps, shows one of them and opens web pages on the
  Mac. Its first lines describe what can be asked. `Phone` is the app's side.
- `uiautomator.py` answers `adb shell uiautomator dump` and `screencap`, for which it asks the app on screen at `INSTANCE.phone`.
  `Nodes` reads the app's views and, from their accessibility node providers, what they draw themselves (web pages, Compose).
  Test: `test/uiautomator/run.sh`.
- `installer.py` installs and removes apps for `capdroid home`, one at a time: it copies the files, compares them with what is
  installed, has the launcher ask, closes the app, and lets apksim do the work. `Installer` is Android's side of it in every
  app: `PackageInstaller` with its sessions, and the intents that open an APK or remove an app. The files of a session are in
  `sessions/` next to the bus. Not there: sessions with several apps, staged ones, preapproval, `transfer` and archiving.
- `Inspect` tells `capdroid inspect` what apksim's view tree leaves out, such as padding, colours and text sizes. It runs only
  when asked. `inspector.py` joins the two, and `inspector.html` is the page.
- `Apps` reads the manifests of all installed apps (`apps.json`) with apksim's own parser, and `Packages` answers the
  package manager's questions from them. An app sees others as from Android 11 on: those its `<queries>` name.
- `Activities` starts screens. The intent goes straight to the other app, which starts the activity in its own process.
  Its result comes back the same way and goes on through apksim. `Pending` does this for pending intents.
- `Chooser` decides what the share sheet and "Open with" offer, and `Sheet` draws them in the app that asks. What the
  user always wants is in `opens.json` next to the bus folder.
- `Grants` keeps who may open which `content://` address, in the app whose provider it is.
- `Broadcasts` finds the receivers in all apps, with Android 8's limits for apps that do not run.
- `Rest` tells whether another app still needs this one. Without `capdroid`, `APKBOX_ON_DEMAND=1` makes it end the app itself.
- `Am` is adb's `am start` and `am broadcast`, which apksim has only in part or not at all. The home screen sends the
  broadcasts, so that the usual rules apply to the app in front, too.
- `Life` takes an app to the background and back: pause, stop, saved state, trim memory and process importance, in
  Android's order. It keeps the process after the last activity closes, and saves the activities so that a killed app
  finds them again. `NAME.life` says where the app is and why, for `capdroid`, which decides which app is in sight.
- `Notes` lists the app's notifications for the tray. `NAME.tray` is a socket that takes what is chosen there.
- `Later` keeps what Android's system would hold for an app that ends: its alarms and jobs, and `Notes` its notifications
  with their pending intents. They are files in the bus folder, so they last until the phone is closed, like Android's
  until a restart. The app's next process takes them over before its own code runs. `NAME.wake` says when the next alarm
  or job is due; `capdroid` then starts the app with `--no-activity` and ends it once it has nothing to do.
- `loader.c` also closes off the memory page that apksim's null points to. Android's compiled code expects a crash there,
  which it turns into a NullPointerException. macOS sometimes put graphics memory in that place, and then an app read
  nonsense instead (one app crashed when it posted a notification).
- `MicroG` shows Google's signature for microG, which microG's manifest asks for. As in LineageOS, only packages signed
  by microG's developers get it.
- `Bars` gives apps Android's system bars. It leaves out the strips that apksim draws, corrects the insets that the window manager
  reports, and gives the focused window real controls for them (`InsetsSourceControl`), so that Android's own code in the app hides and
  shows them. What the window should draw (hidden, dark or light, dimmed by a dialog) goes along with every picture. Volume
  changes go to the window the same way.
- `Certs` points Android's list of authorities added by the user at the folder `APKBOX_CERTS`, whose files have the names Android
  expects (`openssl x509 -subject_hash_old`, then `.0`). Apps read that list only if their network security configuration says so.
  For the browser, which does not, `APKBOX_ALL_CERTS` names a folder that gets links to the built-in and the added ones together.
- `relay.py` runs in CapDroid, on 127.0.0.1, for the phone's browser alone. It looks at each site's certificates first: what the phone can
  check passes untouched, what only macOS trusts (`security verify-cert`) is signed again with the phone's own authority, anything
  else passes untouched as well and gets the browser's warning. It opens connections only through `apkbox-dial` (`dial/main.swift`):
  company filters may leave out Python, and the phone must not become a way around them. Without that program there is no relay.
- `Certs` tells the browser of the relay as its proxy. WebView uses it only a moment after it started, so the first activity waits
  until WebView has loaded a page that the relay answers itself, or 3 s.
- The app's main thread waits in `VMRuntime.setProcessPackageName` until `Bridge` has put its parts in place (about 20 ms, 3 s at most).
  There it also sorts the app's content providers by `android:initOrder`, which apksim ignores: some apps need one of theirs first.
- `loader.c` sorts memory faults between the Android runtime (null, end of the stack) and WebView's scripts. In apksim alone, each
  NullPointerException after WebView has started ends the app, and one before, on another thread, can hang all scripts: macOS's
  `sigprocmask` blocks signals in all threads. Test: `test/faults/run.sh`; `test/relay/run.sh` is for the relay and needs no network.
- `Photos` answers for `MediaStore` (`content://media`) in every app. The list is `library.db` in `.apkbox` of the photos folder, and every
  app reads and writes it itself. It looks at the folder's dates and reads only what changed. The app's own `DCIM`, `Pictures` and `Movies`
  become links to the shared ones, unless there are files in them. `picker()` sends requests for photos to the gallery.
- `Camera` is Android's camera service (`media.camera`) for `camera2`, at the level LEGACY. `Images` and `Tags` fill the app's surfaces and
  describe the pictures. The window (`screen/camera.swift`) hands out the Mac's pictures through shared memory, and only to the app in
  front. The camera itself runs in a process of its own, `apkbox-screen --camera`, which ends when no app in front needs it.
- `OldCamera` and `oldcamera.c` are `android.hardware.Camera`. `Output` draws the pictures for both interfaces, with zoom. `Shown` fits a
  preview to its `SurfaceView`, as apksim does not scale. `ndkcamera/` is a `libcamera2ndk.so` without cameras: apksim's own claims
  success and crashes apps.
- `microphone.c` and `Microphone` decide what an app records. apksim uses the Mac's microphone itself, for `AudioRecord` and AAudio, but its AAudio does
  not look at the permission, and recording goes on in the background. So `microphone.c` stands in front of macOS's audio queues. Without
  `RECORD_AUDIO` none opens. Out of sight an app gets zeros, unless it has a foreground service whose manifest entry has the type `microphone`.
  macOS asks for its own permission in the name of whatever started the phone: CapDroid.app, or the terminal.
- `Finger` and `FingerSheet` are the prompt and the screen lock. `Keys` wraps apksim's ciphers, signatures, MACs and key agreements, so that
  keys which need the user really do. Times since the last success are kept per app.
- `Answers` replies at once for services that apksim lacks (autofill, text classifier, geocoder and others) and is the vibrator. `Nearby` is
  `NsdManager`, through locked files in the bus folder. `Speech` is a `TextToSpeechService` that uses `say -o`.
- `Documents` answers as `com.android.externalstorage.documents` in every app, for `APKBOX_FILES` and the shared photos. `Picker` is the
  screen; other apps' DocumentsProviders answer through `Desk` code 40. `Access` keeps grants in `files/.apkbox/grants.db`; uninstalling
  removes them. `loader.c` maps canonical paths of shared folders back to the phone's storage.
- `events.py` watches the Mac (macOS notices and one timer a minute), writes `system.json` and tells apps. `Events` broadcasts by Android's
  rules, `Choices` applies language, text size and location, and `Alarms` sends alarms' pending intents. `home/opened.json` lists apps not
  in the stopped state. For tests: `APKBOX_MAC`, `APKBOX_LOCALTIME`, `APKBOX_BOOT_AFTER`.
- `Cutout`, `Layout` and `Exclusion` are the screen's edges. `Pip` is picture-in-picture: the app's whole display shrinks, so another of its
  activities ends it.
- `Tasks` divides apksim's one list of activities into tasks, following ActivityStarter. A *guest* is an activity in another app's task;
  when the last one ends, that app is shown. The tray command `foreground N` shows task N, 0 the icon's.
- `Side` and `sides.py` run isolated services, each in a process of its own (about 250 MB while used). Other `android:process` components
  stay in the app's process.
- `Permits` keeps and checks permissions, `Asks` draws the questions, and `permissions.py` owns the files in `~/.apkbox/permissions`.
  Without `APKBOX_PERMISSIONS` everything is granted. `settings.py` serves `launcher/settings` through `apkbox.sock`.
- `video.c` decodes with VideoToolbox. `natives.c` and `Natives` put our methods before Android's native ones. `Codecs`, `Codec`, `Decoder`
  and `Painter` are MediaCodec; `Mp4`, `Files`, `Extractor`, `Retriever` and `Player` are the rest. MediaPlayer keeps apksim's own code for
  files that are not MP4. The test skips Media3 without a Gradle copy (`GRADLE_CACHE`).
- `Mouse.java`: secondary clicks and hovering, which apksim does not have, sent to the app's window as Android would (touch kinds 5 to 7).
- `stubs/` has hidden Android classes that some parts extend, only to compile against.
- `vulkan/` is an empty `libvulkan.so`. It has all of Vulkan 1.3's names, but no graphics chip, so an app that is linked with it starts, and can
  turn to OpenGL. Android's features do not list Vulkan. Android refuses to load a
  writable file, and in an app from the disk image all files are writable, as macOS cannot mark read-only ones as allowed. `Bridge.load`
  then loads a read-only copy from the bus folder. The same goes for `libcamera2ndk.so`.
- `Bridge.start` runs next to the app's own start. What the app needs first comes first, and `Uri` is loaded before anything else:
  two threads that load it and one of its subclasses at the same time wait for each other for ever. It also sets the time zone: the
  system property, and what `RuntimeInit` does on a phone and apksim leaves out, telling Java to read it.

**Touches and pictures.** apksim's control socket answers a touch only when the app is done with it, and packs every
picture as a PNG; a drag through it shows about 30 pictures a second. `Screen.java` gives the window a line of its own,
`INSTANCE.screen` in the bus folder. Touches go straight into apksim's queue, with the time they had. When apksim's counters say
that something was drawn, the display is copied to memory that the window shares. A picture follows the finger by about
13 ms, and nothing runs while nothing changes. The window (`screen/direct.swift`) uses the control socket for apps without it.
apksim's compositor takes over what an app has drawn only once in each period of the display, halfway through, and loses pictures that
are done around that moment. `sleepLess` in `loader.c` wakes it as soon as there is one, but on average no more often than the display.

**Home screen** (`HomeScreen`, `Shortcuts`, `Launchers`, `Pins`, `PinSheet`, `Widgets`). Each app keeps its own shortcuts, and the
home screen reads them through `LauncherApps`. The widget service runs in the launcher's process and keeps its state in
`widgets.json`; other apps' calls are forwarded to it (`Desk` codes 50 to 55). Closed providers are started for their broadcasts.
Widgets update at most every 30 minutes; tests shorten this with `APKBOX_WIDGET_PERIOD` (ms). Only the home screen can be a widget
host, and generated previews are not kept over restarts.

**Memory.**
- `android` starts apksim and then only waits, with about 90 MB. `Run` in `capdroid` ends it 5 seconds after apksim runs, and watches
  apksim itself. apksim still starts the way Google intends.
- Android unpacks an app's code into memory of its own. `loader.c` stands in front of `mprotect`: when such a block becomes
  read-only, it writes the same bytes to a file in `APKBOX_CODE`, compares them, and maps the file in the block's place. If
  anything goes wrong, the block stays as it was.
- `Tidy.java` lets Java and the renderer free what they no longer need when an app is out of sight or its screen has another size.
- With nothing drawn for 3 seconds, `Screen.java` looks only every 15 seconds: macOS keeps the graphics card's memory for as long as
  there is work.

## microG

Tried with microG 0.3.19.252432, its Companion (which stands for the Play Store, and which Google's library insists on)
and Google's client library (play-services-location 21.3.0), each in its own process. Play services count as available;
the advertising ID, the current and last location, location updates and Companion's install referrer work.

apksim's option `--no-activity` keeps an app running without any screen, so microG and Companion stay in the background.

- Push messages need the phone to be registered with Google. `capdroid` turns both off in microG's settings, unless you run
  `capdroid microg --push on`.
- Sign-in, push messages and maps have not been tried. They talk to Google's servers.

## Android Studio's Layout Inspector

Studio puts a helper, a library and its inspectors on a device. The helper is a program for Android's own system, so it cannot run
here: `studio.py` answers in its place, over gRPC. `Studio` loads Studio's library and inspectors in the app, from copies in the
phone's folder, and answers for the library's native half. Nothing of Studio's is in CapDroid.
Before it does any of this, Studio asks each debuggable
app for its name, over `jdwp`. `debugger.py` answers that itself, so that no app gets slower. Test: `test/studio/run.sh`, with the
parts of an installed Studio, for views only: try Compose with Studio itself.

Compose's inspector counts recompositions by watching two methods of the app's `Composer`. On a phone, Studio's agent rewrites them. Here
`Watch` does it, without a debug agent, so the app stays fast: `natives.c` copies ART's record of the method, makes the record itself that
of a native method, and runs the copy from there. Compiled code is dropped then, as it can have the method inside it. A watched call takes
about 0.6 µs more. This depends on the layout of ART's records and on names in `libart.dylib`.

## Android Studio's Running Devices

For its mirrored screen, which the embedded Layout Inspector draws on, Studio starts another program for Android's own system. `mirror.py`
takes that command and answers in its place. It opens the three connections Studio waits for (video, sound, control), and does what
Studio asks. The video comes from `capdroid-mirror` (`screen/mirror/main.swift`), which reads the app's pictures as the phone's window does
and makes H.264 of them on the Mac's video hardware. Two things to know when changing it:

- adb's server ends itself when a device opens a port that nobody asked for with `reverse:forward`, or no longer. So the relay opens only
  the port that was asked for on the same connection, and all three at once.
- Studio's decoder gives up when a frame comes late, so there are no reordered frames. It also takes all colours for BT.601.

Test: `test/mirror/run.sh`, which does not need Studio.

## Debuggers

`debugger.py` answers adb's `jdwp` services and a few shell commands, in front of apksim's own adb endpoint, which has none of them.
In a debuggable app, `Debugger` loads the JDWP agent once a debugger connects, not before: the app's Java code is several times
slower with it. The agent listens on 127.0.0.1. apksim's agent reports breakpoints to a process's first debugger only, unless
the app was paused once, so `debugger.py` pauses it for a moment for later ones. An app that waits for a debugger goes on when
the debugger has been quiet for 1.3 s, not counting "resume", which `jdb` sends for every new thread. `deopt.c` corrects a fault in apksim's `libart.dylib`, see there. Test:
`test/debugger/run.sh`.

## Limits

- `taskAffinity` across apps does not exist, and Recents shows one card for each app.
- An App Link opens the app that names its host; nobody asks the website whether that app may.
- An alarm with another app's pending intent is lost when the process that set it ends.
- A sticky broadcast stays in its app, and the lists of apps or permissions to leave out are ignored.
- Apps hear nothing about connectivity, and jobs that wait for charging do not look at the Mac's power. microG gets no `BOOT_COMPLETED`.
- Within one app, a receiver's permission for its sender is not checked.
- apksim never frees the textures of old surfaces, so each change of the screen size, and resizing a window on the desktop, takes memory until the app ends.
- Rounded corners and the bounds of the privacy indicator are not reported.
- After a stack overflow on another thread than the main one, apksim gives the damaged stack to a later thread, and WebView's scripts can hang.
- `mailto:` and `geo:` links open nothing unless an app takes them.
- Two sandboxes with the same package cannot both be on the bus.
- A runtime ("dangerous") permission that another app defines is always refused, because nothing asks the user for those.
- An app says itself which package it is. Any process of the same Mac user could claim a name.
- The camera has no video, flash or raw pictures, and the NDK finds none, as apksim's `AImageReader` is empty.
- It depends on internals of apksim and Android, so an update of the Android CLI can break it. Run the test after one.
