package capdroid.engine;

import android.app.ActivityThread;
import android.app.ContentProviderHolder;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ProviderInfoList;
import android.content.res.CompatibilityInfo;
import android.content.res.Configuration;
import android.content.ComponentName;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.IServiceManager;
import android.os.Looper;
import android.os.Process;
import android.os.ServiceManager;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.LinkedBlockingQueue;
import org.json.JSONObject;

/**
 * Runs one Android app in this process: puts the system services in place that the app looks for, and then starts Android's own
 * ActivityThread, as Zygote does on a phone. The options are NAME=VALUE: `root`, the
 * folder of the instance; `app`; `profile`, a JSON file about the phone; `framework`; and `start`, one word for `am start`, as often as needed.
 */
public class Main {
    static final LinkedBlockingQueue<String> news = new LinkedBlockingQueue<>();

    /** Tells the program that started this process something that only it can do. */
    static void tell(String what) {
        news.add(what);
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = new HashMap<>();
        List<String> start = new ArrayList<>();
        for (String a : args) {
            String name = a.substring(0, a.indexOf('=')), value = a.substring(a.indexOf('=') + 1);
            if (name.equals("start")) {
                start.add(value);
            } else {
                options.put(name, value);
            }
        }
        File root = new File(options.get("root"));
        String name = options.get("app");
        System.loadLibrary("android_runtime");
        System.loadLibrary("capdroid_app");
        android.webkit.WebViewFactory.prepareWebViewInZygote();
        if (options.containsKey("audio")) {   // `null`: nothing is heard. libandroid_runtime.so reads it
            android.os.SystemProperties.set("debug.capdroid.audio", options.get("audio"));
        }
        if (System.getenv("CAPDROID_PHONE") != null) {
            endWith(Integer.parseInt(System.getenv("CAPDROID_PHONE")));
        }
        if (options.containsKey("timeout")) {
            end(Long.parseLong(options.get("timeout")));
        }
        Looper.prepareMainLooper();
        AppRunner.app = name;
        AppRunner.instance = root.getName();
        DeviceConfiguration.start(new JSONObject(new String(Files.readAllBytes(new File(options.get("profile")).toPath()))));
        ProcessIdentity.set(uid(root, name), uid(root, name));
        Log.i("capdroid", "process identity: " + name + " in " + AppRunner.instance);
        Keystore.install();
        SystemAssets.framework = new File(options.get("framework"));
        ParsedCache.folder = new File(root, "data/system/package_cache");
        InstalledPackages packages = new InstalledPackages(features(root));
        InstalledPackages.choices(new File(root, "data/system/users/0/package-restrictions.json"));
        packages.add(SystemAssets.framework, new File(root, "data/system"), new File("/system/lib64"), Process.SYSTEM_UID, true);
        for (File one : list(new File(root, "data/app"))) {
            try {
                String of = one.getName().split("-")[0];
                packages.add(one, new File(root, "data/data/" + of), new File(one, "lib/arm64"), uid(root, of), false);
            } catch (Exception e) {
                Log.e("capdroid", "cannot read " + one, e);
            }
        }
        InstalledPackages.Pkg app = packages.get(name);
        if (app == null) {
            System.err.println("capdroid-engine: " + name + " is not installed");
            System.exit(2);
        }
        String denied = options.getOrDefault("deny", "");
        RuntimePermissions.sDenyAll = denied.equals("*");
        for (String one : denied.isEmpty() ? new String[0] : denied.split(",")) {
            RuntimePermissions.sDenials.put(one, 1);
        }
        AppRunner.target = app.manifest.getTargetSdkVersion();
        DeviceConfiguration.again();
        for (String f : new String[] {"data/data/" + name + "/cache", "data/data/" + name + "/code_cache", "data/data/" + name + "/files", "data/user_de/0/" + name}) {
            new File(root, f).mkdirs();
        }
        if (packages.get(InputMethods.PACKAGE) != null) {
            for (String f : new String[] {"data/data/" + InputMethods.PACKAGE, "data/user_de/0/" + InputMethods.PACKAGE}) {
                new File(root, f).mkdirs();
            }
        }

        // What all processes of a phone see of each other
        com.android.internal.os.ApplicationSharedMemory shared = com.android.internal.os.ApplicationSharedMemory.create();
        shared.writeSystemFeaturesCache(new android.content.pm.SystemFeaturesCache(packages.features()).getSdkFeatureVersions());
        java.io.FileDescriptor sharedFile = shared.getReadOnlyFileDescriptor();
        Settings settings = new Settings(new File(root, "data/system/settings.properties"), firstSettings());
        Downloads downloads = new Downloads(new File(root, "data/data/" + name + "/no_backup/capdroid-downloads.db"), name);
        if (System.getenv("APKBOX_SIDE") != null || System.getenv("CAPDROID_PROCESS") != null) {
            android.os.SystemProperties.set("capdroid.hold", "1");      // until the bridge has made it the process of an isolated service, see Side.java
        }
        // The companion's uid file is a copy of the app's. Use that same number, which ProcessIdentity already has from the copy.
        if (System.getenv("CAPDROID_PROCESS") != null && System.getenv("CAPDROID_UID") != null) {
            int uid = Integer.parseInt(System.getenv("CAPDROID_UID"));
            ProcessIdentity.set(uid, uid);
        }
        ActivityTasks tasks = ActivityTasks.get();
        first(tasks, options, start, name);
        Processes[] all = new Processes[1];
        all[0] = new Processes((thread, begun) -> {
            ApplicationInfo info = packages.application(name, PackageManager.GET_META_DATA | PackageManager.GET_SHARED_LIBRARY_FILES);
            offer(all[0], "settings", settings);
            offer(all[0], android.provider.Downloads.Impl.AUTHORITY, downloads);
            Notifications.get().start(new File(root, "data/system/notifications"));
            for (int i = 0; i < 5000 && !android.os.SystemProperties.get("capdroid.hold").isEmpty(); i++) {
                android.os.SystemClock.sleep(1);        // the bridge wants to be there first
            }
            BroadcastQueue.get().putSticky(BatteryService.stickyIntent());
            String named = System.getenv("CAPDROID_PROCESS");
            String process = named == null || named.isEmpty() ? info.processName : named;
            if (named != null && !named.isEmpty()) info.processName = process;
            // Another process of this app shares its data, and the providers it reads may live in the default process.
            List<ProviderInfo> providers = named == null || named.isEmpty() ? packages.providers(info.processName)
                    : new ArrayList<>(packages.providers(null).stream().filter(p -> name.equals(p.packageName)).toList());
            thread.bindApplication(process, info, null, null, false, ProviderInfoList.fromList(providers), null, null, null, null,
                    null, options.containsKey("debug") ? android.app.ApplicationThreadConstants.DEBUG_WAIT : android.app.ApplicationThreadConstants.DEBUG_OFF, false, false,
                    false, false, new Configuration(DeviceConfiguration.global()), CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO, null /* no services: the bridge may have looked some up */, new Bundle(), "unknown", null, null,
                    without(options.get("framework"), info.targetSdkVersion), new long[0], new long[0], false, null, sharedFile, begun, begun);
            new android.os.Handler(Looper.getMainLooper()).post(downloads::resume);    // once the app is there
        });
        publish(all[0], new File(root, "data/system/keystore/" + name));
        if (options.containsKey("boot")) {
            BroadcastQueue.get().sendBootBroadcasts(name);
        }
        JobRunner.get().ready(new File(root, "data/system/jobs"));
        zone();
        ActivityThread.initializeMainlineModules();
        java.lang.reflect.Method begin = com.android.internal.os.RuntimeInit.class.getDeclaredMethod("commonInit");
        begin.setAccessible(true);
        begin.invoke(null);
        libcore.content.type.MimeMap.setDefaultSupplier(android.content.type.DefaultMimeMapFactory::create);
        new Control(new File(options.getOrDefault("socket", root + "/control.sock"))).start();
        ScreenLink.watch();

        java.lang.reflect.Constructor<ActivityThread> made = ActivityThread.class.getDeclaredConstructor();
        made.setAccessible(true);
        ActivityThread thread = made.newInstance();
        // ActivityThread.main() keeps it for the process, and Android posts to it: listeners of settings, for one
        java.lang.reflect.Field main = ActivityThread.class.getDeclaredField("sMainThreadHandler");
        main.setAccessible(true);
        main.set(null, thread.getHandler());
        java.lang.reflect.Method attach = ActivityThread.class.getDeclaredMethod("attach", boolean.class, long.class);
        attach.setAccessible(true);
        attach.invoke(thread, false, android.os.SystemClock.uptimeMillis());
        Looper.loop();
    }

