package life;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;

public class App extends Application {
    @Override protected void attachBaseContext(Context base) { super.attachBaseContext(base); Trace.add("App.attach"); }

    @Override public void onCreate() {
        super.onCreate();
        Trace.app = this;
        Trace.add("App.create");
        registerActivityLifecycleCallbacks(new Callbacks());
        if (Death.happened()) new Thread(Death::after, "cases").start();
    }

    @Override public void onTrimMemory(int level) { super.onTrimMemory(level); Trace.add("App.trim" + level); }
    @Override public void onConfigurationChanged(Configuration c) { super.onConfigurationChanged(c); if (Trace.callbacks) Trace.add("App.config"); }

    /** Only logged while Trace.callbacks is on: they surround each step of an activity. */
    private static final class Callbacks implements ActivityLifecycleCallbacks {
        private static void add(Activity a, String what) { if (Trace.callbacks) Trace.add("(" + Trace.name(a) + "." + what + ")"); }
        @Override public void onActivityPreCreated(Activity a, Bundle b) { add(a, "preCreated"); }
        @Override public void onActivityCreated(Activity a, Bundle b) { add(a, "created"); }
        @Override public void onActivityPostCreated(Activity a, Bundle b) { add(a, "postCreated"); }
        @Override public void onActivityPreStarted(Activity a) { add(a, "preStarted"); }
        @Override public void onActivityStarted(Activity a) { add(a, "started"); }
        @Override public void onActivityPostStarted(Activity a) { add(a, "postStarted"); }
        @Override public void onActivityPreResumed(Activity a) { add(a, "preResumed"); }
        @Override public void onActivityResumed(Activity a) { add(a, "resumed"); }
        @Override public void onActivityPostResumed(Activity a) { add(a, "postResumed"); }
        @Override public void onActivityPrePaused(Activity a) { add(a, "prePaused"); }
        @Override public void onActivityPaused(Activity a) { add(a, "paused"); }
        @Override public void onActivityPostPaused(Activity a) { add(a, "postPaused"); }
        @Override public void onActivityPreStopped(Activity a) { add(a, "preStopped"); }
        @Override public void onActivityStopped(Activity a) { add(a, "stopped"); }
        @Override public void onActivityPostStopped(Activity a) { add(a, "postStopped"); }
        @Override public void onActivityPreSaveInstanceState(Activity a, Bundle b) { add(a, "preSaved"); }
        @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { add(a, "saved"); }
        @Override public void onActivityPostSaveInstanceState(Activity a, Bundle b) { add(a, "postSaved"); }
        @Override public void onActivityPreDestroyed(Activity a) { add(a, "preDestroyed"); }
        @Override public void onActivityDestroyed(Activity a) { add(a, "destroyed"); }
        @Override public void onActivityPostDestroyed(Activity a) { add(a, "postDestroyed"); }
    }
}
