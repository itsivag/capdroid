package capdroid.engine;

import android.app.WindowConfiguration;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.LocaleList;
import android.os.SystemProperties;
import org.json.JSONObject;

/** The phone's screen and what goes with it. CapDroid's bridge reads and changes it, by these names. */
class DeviceConfiguration {
    static int width, height, density, top, bottom, rotation;
    static float rate;
    static boolean night;
    private static float text;
    /** What apps are told now. */
    static Configuration sGlobal;

    static void start(JSONObject profile) throws org.json.JSONException {
        width = profile.getInt("width");
        height = profile.getInt("height");
        density = profile.getInt("densityDpi");
        boolean bars = profile.optBoolean("systemBars", true);
        top = bars ? dpToPx(profile.optInt("statusBarHeight", 24)) : 0;
        bottom = bars ? dpToPx(profile.optInt("navigationBarHeight", 0)) : 0;
        rate = (float) profile.optDouble("refreshRate", 60);
        SurfaceFlinger.rate(rate);
        SystemProperties.set("debug.capdroid.rate", Float.toString(rate));      // for Choreographer: see vsync.cpp
        night = profile.optBoolean("night");
        text = (float) profile.optDouble("fontScale", 1);
        if (SystemProperties.get("persist.sys.locale").isEmpty()) {
            SystemProperties.set("persist.sys.locale", profile.optString("locale", java.util.Locale.getDefault().toLanguageTag()));
        }
        SystemProperties.set("ro.droidsim.device.font_scale", String.valueOf(text));
        sGlobal = build();
        sGlobal.seq = 1;
    }

    /** Once it is known which app this is for. */
    static synchronized void again() {
        sGlobal = build();
    }

    static synchronized int[] displaySizePx() {
        return new int[] {width, height};
    }

    static int rotation() {
        return rotation;
    }

    static int dpToPx(int dp) {
        return Math.round(dp * density / 160f);
    }

    static int statusBarPx() {
        return top;
    }

    static int navigationBarPx() {
        return bottom;
    }

    static float fontScale() {
        String now = SystemProperties.get("ro.droidsim.device.font_scale");
        return now.isEmpty() ? text : Float.parseFloat(now);
    }

    static LocaleList locales() {
        return LocaleList.forLanguageTags(SystemProperties.get("persist.sys.locale"));
    }

    static synchronized Configuration global() {
        return sGlobal;
    }

    static Rect screen() {
        return new Rect(0, 0, width, height);
    }

    /** The configuration that follows from all of this. */
    static synchronized Configuration build() {
        Configuration c = new Configuration();
        c.setToDefaults();
        float dp = density / 160f;
        c.densityDpi = density;
        c.fontScale = fontScale();
        // Apps that know Android 15 have the area of the bars as well
        int bars = AppRunner.target >= 35 ? 0 : top + bottom;
        c.screenWidthDp = c.compatScreenWidthDp = (int) (width / dp);
        c.screenHeightDp = c.compatScreenHeightDp = (int) ((height - bars) / dp);
        c.smallestScreenWidthDp = c.compatSmallestScreenWidthDp = (int) (Math.min(width, height) / dp);
        c.orientation = width > height ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
        c.screenLayout = Configuration.reduceScreenLayout(Configuration.resetScreenLayout(Configuration.SCREENLAYOUT_UNDEFINED),
                Math.max(c.screenWidthDp, c.screenHeightDp), Math.min(c.screenWidthDp, c.screenHeightDp)) | Configuration.SCREENLAYOUT_ROUND_NO;
        c.colorMode = Configuration.COLOR_MODE_WIDE_COLOR_GAMUT_NO | Configuration.COLOR_MODE_HDR_NO;
        c.touchscreen = Configuration.TOUCHSCREEN_FINGER;
        c.keyboard = Configuration.KEYBOARD_NOKEYS;
        c.keyboardHidden = Configuration.KEYBOARDHIDDEN_YES;
        c.hardKeyboardHidden = Configuration.HARDKEYBOARDHIDDEN_YES;
        c.navigation = Configuration.NAVIGATION_NONAV;
        c.navigationHidden = Configuration.NAVIGATIONHIDDEN_YES;
        c.uiMode = Configuration.UI_MODE_TYPE_NORMAL | (night ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
        c.setLocales(locales());    // and the direction that they are read in
        WindowConfiguration w = c.windowConfiguration;
        w.setBounds(screen());
        w.setMaxBounds(screen());
        w.setAppBounds(new Rect(0, top, width, height - bottom));
        w.setWindowingMode(WindowConfiguration.WINDOWING_MODE_FULLSCREEN);
        w.setActivityType(WindowConfiguration.ACTIVITY_TYPE_STANDARD);
        w.setRotation(rotation);
        w.setDisplayRotation(rotation);
        c.seq = sGlobal == null ? 1 : sGlobal.seq;
        return c;
    }
}
