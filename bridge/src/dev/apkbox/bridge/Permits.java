package dev.apkbox.bridge;

import static android.Manifest.permission.*;

import android.app.Activity;
import android.app.AppOpsManager;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.os.IBinder;
import android.os.SystemClock;
import android.provider.MediaStore;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What the user allowed the apps. apksim grants all that an app declares, or what its RuntimePermissions is told, which is
 * what all its services look at. So this tells it, and asks the user (Asks draws that) when the app requests something.
 *
 * APKBOX_PERMISSIONS is a folder with a file for each app, which capdroid writes too: {"state": {permission: state}}. A state
 * is "granted"; "selected" (some photos); "once", until the process ends; "denied", after which the app may ask again;
 * "fixed", after which it may not; or "ask", as if it had never asked. "*": "granted" is for an app from the time before
 * there were questions: it has all it declares, and "always" for the phone's own parts. Without the folder nothing is asked and everything is granted.
 */
final class Permits {
    static final String LIMITED = "android.permission.READ_MEDIA_VISUAL_USER_SELECTED", LOCATION = "location", VISUAL = "visual", STORAGE = "storage";
    private static final Class<?> sim = Hidden.type("com.droidsim.pm.RuntimePermissions");

    private static final String EXTRA_NAMES = "android.content.pm.extra.REQUEST_PERMISSIONS_NAMES", EXTRA_RESULTS = "android.content.pm.extra.REQUEST_PERMISSIONS_RESULTS";

    private static File folder, file;
    private static Map<String, String> state;               // of this app's permissions; null until it is known which app this is
    private static List<String> declared;
    private static boolean custom;                          // permissions of other apps are looked up, too
    private static int target;

    static boolean on() { return folder != null; }

    // Starting

    /** Before the app runs, when only its sandbox is known. */
    static void install() {
        String set = System.getenv("APKBOX_PERMISSIONS");
        if (set == null) return;
        folder = new File(set);
        boolean all = false;
        File[] files = folder.listFiles((in, name) -> name.startsWith(Bridge.instance + "_") && name.endsWith(".json"));
        for (File each : files == null ? new File[0] : files) {
            Map<String, String> its = read(each);
            all |= its.containsKey("*");
            String app = each.getName().substring(Bridge.instance.length() + 1, each.getName().length() - 5);
            its.forEach((what, how) -> tell(app, what, has(how) && !how.equals("once")));
        }
        Hidden.set(sim, "sDenyAll", null, !all);
        // Android remembers these answers until the system says that something changed, which here nobody does.
        Class<?> manager = Hidden.type("android.permission.PermissionManager");
        Hidden.run(manager, "disablePermissionCache");
        Hidden.run(manager, "disablePackageNamePermissionCache");
        Hooks.service("deviceidle", "android.os.IDeviceIdleController", Permits::idle);
    }

    /** Before anything asks about a permission of this app. */
    static synchronized void ready(String permission) {
        if (!on() || Hidden.self() == null) return;
        if (state == null) load();
        if (!custom && (permission == null || platform(permission) == null)) others();
    }

