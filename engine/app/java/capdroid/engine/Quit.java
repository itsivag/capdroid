package capdroid.engine;

import android.util.Log;
import java.util.concurrent.atomic.AtomicBoolean;

/** The end of the app's process, when CapDroid asks for it. */
class Quit {
    static final AtomicBoolean sRequested = new AtomicBoolean();

    static void request(String why) {
        if (sRequested.getAndSet(true)) {
            return;
        }
        Log.i("capdroid", "the app ends: " + why);
        ActivityTasks tasks = ActivityTasks.get();
        AppProcess process = AppProcess.current();
        // The activities get to save what they have, as when the user closes an app
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        main.post(() -> {
            if (process != null && process.state() == AppProcess.BOUND) {
                tasks.finishAll("quit");
            }
        });
        Thread end = new Thread(() -> {
            for (int i = 0; i < 150 && !tasks.activities().isEmpty(); i++) {
                android.os.SystemClock.sleep(10);
            }
            System.exit(0);
        }, "capdroid quit");
        end.start();
    }
}
