package dev.apkbox.bridge;

import android.util.Log;

/**
 * Lets apps in separate apksim processes use each other's services, providers and broadcast receivers. apksim gives
 * every app its own stand-ins for Android's system services, which know only that app. This puts itself in front of
 * two of them, the activity manager and the package manager, and asks the other apps when they do not know an answer.
 */
public final class Bridge {
    static Bus bus;
    static final Desk desk = new Desk();
    static String instance; // the sandbox this app runs in

    static void log(String what, Throwable e) { Log.w("apkbox-bridge", what, e); }

    static void ended(Link link) {
        bus.ended(link);
        desk.ended(link);
        if (Side.NAME != null) return;
        Side.ended(link);
        Elsewhere.ended(link);
        Activities.ended(link);
    }

    private static volatile String zone;

    /** The Mac's time zone, also when it has changed. apksim leaves out what tells Java about it while Android starts (RuntimeInit), and then Java and ICU have UTC. */
    static void zone() {
        try {
            String link = System.getenv("APKBOX_LOCALTIME"), file = android.system.Os.readlink(link == null ? "/etc/localtime" : link); // tests have their own
            int at = file.indexOf("/zoneinfo/");
            if (at < 0) return;
            boolean first = zone == null;
            zone = file.substring(at + 10);
            Hidden.run(Hidden.type("android.os.SystemProperties"), "set", "persist.sys.timezone", zone);
            if (first) {
                try {
                    Hidden.run(Hidden.type("dalvik.system.RuntimeHooks"), "setTimeZoneIdSupplier", (java.util.function.Supplier<String>) () -> zone);
                } catch (UnsupportedOperationException e) {
                    // It takes only one: our own engine has given it Android's, which reads the property
                }
            }
            java.util.TimeZone.setDefault(null);    // in case that something has asked already
        } catch (Exception | LinkageError e) {
            log("the time zone is not the Mac's", e);
        }
    }

    /**
     * Loads a library that is next to bridge.jar. Android refuses one that is writable, which it is in an app from the disk image: macOS
     * cannot mark a read-only file as allowed. Then a read-only copy in the phone's folder is loaded.
     */
    static void load(String folder, String name) throws java.io.IOException {
        String jar = Bridge.class.getClassLoader().toString();
        java.io.File file = new java.io.File(jar.substring(jar.indexOf("zip file \"") + 10, jar.indexOf("bridge.jar\"")), name);
        if (file.canWrite()) {
            byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
            java.io.File copy = new java.io.File(folder, name);
            if (!copy.isFile() || copy.canWrite() || !java.util.Arrays.equals(bytes, java.nio.file.Files.readAllBytes(copy.toPath()))) {
                java.io.File part = java.io.File.createTempFile(name, ".part", new java.io.File(folder)); // other apps may be starting too
                try {
                    java.nio.file.Files.write(part.toPath(), bytes);
                    if (!part.setReadOnly() || !part.renameTo(copy)) throw new java.io.IOException("no read-only copy of " + name);
                } finally {
                    part.delete();
                }
            }
            file = copy;
        }
        System.load(file.getPath());
    }

