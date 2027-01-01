package dev.apkbox.bridge;

import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.IBinder;
import android.util.Rational;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Picture-in-picture. The activity is paused, not stopped, and its app's display becomes as small as the picture, with the
 * windowing mode in the configuration from which Android's own classes tell the app. The window on the Mac shows it over the
 * other app. Life moves the activity; NAME.life says "pip" then, and NAME.pip in the bus folder describes the picture.
 */
final class Pip {
    private static final String FEATURE = "android.software.picture_in_picture";
    private static final int PINNED = 2, FULLSCREEN = 1, SUPPORTS = 0x400000;  // WindowConfiguration, ActivityInfo.FLAG_SUPPORTS_PICTURE_IN_PICTURE
    private static final float MOST = 2.39f;

    private static File file;
    private static final Map<IBinder, PictureInPictureParams> known = new WeakHashMap<>();
    static volatile Object wanted;          // the activity that goes there, or is there
    static volatile boolean on;
    private static int[] full;              // width, height and rotation before

    static void install(String bus, String name) {
        file = new File(bus, name + ".pip");
        file.delete();
        if (offer()) return;
        Thread wait = new Thread(() -> { // it is made right before the app's own code runs
            for (int i = 0; i < 5000 && !offer(); i++) android.os.SystemClock.sleep(1);
        }, "apkbox-features");
        wait.setDaemon(true);
        wait.start();
    }

    /** Android keeps a list of what the phone has. False if it is not made yet. */
    private static boolean offer() {
        Class<?> list = Hidden.type("android.content.pm.SystemFeaturesCache");
        if (!(Boolean) Hidden.run(list, "hasInstance")) return false;
        int[] versions = (int[]) Hidden.get(list, "mSdkFeatureVersions", Hidden.run(list, "getInstance"));
        versions[(Integer) Hidden.run(android.content.pm.PackageManager.class, "maybeGetSdkFeatureIndex", FEATURE)] = 0;
        versions[(Integer) Hidden.run(android.content.pm.PackageManager.class, "maybeGetSdkFeatureIndex", android.content.pm.PackageManager.FEATURE_MICROPHONE)] = 0;
        return true;
    }

    static boolean has(String feature) { return file != null && FEATURE.equals(feature); }
    static Object addTo(Object features) {
        if (file == null) return features;
        List<Object> all = new ArrayList<>((List<?>) Hidden.run(features, "getList"));
        for (String each : new String[] {FEATURE, android.content.pm.PackageManager.FEATURE_MICROPHONE}) {
            android.content.pm.FeatureInfo info = new android.content.pm.FeatureInfo();
            info.name = each;
            all.add(info);
        }
        return Hidden.make(features.getClass(), all);
    }

    // What an activity asks for, on its main thread

    private static PictureInPictureParams keep(IBinder token, PictureInPictureParams next) {
        synchronized (known) {
            PictureInPictureParams now = known.get(token);
            if (now == null) known.put(token, now = new PictureInPictureParams.Builder().build());
            if (next != null) Hidden.run(now, "copyOnlySet", next);
            return now;
        }
    }

    private static void check(Object record, PictureInPictureParams params) {
        if ((((ActivityInfo) Life.of(record, "info")).flags & SUPPORTS) == 0) throw new IllegalStateException("enterPictureInPictureMode: Current activity does not support picture-in-picture.");
        Rational ratio = params == null ? null : params.getAspectRatio();
        if (ratio != null && (ratio.floatValue() > MOST || ratio.floatValue() < 1 / MOST)) {
            throw new IllegalArgumentException("enterPictureInPictureMode: Aspect ratio is too extreme (must be between " + 1 / MOST + " and " + MOST + ").");
        }
    }

    static boolean enter(IBinder token, PictureInPictureParams params) {
        Object record = Life.find(token);
        if (file == null || record == null) return false;
        check(record, params);
        if (on) { change(token, params); return wanted == record; }
        if (!Life.is(record, "RESUMED", "PAUSING")) return false;
        keep(token, params);
        wanted = record;
        Life.shrink();  // if it is pausing, because the user leaves, that goes on already
        return true;
    }

    static void change(IBinder token, PictureInPictureParams params) {
        Object record = Life.find(token);
        if (file == null || record == null) return;
        check(record, params);
        keep(token, params);
        if (on && wanted == record) Life.later(() -> {
            if (!on) return;
            resize(size());
            describe();
            Life.tell("pip", "changed");
        });
    }

    /** The user leaves the app. */
    static void leaving(Object top) {
        if (file == null || top == null) return;
        if ((((ActivityInfo) Life.of(top, "info")).flags & SUPPORTS) != 0 && keep((IBinder) Life.of(top, "token"), null).isAutoEnterEnabled()) wanted = top;
    }

    // On Life's thread. The simulator's display has a thread of its own, which takes the lock of the activities.

    static void shrink() {
        Object display = Hidden.type("com.droidsim.wm.DisplayController");
        int[] now = (int[]) Hidden.run(simulated(), "displaySizePx");
        full = new int[] {now[0], now[1], (Integer) Hidden.run(simulated(), "rotation")};
        state(true);
        on = true;
        resize(size());
        mode();
        configure("PauseActivityItem");
        state(false);
        describe();
    }

