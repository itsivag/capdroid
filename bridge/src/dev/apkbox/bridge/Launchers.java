package dev.apkbox.bridge;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ShortcutInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.ParcelFileDescriptor;
import android.os.UserHandle;
import android.provider.Settings;
import java.io.File;
import java.io.FileNotFoundException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.json.JSONException;
import org.json.JSONObject;

/** Android's LauncherApps, which apksim does not have: what launchers may ask about apps. Shortcuts are for the home screen only. */
final class Launchers {
    private static final Class<?> QUERY = LauncherApps.ShortcutQuery.class;
    private static final List<Object> listeners = new CopyOnWriteArrayList<>();

    @SuppressWarnings("unchecked")
    static void install() {
        String type = "android.content.pm.ILauncherApps";
        Binder ours = new Binder();
        ours.attachInterface((IInterface) Hooks.front(type, Launchers::handle), type);
        ((Map<String, IBinder>) Hidden.get(Hidden.type("android.os.ServiceManager"), "sCache", null)).put("launcherapps", ours);
    }

    private static void home() { if (!HomeScreen.here()) throw new SecurityException("Caller can't access shortcut information"); }

    private static Object handle(Method method, Object[] args) throws Throwable {
        switch (method.getName()) {
            case "asBinder": return null;
            case "addOnAppsChangedListener": listeners.add(args[1]); return null;
            case "removeOnAppsChangedListener": listeners.removeIf(each -> ((IInterface) each).asBinder() == ((IInterface) args[0]).asBinder()); return null;
            case "getLauncherActivities": return Shortcuts.slice(activities((String) args[1]));
            case "resolveLauncherActivityInternal": {
                ActivityInfo info = activity((ComponentName) args[1]);
                return info == null ? null : internal(info);
            }
            case "isActivityEnabled": return activity((ComponentName) args[1]) != null;
            case "isPackageEnabled": return info((String) args[1], 0) != null;
            case "getApplicationInfo": return info((String) args[1], (Integer) args[2]);
            case "getUserProfiles": return new ArrayList<>(Collections.singletonList(android.os.Process.myUserHandle()));
            case "startActivityAsUser": {
                Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent((ComponentName) args[4])
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                if (Activities.start(Hidden.self(), main, null, null, null, -1, null) < 0) throw new android.content.ActivityNotFoundException("Activity could not be launched");
                return null;
            }
            case "showAppDetailsAsUser":
                Activities.start(Hidden.self(), new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", ((ComponentName) args[4]).getPackageName(), null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), null, null, null, -1, null);
                return null;
            case "hasShortcutHostPermission": return HomeScreen.here();
            case "getShortcuts": home(); return Shortcuts.slice(shortcuts(args[1]));
            case "pinShortcuts": home(); Shortcuts.pin((String) args[1], ids(args[2])); return null;
            case "getShortcutIconFd": {
                home();
                File icon = Shortcuts.icon((String) args[1], (String) args[2]);
                try {
                    return icon == null ? null : ParcelFileDescriptor.open(icon, ParcelFileDescriptor.MODE_READ_ONLY);
                } catch (FileNotFoundException e) {
                    return null;
                }
            }
            case "getShortcutIconResId": {
                home();
                List<ShortcutInfo> it = Shortcuts.find((String) args[1], each -> each.it.getId().equals(args[2]), 0);
                return it.isEmpty() ? 0 : Hidden.run(it.get(0), "getIconResourceId");
            }
            case "startShortcut": home(); return start((String) args[2], (String) args[4]);
        }
        Class<?> type = method.getReturnType();     // the rest is about profiles, sessions and usage limits, which are not here
        return type == boolean.class ? (Object) false : type == int.class ? (Object) 0 : type == Map.class ? Collections.emptyMap() : type == List.class ? Collections.emptyList()
                : type.getSimpleName().equals("ParceledListSlice") ? Shortcuts.slice(Collections.emptyList()) : null;
    }

    @SuppressWarnings("unchecked") private static List<String> ids(Object of) { return of == null ? null : (List<String>) of; }

    private static Object info(String app, int flags) {
        return app.equals(Hidden.self()) || Apps.sees(app) ? Hidden.run(Apps.view(false), "applicationInfo", app, (long) flags) : null;
    }

    private static List<Object> activities(String app) {
        List<Object> out = new ArrayList<>();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app);
        for (ResolveInfo each : Apps.query(false, Apps.ACTIVITY, main, null, PackageManager.GET_META_DATA)) out.add(internal(each.activityInfo));
        return out;
    }

