package dev.apkbox.bridge;

import android.net.Uri;
import android.os.Handler;
import org.json.JSONObject;

/** What the user chooses for the whole phone: its language, the size of text, and where it is. Running apps follow at once, as on Android. */
final class Choices {
    private static final Class<?> device = Hidden.type("com.droidsim.am.DeviceConfiguration"), display = Hidden.type("com.droidsim.wm.DisplayController");

    /** What differs from what the app started with. */
    static void all() {
        language();
        textSize();
        location();
    }

    /** The phone's languages; `known` is the answer without capdroid. */
    static String language(String known) { return Events.state().optString("language", known); }

    static void language() { if (Events.state().has("language")) onDisplay(Life::speak); }

    static void textSize() {
        double wanted = Events.state().optDouble("fontScale", 0);
        if (wanted == 0 || Math.abs(wanted - (Float) Hidden.run(device, "fontScale")) < 0.001) return;
        // apksim reads the size from a property that nobody can change once Android has started.
        long method = (Long) Hidden.get(java.lang.reflect.Executable.class, "artMethod", Hidden.method(Hidden.type("android.os.SystemProperties"), "native_get", String.class, String.class));
        if (!Sockets.property(method, "ro.droidsim.device.font_scale", String.valueOf(wanted))) throw new IllegalStateException("SystemProperties is different in this version");
        onDisplay(() -> Life.configure("text size"));
        changed("content://settings/system/font_scale");
    }

    static void location() {
        JSONObject wanted = Events.state().optJSONObject("location");
        if (wanted == null) return;
        Object service = Hidden.run(Hidden.type("com.droidsim.services.LocationService"), "get");
        Object model = Hidden.run(service, "model"), now = Hidden.run(model, "sample");
        double latitude = wanted.optDouble("latitude"), longitude = wanted.optDouble("longitude");
        if (latitude != (Double) Hidden.get(now.getClass(), "latitude", now) || longitude != (Double) Hidden.get(now.getClass(), "longitude", now)) {
            Hidden.run(service, "command", "set " + latitude + " " + longitude + " 10 5");
        }
        Hidden.run(service, "setEnabled", wanted.optBoolean("on"), "apkbox"); // does nothing if it is so already
    }

    /** On the thread where apksim changes its configuration. Waits for it. */
    private static void onDisplay(Runnable what) {
        Handler handler = (Handler) Hidden.get(display, "mHandler", Hidden.run(display, "get"));
        Hidden.run(handler, "runWithScissors", what, 10_000L);
    }

    private static void changed(String setting) {
        Hidden.app().getContentResolver().notifyChange(Uri.parse(setting), null);
    }
}