    /** Gives the app its display back. The activity hears of it now if it has stopped, else when it resumes. */
    static void grow(boolean stopped) {
        if (!on) return;
        int[] now = (int[]) Hidden.run(simulated(), "displaySizePx"), small = size();
        on = false;
        file.delete();
        if (now[0] == small[0] && now[1] == small[1]) resize(full); // else the window has already given it another size
        mode();
        if (stopped) configure(null);
        wanted = null;
    }

    private static Class<?> simulated() { return Hidden.type("com.droidsim.am.DeviceConfiguration"); }

    /** An area like that of Android's, which is the same for each shape. */
    private static int[] size() {
        double ratio = 16 / 9.0, wide = Math.min(full[0], Math.min(full[1], Bars.dp(420))) * .6;
        Rational asked = keep((IBinder) Life.of(wanted, "token"), null).getAspectRatio();
        if (asked != null) ratio = asked.doubleValue();
        double area = wide * wide * 9 / 16;
        return new int[] {(int) Math.round(Math.sqrt(area * ratio)), (int) Math.round(Math.sqrt(area / ratio)), full[2]};
    }

    private static void resize(int[] to) {
        Class<?> type = Hidden.type("com.droidsim.wm.DisplayController");
        Hidden.call(type, "run", Hidden.run(type, "get"), new Class<?>[] {int.class, int.class, int.class, String.class, boolean.class}, to[0], to[1], to[2], "picture-in-picture", false);
    }

    /** apksim makes its configuration anew for each size, without the mode. Layout calls this before a window hears of the new one. */
    static void mode() {
        Object record = wanted;
        if (full == null) return;
        int mode = on ? PINNED : FULLSCREEN;
        synchronized (simulated()) {
            Object window = Hidden.get(Configuration.class, "windowConfiguration", Hidden.get(simulated(), "sGlobal", null));
            Hidden.run(window, "setWindowingMode", mode);
            Object own = record == null ? null : Life.of(record, "overrideConfig");
            if (own != null) Hidden.run(Hidden.get(Configuration.class, "windowConfiguration", own), "setWindowingMode", mode);
        }
    }

    /** Sends the activity its new configuration, which apksim does only for one that is resumed. */
    private static void configure(String then) {
        Object item, tasks = Life.tasks();
        synchronized (tasks) {
            Object seen = Life.of(wanted, "reportedGlobal"), own = Life.of(wanted, "reportedOverride");
            item = Hidden.call(tasks.getClass(), "configItemForResume", tasks, new Class<?>[] {wanted.getClass()}, wanted);
            if (item == null) return;
            if (item.getClass().getSimpleName().equals("ActivityRelaunchItem")) {
                if (then == null) { // it starts anew when one sees it again
                    Hidden.set(wanted.getClass(), "reportedGlobal", wanted, seen);
                    Hidden.set(wanted.getClass(), "reportedOverride", wanted, own);
                    return;
                }
                Life.schedule(wanted, "pip", item, pause());
            } else Life.schedule(wanted, "pip", item);
        }
    }

    static Object pause() { return Hidden.make(Hidden.type("android.app.servertransaction.PauseActivityItem"), Life.of(wanted, "token"), false, false, true, false); }

    private static void state(boolean moving) {
        Object state = Hidden.run(Hidden.run(Hidden.make(Hidden.type("android.app.PictureInPictureUiState$Builder")), "setTransitioningToPip", moving), "build");
        Life.schedule(wanted, "pip-state", Hidden.make(Hidden.type("android.app.servertransaction.PipStateTransactionItem"), Life.of(wanted, "token"), state));
    }

    // For capdroid

    private static List<RemoteAction> actions() {
        List<RemoteAction> all = keep((IBinder) Life.of(wanted, "token"), null).getActions();
        return all.subList(0, Math.min(3, all.size())); // as many as Android shows
    }

    private static void describe() {
        try {
            JSONArray buttons = new JSONArray();
            for (RemoteAction each : actions()) {
                Drawable icon = each.getIcon().loadDrawable(Hidden.app());
                Bitmap bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
                if (icon != null) {
                    icon.mutate().setTint(Color.WHITE);
                    icon.setBounds(0, 0, 64, 64);
                    icon.draw(new Canvas(bitmap));
                }
                ByteArrayOutputStream png = new ByteArrayOutputStream();
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, png);
                buttons.put(new JSONObject().put("title", each.getTitle()).put("enabled", each.isEnabled()).put("icon", android.util.Base64.encodeToString(png.toByteArray(), android.util.Base64.NO_WRAP)));
            }
            int[] size = size();
            Notes.replace(file, new JSONObject().put("width", size[0]).put("height", size[1]).put("actions", buttons).toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException | JSONException | RuntimeException e) {
            Bridge.log("cannot describe the small picture", e);
        }
    }

    /** The user presses a button on the picture. */
    static void press(int number) throws PendingIntent.CanceledException {
        if (!on || number >= actions().size() || !actions().get(number).isEnabled()) return;
        actions().get(number).getActionIntent().send();
    }
}
