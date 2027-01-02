package dev.apkbox.bridge;

import java.util.List;

/** Ends a process that the phone started only because another app needed it, once nothing uses it any more. */
final class Rest {
    private static final long QUIET = seconds() * 1000;
    private static volatile long used;   // no one has called yet

    private static long seconds() {
        String set = System.getenv("APKBOX_REST");
        return set == null ? 30 : Long.parseLong(set);
    }

    /** Whether another app needs this one: it called seconds ago, holds a service, or waits for a broadcast. */
    static boolean needed() {
        for (Object each : (List<?>) Hidden.run(Hidden.run(Hidden.type("com.droidsim.am.ActiveServices"), "get"), "getServices", 100)) {
            if (((android.app.ActivityManager.RunningServiceInfo) each).clientCount > 0) return true;
        }
        return Broadcasts.active() || System.currentTimeMillis() - used < 10_000;
    }

    /** Another app called. */
    static void used() { used = System.currentTimeMillis(); }

    static void watch() {
        used();
        Thread thread = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    return;
                }
                if (busy()) used();
                else if (System.currentTimeMillis() - used > QUIET) break;
            }
            android.util.Log.i("apkbox-bridge", "nothing uses " + Hidden.self() + " any more");
            Hidden.run(Hidden.type("com.droidsim.am.Quit"), "request", "apkbox: not used");
        }, "apkbox-rest");
        thread.setDaemon(true);
        thread.start();
    }

    private static boolean busy() {
        return !((List<?>) Hidden.run(Activities.tasks, "activities")).isEmpty()
                || !((List<?>) Hidden.run(Hidden.run(Hidden.type("com.droidsim.am.ActiveServices"), "get"), "getServices", 1)).isEmpty()
                || Broadcasts.active();
    }
}
