package dev.apkbox.bridge;

import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.os.BatteryManager;
import android.os.Build;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What Android itself tells apps: that it has started, the time, the battery, and what the user chose for the whole
 * phone. capdroid watches the Mac, writes how things are to system.json in the bus folder, and sends the words for what has
 * changed to every app that runs (see events.py). It starts closed apps only for what takers() finds.
 */
final class Events {
    private static final Object queue = Hidden.run(Hidden.type("com.droidsim.am.BroadcastQueue"), "get");
    private static final int INCLUDE_BACKGROUND = 0x01000000; // hidden in Intent: reaches receivers in the manifest since Android 8, too
    private static final int REGISTERED = Intent.FLAG_RECEIVER_REGISTERED_ONLY, SOON = Intent.FLAG_RECEIVER_FOREGROUND, LAST = Intent.FLAG_RECEIVER_REPLACE_PENDING;
    private static final ExecutorService telling = Executors.newSingleThreadExecutor(work -> {
        Thread thread = new Thread(work, "apkbox-events");
        thread.setDaemon(true);
        return thread;
    });

    private static volatile JSONObject state = new JSONObject();

    /** How the phone is, by the names in system.json. */
    static JSONObject state() { return state; }

    private static void read() {
        File file = Bridge.bus.file("system.json");
        try {
            if (file.exists()) state = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        } catch (java.io.IOException | JSONException e) {
            Bridge.log("cannot read " + file, e);
        }
    }

    /** Before the app's code runs. */
    static void install() {
        read();
        Hooks.service("batteryproperties", "android.os.IBatteryPropertiesRegistrar", (method, args) -> {
            JSONObject battery = state.optJSONObject("battery");
            if (battery == null || !method.getName().equals("getProperty")) return null;
            int what = (Integer) args[0], level = battery.optInt("level");
            Object own = Hidden.run(Hidden.type("com.droidsim.services.BatteryService"), "stickyIntent");
            long is = what == BatteryManager.BATTERY_PROPERTY_CAPACITY ? level : what == BatteryManager.BATTERY_PROPERTY_STATUS ? battery.optInt("status")
                    : what == BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER ? ((Intent) own).getIntExtra("charge_counter", 0) / 100L * level : Long.MIN_VALUE;
            if (is == Long.MIN_VALUE) return null;
            Hidden.run(args[1], "setLong", is);
            return 0;
        });
        Hooks.service("batterystats", "com.android.internal.app.IBatteryStats", (method, args) -> {
            JSONObject battery = state.optJSONObject("battery");
            if (battery == null || !method.getName().equals("isCharging")) return null;
            int status = battery.optInt("status");
            return status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL;
        });
        if (battery() != null) Hidden.run(queue, "putSticky", battery());
    }

    /** Once capdroid can reach this app: what changed since it began to start. */
    static void ready() {
        read();
        Bridge.zone();
        if (battery() != null) Hidden.run(queue, "putSticky", battery());
        Desk.app();
        Choices.all();
    }

    /** What capdroid tells. The words say what has changed. */
    static void hear(JSONArray words, long step) throws JSONException {
        Desk.app();
        read();
        for (int i = 0; i < words.length(); i++) {
            String word = words.getString(i);
            telling.execute(() -> {
                try {
                    happened(word, step);
                } catch (RuntimeException | LinkageError e) {
                    Bridge.log("cannot tell the app about: " + word, e);
                }
            });
        }
    }

    private static void happened(String word, long step) {
        switch (word) {
            case "boot":
                Hidden.run(queue, "sendBootBroadcasts", Hidden.self());
                return;
            case "zone":
                Bridge.zone();
                break;
            case "time":
                Alarms.shift(step);
                break;
            case "battery":
                Hidden.run(queue, "broadcastFromSystem", battery(), true);
                return;
            case "language":
                Choices.language();
                break;
            case "textsize":
                Choices.textSize();
                return; // the new configuration speaks for itself
            case "location":
                Choices.location();
                return; // apksim says it
        }
        for (Intent each : intents(word)) say(each);
    }

    /** Android tells the app's own receivers, by the rules for its manifest. */
    private static void say(Intent intent) { Hidden.run(queue, "broadcastFromSystem", intent, false); }