    /**
     * Called by loader.c on a thread of its own, before the app's code runs. APKBOX_INSTANCE asks for the app's
     * notifications under that name; APKBOX_ALONE keeps the app apart from the others. For APKBOX_CERTS see Certs.
     */
    public static void start(String folder) throws Exception {
        String tray = System.getenv("APKBOX_INSTANCE");
        boolean alone = System.getenv("APKBOX_ALONE") != null;
        new java.io.File(folder).mkdirs();
        if (tray != null && System.getenv("APKBOX_DEBUG") != null) {
            Debugger.listen(folder, tray);
            Studio.listen(folder, tray);
        }
        // Uri and its subclasses need each other to load. The app's thread starts with Uri, and reading manifests (Apps) with a
        // subclass: at the same moment, both would wait for ever. Once Uri is there, the order does not matter.
        android.net.Uri.EMPTY.toString();
        zone();
        try {
            Certs.install();
        } catch (Exception | LinkageError e) { // a new version of apksim, perhaps: go on with the built-in ones
            log("added certificates are not used", e);
        }
        if (System.getenv("APKBOX_SIDE") != null) {
            Side.start(folder);
            return;
        }
        if (System.getenv("CAPDROID_PROCESS") != null) {
            Elsewhere.start(folder);
            return;
        }
        if (!alone) {
            bus = new Bus(folder);
            instance = (String) Hidden.run(Hidden.type("com.droidsim.am.AppRunner"), "instanceName");
            Hooks.install();
            try {
                Events.install();
                Alarms.install();
            } catch (LinkageError | RuntimeException e) { // a new version of apksim, perhaps: go on without
                log("the app hears less from the system", e);
            }
        }
        Life.install(folder, tray);
        Video.start();
        if (tray != null) {     // the app may look for its notifications, alarms and jobs at once
            Notes.watch(folder, tray);
            try {
                Later.watch(new java.io.File(folder), tray);
            } catch (LinkageError | RuntimeException e) { // a new version of apksim, perhaps: go on without
                log("alarms and jobs end with the app", e);
            }
        }
        // An app may ask for these two at once, and only what asks after they are loaded gets them
        try {
            // An empty Vulkan, which apksim has not even the name of. Whatever asks for libvulkan.so later gets the one that is loaded.
            load(folder, "libvulkan.so");
        } catch (LinkageError | RuntimeException | java.io.IOException e) {
            log("there is no empty Vulkan", e);
        }
        Camera.withoutNdk(folder); // apksim's own library for that crashes apps
        Sockets.ready(); // up to here the app has waited; it can do without the rest for a moment
        if (tray != null || !alone) {
            try {
                if (tray != null) Cutout.install(folder); // the home screen has no use for it
            } catch (LinkageError | RuntimeException e) {
                log("the app does not know of the camera's hole", e);
            }
            try {
                Bars.install();
            } catch (LinkageError | RuntimeException e) { // a new version of apksim, perhaps: go on with its plain strips
                log("the bars do not follow the app", e);
            }
            try {
                Bars.installVolume();
            } catch (LinkageError | RuntimeException e) {
                log("the volume keys show nothing", e);
            }
        }
        if (!alone) {
            try {
                Photos.install();
                Documents.install();
            } catch (RuntimeException e) { // no such folder, or no access to it: go on with an empty list
                log("there are no shared photos", e);
            }
        }
        try {
            if (!"off".equals(System.getenv("APKBOX_CAMERA"))) Camera.install(new Camera.Window(new java.io.File(folder, "camera.sock").getPath(), tray));
        } catch (LinkageError | RuntimeException e) { // a new version of apksim, perhaps: go on without
            log("there is no camera", e);
        }
        try {
            Finger.install();
        } catch (LinkageError | RuntimeException e) { // a new version of apksim, perhaps: go on without
            log("there is no fingerprint sensor", e);
        }
        try {
            Answers.install();
        } catch (LinkageError | RuntimeException e) { // a new version of apksim, perhaps: go on without
            log("some calls will wait long for an answer", e);
        }
        try {
            Nearby.install(alone ? null : new java.io.File(folder));
        } catch (LinkageError | RuntimeException e) { // a new version of apksim, perhaps: go on without
            log("apps do not find each other's network services", e);
        }
        try {
            if (!alone) Speech.install(new java.io.File(folder));
        } catch (LinkageError | RuntimeException e) { // a new version of apksim, perhaps: go on without
            log("there is no text-to-speech", e);
        }
        if (tray != null || !alone) Screen.watch(folder, tray != null ? tray : instance);
        if (alone) return;
        String self;
        while ((self = Hidden.self()) == null) Thread.sleep(1);
        Phone.listen(); // before other apps find this one, as the phone then counts on it
        bus.join();
        Log.i("apkbox-bridge", self + " is on the bus as uid " + bus.uid());
        Access.start();
        Grants.load();
        HomeScreen.ready();
        Tidy.begin();
        Debugger.await(); // Events.ready() gives an app that does not start a few seconds only
        try {
            Events.ready();
        } catch (LinkageError | RuntimeException e) {
            log("the phone's language, text size or location is not used", e);
        }
        if (System.getenv("APKBOX_ON_DEMAND") != null) Rest.watch(); // apkbox itself uses Later instead
        Permits.ready(null);
        Apps.view(false); // reads the other apps' manifests before this app asks about them
    }

    /**
     * Called by loader.c on the main thread, before the app's providers start: the highest android:initOrder first. apksim takes the
     * manifest's order. Then, if asked to, waits for a debugger.
     */
    static void order() throws Exception {
        Class<?> thread = Hidden.type("android.app.ActivityThread");
        Object bound = Hidden.get(thread, "mBoundApplication", Hidden.run(thread, "currentActivityThread"));
        java.util.List<android.content.pm.ProviderInfo> all = (java.util.List) Hidden.get(bound.getClass(), "providers", bound);
        if (all != null) {
            all = new java.util.ArrayList<>(all);
            all.sort((a, b) -> Integer.compare(b.initOrder, a.initOrder));
            Hidden.set(bound.getClass(), "providers", bound, all);
        }
        Debugger.await();
    }
}
