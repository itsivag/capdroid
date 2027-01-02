package capdroid.engine;

import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.FeatureInfo;
import android.content.pm.IPackageManager;
import android.content.pm.InstallSourceInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInfoList;
import android.content.pm.PackageManager;
import android.content.pm.ParceledListSlice;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import com.android.internal.pm.parsing.AppInfoUtils;
import com.android.internal.pm.parsing.PackageInfoCommonUtils;
import com.android.internal.pm.parsing.PackageParserException;
import com.android.internal.pm.parsing.pkg.ParsedPackage;
import com.android.internal.pm.pkg.component.ParsedIntentInfo;
import com.android.internal.pm.pkg.component.ParsedMainComponent;
import com.android.server.pm.pkg.AndroidPackage;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** The installed apps: Android's own parser reads their manifests, and this answers what an app asks about them. */
class InstalledPackages {
    static final long ALL = PackageManager.GET_ACTIVITIES | PackageManager.GET_SERVICES | PackageManager.GET_RECEIVERS | PackageManager.GET_PROVIDERS
            | PackageManager.GET_META_DATA | PackageManager.GET_PERMISSIONS | PackageManager.GET_SHARED_LIBRARY_FILES | PackageManager.GET_SIGNING_CERTIFICATES
            | PackageManager.GET_INTENT_FILTERS | PackageManager.GET_CONFIGURATIONS | PackageManager.GET_GIDS;

    /** An activity, service, receiver or provider as the manifest has it, and as apps see it. */
    record Part(ParsedMainComponent parsed, ComponentInfo info) {
        ComponentName name() {
            return info.getComponentName();
        }
    }

    /** One installed app: its manifest, and what it holds: kind -> name -> part. CapDroid's bridge makes some too, for the apps of the phone that run elsewhere. */
    static class Pkg {
        final ParsedPackage manifest;
        final PackageInfo info;
        final String name;
        final Map<String, Map<String, Part>> parts = new HashMap<>();

        Pkg(String name, int uid, boolean system, long installed, long updated, Object more, AndroidPackage parsed, List<?> none, String key) {
            this((ParsedPackage) parsed, uid, system, new File("/data/data/" + name), new File(parsed.getNativeLibraryDir() == null ? "/system/lib64" : parsed.getNativeLibraryDir()));
            info.firstInstallTime = installed;
            info.lastUpdateTime = updated;
        }

        Pkg(ParsedPackage p, int uid, boolean system, File data, File libraries) {
            manifest = p;
            name = p.getPackageName();
            info = PackageInfoCommonUtils.generate(p, ALL | PackageManager.MATCH_DISABLED_COMPONENTS | PackageManager.MATCH_DIRECT_BOOT_AWARE
                    | PackageManager.MATCH_DIRECT_BOOT_UNAWARE, 0);
            ApplicationInfo app = info.applicationInfo;
            app.uid = uid;
            app.sourceDir = app.publicSourceDir = p.getBaseApkPath();
            app.splitSourceDirs = app.splitPublicSourceDirs = p.getSplitCodePaths() == null || p.getSplitCodePaths().length == 0 ? null : p.getSplitCodePaths();
            app.setCodePath(p.getPath());
            app.setBaseCodePath(p.getBaseApkPath());
            app.setResourcePath(p.getPath());
            app.setBaseResourcePath(p.getBaseApkPath());
            app.primaryCpuAbi = "arm64-v8a";
            app.nativeLibraryDir = libraries.getPath();
            app.nativeLibraryRootDir = libraries.getParent();
            app.dataDir = app.credentialProtectedDataDir = data.getPath();
            app.deviceProtectedDataDir = new File(data.getParentFile().getParentFile(), "user_de/0/" + name).getPath();
            app.privateFlags = AppInfoUtils.appInfoPrivateFlags(p);
            app.privateFlagsExt = AppInfoUtils.appInfoPrivateFlagsExt(p, false);
            // The WebView is part of the phone, but WebViewFactory still needs who signed it.
            system = system || WebViewUpdate.PACKAGE.equals(name);
            app.flags = AppInfoUtils.appInfoFlags(p) | ApplicationInfo.FLAG_INSTALLED | (system ? ApplicationInfo.FLAG_SYSTEM : 0);
            app.enabled = true;
            app.seInfo = "default";
            info.firstInstallTime = info.lastUpdateTime = new File(p.getBaseApkPath()).lastModified();
            parts.put("activity", parts(p.getActivities(), info.activities));
            parts.put("receiver", parts(p.getReceivers(), info.receivers));
            parts.put("service", parts(p.getServices(), info.services));
            parts.put("provider", parts(p.getProviders(), info.providers));
        }