    private static void load() {
        PackageInfo info = Hooks.ownPackageInfo(PackageManager.GET_PERMISSIONS);
        if (info == null) return;
        target = info.applicationInfo.targetSdkVersion;
        declared = info.requestedPermissions == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(info.requestedPermissions));
        if (target < 33 && !declared.contains(POST_NOTIFICATIONS)) declared.add(POST_NOTIFICATIONS);
        file = file(Bridge.instance, Hidden.self());
        state = mine();
        Map<String, String> changed = new HashMap<>();
        state.forEach((what, how) -> { if (how.equals("once")) changed.put(what, "ask"); });
        if (!declared.contains(LIMITED) && state.containsKey(LIMITED)) changed.put(LIMITED, null);
        // Before Android 6 an app has everything from its installation on. Notifications came later, and are asked for.
        if (state.containsKey("*") || target < 23) {
            for (String each : declared) {
                if (!always() && !state.containsKey(each) && runtime(each) && (state.containsKey("*") || !each.equals(POST_NOTIFICATIONS))) changed.put(each, "granted");
            }
        }
        if (state.containsKey("*") && !always()) changed.put("*", null);
        if (!changed.isEmpty()) save(changed);
        for (String each : declared) if (platform(each) != null && runtime(each)) tell(each);
        Hidden.set(sim, "sDenyAll", null, true);
    }

    /** apksim does not know the permissions that other apps define. Those may come and go while this app runs. */
    static synchronized void others() {
        if (!on() || state == null) return;
        custom = true;
        for (String each : declared) if (platform(each) == null) tell(Hidden.self(), each, Apps.holds(Hidden.self(), each));
    }

    /** capdroid has changed the file. */
    static synchronized void reload() {
        if (state == null) return;
        state = mine();
        for (String each : declared) if (platform(each) != null && runtime(each)) tell(each);
        others();
    }

    // What is kept

    private static File file(String instance, String app) { return new File(folder, instance + "_" + app + ".json"); }

    private static Map<String, String> read(File file) {
        Map<String, String> all = new HashMap<>();
        if (!file.exists()) return all;
        try {
            JSONObject from = new JSONObject(Bus.read(file)).getJSONObject("state");
            for (Iterator<String> each = from.keys(); each.hasNext(); ) {
                String name = each.next();
                all.put(name, from.getString(name));
            }
        } catch (JSONException e) {
            Bridge.log("cannot read " + file, e);
        }
        return all;
    }

    /** The app's data folder: another one after it was uninstalled or its data was cleared, and then the user is asked again. */
    private static long home() {
        try {
            return android.system.Os.stat(Hidden.info().dataDir).st_ino;
        } catch (android.system.ErrnoException e) {
            return 0;
        }
    }

    private static Map<String, String> mine() {
        try {
            long then = file.exists() ? new JSONObject(Bus.read(file)).optLong("home") : 0, now = home();
            if (then != 0 && now != 0 && then != now) return new HashMap<>();
        } catch (JSONException e) {
            // read() says so
        }
        return read(file);
    }

    /** Changes some states, in the file and here. The file is read again, as capdroid may have written it. */
    private static synchronized void save(Map<String, String> changes) {
        Map<String, String> now = mine();
        changes.forEach((what, how) -> { if (how == null) now.remove(what); else now.put(what, how); });
        state = now;
        try {
            File part = new File(folder, file.getName() + "." + android.os.Process.myPid());
            Files.write(part.toPath(), new JSONObject().put("app", Bridge.instance + "/" + Hidden.self()).put("home", home()).put("state", new JSONObject(now)).toString().getBytes(StandardCharsets.UTF_8));
            Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | JSONException e) {
            Bridge.log("the user's choice will be forgotten", e);
        }
    }

    private static boolean has(String how) { return "granted".equals(how) || "once".equals(how) || "selected".equals(how); }

    /** Tells apksim how one of this app's permissions is now. */
    private static void tell(String what) {
        String how = state.get(what);
        tell(Hidden.self(), what, granted(what));
        @SuppressWarnings("unchecked") Map<String, Integer> denials = (Map<String, Integer>) Hidden.get(sim, "sDenials", null);
        synchronized (Hidden.get(sim, "sLock", null)) {
            if ("denied".equals(how) || "fixed".equals(how)) denials.put(what, how.equals("fixed") ? 2 : 1);
            else denials.remove(what);
        }
    }

    private static void tell(String app, String what, boolean granted) { Hidden.run(sim, granted ? "grantRuntimePermission" : "revokeRuntimePermission", app, what); }

    // Permissions

    private static PermissionInfo platform(String permission) {
        Object it = ((Map<?, ?>) Hidden.run(Hidden.type("com.droidsim.pm.PermissionDefs"), "platform")).get(permission);
        return it == null ? null : (PermissionInfo) Hidden.run(it, "toInfo");
    }

    static boolean runtime(String permission) {
        if ((Boolean) Hidden.run(sim, "isRuntime", permission)) return true;
        PermissionInfo info = Apps.definition(permission);
        return info != null && info.getProtection() == PermissionInfo.PROTECTION_DANGEROUS;
    }

    private static boolean always() { return "always".equals(state.get("*")); }
    private static boolean granted(String permission) { return has(state.get(permission)) || always() && !state.containsKey(permission); }

    /** Whether the user allowed an app a dangerous permission that it declares. */
    static boolean granted(String app, String permission, int target) {
        if (app.equals(Hidden.self())) {
            ready(ACCESS_FINE_LOCATION); // any of Android's: this must not look for the others
            return state != null && granted(permission);
        }
        Apps.App it = Apps.get(app);
        Map<String, String> its = it == null ? Collections.emptyMap() : read(file(it.instance, app));
        String how = its.get(permission);
        if (how == null) return its.containsKey("*") || target < 23 && !permission.equals(POST_NOTIFICATIONS);
        return how.equals("once") ? Bridge.bus.to(app) != null : has(how);
    }

    /** Another app's package as the package manager describes it: with what it was granted. */
    static void describe(PackageInfo info) {
        if (!on() || info == null || info.requestedPermissions == null || info.packageName.equals(Hidden.self())) return;
        for (int i = 0; i < info.requestedPermissions.length; i++) {
            if (Apps.holds(info.packageName, info.requestedPermissions[i])) info.requestedPermissionsFlags[i] |= PackageInfo.REQUESTED_PERMISSION_GRANTED;
            else info.requestedPermissionsFlags[i] &= ~PackageInfo.REQUESTED_PERMISSION_GRANTED;
        }
    }

    /** As IPermissionManager answers about this app, or null for what apksim knows. */
    static Object answer(String method, Object[] args) {
        if (!on() || !Hidden.self().equals(args[0])) return null;
        ready((String) args[1]);
        String how = state == null ? null : state.get((String) args[1]);
        switch (method) {
            case "shouldShowRequestPermissionRationale": return "denied".equals(how);
            case "getPermissionRequestState": return "selected".equals(how) ? 1 : state != null && granted((String) args[1]) ? 0 : "fixed".equals(how) || !declared.contains(args[1]) ? 2 : 1;
            default: return null;
        }
    }

    /** Whether the camera may open, and so on. Throws what Android's camera service does. */
    static void need(String permission, String what) {
        if (on() && Hidden.app().checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            throw (RuntimeException) Hidden.make(Hidden.type("android.os.ServiceSpecificException"), 1, "Permission Denial: " + what + " requires " + permission);
        }
    }

    /** Android refuses to have another app take a picture, or call, for one that asks for the permission but does not have it. */
    static void check(Intent intent) {
        String action = intent.getAction(), needs = MediaStore.ACTION_IMAGE_CAPTURE.equals(action) || MediaStore.ACTION_VIDEO_CAPTURE.equals(action) ? CAMERA
                : Intent.ACTION_CALL.equals(action) ? CALL_PHONE : null;
        if (!on() || needs == null) return;
        ready(needs);
        if (state != null && declared.contains(needs) && !granted(needs)) throw new SecurityException("Permission Denial: starting " + intent + " from " + Hidden.self() + " with revoked permission " + needs);
    }

    /** The same for its own list of contacts and so on: Android does not open a provider without the permission. */
    static void open(String authority) {
        String about = authority == null ? "" : authority.equals("com.android.contacts") ? "CONTACTS" : authority.equals("com.android.calendar") ? "CALENDAR" : authority.equals("call_log") ? "CALL_LOG" : "";
        if (!on() || about.isEmpty()) return;
        String read = "android.permission.READ_" + about, write = "android.permission.WRITE_" + about;
        ready(read);
        if (state == null || granted(read) || granted(write)) return;
        throw new SecurityException("Permission Denial: opening provider " + authority + " from " + Hidden.self() + " requires " + read + " or " + write);
    }

    /** Whether another app may not do what this app op stands for. */
    static boolean denies(String app, Object op) {
        if (!on() || !(op instanceof Integer)) return false;
        String permission = (String) Hidden.run(AppOpsManager.class, "opToPermission", op);
        return permission != null && (Boolean) Hidden.run(sim, "isRuntime", permission) && !Apps.holds(app, permission);
    }

    // What the user changes only in the settings: the app has it unless it was taken away there

    static final String SETTINGS = "dev.apkbox.settings", BATTERY = "battery";
    private static final List<String> special = Arrays.asList(SYSTEM_ALERT_WINDOW, MANAGE_EXTERNAL_STORAGE, WRITE_SETTINGS, REQUEST_INSTALL_PACKAGES, SCHEDULE_EXACT_ALARM, MANAGE_MEDIA);

    static boolean refused(String permission) { return on() && state != null && "denied".equals(state.get(permission)); }

    /** Whether an app op is one of these, asked about this app, and off. */
    static boolean off(java.lang.reflect.Method method, Object op, Object app) {
        if (!on() || !(op instanceof Integer) || !method.getName().startsWith("checkOperation") || !Hidden.self().equals(app)) return false;
        String permission = (String) Hidden.run(AppOpsManager.class, "opToPermission", op);
        return special.contains(permission) && refused(permission);
    }

    /** Whether an app wants the user to be asked about the battery, and there is nothing to ask. Android opens a page that closes at once. */
    static boolean settled(Intent intent) {
        return on() && state != null && "android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS".equals(intent.getAction()) && Apps.get(SETTINGS) != null
                && intent.getData() != null && Hidden.self().equals(intent.getData().getSchemeSpecificPart()) && ("granted".equals(state.get(BATTERY)) || !declared.contains(REQUEST_IGNORE_BATTERY_OPTIMIZATIONS));
    }

    /** For PowerManager.isIgnoringBatteryOptimizations. */
    private static Object idle(java.lang.reflect.Method method, Object[] args) {
        return method.getName().startsWith("isPowerSaveWhitelist") && Hidden.self().equals(args[0]) && state != null ? (Object) "granted".equals(state.get(BATTERY)) : null;
    }

    // Asking

    private static final Map<String, List<String>> groups = new LinkedHashMap<>();
    static {
        groups.put("contacts", Arrays.asList(READ_CONTACTS, WRITE_CONTACTS, GET_ACCOUNTS));
        groups.put("calendar", Arrays.asList(READ_CALENDAR, WRITE_CALENDAR));
        groups.put("sms", Arrays.asList(SEND_SMS, RECEIVE_SMS, READ_SMS, RECEIVE_MMS, RECEIVE_WAP_PUSH, "android.permission.READ_CELL_BROADCASTS"));
        groups.put(STORAGE, Arrays.asList(READ_EXTERNAL_STORAGE, WRITE_EXTERNAL_STORAGE));
        groups.put(LOCATION, Arrays.asList(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION, ACCESS_BACKGROUND_LOCATION));
        groups.put("call_log", Arrays.asList(READ_CALL_LOG, WRITE_CALL_LOG, "android.permission.PROCESS_OUTGOING_CALLS"));
        groups.put("phone_calls", Arrays.asList(READ_PHONE_STATE, READ_PHONE_NUMBERS, CALL_PHONE, ADD_VOICEMAIL, USE_SIP, ANSWER_PHONE_CALLS, ACCEPT_HANDOVER));
        groups.put("microphone", Arrays.asList(RECORD_AUDIO));
        groups.put("activity_recognition", Arrays.asList(ACTIVITY_RECOGNITION));
        groups.put("camera", Arrays.asList(CAMERA));
        groups.put("sensors", Arrays.asList(BODY_SENSORS, BODY_SENSORS_BACKGROUND));
        groups.put("nearby_devices", Arrays.asList(BLUETOOTH_SCAN, BLUETOOTH_CONNECT, BLUETOOTH_ADVERTISE, UWB_RANGING, NEARBY_WIFI_DEVICES, "android.permission.RANGING"));
        groups.put("notifications", Arrays.asList(POST_NOTIFICATIONS));
        groups.put(VISUAL, Arrays.asList(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO, ACCESS_MEDIA_LOCATION, LIMITED));
        groups.put("aural", Arrays.asList(READ_MEDIA_AUDIO));
    }

    /** The group that is asked for together. One that another app defines, or that has none, is its own. */
    static String group(String permission) {
        if (permission.equals(ACCESS_MEDIA_LOCATION) && target < 33) return STORAGE;
        for (Map.Entry<String, List<String>> each : groups.entrySet()) if (each.getValue().contains(permission)) return each.getKey();
        PermissionInfo info = Apps.definition(permission);
        return info == null || info.group == null || info.group.startsWith("android.") ? permission : info.group;
    }

    private static int asked;

    /** An activity requests permissions: ActivityTaskManager.startActivity with Android's intent for that. */
    static int ask(String from, Intent intent, IBinder source, String who, int code) {
        ready(null);
        String[] names = intent.getStringArrayExtra(EXTRA_NAMES);
        if (names == null) names = new String[0];
        Map<String, List<String>> questions = new LinkedHashMap<>();
        for (String each : names) {
            // Who may see some photos can be asked for more.
            if (each != null && declared.contains(each) && runtime(each) && (!granted(each) || "selected".equals(state.get(each)))) questions.computeIfAbsent(group(each), it -> new ArrayList<>()).add(each);
        }
        Asks asks = new Asks(names);
        questions.forEach((group, wanted) -> { if (settle(group, wanted)) asks.questions.add(new Asks.Question(group, wanted)); });
        if (asks.questions.isEmpty()) {
            Activities.waiting(intent, source, who, code).answer(Activity.RESULT_OK, result(names));
            return 0; // ActivityManager.START_SUCCESS
        }
        return Activities.sheet(from, source, who, code, sheet(asks));
    }

    private static synchronized String sheet(Asks asks) {
        String key = "permissions-" + ++asked;
        Chooser.sheets.put(key, asks::show);
        Chooser.watch();
        return key;
    }

    static Intent result(String[] names) {
        int[] results = new int[names.length];
        for (int i = 0; i < names.length; i++) results[i] = names[i] == null ? PackageManager.PERMISSION_DENIED : Hidden.app().checkSelfPermission(names[i]);
        return new Intent("android.content.pm.action.REQUEST_PERMISSIONS").putExtra(EXTRA_NAMES, names)
                .putExtra(EXTRA_RESULTS, results);
    }

    /** Does what needs no question. Returns whether there is something to ask. */
    private static boolean settle(String group, List<String> wanted) {
        if (wanted.stream().allMatch(each -> "fixed".equals(state.get(each)))) return false;
        if (group.equals(STORAGE) && target >= 33) return false;    // the media permissions took their place
        if (group.equals("notifications") && target < 33) return false; // the phone asks by itself: see channel()
        if (group.equals(LOCATION)) {
            boolean near = wanted.contains(ACCESS_FINE_LOCATION) || wanted.contains(ACCESS_COARSE_LOCATION), always = wanted.contains(ACCESS_BACKGROUND_LOCATION);
            if (near && always && target >= 30) return false;
            if (always && !near) return granted(ACCESS_FINE_LOCATION) || granted(ACCESS_COARSE_LOCATION);
            if (!wanted.contains(ACCESS_FINE_LOCATION) && granted(ACCESS_FINE_LOCATION)) {
                set(wanted, state.get(ACCESS_FINE_LOCATION));
                return false;
            }
            return target < 31 || wanted.contains(ACCESS_COARSE_LOCATION) || granted(ACCESS_COARSE_LOCATION);
        }
        if (group.equals(VISUAL) && limited()) {
            if (!wanted.equals(Arrays.asList(ACCESS_MEDIA_LOCATION))) return true;
            set(wanted, "granted");
            return false;
        }
        // Who has one of a group gets the others without a question.
        for (String each : declared) {
            if (!granted(each) || !group(each).equals(group)) continue;
            set(wanted, state.get(each));
            return false;
        }
        return true;
    }

    // What the user answers

    static void set(List<String> which, String how) {
        Map<String, String> changes = new HashMap<>();
        for (String each : which) changes.put(each, !how.equals("denied") || !"denied".equals(state.get(each)) ? how : "fixed");
        synchronized (Permits.class) {
            save(changes);
            for (String each : which) {
                if (platform(each) != null) tell(each);
                else tell(Hidden.self(), each, granted(each));
            }
        }
        if (how.equals("once")) expire();
    }

    /** Which photos and videos an app may see: "granted" is all, "selected" those that Photos was told. */
    static void photos(List<String> wanted, String how) {
        boolean some = how.equals("selected"), knows = declared.contains(LIMITED);
        List<String> media = new ArrayList<>(wanted), place = new ArrayList<>(wanted);
        media.removeAll(Arrays.asList(LIMITED, ACCESS_MEDIA_LOCATION));
        place.retainAll(Arrays.asList(ACCESS_MEDIA_LOCATION));
        if (!some) Photos.select(Collections.emptyList());
        // An app that does not know this choice believes that it sees everything, until it ends.
        set(media, !some ? how : knows ? "ask" : "once");
        set(place, some ? "granted" : how);
        if (knows || some) set(Arrays.asList(LIMITED), how);
        else synchronized (Permits.class) {
            save(Collections.singletonMap(LIMITED, null));
        }
    }

    static boolean limited() { return state != null && "selected".equals(state.get(LIMITED)); }

    static boolean declares(String permission) { return declared.contains(permission); }
    static boolean isGranted(String permission) { return granted(permission); }
    static int target() { return target; }

    // "Only this time"

    private static boolean expiring;

    /** It ends when the app was not on the screen for a minute. As for any permission that is taken away, the process ends with it. */
    private static synchronized void expire() {
        if (expiring) return;
        expiring = true;
        String set = System.getenv("APKBOX_ONCE_SECONDS"); // for tests
        long limit = set == null ? 60000 : Long.parseLong(set) * 1000;
        Notes.thread("apkbox-once", () -> {
            for (long left = 0; ; Thread.sleep(500)) {
                if (!Life.away() || Later.busy()) left = 0;
                else if (left == 0) left = SystemClock.elapsedRealtime();
                else if (SystemClock.elapsedRealtime() - left > limit) break;
            }
            Map<String, String> over = new HashMap<>();
            state.forEach((what, how) -> { if (how.equals("once")) over.put(what, "ask"); });
            if (over.isEmpty()) {   // given for good meanwhile
                synchronized (Permits.class) {
                    expiring = false;
                }
                return;
            }
            save(over);
            Hidden.run(Hidden.type("com.droidsim.am.Quit"), "request", "apkbox: a permission was for this time only");
        });
    }

    // Notifications of older apps

    private static boolean told;

    /** An app from before Android 13 cannot ask. Android does so when it makes a channel, if it shows an activity. */
    static void channel() {
        if (!on()) return;
        ready(POST_NOTIFICATIONS);
        synchronized (Permits.class) {
            if (told || state == null || target >= 33 || state.containsKey(POST_NOTIFICATIONS)) return;
            told = true;
        }
        Notes.thread("apkbox-channel", () -> {
            while (Life.away() || Hidden.run(Activities.tasks, "resumed") == null) Thread.sleep(200);
            Asks asks = new Asks(new String[0]);
            asks.questions.add(new Asks.Question("notifications", Collections.singletonList(POST_NOTIFICATIONS)));
            String key = sheet(asks);
            Hidden.app().getMainExecutor().execute(() -> Activities.sheet(Hidden.self(), null, null, -1, key));
        });
    }
}
