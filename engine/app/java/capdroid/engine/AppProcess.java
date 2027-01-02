package capdroid.engine;

import android.app.IApplicationThread;
import android.os.Looper;
import android.os.MessageQueue;

/** The app's process, as the system sees it. */
class AppProcess {
    static final int STARTING = 0, ATTACHED = 1, BOUND = 2;
    private static AppProcess now;
    /** What the system tells the app goes through here. CapDroid's bridge puts itself in between. */
    IApplicationThread mThread;
    private int state = STARTING;

    static synchronized AppProcess current() {
        return now;
    }

    static synchronized AppProcess attach(IApplicationThread thread) {
        now = new AppProcess();
        now.mThread = thread;
        now.state = ATTACHED;
        return now;
    }

    int state() {
        return state;
    }

    void bound() {
        state = BOUND;
    }

    /** The last activity is gone: the app ends once it has nothing more to do. The bridge takes this back when the phone wants it to stay. */
    static class Idle implements MessageQueue.IdleHandler {
        @Override
        public boolean queueIdle() {
            if (ActivityTasks.get().activities().isEmpty() && ActiveServices.get().getServices(1).isEmpty()) {
                System.exit(0);
            }
            if (ActivityTasks.get().activities().isEmpty() && InputMethods.installed()) {
                boolean onlyKeyboard = ActiveServices.get().getServices(8).stream()
                        .allMatch(s -> InputMethods.PACKAGE.equals(s.service.getPackageName()));
                if (onlyKeyboard) {
                    System.exit(0);
                }
            }
            return false;
        }
    }

    static void endWhenIdle() {
        // A provider such as microG serves other apps after its screens close, until the phone ends it.
        if (System.getenv("CAPDROID_STAY") != null && System.getenv("APKBOX_SIDE") == null) {
            return;
        }
        Looper.getMainLooper().getQueue().addIdleHandler(new Idle());
    }

    /** The app's, or as long as there is none the system's. */
    static android.content.Context context() {
        android.app.Application app = android.app.ActivityThread.currentApplication();
        return app != null ? app : android.app.ActivityThread.currentActivityThread().getSystemContext();
    }
}