        AndroidPackage parsed() {
            return manifest;
        }

        String name() {
            return name;
        }

        int uid() {
            return info.applicationInfo.uid;
        }

        Collection<Part> all(String kind) {
            return parts.get(kind).values();
        }
    }

    /** An activity, service, receiver or provider that an intent fits. */
    record Match(ComponentInfo info, IntentFilter filter, int how, Pkg app) {}

    private static final Map<ComponentName, Integer> enabled = new HashMap<>();
    private static Set<String> features;
    private static InstalledPackages now;
    private final Map<String, Pkg> apps = Collections.synchronizedMap(new TreeMap<>());
    /** Where the phone keeps which parts of its apps are turned on. */
    private static File choices;
    final Service service;

    InstalledPackages(Set<String> features) {
        InstalledPackages.features = features;
        now = this;
        service = service();
    }

    /** A view of the phone with some apps only: what this app may see of it. */
    InstalledPackages(File none, long first, long last) {
        service = null;
    }

    /** All that this process knows of. */
    static InstalledPackages current() {
        return now;
    }

    private Service service() {
        return new Service(IPackageManager.class)
                .on("getPackageInfo", a -> info((String) a[0], (Long) a[1]))
                .on("getApplicationInfo", a -> application((String) a[0], (Long) a[1]))
                .on("getActivityInfo", a -> component(((ComponentName) a[0]), "activity", (Long) a[1]))
                .on("getReceiverInfo", a -> component(((ComponentName) a[0]), "receiver", (Long) a[1]))
                .on("getServiceInfo", a -> component(((ComponentName) a[0]), "service", (Long) a[1]))
                .on("getProviderInfo", a -> component(((ComponentName) a[0]), "provider", (Long) a[1]))
                .on("getPackageUid", a -> apps.containsKey(a[0]) ? apps.get(a[0]).uid() : -1)
                .on("getPackagesForUid", a -> apps.values().stream().filter(p -> p.uid() == (Integer) a[0]).map(Pkg::name).toArray(String[]::new))
                .on("getNameForUid", a -> apps.values().stream().filter(p -> p.uid() == (Integer) a[0]).map(Pkg::name).findFirst().orElse(null))
                .on("isPackageAvailable", a -> apps.containsKey(a[0]))
                .on("getInstalledPackages", a -> new PackageInfoList(apps.keySet().stream().map(n -> info(n, (Long) a[0])).toList()))
                .on("getInstalledApplications", a -> new ParceledListSlice<>(new ArrayList<>(apps.keySet().stream().map(n -> application(n, (Long) a[0])).toList())))
                .on("resolveIntent", a -> resolved(find("activity", (Intent) a[0], (String) a[1], (Long) a[2])))
                .on("resolveService", a -> resolved(find("service", (Intent) a[0], (String) a[1], (Long) a[2])))
                .on("queryIntentActivities", a -> slice(find("activity", (Intent) a[0], (String) a[1], (Long) a[2])))
                .on("queryIntentServices", a -> slice(find("service", (Intent) a[0], (String) a[1], (Long) a[2])))
                .on("queryIntentReceivers", a -> slice(find("receiver", (Intent) a[0], (String) a[1], (Long) a[2])))
                .on("queryIntentContentProviders", a -> slice(find("provider", (Intent) a[0], (String) a[1], (Long) a[2])))
                .on("resolveContentProvider", a -> provider((String) a[0], (Long) a[1]))
                .on("queryContentProviders", a -> new ParceledListSlice<>(new ArrayList<>(providers((String) a[0]))))
                .on("hasSystemFeature", a -> features.contains(a[0]))
                .on("getSystemAvailableFeatures", a -> new ParceledListSlice<>(new ArrayList<>(features.stream().map(InstalledPackages::feature).toList())))
                .on("checkPermission", a -> check((String) a[1], (String) a[0]))
                .on("checkUidPermission", a -> checkUid((Integer) a[1], (String) a[0]))
                .on("getComponentEnabledSetting", a -> enabled.getOrDefault(a[0], PackageManager.COMPONENT_ENABLED_STATE_DEFAULT))
                .on("setComponentEnabledSetting", a -> turn((ComponentName) a[0], (Integer) a[1]))
                .on("setComponentEnabledSettings", a -> {
                    for (Object each : (List<?>) a[0]) {
                        PackageManager.ComponentEnabledSetting one = (PackageManager.ComponentEnabledSetting) each;
                        turn(one.isComponent() ? one.getComponentName() : new ComponentName(one.getPackageName(), ""), one.getEnabledState());
                    }
                    return null;
                })
                .on("getApplicationEnabledSetting", a -> enabled.getOrDefault(new ComponentName((String) a[0], ""), PackageManager.COMPONENT_ENABLED_STATE_DEFAULT))
                .on("setApplicationEnabledSetting", a -> turn(new ComponentName((String) a[0], ""), (Integer) a[1]))
                .on("getPermissionInfo", a -> PermissionDefs.info((String) a[0]))
                .on("getHomeActivities", a -> null)
                .on("getInstrumentationInfoAsUser", a -> null)
                .on("canRequestPackageInstalls", a -> false)
                .on("getPackageGids", a -> new int[0])
                .on("getTargetSdkVersion", a -> apps.containsKey(a[0]) ? apps.get(a[0]).manifest.getTargetSdkVersion() : -1)
                .on("getSharedLibraries", a -> ParceledListSlice.emptyList())
                .on("isPackageSuspendedForUser", a -> false)
                .on("hasSigningCertificate", a -> signed((String) a[0], (byte[]) a[1], (Integer) a[2]))
                .on("getInstallSourceInfo", a -> new InstallSourceInfo(null, null, null, null))
                .on("getSystemSharedLibraryNames", a -> new String[0])
                .on("getServicesSystemSharedLibraryPackageName", a -> "android")
                .on("getSharedSystemSharedLibraryPackageName", a -> "android")
                .on("notifyPackageUse", a -> null)
                .on("getPropertyAsUser", a -> property((String) a[0], (String) a[1], (String) a[2]))
                .on("getInstallerPackageName", a -> null)
                .on("checkSignatures", a -> checkSignatures((String) a[0], (String) a[1]))
                .on("isInstantApp", a -> false)
                .on("isSafeMode", a -> false);
    }

