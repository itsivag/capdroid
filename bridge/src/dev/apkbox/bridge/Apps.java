package dev.apkbox.bridge;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import java.io.File;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Every app of the phone, running or not. capdroid lists them in the bus folder (apps.json), and each running app adds
 * itself (UID.app). apksim's own parser reads their APKs, and its own matching answers questions about them: its
 * InstalledPackages takes them next to the packages of this app's sandbox.
 */
final class Apps {
    static final int ACTIVITY = 0, RECEIVER = 1, SERVICE = 2;    // the kinds of components, as apksim numbers them
    static final long MATCH = 1024, DEFAULT = PackageManager.MATCH_DEFAULT_ONLY | MATCH;
    private static final Class<?> packages = Hidden.type("com.droidsim.pm.InstalledPackages"), pkg = Hidden.type("com.droidsim.pm.InstalledPackages$Pkg"),
            installer = Hidden.type("com.droidsim.pm.ApkInstaller");
    private static final List<String> forced = Arrays.asList("com.google.android.gms", "com.android.vending", Permits.SETTINGS); // seen by every app on a phone, too

    static final class App {
        String id, instance, name;
        int uid;
        boolean stopped;        // the user has not opened it yet, or has stopped it: Android does not start it for broadcasts
        private File apk;
        private Object pkg;     // InstalledPackages.Pkg
        private Object parsed;  // AndroidPackage
    }

    private static final Map<String, Object> parsed = new HashMap<>();  // by path and date, or an error
    private static final Set<String> met = ConcurrentHashMap.newKeySet();    // apps that used this one: it may see them
    private static Map<String, App> apps = Collections.emptyMap();
    private static String read = "";
    private static Object base, everyone, visible;

    // The list

    /** All other apps by package. */
    static synchronized Map<String, App> others() {
        File[] files = Bridge.bus.lists();
        StringBuilder state = new StringBuilder();
        for (File file : files) state.append(file.getName()).append(file.lastModified()).append(' ').append(file.length()).append(' ');
        if (state.toString().equals(read)) return apps;
        Map<String, App> now = new TreeMap<>();
        for (File file : files) {
            try {
                JSONArray list = new JSONArray(Bus.read(file));
                for (int i = 0; i < list.length(); i++) add(now, list.getJSONObject(i), file.getName().equals("apps.json"));
            } catch (JSONException e) {
                Bridge.log("cannot read " + file, e);   // being written right now; the next look finds it whole
            }
        }
        apps = now;
        read = state.toString();
        everyone = visible = null;
        return apps;
    }

    private static void add(Map<String, App> all, JSONObject from, boolean listed) throws JSONException {
        App app = new App();
        app.name = from.getString("package");
        app.instance = from.getString("instance");
        app.id = from.optString("id", app.instance + "/" + app.name);
        app.apk = new File(from.getString("apk"));
        app.stopped = from.optBoolean("stopped");
        if (app.name.equals(Hidden.self()) || !app.apk.exists()) return;
        // One package can be installed several times. This app's own sandbox comes first, then the one with its name.
        App other = all.get(app.name);
        if (other != null && (!listed || rank(other) <= rank(app))) return;
        app.uid = Bridge.bus.uidOf(app.name);
        all.put(app.name, app);
    }

    private static int rank(App app) { return app.instance.equals(Bridge.instance) ? 0 : app.instance.equals(app.name) ? 1 : 2; }

    /** Another app by its package, or null. */
    static App get(String name) { return name == null ? null : others().get(name); }

    static boolean stopped(String name) {
        App app = get(name);
        return app != null && app.stopped;
    }

    /** Whether a component of another app is on. An app can change that for its own, which apksim keeps in its sandbox. */
    static boolean enabled(App app, ComponentInfo info) {
        File file = new File(app.apk.getParentFile().getParentFile().getParentFile(), "system/users/0/package-restrictions.json");
        JSONObject own = null;
        try {
            if (file.exists()) own = new JSONObject(Bus.read(file)).optJSONObject(app.name);
        } catch (JSONException e) {
            Bridge.log("cannot read " + file, e);
        }
        JSONObject parts = own == null ? null : own.optJSONObject("components");
        int all = own == null ? 0 : own.optInt("enabled"), one = parts == null ? 0 : parts.optInt(info.name); // PackageManager.COMPONENT_ENABLED_STATE_…
        return (all == 0 ? info.applicationInfo.enabled : all == 1) && (one == 0 ? info.enabled : one == 1);
    }

