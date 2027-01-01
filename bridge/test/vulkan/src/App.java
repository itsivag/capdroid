package dev.apkbox.vulkantest;

import android.content.Context;

/** Looks for Vulkan as early as an app can: what the bridge brings has to be there by then. */
public class App extends android.app.Application {
    static int early;
    static Throwable linked;

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        System.loadLibrary("looks");
        early = Main.looked();
        try { System.loadLibrary("linked"); } catch (Throwable e) { linked = e; }
    }
}