    android.util.ArrayMap<String, FeatureInfo> features() {
        android.util.ArrayMap<String, FeatureInfo> all = new android.util.ArrayMap<>();
        features.forEach(f -> all.put(f, feature(f)));
        return all;
    }

    private static FeatureInfo feature(String name) {
        FeatureInfo f = new FeatureInfo();
        f.name = name;
        return f;
    }

    /** Reads an app. `code` is an APK or a folder of its parts, `data` the folder that is the app's own. */
    Pkg add(File code, File data, File libraries, int uid, boolean system) throws PackageParserException {
        Pkg one = new Pkg(ApkInstaller.read(code, features, system), uid, system, data, libraries);
        add(one);
        return one;
    }

    void add(Pkg one) {
        apps.put(one.name(), one);
    }

    List<Pkg> all() {
        synchronized (apps) {
            return new ArrayList<>(apps.values());
        }
    }

    static boolean hasSplitApks(File folder) {
        String[] parts = folder.list((f, name) -> name.endsWith(".apk"));
        return parts != null && parts.length > 1;
    }

    // ---- as CapDroid's bridge asks ------------------------------------------------------------------------------------------------

    private static final String[] KINDS = {"activity", "receiver", "service", "provider"};

    List<ResolveInfo> query(int kind, Intent intent, String type, long flags) {
        return new ArrayList<>(find(KINDS[kind], intent, type, flags).stream().map(InstalledPackages::describe).toList());
    }

    ComponentInfo component(int kind, ComponentName name, long flags) {
        return component(name, KINDS[kind], flags);
    }

    PackageInfo packageInfo(String name, long flags) {
        return info(name, flags);
    }

    PackageInfo packageInfo(Pkg app, long flags) {
        return info(app.name(), flags);
    }

    ApplicationInfo applicationInfo(String name, long flags) {
        return application(name, flags);
    }

    List<ProviderInfo> providers(String process, int uid, long flags, String key) {
        return providers(process);
    }

    boolean hasSigningCertificate(String app, byte[] wanted, int kind) throws java.security.GeneralSecurityException {
        return signed(app, wanted, kind);
    }