    private static ActivityInfo activity(ComponentName name) {
        return name.getPackageName().equals(Hidden.self()) || Apps.sees(name.getPackageName()) ? (ActivityInfo) Apps.component(Apps.ACTIVITY, name) : null;
    }

    private static Object internal(ActivityInfo info) {
        Object loaded = Hidden.make(Hidden.type("android.content.pm.IncrementalStatesInfo"), false, 1f, 0L);
        return Hidden.make(Hidden.type("android.content.pm.LauncherActivityInfoInternal"), info, loaded, UserHandle.getUserHandleForUid(info.applicationInfo.uid), false);
    }

    private static List<ShortcutInfo> shortcuts(Object query) {
        int wanted = (Integer) Hidden.run(query, "getQueryFlags");
        long since = (Long) Hidden.run(query, "getChangedSince");
        String app = (String) Hidden.run(query, "getPackage");
        ComponentName activity = (ComponentName) Hidden.run(query, "getActivity");
        List<String> ids = ids(Hidden.run(query, "getShortcutIds"));
        List<?> places = (List<?>) Hidden.run(query, "getLocusIds");
        if (ids != null && app == null) throw new IllegalArgumentException("To query by shortcut ID, package name must also be set");
        int flags = ((wanted & 1) != 0 ? 1 : 0) | ((wanted & (2 | 1024)) != 0 ? 2 : 0) | ((wanted & 8) != 0 ? 32 : 0) | ((wanted & 16) != 0 ? 1610629120 : 0);
        int without = (wanted & LauncherApps.ShortcutQuery.FLAG_GET_KEY_FIELDS_ONLY) != 0 ? 4 : (wanted & 2048) != 0 ? 11 : 27;    // intents are for nobody else
        List<ShortcutInfo> out = new ArrayList<>();
        for (String each : app != null ? Collections.singletonList(app) : new ArrayList<>(Apps.others().keySet())) {
            if (!Apps.sees(each)) continue;
            try {
                out.addAll(Shortcuts.find(each, it -> (it.flags() & flags) != 0 && it.it.getLastChangedTimestamp() >= since && (ids == null || ids.contains(it.it.getId()))
                        && (places == null || places.contains(it.it.getLocusId())) && (activity == null || activity.equals(it.it.getActivity())), without));
            } catch (RuntimeException e) {
                Bridge.log("cannot read the shortcuts of " + each, e);
            }
        }
        return out;
    }

    /** Starts it as the app's own doing: capdroid opens the app, which then finds the intents in its book. */
    private static boolean start(String app, String id) {
        List<ShortcutInfo> it = Shortcuts.find(app, each -> each.it.getId().equals(id), 0);
        if (it.isEmpty() || !it.get(0).isEnabled()) return false;
        try {
            return Phone.ask(new JSONObject().put("shortcut", id).put("of", Apps.get(app).id)) != null;
        } catch (JSONException e) {
            throw new AssertionError(e);
        }
    }

    /** An app has changed its shortcuts. */
    static void changed(String app) {
        for (Object each : listeners) {
            try {
                Hidden.run(each, "onShortcutChanged", android.os.Process.myUserHandle(), app, Shortcuts.slice(Shortcuts.find(app, it -> true, 4)));
            } catch (RuntimeException e) {
                Bridge.log("a launcher did not hear about shortcuts", e);
            }
        }
    }
}
