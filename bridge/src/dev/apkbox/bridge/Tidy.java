package dev.apkbox.bridge;

import android.content.ComponentCallbacks2;
import android.content.res.Configuration;

/**
 * Frees graphics memory that nobody needs anymore. A window that changes its size gets a new surface, and the old one, some ten MB, is only
 * freed when Java collects the object that holds it. Java does not see how much that is, so it may never do that by itself. (apksim keeps
 * a part of it all the same.)
 */
final class Tidy implements ComponentCallbacks2 {
    private static final long QUIET = 700; // ms, so that a window being resized collects once
    private static long due;
    private static boolean waiting;

    static void begin() {
        Notes.thread("apkbox-tidy", () -> {
            while (Hidden.app() == null || Hidden.app().getResources() == null) Thread.sleep(50);
            Hidden.app().registerComponentCallbacks(new Tidy());
        });
    }

    /** Soon, on a thread of its own. */
    static synchronized void soon() {
        due = System.currentTimeMillis() + QUIET;
        if (waiting) return;
        waiting = true;
        Notes.thread("apkbox-tidy", () -> {
            while (!over()) Thread.sleep(100);
            Runtime.getRuntime().gc();
            Class<?> global = Hidden.type("android.view.WindowManagerGlobal"); // and what the renderer keeps to be quicker
            Hidden.call(global, "trimMemory", Hidden.run(global, "getInstance"), new Class<?>[] {int.class}, TRIM_MEMORY_BACKGROUND);
        });
    }

    private static synchronized boolean over() {
        if (System.currentTimeMillis() < due) return false;
        waiting = false;
        return true;
    }

    private String last = size(Hidden.app().getResources().getConfiguration());

    private static String size(Configuration now) { return now.screenWidthDp + "x" + now.screenHeightDp + "@" + now.densityDpi; }

    @Override public void onConfigurationChanged(Configuration now) {
        String size = size(now);
        if (size.equals(last)) return;
        last = size;
        soon();
    }

    @Override public void onTrimMemory(int level) { if (level >= TRIM_MEMORY_UI_HIDDEN) soon(); }
    @Override public void onLowMemory() {}
}