    int checkSignatures(String one, String other) {
        PackageInfo a = info(one, PackageManager.GET_SIGNING_CERTIFICATES), b = info(other, PackageManager.GET_SIGNING_CERTIFICATES);
        if (a == null || b == null) {
            return PackageManager.SIGNATURE_UNKNOWN_PACKAGE;
        }
        boolean none = a.signingInfo == null, neither = b.signingInfo == null;
        if (none || neither) {
            return none && neither ? PackageManager.SIGNATURE_NEITHER_SIGNED : none ? PackageManager.SIGNATURE_FIRST_NOT_SIGNED : PackageManager.SIGNATURE_SECOND_NOT_SIGNED;
        }
        return new HashSet<>(Arrays.asList(a.signingInfo.getApkContentsSigners())).equals(new HashSet<>(Arrays.asList(b.signingInfo.getApkContentsSigners())))
                ? PackageManager.SIGNATURE_MATCH : PackageManager.SIGNATURE_NO_MATCH;
    }

    ProviderInfo providerForAuthority(String authority, long flags) {
        return provider(authority, flags);
    }

    ResolveInfo resolveActivity(Intent intent, String type, long flags) {
        return resolved(find("activity", intent, type, flags));
    }

    // ---- which parts are turned on -----------------------------------------------------------------------------------------------

    /** Reads the choices of all apps; only the app's own can change from here. */
    static void choices(File file) {
        choices = file;
        try {
            org.json.JSONObject all = new org.json.JSONObject(new String(java.nio.file.Files.readAllBytes(file.toPath())));
            for (String app : (Iterable<String>) all::keys) {
                org.json.JSONObject one = all.getJSONObject(app), parts = one.optJSONObject("components");
                if (one.optInt("enabled") != 0) {
                    enabled.put(new ComponentName(app, ""), one.optInt("enabled"));
                }
                for (String part : parts == null ? List.<String>of() : (Iterable<String>) parts::keys) {
                    enabled.put(new ComponentName(app, part), parts.getInt(part));
                }
            }
        } catch (java.nio.file.NoSuchFileException e) {
            // Nobody has chosen anything yet
        } catch (java.io.IOException | org.json.JSONException e) {
            android.util.Log.w("PackageManager", "cannot read which parts of apps are on", e);
        }
    }