    /** Every new configuration, for whatever reason. Called while apksim holds its locks. */
    static void configured() { telling.execute(() -> say(new Intent(Intent.ACTION_CONFIGURATION_CHANGED).addFlags(REGISTERED | LAST | SOON))); }

    /** The broadcasts for a word, as Android sends them. */
    private static Intent[] intents(String word) {
        switch (word) {
            case "boot": return new Intent[] {new Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED).addFlags(INCLUDE_BACKGROUND), new Intent(Intent.ACTION_BOOT_COMPLETED).addFlags(INCLUDE_BACKGROUND)};
            case "tick": return new Intent[] {new Intent(Intent.ACTION_TIME_TICK).addFlags(REGISTERED | SOON)};
            case "time": return new Intent[] {new Intent(Intent.ACTION_TIME_CHANGED).addFlags(LAST | INCLUDE_BACKGROUND)};
            case "zone": return new Intent[] {new Intent(Intent.ACTION_TIMEZONE_CHANGED).addFlags(LAST | SOON | INCLUDE_BACKGROUND).putExtra(Intent.EXTRA_TIMEZONE, java.util.TimeZone.getDefault().getID())};
            case "date": return new Intent[] {new Intent(Intent.ACTION_DATE_CHANGED).addFlags(LAST)};
            case "language": return new Intent[] {new Intent(Intent.ACTION_LOCALE_CHANGED).addFlags(LAST | SOON | INCLUDE_BACKGROUND)};
            case "low": return new Intent[] {new Intent(Intent.ACTION_BATTERY_LOW)};
            case "okay": return new Intent[] {new Intent(Intent.ACTION_BATTERY_OKAY)};
            case "plugged": return new Intent[] {new Intent(Intent.ACTION_POWER_CONNECTED)};
            case "unplugged": return new Intent[] {new Intent(Intent.ACTION_POWER_DISCONNECTED)};
            default: return new Intent[0];
        }
    }

    /** The battery as Android tells it, or null for apksim's, which is always full. */
    private static Intent battery() {
        JSONObject is = state.optJSONObject("battery");
        if (is == null) return null;
        return ((Intent) Hidden.run(Hidden.type("com.droidsim.services.BatteryService"), "stickyIntent"))
                .putExtra(BatteryManager.EXTRA_LEVEL, is.optInt("level")).putExtra(BatteryManager.EXTRA_STATUS, is.optInt("status"))
                .putExtra(BatteryManager.EXTRA_PLUGGED, is.optBoolean("plugged") ? BatteryManager.BATTERY_PLUGGED_AC : 0)
                .putExtra(BatteryManager.EXTRA_BATTERY_LOW, is.optBoolean("low"));
    }

    // Closed apps

    /** The apps, by their ids, that Android would start for one of these words. The home screen answers this. */
    static JSONArray takers(JSONArray words) throws JSONException {
        JSONArray out = new JSONArray();
        for (Apps.App app : Apps.others().values()) if (!app.stopped && takes(app, words)) out.put(app.id);
        return out;
    }

    private static boolean takes(Apps.App app, JSONArray words) throws JSONException {
        for (int i = 0; i < words.length(); i++) {
            String word = words.getString(i);
            if (word.equals("boot") && !Apps.holds(app.name, android.Manifest.permission.RECEIVE_BOOT_COMPLETED)) continue;
            for (Intent each : intents(word)) {
                if ((each.getFlags() & REGISTERED) != 0) continue;
                for (ResolveInfo found : receivers(app, each)) {
                    boolean old = found.activityInfo.applicationInfo.targetSdkVersion < Build.VERSION_CODES.O;
                    if ((old || (each.getFlags() & INCLUDE_BACKGROUND) != 0) && Apps.enabled(app, found.activityInfo)) return true;
                }
            }
        }
        return false;
    }

    private static List<ResolveInfo> receivers(Apps.App app, Intent intent) {
        return Apps.query(true, Apps.RECEIVER, new Intent(intent).setPackage(app.name), null, Apps.MATCH | android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS
                | android.content.pm.PackageManager.MATCH_DIRECT_BOOT_AWARE | android.content.pm.PackageManager.MATCH_DIRECT_BOOT_UNAWARE);
    }
}
