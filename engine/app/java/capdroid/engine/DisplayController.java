package capdroid.engine;

import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import java.util.ArrayList;

/** Changes the screen while the app runs: its size, how it is held, light and dark, languages. On a thread of its own. */
class DisplayController {
    private static final DisplayController one = new DisplayController();
    final Handler mHandler;

    private DisplayController() {
        HandlerThread thread = new HandlerThread("capdroid display");
        thread.start();
        mHandler = new Handler(thread.getLooper());
    }

    static DisplayController get() {
        return one;
    }

    /** Another size. `turned` says that the user turned the phone. Comes back once the new size is there and the app has been told. */
    void run(int width, int height, int rotation, String why, boolean turned) {
        if (Looper.myLooper() == mHandler.getLooper()) {
            change(width, height, rotation, why);
        } else {
            mHandler.runWithScissors(() -> change(width, height, rotation, why), 5000);
        }
    }

    private void change(int width, int height, int rotation, String why) {
        synchronized (DeviceConfiguration.class) {
            if (DeviceConfiguration.width == width && DeviceConfiguration.height == height && DeviceConfiguration.rotation == rotation) {
                return;
            }
            DeviceConfiguration.width = width;
            DeviceConfiguration.height = height;
            DeviceConfiguration.rotation = rotation;
        }
        DisplayService.onDisplayChanged();
        configure(why);
    }

    /**
     * Turns the screen the way that an activity wants it, before it runs. On a large screen Android does not do that for apps
     * that know Android 16. Called with the activities' lock.
     */
    void fit(ActivityRecord r) {
        int wanted = r.orientation;
        for (int i = ActivityTasks.get().mActivities.indexOf(r); wanted == ActivityInfo.SCREEN_ORIENTATION_BEHIND; ) {
            wanted = --i < 0 ? ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED : ActivityTasks.get().mActivities.get(i).orientation;
        }
        Configuration now = DeviceConfiguration.global();
        if (now.smallestScreenWidthDp >= 600 && r.info.applicationInfo.targetSdkVersion >= 36) {
            wanted = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        }
        boolean wide = DeviceConfiguration.width > DeviceConfiguration.height, fixed = true, want = wide;
        if (ActivityInfo.isFixedOrientationLandscape(wanted)) {
            want = true;
        } else if (ActivityInfo.isFixedOrientationPortrait(wanted)) {
            want = false;
        } else {
            fixed = false;
        }
        int to = fixed ? want == wide ? DeviceConfiguration.rotation : want == naturallyWide() ? 0 : 1 : held;
        if (to != DeviceConfiguration.rotation) {
            boolean swap = (to + DeviceConfiguration.rotation) % 2 != 0;
            change(swap ? DeviceConfiguration.height : DeviceConfiguration.width, swap ? DeviceConfiguration.width : DeviceConfiguration.height, to, "orientation");
        }
    }

    private static boolean naturallyWide() {
        boolean wide = DeviceConfiguration.width > DeviceConfiguration.height;
        return DeviceConfiguration.rotation % 2 == 0 ? wide : !wide;
    }

    /** How the user holds the phone. */
    private int held;

    /** 0, 90, 180 or 270 degrees from how the phone is held first. */
    void turn(int degrees) {
        int to = degrees / 90 % 4;
        mHandler.post(() -> {
            held = to;
            boolean swap = (DeviceConfiguration.rotation + to) % 2 != 0;
            run(swap ? DeviceConfiguration.height : DeviceConfiguration.width, swap ? DeviceConfiguration.width : DeviceConfiguration.height, to, "rotation", true);
        });
    }

    String resize(int width, int height) {
        run(width, height, DeviceConfiguration.rotation, "resize", false);
        return "";
    }

    /** `portrait` or `landscape`, or degrees. */
    String rotate(String to) {
        boolean wide = naturallyWide();
        turn(to.matches("\\d+") ? Integer.parseInt(to) : to.equals("landscape") == wide ? 0 : 90);
        return "";
    }

    String setNight(boolean on, int mode, String why, boolean told) {
        night(on);
        return "";
    }

    void night(boolean on) {
        mHandler.post(() -> {
            DeviceConfiguration.night = on;
            configure("night");
        });
    }

    /** Works out the configuration anew and tells the app. */
    private void configure(String why) {
        Configuration next;
        synchronized (DeviceConfiguration.class) {
            next = DeviceConfiguration.build();
            next.seq = DeviceConfiguration.sGlobal.seq + 1;
            DeviceConfiguration.sGlobal = next;
        }
        applyConfiguration(new Configuration(next), why);
    }

    void applyConfiguration(Configuration next, String why) {
        ActivityTasks.get().configure(next, why);
        WindowManagerState.get().onDisplayChanged(new ArrayList<>());
    }
}