    private synchronized Object turn(ComponentName part, int state) {
        Pkg app = apps.get(part.getPackageName());
        if (app == null || !part.getClassName().isEmpty() && app.parts.values().stream().noneMatch(m -> m.containsKey(part.getClassName()))) {
            throw new IllegalArgumentException("Component class " + part.getClassName() + " does not exist in " + part.getPackageName());
        }
        if (WebViewUpdate.PACKAGE.equals(part.getPackageName()) && part.getClassName().isEmpty()
                && state != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && state != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
            throw new SecurityException("Cannot disable a protected package: " + WebViewUpdate.PACKAGE);
        }
        if (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) {
            enabled.remove(part);
        } else {
            enabled.put(part, state);
        }
        try {
            org.json.JSONObject all = new org.json.JSONObject();
            for (Map.Entry<ComponentName, Integer> e : enabled.entrySet()) {
                String name = e.getKey().getPackageName(), its = e.getKey().getClassName();
                org.json.JSONObject one = all.optJSONObject(name);
                if (one == null) {
                    all.put(name, one = new org.json.JSONObject().put("enabled", 0).put("components", new org.json.JSONObject()));
                }
                if (its.isEmpty()) {
                    one.put("enabled", e.getValue());
                } else {
                    one.getJSONObject("components").put(its, e.getValue());
                }
            }
            choices.getParentFile().mkdirs();
            File part2 = new File(choices.getPath() + "." + android.os.Process.myPid());
            java.nio.file.Files.write(part2.toPath(), all.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            part2.renameTo(choices);
        } catch (java.io.IOException | org.json.JSONException e) {
            android.util.Log.w("PackageManager", "it is not kept that " + part + " is " + state, e);
        }
        return null;
    }

    private boolean signed(String app, byte[] wanted, int kind) throws java.security.GeneralSecurityException {
        PackageInfo info = info(app, PackageManager.GET_SIGNING_CERTIFICATES);
        if (info == null || info.signingInfo == null) {
            return false;
        }
        for (android.content.pm.Signature s : info.signingInfo.hasMultipleSigners() ? info.signingInfo.getApkContentsSigners() : info.signingInfo.getSigningCertificateHistory()) {
            byte[] its = kind == PackageManager.CERT_INPUT_SHA256 ? java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()) : s.toByteArray();
            if (Arrays.equals(its, wanted)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Part> parts(List<? extends ParsedMainComponent> parsed, ComponentInfo[] infos) {
        Map<String, Part> parts = new LinkedHashMap<>();
        Map<String, ComponentInfo> named = new HashMap<>();
        for (ComponentInfo info : infos == null ? new ComponentInfo[0] : infos) {
            named.put(info.name, info);
        }
        for (ParsedMainComponent c : parsed) {
            if (named.containsKey(c.getName())) {
                parts.put(c.getName(), new Part(c, named.get(c.getName())));
            }
        }
        return parts;
    }

    Pkg get(String name) {
        return apps.get(name);
    }

    /** What apps get to know: a copy, as they may change it. */
    PackageInfo info(String name, long flags) {
        Pkg app = apps.get(name);
        if (app == null) {
            return null;
        }
        PackageInfo all = app.info, info = PackageInfoCommonUtils.generate(app.manifest, flags & ~(PackageManager.GET_ACTIVITIES
                | PackageManager.GET_RECEIVERS | PackageManager.GET_SERVICES | PackageManager.GET_PROVIDERS), 0);
        info.applicationInfo = application(name, flags);
        info.firstInstallTime = all.firstInstallTime;
        info.lastUpdateTime = all.lastUpdateTime;
        info.activities = (flags & PackageManager.GET_ACTIVITIES) == 0 ? null : described(app, "activity", ActivityInfo[]::new);
        info.receivers = (flags & PackageManager.GET_RECEIVERS) == 0 ? null : described(app, "receiver", ActivityInfo[]::new);
        info.services = (flags & PackageManager.GET_SERVICES) == 0 ? null : described(app, "service", ServiceInfo[]::new);
        info.providers = (flags & PackageManager.GET_PROVIDERS) == 0 ? null : described(app, "provider", ProviderInfo[]::new);
        for (int i = 0; info.requestedPermissions != null && i < info.requestedPermissions.length; i++) {
            if (check(name, info.requestedPermissions[i]) == PackageManager.PERMISSION_GRANTED) {
                info.requestedPermissionsFlags[i] |= PackageInfo.REQUESTED_PERMISSION_GRANTED;
            }
        }
        return info;
    }

    /** The parts of one kind that are turned on, `null` if the app has none. */
    private <T extends ComponentInfo> T[] described(Pkg app, String kind, java.util.function.IntFunction<T[]> array) {
        T[] found = app.all(kind).stream().filter(this::on).map(InstalledPackages::describe).toArray(array);
        return app.all(kind).isEmpty() ? null : found;
    }

    ApplicationInfo application(String name, long flags) {
        Pkg app = apps.get(name);
        if (app == null) {
            return null;
        }
        ApplicationInfo info = new ApplicationInfo(app.info.applicationInfo);
        info.metaData = (flags & PackageManager.GET_META_DATA) == 0 ? null : info.metaData;
        return info;
    }

    private PackageManager.Property property(String property, String name, String part) {
        Pkg app = apps.get(name);
        if (app == null) {
            return null;
        }
        if (part == null) {
            return app.manifest.getProperties().get(property);
        }
        return app.parts.values().stream().map(m -> m.get(part)).filter(p -> p != null).map(p -> p.parsed.getProperties().get(property))
                .filter(p -> p != null).findFirst().orElse(null);
    }

    /** An app may do what its manifest asks for, and what is dangerous only once the user has said yes. */
    int check(String app, String permission) {
        Pkg one = apps.get(app);
        boolean may = one != null && one.manifest.getRequestedPermissions().contains(permission)
                && (RuntimePermissions.given(app, permission) || RuntimePermissions.isRuntime(permission) ? RuntimePermissions.checkPackage(app, permission) == 0 : PermissionDefs.ordinary(permission));
        return may ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED;
    }

    int checkUid(int uid, String permission) {
        return apps.values().stream().anyMatch(p -> p.uid() == uid && check(p.name(), permission) == PackageManager.PERMISSION_GRANTED)
                ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED;
    }

    /** A copy, as whoever asks may change it. */
    private static ComponentInfo describe(Part p) {
        ComponentInfo info = p.info instanceof ActivityInfo a ? new ActivityInfo(a) : p.info instanceof ServiceInfo s ? new ServiceInfo(s)
                : new ProviderInfo((ProviderInfo) p.info);
        info.applicationInfo = new ApplicationInfo(p.info.applicationInfo);
        return info;
    }

    private boolean on(Part p) {
        int whole = enabled.getOrDefault(new ComponentName(p.info.packageName, ""), PackageManager.COMPONENT_ENABLED_STATE_DEFAULT);
        if (whole > PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
            return false;
        }
        int state = enabled.getOrDefault(p.name(), PackageManager.COMPONENT_ENABLED_STATE_DEFAULT);
        return state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ? p.info.enabled : state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    ComponentInfo component(ComponentName name, String kind, long flags) {
        Pkg app = apps.get(name.getPackageName());
        Part part = app == null ? null : app.parts.get(kind).get(name.getClassName());
        return part == null ? null : describe(part);
    }

    /** The parts of all apps that an intent fits, the best first. */
    List<Match> find(String kind, Intent intent, String type, long flags) {
        List<Match> found = new ArrayList<>();
        Intent wanted = intent.getSelector() != null && intent.getComponent() == null ? intent.getSelector() : intent;
        for (Pkg app : all()) {
            String only = wanted.getComponent() != null ? wanted.getComponent().getPackageName() : wanted.getPackage();
            if (only != null && !only.equals(app.name())) {
                continue;
            }
            if (wanted.getComponent() != null) {
                Part part = app.parts.get(kind).get(wanted.getComponent().getClassName());
                if (part != null && (on(part) || (flags & PackageManager.MATCH_DISABLED_COMPONENTS) != 0)) {
                    found.add(new Match(describe(part), null, 0, app));
                }
                continue;
            }
            for (Part part : app.all(kind)) {
                if (!on(part) && (flags & PackageManager.MATCH_DISABLED_COMPONENTS) == 0) {
                    continue;
                }
                for (ParsedIntentInfo i : part.parsed.getIntents()) {
                    IntentFilter filter = i.getIntentFilter();
                    int how = filter.match(wanted.getAction(), type, wanted.getScheme(), wanted.getData(), wanted.getCategories(), "capdroid");
                    boolean chosen = (flags & PackageManager.MATCH_DEFAULT_ONLY) == 0 || filter.hasCategory(Intent.CATEGORY_DEFAULT);
                    if (how >= 0 && chosen) {
                        found.add(new Match(describe(part), filter, how, app));
                        break;
                    }
                }
            }
        }
        found.sort((x, y) -> y.filter == null || x.filter == null ? 0
                : y.filter.getPriority() != x.filter.getPriority() ? y.filter.getPriority() - x.filter.getPriority() : y.how - x.how);
        return found;
    }

    static ResolveInfo describe(Match m) {
        ResolveInfo r = new ResolveInfo();
        if (m.info instanceof ActivityInfo a) {
            r.activityInfo = a;
        } else if (m.info instanceof ServiceInfo s) {
            r.serviceInfo = s;
        } else {
            r.providerInfo = (ProviderInfo) m.info;
        }
        r.filter = m.filter;
        r.match = m.how;
        r.priority = m.filter == null ? 0 : m.filter.getPriority();
        r.isDefault = m.filter != null && m.filter.hasCategory(Intent.CATEGORY_DEFAULT);
        r.resolvePackageName = m.app.name();
        r.labelRes = m.info.labelRes;
        r.icon = m.info.icon;
        return r;
    }

    private static ResolveInfo resolved(List<Match> found) {
        return found.isEmpty() ? null : describe(found.get(0));
    }

    private static ParceledListSlice<ResolveInfo> slice(List<Match> found) {
        return new ParceledListSlice<>(new ArrayList<>(found.stream().map(InstalledPackages::describe).toList()));
    }

    ProviderInfo provider(String authority, long flags) {
        for (Pkg app : all()) {
            for (Part p : app.all("provider")) {
                String names = ((ProviderInfo) p.info).authority;
                if (names != null && Arrays.asList(names.split(";")).contains(authority)) {
                    return (ProviderInfo) describe(p);
                }
            }
        }
        return null;
    }

    /** The providers of a process, in the order in which Android starts them. */
    List<ProviderInfo> providers(String process) {
        List<ProviderInfo> found = new ArrayList<>();
        for (Pkg app : all()) {
            for (Part p : app.all("provider")) {
                if (on(p) && (process == null || process.equals(p.info.processName))) {
                    found.add((ProviderInfo) describe(p));
                }
            }
        }
        found.sort((x, y) -> y.initOrder - x.initOrder);
        return found;
    }
}
