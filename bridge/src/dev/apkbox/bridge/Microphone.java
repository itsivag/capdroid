package dev.apkbox.bridge;

import android.app.ActivityManager.RunningServiceInfo;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;

/**
 * Whether the app may hear the Mac's microphone, for microphone.c: with the permission, and while it is in sight. As on Android, an app
 * in the background records silence, unless it has a foreground service for the microphone.
 */
final class Microphone {
    private static boolean watching;

    /** What the app records is silent from now on, or not. Says whether it records at all. */
    private static native boolean listen(boolean hears);

    /** microphone.c calls this when a recording opens. Without the permission it does not. */
    static synchronized boolean opens() {
        if (Hidden.app().checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false;
        listen(hears());
        if (!watching) {
            watching = true;
            Notes.thread("apkbox-microphone", () -> { while (goesOn()) Thread.sleep(100); });
        }
        return true;
    }

    private static synchronized boolean goesOn() { return watching = listen(hears()); }

    private static boolean hears() {
        try {
            if (Life.inSight()) return true;
            Context app = Hidden.app();
            for (RunningServiceInfo each : Life.services()) {
                if (!each.foreground) continue;
                if (app.getApplicationInfo().targetSdkVersion < Build.VERSION_CODES.R) return true;
                if ((app.getPackageManager().getServiceInfo(each.service, 0).getForegroundServiceType() & ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0) return true;
            }
        } catch (LinkageError | RuntimeException | PackageManager.NameNotFoundException e) { // a new version of apksim, perhaps
            Bridge.log("the app records silence", e);
        }
        return false;
    }
}
