package dev.apkbox.vulkantest;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;

public class Main extends Activity {
    private static final int INCOMPATIBLE_DRIVER = -9;
    static native int linked();
    static native int looked();
    static native int extensions();
    static native boolean gl();

    private static void check(String what, Object found, Object expected) {
        Log.i("VULKANTEST", expected.equals(found) ? "ok    " + what : "FAIL  " + what + ": " + found + ", expected " + expected);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            check("an app that looks for Vulkan at once is told that there is no driver", App.early, INCOMPATIBLE_DRIVER);
            check("and one that is linked with it loads at once", String.valueOf(App.linked), "null");
            System.loadLibrary("looks");
            check("an app that looks for Vulkan is told that there is no driver", looked(), INCOMPATIBLE_DRIVER);
            check("and no extensions", extensions(), 0);
            check("OpenGL is there", gl(), true);
            System.loadLibrary("linked");
            check("an app that is linked with Vulkan starts, and is told the same", linked(), INCOMPATIBLE_DRIVER);
            for (String each : new String[] {"level", "version", "compute"}) check("no feature " + each, getPackageManager().hasSystemFeature("android.hardware.vulkan." + each), false);
        } catch (Throwable e) {
            Log.i("VULKANTEST", "FAIL  " + e);
        }
        Log.i("VULKANTEST", "done");
        new Thread(() -> { android.os.SystemClock.sleep(200); System.exit(0); }).start();
    }
}