    /** The main APK of another app, or null. */
    static String apk(String name) {
        App app = get(name);
        return app == null ? null : app.apk.getPath();
    }

    // Their packages

    private static synchronized boolean load(App app) {
        if (app.pkg != null) return true;
        String key = app.apk + "@" + app.apk.lastModified() + "/" + app.apk.length();
        try {
            if (!parsed.containsKey(key)) {
                parsed.put(key, null);  // not again if it fails
                File folder = app.apk.getParentFile();
                boolean splits = app.apk.getName().equals("base.apk") && (Boolean) Hidden.run(packages, "hasSplitApks", folder);
                Object it = Hidden.run(installer, "parseFull", splits ? folder : app.apk);
                Hidden.run(it, "setUid", app.uid);
                Hidden.run(it, "setPath", splits ? folder.getPath() : app.apk.getPath());
                Hidden.run(it, "setNativeLibraryRootDir", new File(folder, "lib").getPath());
                Hidden.run(it, "setNativeLibraryDir", new File(folder, "lib/arm64").getPath());
                Hidden.run(it, "setSystem", false);
                parsed.put(key, Hidden.run(it, "hideAsFinal"));
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) { // apksim's InstallException, which Hidden passes on
            Bridge.log("cannot read " + app.apk, e);
        }
        app.parsed = parsed.get(key);
        if (app.parsed == null) return false;
        long date = app.apk.lastModified();
        app.pkg = Hidden.make(pkg, app.name, app.uid, false, date, date, null, app.parsed, Collections.emptyList(), key);
        return true;
    }

    /** apksim's packages: those in this app's sandbox, and the other apps, either all or those this app may see. */
    static synchronized Object view(boolean all) {
        Collection<App> others = others().values();
        Object own = Hidden.run(packages, "current");
        if (own != base) everyone = visible = null;
        base = own;
        if (everyone == null) {
            Object found = copy(own);
            for (App app : others) if (load(app)) Hidden.run(found, "add", app.pkg);
            everyone = found;
        }
        if (all) return everyone;
        Object known = visible;
        if (known == null) {
            known = copy(own);
            for (App app : others) if (app.pkg != null && sees(app)) Hidden.run(known, "add", app.pkg);
            if (everyone != null) visible = known;    // else the phone's apps have changed meanwhile
        }
        return known;
    }

    private static Object copy(Object from) {
        Object it = Hidden.make(packages, new File("/"), 0L, 0L);
        for (Object each : (List<?>) Hidden.run(from, "all")) Hidden.run(it, "add", each);
        return it;
    }

    // Which apps this one may see: Android 11's package visibility

    static void met(String app) {
        if (!met.add(app)) return;
        synchronized (Apps.class) {
            visible = null;
        }
    }

    static boolean sees(String app) {
        App it = get(app);
        return it != null && sees(it);
    }

    private static Object manifest() { return Hidden.run(Hidden.run(Hidden.run(packages, "current"), "get", Hidden.self()), "parsed"); }

    private static boolean seesAll(Object self) {
        return (Integer) Hidden.run(self, "getTargetSdkVersion") < 30 || ((Collection<?>) Hidden.run(self, "getRequestedPermissions")).contains("android.permission.QUERY_ALL_PACKAGES");
    }

    private static synchronized boolean sees(App app) {
        if (!load(app)) return false;
        if (forced.contains(app.name) || met.contains(app.name)) return true;
        Object self = manifest();
        if (seesAll(self)) return true;
        if (((Collection<?>) Hidden.run(self, "getQueriesPackages")).contains(app.name)) return true;
        for (Object authority : (Collection<?>) Hidden.run(self, "getQueriesProviders")) {
            if (name(Hidden.run(view(true), "providerForAuthority", authority, 0L)).equals(app.name)) return true;
        }
        for (Object intent : (Collection<?>) Hidden.run(self, "getQueriesIntents")) {
            Intent in = new Intent((Intent) intent).setPackage(app.name);
            for (int kind = ACTIVITY; kind <= SERVICE; kind++) {
                for (ResolveInfo each : query(true, kind, in, in.getType(), 0)) if (component(each).exported) return true;
            }
        }
        return false;
    }

    /** Whether this app may know that the phone can open web pages. */
    static boolean seesBrowsers(Intent web) {
        Object self = manifest();
        if (seesAll(self)) return true;
        for (Object each : (Collection<?>) Hidden.run(self, "getQueriesIntents")) {
            Intent query = (Intent) each;
            if (Intent.ACTION_VIEW.equals(query.getAction()) && web.getScheme().equals(query.getScheme())) return true;
        }
        return false;
    }

    private static String name(Object component) { return component == null ? "" : ((ComponentInfo) component).packageName; }

    // Questions

    static ComponentInfo component(ResolveInfo info) { return info.activityInfo != null ? info.activityInfo : info.serviceInfo != null ? info.serviceInfo : info.providerInfo; }

    @SuppressWarnings("unchecked")
    static List<ResolveInfo> query(boolean all, int kind, Intent intent, String type, long flags) {
        return (List<ResolveInfo>) Hidden.run(view(all), "query", kind, intent, type, flags);
    }

    static ComponentInfo component(int kind, ComponentName name) {
        return (ComponentInfo) Hidden.run(view(true), "component", kind, name, MATCH);
    }

    static PackageInfo info(String app, long flags) { return (PackageInfo) Hidden.run(view(true), "packageInfo", app, flags); }

    /** Whether an app has a permission: it asks for it, and Android, the phone or the app that defines it would give it. */
    static boolean holds(String app, String permission) {
        Object it = Hidden.run(view(true), "get", app);
        Object manifest = it == null ? null : Hidden.run(it, "parsed");
        if (manifest == null || !((Collection<?>) Hidden.run(manifest, "getRequestedPermissions")).contains(permission)) return false;
        if (app.equals(Hidden.self()) && (Integer) Hidden.run(Hidden.type("com.droidsim.pm.RuntimePermissions"), "checkPackage", app, permission) != 0) {
            if ((Boolean) Hidden.run(Hidden.type("com.droidsim.pm.RuntimePermissions"), "isRuntime", permission)) return false; // the user's own choice
        }
        PermissionInfo info = definition(permission);
        if (info == null) return false;
        switch (info.getProtection()) {
            case PermissionInfo.PROTECTION_NORMAL: return true;
            case PermissionInfo.PROTECTION_SIGNATURE: return sameSigner(app, info.packageName);
            default: return Permits.on() ? Permits.granted(app, permission, (Integer) Hidden.run(manifest, "getTargetSdkVersion")) : info.packageName.equals("android");
        }
    }

    /** What the app that defines a permission, or Android, says about it. */
    static PermissionInfo definition(String permission) {
        Object platform = ((Map<?, ?>) Hidden.run(Hidden.type("com.droidsim.pm.PermissionDefs"), "platform")).get(permission);
        if (platform != null) return (PermissionInfo) Hidden.run(platform, "toInfo");
        for (Object each : (List<?>) Hidden.run(view(true), "all")) {
            PackageInfo definer = (PackageInfo) Hidden.run(view(true), "packageInfo", each, (long) PackageManager.GET_PERMISSIONS);
            for (PermissionInfo defined : definer == null || definer.permissions == null ? new PermissionInfo[0] : definer.permissions) if (defined.name.equals(permission)) return defined;
        }
        return null;
    }

    static boolean sameSigner(String one, String other) {
        Signature[] mine = signers(one), theirs = signers(other);
        return mine != null && theirs != null && Arrays.equals(mine, theirs);
    }

    private static Signature[] signers(String app) {
        PackageInfo info = info(app, PackageManager.GET_SIGNING_CERTIFICATES);
        return info == null || info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
    }

    /** Throws what Android would, if this app may not use a component of another one. */
    static void check(String caller, String what, ComponentInfo info, String permission) {
        String who = what + " from " + caller + " (uid=" + (get(caller) == null && !caller.equals(Hidden.self()) ? android.os.Process.SHELL_UID : Bridge.bus.uidOf(caller)) + ")";
        if (caller.equals(HomeScreen.APP) && info instanceof ActivityInfo) return;   // it opens the settings of widgets, which need not be exported
        if (!info.exported) throw new SecurityException("Permission Denial: " + who + " not exported from uid " + info.applicationInfo.uid);
        if (permission != null && !holds(caller, permission)) throw new SecurityException("Permission Denial: " + who + " requires " + permission);
    }

    static boolean allowed(String caller, ActivityInfo info) {
        return info.packageName.equals(caller) || caller.equals(HomeScreen.APP) || info.exported && (info.permission == null || holds(caller, info.permission));
    }
}