    /** The phone is where the Mac is. */
    private static void zone() {
        try {
            String to = Files.readSymbolicLink(java.nio.file.Path.of("/etc/localtime")).toString();
            android.os.SystemProperties.set("persist.sys.timezone", to.substring(to.indexOf("zoneinfo/") + 9));
        } catch (IOException | RuntimeException e) {
            Log.w("capdroid", "cannot tell the time zone", e);
        }
    }

    /** The changes in Android's behaviour that this app does not get (framework/compat.py). */
    private static long[] without(String framework, int target) {
        try {
            return Files.readAllLines(new File(new File(framework).getParent(), "compat.txt").toPath()).stream().map(l -> l.split(" "))
                    .filter(c -> c[1].equals("-") || Integer.parseInt(c[1]) > target).mapToLong(c -> Long.parseLong(c[0])).sorted().toArray();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static File[] list(File folder) {
        File[] found = folder.listFiles(f -> f.isDirectory() && !f.getName().startsWith("."));
        if (found == null) {
            return new File[0];
        }
        Arrays.sort(found);
        return found;
    }

    /** Every app has a user of its own, which stays the same for as long as it is installed. */
    private static int uid(File root, String name) throws IOException {
        File file = new File(root, "data/system/uids/" + name);
        file.getParentFile().mkdirs();
        if (!file.exists()) {
            int most = Process.FIRST_APPLICATION_UID - 1;
            for (File f : file.getParentFile().listFiles()) {
                most = Math.max(most, Integer.parseInt(new String(Files.readAllBytes(f.toPath())).trim()));
            }
            Files.write(file.toPath(), String.valueOf(most + 1).getBytes());
        }
        return Integer.parseInt(new String(Files.readAllBytes(file.toPath())).trim());
    }

    private static java.util.Set<String> features(File root) throws IOException {
        File file = new File(root, "data/system/features");
        return new java.util.HashSet<>(file.exists() ? Files.readAllLines(file.toPath()) : List.of(
                PackageManager.FEATURE_TOUCHSCREEN, PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH, PackageManager.FEATURE_FAKETOUCH, PackageManager.FEATURE_WIFI,
                PackageManager.FEATURE_SCREEN_PORTRAIT, PackageManager.FEATURE_SCREEN_LANDSCAPE, PackageManager.FEATURE_AUDIO_OUTPUT, PackageManager.FEATURE_APP_WIDGETS,
                PackageManager.FEATURE_WEBVIEW));
    }

    private static Map<String, String> firstSettings() {
        Map<String, String> s = new TreeMap<>();
        s.put("system/screen_brightness", "128");
        s.put("system/font_scale", "1.0");
        s.put("system/time_12_24", "24");
        s.put("system/accelerometer_rotation", "0");
        s.put("global/device_provisioned", "1");
        s.put("global/window_animation_scale", "1.0");
        s.put("global/transition_animation_scale", "1.0");
        s.put("global/animator_duration_scale", "1.0");
        s.put("secure/user_setup_complete", "1");
        s.put("secure/android_id", Long.toHexString(new java.security.SecureRandom().nextLong() | 1L << 63));
        if (InputMethods.on()) {
            s.put("secure/default_input_method", InputMethods.ID);
            s.put("secure/enabled_input_methods", InputMethods.ID);
        }
        return s;
    }

    /** The intent that `am start` makes of these words. */
    static Intent intent(String[] words) {
        try {
            android.os.ShellCommand command = new android.os.ShellCommand() {
                @Override
                public int onCommand(String c) {
                    return 0;
                }

                @Override
                public void onHelp() {}
            };
            if (java.util.Arrays.stream(words).noneMatch(java.util.Set.of("-a", "-n", "-d", "-t", "-c", "-p")::contains) && words.length > 0 && words[0].startsWith("-")) {
                // Only what goes with it: then it is for what the app's icon opens
                String[] all = {"-a", Intent.ACTION_MAIN, "-c", Intent.CATEGORY_LAUNCHER};
                words = java.util.stream.Stream.concat(java.util.Arrays.stream(all), java.util.Arrays.stream(words)).toArray(String[]::new);
            }
            command.init(null, null, null, null, words, 0);
            return Intent.parseCommandArgs(command, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        } catch (java.net.URISyntaxException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
    }

    /** The app does not outlive the phone that shows it, even if that was killed. */
    private static void endWith(int phone) {
        Thread watch = new Thread(() -> {
            try {
                while (true) {
                    android.system.Os.kill(phone, 0);
                    android.os.SystemClock.sleep(1000);
                }
            } catch (android.system.ErrnoException e) {
                Quit.request("the phone is gone");
            }
        }, "capdroid phone");
        watch.setDaemon(true);
        watch.start();
    }

    private static void end(long seconds) {
        Thread timer = new Thread(() -> {
            android.os.SystemClock.sleep(seconds * 1000);
            Runtime.getRuntime().halt(124);
        }, "capdroid timeout");
        timer.setDaemon(true);
        timer.start();
    }

    /** What the app opens with: what the words of `am start` say, or else what its icon opens. */
    private static void first(ActivityTasks tasks, Map<String, String> options, List<String> start, String name) {
        if (options.containsKey("quiet")) {
            return;
        }
        EntryActivity icon = EntryActivity.resolve(name, options.get("activity"));
        if (options.containsKey("activity") && icon.component == null) {    // not one with an icon
            icon.component = new ComponentName(name, options.get("activity"));
        }
        Intent wanted = start.isEmpty() ? null : intent(start.toArray(new String[0])).setPackage(name);
        if (wanted != null && wanted.getComponent() == null && Intent.ACTION_MAIN.equals(wanted.getAction()) && icon.component != null) {
            wanted.setComponent(icon.component);
        }
        ComponentName opens = icon.component;
        if (wanted != null) {
            List<InstalledPackages.Match> found = InstalledPackages.current().find("activity", wanted, wanted.getType(), 0);
            if (found.isEmpty()) {
                System.err.println("capdroid-engine: cannot start " + wanted);
                System.exit(2);
            }
            opens = found.get(0).info().getComponentName();
        }
        tasks.mEntry = opens;
        tasks.mLaunchOnBind = opens != null;
        tasks.entry = wanted != null ? wanted : icon.launchCategory == null ? null : new Intent(Intent.ACTION_MAIN).addCategory(icon.launchCategory);
    }

    /** A provider of the engine's own, which apps find as one of the system's. */
    private static void offer(Processes processes, String authority, android.content.ContentProvider provider) {
        ProviderInfo info = new ProviderInfo();
        info.authority = authority;
        info.name = provider.getClass().getName();
        info.packageName = info.processName = "android";
        info.exported = true;
        info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = "android";
        info.applicationInfo.uid = Process.SYSTEM_UID;
        provider.attachInfo(AppProcess.context(), info);      // insert asks it whose it is
        ContentProviderHolder holder = new ContentProviderHolder(info);
        holder.provider = provider.getIContentProvider();
        holder.noReleaseNeeded = true;
        processes.offer(authority, holder);
    }

    /** Puts the services where apps look for them. A name that nobody offers is null, as on a phone without that service. */
    private static void publish(Processes processes, File keys) throws ReflectiveOperationException {
        Map<String, Service> services = new HashMap<>();
        services.put("package", InstalledPackages.current().service);
        services.put("activity", processes.service);
        services.put("activity_task", ActivityTasks.get().service);
        services.put("window", WindowManagerState.get().manager);
        services.put("display", DisplayService.service);
        services.put("input", Keyboard.service());
        services.put("alarm", AlarmScheduler.get().service);
        services.put("jobscheduler", JobRunner.get().service);
        services.put("notification", Notifications.get().service);
        services.put("clipboard", new Clipboard().service);
        services.put("content", new Content().service);
        services.put("audio", AudioService.service);
        services.put("media_session", MediaSessionService.sInstance.service);
        services.put("connectivity", Connectivity.get().service);
        services.put("location", LocationService.get().service);
        services.put("batteryproperties", BatteryService.service);
        services.put("webviewupdate", new WebViewUpdate().service);
        services.put("input_method", InputMethods.get().service);
        // Only a binder under that name, which microG's DroidGuard looks up: pictures are put together in this process (SurfaceFlinger)
        services.put("SurfaceFlinger", new Service(IInterface.class));
        Quiet.add(services);
        Keystore.add(services, keys);
        Map<String, IBinder> cache = new HashMap<>();
        services.forEach((name, service) -> cache.put(name, service.binder));
        Service names = new Service(IServiceManager.class)
                .on("getService2", a -> found(cache.get(a[0])))
                .on("checkService2", a -> found(cache.get(a[0])))
                .on("getService", a -> cache.get(a[0]))
                .on("checkService", a -> cache.get(a[0]))
                .on("isDeclared", a -> cache.containsKey(a[0]))
                .on("listServices", a -> cache.keySet().toArray(new String[0]))
                .on("addService", a -> cache.put((String) a[0], (IBinder) a[1]));
        Field field = ServiceManager.class.getDeclaredField("sServiceManager");
        field.setAccessible(true);
        field.set(null, names.proxy);
    }

    private static android.os.Service found(IBinder binder) {
        android.os.ServiceWithMetadata one = new android.os.ServiceWithMetadata();
        one.service = binder;
        return android.os.Service.serviceWithMetadata(one);
    }
}
