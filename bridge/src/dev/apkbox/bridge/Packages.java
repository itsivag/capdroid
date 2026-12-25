package dev.apkbox.bridge;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** What the package manager says about other apps that this one may see, from their manifests; null for what apksim answers. */
final class Packages {
    private static final int PROVIDER = 3;

    static Object answer(String method, Object[] args) {
        switch (method) {
            case "getPackageInfo": return other(args[0]) ? signed(Apps.info((String) args[0], (Long) args[1])) : null;
            case "getApplicationInfo": return other(args[0]) ? ask("applicationInfo", args[0], args[1]) : null;
            case "getPackageUid": return other(args[0]) ? (Object) Apps.get((String) args[0]).uid : null;
            case "getTargetSdkVersion": return other(args[0]) ? (Object) ((ApplicationInfo) ask("applicationInfo", args[0], 0L)).targetSdkVersion : null;
            case "isPackageAvailable": return other(args[0]) ? true : null;
            case "getApplicationEnabledSetting":
            case "getComponentEnabledSetting": return other(args[0]) ? (Object) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT : null;
            case "getActivityInfo": return component(Apps.ACTIVITY, args);
            case "getReceiverInfo": return component(Apps.RECEIVER, args);
            case "getServiceInfo": return component(Apps.SERVICE, args);
            case "getProviderInfo": return component(PROVIDER, args);
            case "queryIntentActivities": return slice(activities((Intent) args[0], (String) args[1], (Long) args[2]));
            case "queryIntentReceivers": return slice(query(Apps.RECEIVER, args));
            case "queryIntentServices": return slice(Speech.add(query(Apps.SERVICE, args), (Intent) args[0]));
            case "queryIntentContentProviders": {
                List<ResolveInfo> found = query(PROVIDER, args);
                if (Documents.on() && android.provider.DocumentsContract.PROVIDER_INTERFACE.equals(((Intent) args[0]).getAction())) found.add(Documents.resolve());
                return slice(found);
            }
            case "resolveIntent": return resolve((Intent) args[0], (String) args[1], (Long) args[2]);
            case "resolveService": {
                List<ResolveInfo> found = query(Apps.SERVICE, args);
                return found.isEmpty() ? null : found.get(0);
            }
            case "resolveContentProvider": return Documents.resolve(args[0]) != null ? Documents.resolve(args[0]) : ask("providerForAuthority", args[0], args[1]);
            case "queryContentProviders": return args[0] == null ? slice((List<?>) ask("providers", args)) : null;
            case "getInstalledPackages": {
                List<PackageInfo> all = new ArrayList<>();
                for (Object each : (Collection<?>) ask("all")) add(all, signed((PackageInfo) ask("packageInfo", each, args[0])));
                return Hidden.make(Hidden.type("android.content.pm.PackageInfoList"), all);
            }
            case "getInstalledApplications": {
                List<Object> all = new ArrayList<>();
                for (Object each : (Collection<?>) ask("all")) add(all, ask("applicationInfo", Hidden.get(each.getClass(), "name", each), args[0]));
                return slice(all);
            }
            case "checkSignatures": return ask("checkSignatures", args[0], args[1]);
            case "hasSigningCertificate": return other(args[0]) ? ask("hasSigningCertificate", args) : null;
            default: return null;
        }
    }

    private static boolean other(Object of) { return Apps.sees(of instanceof ComponentName ? ((ComponentName) of).getPackageName() : (String) of); }
    private static Object ask(String what, Object... args) { return Hidden.run(Apps.view(false), what, args); }
    private static <T> void add(List<T> all, T one) { if (one != null) all.add(one); }
    private static Object slice(List<?> all) { return Hidden.make(Hidden.type("android.content.pm.ParceledListSlice"), all); }
    private static Object component(int kind, Object[] args) { return other(args[0]) ? ask("component", kind, args[0], args[1]) : null; }
    private static List<ResolveInfo> query(int kind, Object[] args) { return Apps.query(false, kind, (Intent) args[0], (String) args[1], (Long) args[2]); }

    private static PackageInfo signed(PackageInfo info) {
        Permits.describe(info);
        if (info != null && MicroG.wants(info)) MicroG.sign(info, (ApplicationInfo) ask("applicationInfo", info.packageName, (long) PackageManager.GET_META_DATA));
        return info;
    }

    private static List<ResolveInfo> activities(Intent wanted, String wantedType, long flags) {
        Intent intent = Photos.picker(wanted);
        String type = intent == wanted ? wantedType : intent.getType();
        List<ResolveInfo> found = Apps.query(false, Apps.ACTIVITY, intent, type, flags);
        if (Installer.takes(intent, type)) found.add(0, Installer.info());
        if (Picker.takes(intent, type)) found.add(0, Picker.info());
        if (Activities.isWeb(intent) && intent.getPackage() == null && intent.getComponent() == null && Apps.seesBrowsers(intent)
                && found.stream().noneMatch(Activities::takesAnyPage)) found.add(Activities.browser());
        return found;
    }

    /** As Android: the one that would open, or its own chooser if the user would be asked. */
    private static ResolveInfo resolve(Intent wanted, String wantedType, long flags) {
        Intent intent = Photos.picker(wanted);
        String type = intent == wanted ? wantedType : intent.getType();
        List<ResolveInfo> found = activities(intent, type, flags);
        if (Picker.takes(intent, type)) return found.get(0);
        ResolveInfo one = Activities.best(intent, type, found);
        if (one != null || found.isEmpty()) return one;
        ComponentInfo asks = Apps.component(Apps.ACTIVITY, new ComponentName("android", "com.android.internal.app.ResolverActivity"));
        if (asks == null) return found.get(0);
        ResolveInfo chooser = new ResolveInfo();
        chooser.activityInfo = (android.content.pm.ActivityInfo) asks;
        return chooser;
    }
}
