package dev.apkbox.bridge;

import android.app.ActivityManager;
import android.app.ActivityManager.RunningAppProcessInfo;
import android.app.ActivityManager.RunningServiceInfo;
import android.app.Application;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.LocaleList;
import android.os.Looper;
import android.os.MessageQueue;
import android.os.Parcel;
import android.os.PersistableBundle;
import android.os.Process;
import android.util.Log;
import android.util.Size;
import android.view.Choreographer;
import android.view.Surface;
import android.view.SurfaceControl;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The parts of Android's lifecycle that apksim leaves out, because it shows one app that is always in front: the app goes
 * to the background and comes back, survives its last activity, and finds its activities again after its process ended.
 *
 * apksim has its own small version of Android's list of activities (ActivityTasks). It sends the same transactions to the
 * app as Android does. Life moves that list from state to state, and corrects some transactions on their way.
 */
final class Life {
    private static final int LIMIT = 5000; // ms to wait for the app's main thread
    private static final Class<?>[] NONE = {};

    private static File folder;
    private static String name;
    private static ClassLoader loader;                   // of apksim's classes
    private static Class<?> tasksType, recordType, processType;
    private static Object tasks, process, manager;       // apksim's activities, app process and activity manager
    private static Object thread;                        // what Android's system server uses to talk to this app
    private static boolean back;                         // apkbox knows that the app is in the background
    private static SurfaceControl picture;               // covers the display while the app is in the background
    private static Surface pictureSurface;
    private static Size pictureSize;
    private static int changes;

    /** Everything that changes the state waits its turn here. */
    private static final ExecutorService work = Executors.newSingleThreadExecutor(it -> {
        Thread thread = new Thread(it, "apkbox-life");
        thread.setDaemon(true);
        return thread;
    });

    // For capdroid. Each waits until the activities have arrived, but not for longer than LIMIT, and says whether they did.
    // They may be called at any time, from any thread but the main one, and do nothing if it is already so.

    /** Another app is in front now. "left": the user went there (Home, Recents), which Android tells the activity. */
    static boolean background(boolean left) {
        return done(() -> {
            if (Pip.on) return close();
            if (left) Tasks.left();
            return !leave(left) || settle("asked");
        });
    }

    /** The app's small picture again, after the screen was off. */
    static boolean pip() {
        return done(() -> {
            Object top = Hidden.call(tasksType, "topRunning", tasks, NONE);
            if (Pip.on || top == null || !away()) return Pip.on;
            synchronized (tasks) {
                Pip.wanted = top;
                state(top, "PAUSING");
                schedule(top, "pip", Hidden.make(Hidden.type("android.app.servertransaction.StartActivityItem"), of(top, "token"), null),
                        Hidden.make(Hidden.type("android.app.servertransaction.PauseActivityItem"), of(top, "token"), false, false, false, false));
            }
            return settle("asked");
        });
    }

    /** The app is in front again, with the task in front that has this number, the one that its icon opens for 0, or the last one for -1. */
    static boolean foreground(int task) {
        return done(() -> {
            Object small = Pip.on ? Pip.wanted : null;
            Pip.grow(false);
            synchronized (tasks) {
                boolean other = task >= 0 && !activities().isEmpty() && Tasks.choose(task);
                if (other && small != null && is(small, "PAUSED") && small != activities().get(activities().size() - 1)) stopLater(small);
                if (!away() && !other) return true;
                back = false;
                Hidden.set(tasksType, "mInBackground", tasks, false);
                if (activities().isEmpty()) Hidden.call(tasksType, "onProcessBound", tasks, new Class<?>[] {processType}, process);
                else Hidden.call(tasksType, "resumeTop", tasks, new Class<?>[] {String.class, boolean.class}, "foreground", false);
            }
            return arrive("asked");
        });
    }

    private static boolean done(Callable<Boolean> what) {
        try {
            return work.submit(what).get(2 * LIMIT, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            Bridge.log("the app did not change its state", e);
            return false;
        }
    }

    // Setting up

    /** Before the app's code runs. The name, if there is one, is for the files that tell capdroid about the app. */
    static void install(String bus, String instance) throws Exception {
        folder = new File(bus);
        name = instance;
        if (name != null) Pip.install(bus, name);
        IBinder known = (IBinder) Hidden.call(Hidden.type("android.os.ServiceManager"), "getService", null, new Class<?>[] {String.class}, "activity");
        loader = known.getClass().getClassLoader();
        tasksType = sim("am.ActivityTasks");
        recordType = sim("am.ActivityRecord");
        processType = sim("am.AppProcess");
        tasks = Hidden.call(tasksType, "get", null, NONE);
        tell("foreground", "started");
        inFront("android.app.ActivityTaskManager", "IActivityTaskManagerSingleton", "android.app.IActivityTaskManager", Life::start);
        manager = inFront("android.app.ActivityManager", "IActivityManagerSingleton", "android.app.IActivityManager", Life::ask);
        Hooks.service("locale", "android.app.ILocaleManager", Life::locale);
        // The call that ask() waits for may be over, or just under way. Then this comes right after it, before any activity starts.
        new Handler(Looper.getMainLooper()).postAtFrontOfQueue(() -> {
            Object now = Hidden.call(processType, "current", null, NONE);
            if (now != null && (Integer) Hidden.call(processType, "state", now, NONE) == 2) bound();
        });
    }

    private static Class<?> sim(String name) {
        try {
            return loader.loadClass("com.droidsim." + name);
        } catch (ClassNotFoundException e) {
            throw new AssertionError(e);
        }
    }

    private interface Front { Object handle(Method method, Object[] args, Object real) throws Throwable; }

    /** Puts ours in front of a service that Android keeps in a singleton. Returns the one behind it. */
    private static Object inFront(String owner, String field, String type, Front front) {
        Class<?> singleton = Hidden.type("android.util.Singleton");
        Object holder = Hidden.get(Hidden.type(owner), field, null), real = Hidden.call(singleton, "get", holder, NONE);
        Hidden.set(singleton, "mInstance", holder, Hooks.front(type, (method, args) -> front.handle(method, args, real)));
        return real;
    }

    /** The app's process is set up and no activity has started yet. Runs on the main thread. */
    private static void bound() {
        if (thread != null) return;
        process = Hidden.call(processType, "current", null, NONE);
        thread = Hidden.get(processType, "mThread", process);
        Hidden.set(processType, "mThread", process, Hooks.front("android.app.IApplicationThread", Life::send));

        // What activities report to the system. They get it with the first one that starts.
        String type = "android.app.IActivityClientController";
        Object real = Hidden.get(tasksType, "mClientController", tasks);
        Binder binder = new Binder();
        Object ours = Hooks.front(type, (method, args) -> method.getName().equals("asBinder") ? binder : hear(method, args, real));
        binder.attachInterface((IInterface) ours, type);
        Hidden.set(tasksType, "mClientController", tasks, ours);
        Object known = Hidden.get(Hidden.type("android.app.ActivityClient"), "INTERFACE_SINGLETON", null);
        Hidden.set(known.getClass(), "mKnownInstance", known, ours);
        Tasks.begin();
        if (name != null) restore();
        if (own("language").exists()) try {
            String language = new String(Files.readAllBytes(own("language").toPath()), StandardCharsets.UTF_8);
            speak(language); // here, so that the first activity already starts in it
            Hidden.app().getSystemService(android.app.LocaleManager.class).setApplicationLocales(LocaleList.forLanguageTags(language));
        } catch (IOException e) {
            Bridge.log("the app's language is lost", e);
        }
        else speak("");
    }

    // apksim's list of activities, the oldest first

    @SuppressWarnings("unchecked") private static List<Object> activities() { return (List<Object>) Hidden.get(tasksType, "mActivities", tasks); }
    static boolean away() { return (Boolean) Hidden.get(tasksType, "mInBackground", tasks); }
    static Object of(Object record, String field) { return Hidden.get(recordType, field, record); }
    static boolean is(Object record, String... states) {
        String state = Hidden.call(recordType, "state", record, NONE).toString();
        for (String each : states) if (each.equals(state)) return true;
        return false;
    }
    static Object find(Object token) { return Hidden.call(tasksType, "forToken", tasks, new Class<?>[] {IBinder.class}, token); }
    private static void state(Object record, String state) {
        Class<?> type = sim("am.ActivityRecord$State");
        Hidden.call(recordType, "setState", record, new Class<?>[] {type}, Hidden.get(type, state, null));
    }

    // To the background

    /** Pauses and stops the activities. Says whether the app was in front. */
    private static boolean leave(boolean left) {
        // It may have been opened a moment ago. Without an entry it runs only for a service or a broadcast.
        for (long end = System.nanoTime() + LIMIT * 1000000L; !away() && opening() && System.nanoTime() < end; ) sleep(5);
        if (away()) return false;
        cover();
        synchronized (tasks) {
            if (away()) return false;
            back = true;
            List<Object> all = activities();
            if (all.isEmpty()) {
                Hidden.set(tasksType, "mInBackground", tasks, true);
                return true;
            }
            for (Object each : all) if (is(each, "STARTED")) stopLater(each);
            Object top = Hidden.get(tasksType, "mResumed", tasks);
            Hidden.set(tasksType, "mResumed", tasks, null); // apksim would always pause it as if the user had left
            Hidden.call(tasksType, "moveActivityTaskToBack", tasks, new Class<?>[] {IBinder.class, boolean.class}, of(all.get(0), "token"), true);
            Hidden.set(tasksType, "mResumed", tasks, top);
            if (left) Pip.leaving(top);
            if (top != null) Hidden.call(tasksType, "startPausing", tasks, new Class<?>[] {recordType, boolean.class, String.class}, top, left, "background");
        }
        return true;
    }

    private static boolean opening() { return Looper.myLooper() != Looper.getMainLooper() && activities().isEmpty() && (Boolean) Hidden.get(tasksType, "mLaunchOnBind", tasks); }

    private static void sleep(int ms) { android.os.SystemClock.sleep(ms); }

    /** Waits until all activities have stopped. Then the app frees what it needed for its screen, and capdroid hears about it. */
    private static boolean settle(String cause) throws Exception {
        for (long end = System.nanoTime() + LIMIT * 1000000L; moving(); sleep(2)) {
            if (Pip.wanted != null && is(Pip.wanted, "PAUSED")) return shrunk(cause);
            if (System.nanoTime() > end) throw new IOException("an activity does not stop: " + activities());
        }
        if (!away()) return false; // it came back by itself
        Hidden.call(Hidden.type("android.app.IApplicationThread"), "scheduleTrimMemory", thread, new Class<?>[] {int.class}, Application.TRIM_MEMORY_UI_HIDDEN);
        frame();
        keep();
        tell("background", cause);
        return true;
    }

    // Between the two: see Pip

    private static boolean shrunk(String cause) throws Exception {
        Pip.shrink();
        frame();
        if (picture != null) new SurfaceControl.Transaction().setVisibility(picture, false).apply();
        tell("pip", cause);
        return true;
    }

    /** From the main thread. */
    static void shrink() { if (leave(false)) work.submit(() -> settle("itself")); }
    static void later(Runnable what) { work.submit(what); }
    static Object tasks() { return tasks; }

    /** The user closes the small picture. */
    private static boolean close() throws Exception {
        Object record = Pip.wanted;
        synchronized (tasks) {
            if (is(record, "PAUSED")) {
                state(record, "STOPPING");
                sendTo(record, "stop (background)", "StopActivityItem", new Class<?>[] {IBinder.class}, of(record, "token"));
            }
        }
        for (long end = System.nanoTime() + LIMIT * 1000000L; moving() && System.nanoTime() < end; ) sleep(2);
        Pip.grow(true);
        if (picture != null) new SurfaceControl.Transaction().setVisibility(picture, true).apply();
        return settle("closed");
    }

    private static boolean moving() {
        synchronized (tasks) {
            for (Object each : activities()) {
                if ((Boolean) of(each, "launched") && !is(each, "STOPPED", "DESTROYED")) return away();
            }
        }
        return false;
    }

    /** Waits until the main thread has done all it had to do, and drawn. */
    private static void frame() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        Handler main = new Handler(Looper.getMainLooper());
        main.post(() -> Choreographer.getInstance().postFrameCallback(time -> main.post(done::countDown)));
        if (!done.await(LIMIT, TimeUnit.MILLISECONDS)) throw new IOException("the main thread is busy");
    }

    /** Keeps the last picture on the display, as Android does in Recents: a stopped activity has no surface. */
    private static void cover() {
        if (activities().isEmpty()) return;
        try {
            Bitmap last = (Bitmap) Hidden.call(sim("ctl.Screenshot"), "capture", null, NONE);
            // The same layer each time, because apksim never frees the buffers of one.
            Size size = new Size(last.getWidth(), last.getHeight());
            if (!size.equals(pictureSize)) {
                if (picture != null) new SurfaceControl.Transaction().reparent(picture, null).apply();
                picture = new SurfaceControl.Builder().setName("apkbox last picture").setBufferSize(size.getWidth(), size.getHeight()).setOpaque(true).build();
                pictureSurface = new Surface(picture);
                pictureSize = size;
            }
            Canvas canvas = pictureSurface.lockCanvas(null);
            canvas.drawBitmap(last, 0, 0, null);
            pictureSurface.unlockCanvasAndPost(canvas);
            last.recycle();
            new SurfaceControl.Transaction().setLayer(picture, Integer.MAX_VALUE).setVisibility(picture, true).apply();
        } catch (RuntimeException e) {
            Bridge.log("no last picture", e);
        }
    }

    // To the front

    /** Waits until the app has drawn. */
    private static boolean arrive(String cause) throws Exception {
        Object small = Pip.on ? Pip.wanted : null;
        Pip.grow(false); // another activity of the app has started
        synchronized (tasks) {
            if (small != null && is(small, "PAUSED")) stopLater(small);
        }
        if (name != null) own("stack").delete();
        for (long end = System.nanoTime() + LIMIT * 1000000L; !drawn() && System.nanoTime() < end; ) sleep(2);
        frame();
        if (away()) return false;
        if (picture != null) new SurfaceControl.Transaction().setVisibility(picture, false).apply();
        tell("foreground", cause);
        return true;
    }

    private static boolean drawn() {
        Object top = Hidden.get(tasksType, "mResumed", tasks);
        if (top == null) return away() || activities().isEmpty();
        Class<?> manager = sim("wm.WindowManagerState"), window = sim("wm.WindowState");
        for (Object each : (List<?>) Hidden.call(manager, "windows", Hidden.call(manager, "get", null, NONE), NONE)) {
            if (Hidden.get(window, "activity", each) == top && (Boolean) Hidden.call(window, "shown", each, NONE)) return true;
        }
        return false;
    }

    /** NAME.life in the bus folder says where the app is: "background" or "foreground", why, and a number that grows. */
    static synchronized void tell(String where, String cause) {
        if (name == null) return;
        try {
            Notes.replace(new File(folder, name + ".life"), (where + "\t" + cause + "\t" + ++changes).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Bridge.log("cannot tell apkbox", e);
        }
    }

    // What the app asks the system

    /** The activity manager. */
    private static Object ask(Method method, Object[] args, Object real) {
        switch (method.getName()) {
            case "finishAttachApplication":
                bound();
                break;
            case "getMyMemoryState":
                describe((RunningAppProcessInfo) args[0]);
                return null;
            case "getRunningAppProcesses":
                RunningAppProcessInfo info = new RunningAppProcessInfo(Application.getProcessName(), Process.myPid(), new String[] {Hidden.self()});
                describe(info);
                return new ArrayList<>(Collections.singletonList(info));
        }
        return Hidden.invoke(method, real, args);
    }

    private static void describe(RunningAppProcessInfo info) {
        info.pid = Process.myPid();
        info.uid = Process.myUid();
        info.lastTrimLevel = away() ? Application.TRIM_MEMORY_UI_HIDDEN : 0;
        info.importance = RunningAppProcessInfo.IMPORTANCE_CACHED;
        if (Pip.on) info.importance = RunningAppProcessInfo.IMPORTANCE_VISIBLE;
        if (!away() && !activities().isEmpty()) info.importance = RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
        else for (RunningServiceInfo service : services()) {
            info.importance = Math.min(info.importance, service.foreground ? RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE : RunningAppProcessInfo.IMPORTANCE_SERVICE);
        }
    }

    @SuppressWarnings("unchecked") static List<RunningServiceInfo> services() {
        return (List<RunningServiceInfo>) Hidden.call(Hidden.type("android.app.IActivityManager"), "getServices", manager, new Class<?>[] {int.class, int.class}, 100, 0);
    }

    static boolean inSight() { return Pip.on || !away() && !activities().isEmpty(); }

    /** The activity task manager. */
    private static Object start(Method method, Object[] args, Object real) {
        if (method.getName().equals("startActivity") || method.getName().equals("startActivityAsUser") || method.getName().equals("startActivities")) {
            if (away() && !Pip.on) {
                // Since Android 10. A notification's intent does not come this way.
                Log.w("apkbox-bridge", "Background activity launch blocked: " + (args[3] instanceof Intent[] ? java.util.Arrays.toString((Intent[]) args[3]) : args[3]));
                return Hidden.get(ActivityManager.class, "START_ABORTED", null);
            }
        }
        return Hidden.invoke(method, real, args);
    }

    /** What an activity reports. */
    private static Object hear(Method method, Object[] args, Object real) {
        String what = method.getName();
        switch (what) {
            case "enterPictureInPictureMode": return Pip.enter((IBinder) args[0], (android.app.PictureInPictureParams) args[1]);
            case "setPictureInPictureParams": Pip.change((IBinder) args[0], (android.app.PictureInPictureParams) args[1]); return null;
            case "activityPaused":
                synchronized (tasks) { // apksim would stop it now
                    Object it = find(args[0]);
                    if (it == null || it != Pip.wanted || !is(it, "PAUSING")) break;
                    state(it, "PAUSED");
                    Hidden.set(tasksType, "mPausing", tasks, null);
                    return null;
                }
        }
        if (name != null && what.equals("onBackPressed") && Tasks.isRoot(find(args[0]))) {
            Intent intent = (Intent) of(find(args[0]), "intent");
            // Since Android 12, Back leaves the app's first activity as it is, if the launcher started it.
            if (Intent.ACTION_MAIN.equals(intent.getAction()) && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
                Tasks.toBack(find(args[0]));
                return null;
            }
        }
        if (name != null && what.equals("moveActivityTaskToBack")) {
            boolean may = find(args[0]) != null && ((Boolean) args[1] || Tasks.isRoot(find(args[0])));
            if (may) Tasks.toBack(find(args[0]));
            return may;
        }
        Object result = Tasks.hear(method, args);
        if (result == Tasks.NOTHING) result = Hidden.invoke(method, real, args);
        if (Pip.on && (!activities().contains(Pip.wanted) || (Boolean) of(Pip.wanted, "mFinishing"))) work.submit(() -> {
            Pip.grow(false);
            return !activities().isEmpty() && settle("closed");
        });
        if (name != null) linger();
        return result;
    }

    /** Whether capdroid shows this app, so that something else can be shown instead of it. */
    static boolean shown() { return name != null; }

    /** To the background, for Home or for what "other" shows. That must not wait here: the phone asks this app to leave first. */
    static void goBack(Runnable other) {
        if (leave(false)) work.submit(() -> settle(other == null ? "back" : "asked"));
        if (other != null) other.run();
    }

    /** On Android the process goes on without activities. apksim would end it as soon as the main thread is idle. */
    private static void linger() {
        synchronized (tasks) {
            if (!activities().isEmpty()) return;
            if (((AtomicBoolean) Hidden.get(sim("am.Quit"), "sRequested", null)).get()) { // closed by the user
                own("stack").delete();
                return;
            }
            MessageQueue queue = Looper.getMainLooper().getQueue();
            for (Object each : new ArrayList<>((List<?>) Hidden.get(MessageQueue.class, "mIdleHandlers", queue))) {
                if (each.getClass().getName().startsWith("com.droidsim.am.AppProcess")) queue.removeIdleHandler((MessageQueue.IdleHandler) each);
            }
            Hidden.set(tasksType, "mInBackground", tasks, true);
            back = true;
        }
        work.submit(() -> settle("finished"));
    }

    // What the system tells the app

    private static Object send(Method method, Object[] args) {
        if (!method.getName().equals("scheduleTransaction")) return Hidden.invoke(method, thread, args);
        List<?> items = (List<?>) Hidden.call(args[0].getClass(), "getTransactionItems", args[0], NONE);
        for (Object item : items) correct(item);
        Certs.beforeFirstActivity();
        Object result = Hidden.invoke(method, thread, args);
        for (Object item : items) {
            if (item.getClass().getSimpleName().equals("ConfigurationChangeItem") && Bridge.bus != null) Events.configured();
            if (item.getClass().getSimpleName().equals("StopActivityItem")) see(token(item), false);
            if (item.getClass().getSimpleName().equals("ResumeActivityItem")) resumed(find(token(item)));
        }
        return result;
    }

    private static IBinder token(Object item) { return (IBinder) Hidden.call(Hidden.type("android.app.servertransaction.ClientTransactionItem"), "getActivityToken", item, NONE); }

    private static void correct(Object item) {
        switch (item.getClass().getSimpleName()) {
            case "LaunchActivityItem": {
                Object record = find(token(item));
                if (translucent((ActivityInfo) of(record, "info"))) Hidden.set(recordType, "occludesParent", record, false);
                break;
            }
            case "ActivityRelaunchItem":
            case "StartActivityItem":
            case "ResumeActivityItem":
                see(token(item), true);
                break;
            case "PauseActivityItem": // the user does not leave an activity that finishes
                if ((Boolean) Hidden.get(item.getClass(), "mFinished", item)) Hidden.set(item.getClass(), "mUserLeaving", item, false);
                break;
            case "ActivityConfigurationChangeItem":
                // apksim gives it an old number unless the size changes too, and then the activity would never hear of it.
                Object record = find(token(item));
                int next = (Integer) of(record, "configSeq") + 1;
                Hidden.set(recordType, "configSeq", record, next);
                Hidden.set(Configuration.class, "seq", Hidden.get(item.getClass(), "mConfiguration", item), next);
        }
    }

    /** Whether one sees the activity below. apksim takes every activity for opaque. */
    private static boolean translucent(ActivityInfo info) {
        Resources.Theme theme = Hidden.app().getResources().newTheme();
        theme.applyStyle(info.getThemeResource(), true);
        android.content.res.TypedArray window = theme.obtainStyledAttributes(new int[] {android.R.attr.windowIsTranslucent, android.R.attr.windowIsFloating});
        boolean is = window.getBoolean(0, false) || window.getBoolean(1, false);
        window.recycle();
        return is;
    }

    /**
     * Tells all windows of an activity, also its dialogs, whether they can be seen. The main thread does it, in turn with
     * what the system sends it: apksim may hold its list of activities here, which the main thread wants while it holds
     * the list of windows.
     */
    private static void see(IBinder token, boolean visible) {
        new Handler(Looper.getMainLooper()).post(() -> {
            Class<?> windows = Hidden.type("android.view.WindowManagerGlobal"), root = Hidden.type("android.view.ViewRootImpl");
            Object all = Hidden.call(windows, "getInstance", null, NONE);
            for (Object each : (List<?>) Hidden.call(windows, "getRootViews", all, new Class<?>[] {IBinder.class}, token)) {
                Hidden.call(root, "handleAppVisibility", each, new Class<?>[] {boolean.class, int.class}, visible, 0);
            }
        });
    }

    /** The activities that show through it start as well. */
    private static void resumed(Object record) {
        synchronized (tasks) {
            List<Object> all = activities();
            for (int i = all.indexOf(record); i > 0 && !(Boolean) of(all.get(i), "occludesParent"); i--) {
                Object below = all.get(i - 1);
                if (Tasks.guest(all.get(i)) && Tasks.task(below) != Tasks.task(all.get(i))) break; // below it is the other app
                if (!is(below, "STOPPED", "STOPPING") || (Boolean) of(below, "mFinishing")) continue;
                stopLater(below);
                sendTo(below, "restart-visible", "StartActivityItem", new Class<?>[] {IBinder.class, Hidden.type("android.app.ActivityOptions$SceneTransitionInfo")}, of(below, "token"), null);
            }
            if (!back || away()) return;
            back = false;
        }
        work.submit(() -> arrive("itself"));
    }

    /** Started, not resumed: apksim stops it when another activity covers it. */
    private static void stopLater(Object record) {
        state(record, "PAUSED");
        @SuppressWarnings("unchecked") List<Object> stopping = (List<Object>) Hidden.get(tasksType, "mStopping", tasks);
        if (!stopping.contains(record)) stopping.add(record);
    }

    private static void sendTo(Object record, String why, String item, Class<?>[] types, Object... args) {
        try {
            schedule(record, why, Hidden.type("android.app.servertransaction." + item).getConstructor(types).newInstance(args));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    static void schedule(Object record, String why, Object... all) {
        Object items = java.lang.reflect.Array.newInstance(Hidden.type("android.app.servertransaction.ClientTransactionItem"), all.length);
        for (int i = 0; i < all.length; i++) java.lang.reflect.Array.set(items, i, all[i]);
        Hidden.call(tasksType, "schedule", tasks, new Class<?>[] {recordType, String.class, items.getClass()}, record, why, items);
    }

    /** Our files in the app's data, so they go when that is erased. */
    private static File own(String what) { return new File(Hidden.app().getDataDir(), ".apkbox-" + what); }

    // After the process ended. The file "stack" holds the activities while the app is in the background.

    private static void keep() throws IOException {
        File file = own("stack");
        Parcel all = Parcel.obtain();
        try {
            synchronized (tasks) {
                List<Object> records = new ArrayList<>(activities());
                records.removeIf(it -> (Boolean) of(it, "mFinishing") || Tasks.guest(it));
                if (records.isEmpty()) {
                    file.delete();
                    return;
                }
                all.writeInt(records.size());
                for (Object each : records) {
                    all.writeTypedObject((ComponentName) of(each, "component"), 0);
                    int at = all.dataPosition();
                    all.writeTypedObject((Intent) of(each, "intent"), 0);
                    all.writeBundle((Bundle) of(each, "mSavedState"));
                    all.writePersistableBundle((PersistableBundle) of(each, "mPersistentSavedState"));
                    if (Hidden.hasBinders(all, at, all.dataPosition() - at) || all.hasFileDescriptors(at, all.dataPosition() - at)) {
                        // These end with the process, so the activity starts without its state.
                        all.setDataPosition(at);
                        all.setDataSize(at);
                        all.writeTypedObject(((Intent) of(each, "intent")).cloneFilter(), 0);
                        all.writeBundle(null);
                        all.writePersistableBundle(null);
                    }
                    all.writeInt(records.indexOf(of(each, "resultTo")));
                    all.writeInt((Integer) of(each, "requestCode"));
                    all.writeString((String) of(each, "resultWho"));
                }
                Tasks.write(all, records);
            }
            Notes.replace(file, all.marshall());
        } finally {
            all.recycle();
        }
    }

    /** Puts the activities back in the list. apksim starts the top one, and each other when the user returns to it. */
    private static void restore() {
        File file = own("stack");
        if (!file.exists() || !(Boolean) Hidden.get(tasksType, "mLaunchOnBind", tasks)) return;
        Parcel all = Parcel.obtain();
        try {
            byte[] bytes = Files.readAllBytes(file.toPath());
            file.delete(); // once: if it makes the app crash, the next start is a normal one
            all.unmarshall(bytes, 0, bytes.length);
            all.setDataPosition(0);
            synchronized (tasks) {
                List<Object> records = new ArrayList<>();
                Object entry = Hidden.get(tasksType, "mEntry", tasks);
                Intent icon = Hidden.app().getPackageManager().getLaunchIntentForPackage(Hidden.self());
                if (icon != null && icon.getComponent().equals(entry)) entry = null; // a normal start, whatever task was the last one
                for (int i = 0, n = all.readInt(); i < n; i++) {
                    ComponentName component = all.readTypedObject(ComponentName.CREATOR);
                    if (i == 0 && entry != null && !entry.equals(component)) return; // another activity was asked for
                    Intent intent = all.readTypedObject(Intent.CREATOR);
                    ActivityInfo info = Hidden.app().getPackageManager().getActivityInfo(component, 0);
                    Object record = Hidden.call(tasksType, "newRecord", tasks, new Class<?>[] {Intent.class, ActivityInfo.class, int.class, String.class}, intent, info, Process.myUid(), Hidden.self());
                    Hidden.call(recordType, "setSavedState", record, new Class<?>[] {Bundle.class, PersistableBundle.class}, all.readBundle(), all.readPersistableBundle());
                    records.add(record);
                    int to = all.readInt();
                    if (to >= 0 && to < i) Hidden.set(recordType, "resultTo", record, records.get(to));
                    Hidden.set(recordType, "requestCode", record, all.readInt());
                    Hidden.set(recordType, "resultWho", record, all.readString());
                }
                Tasks.read(all, records);
            }
        } catch (Exception e) { // for example the app was updated and has no such activity anymore
            Bridge.log("the app starts anew", e);
            activities().clear();
        } finally {
            all.recycle();
        }
    }

    // The app's own language. apksim remembers the choice until the app ends, but does not apply it.

    private static String system; // the system's languages, which come after the app's

    private static Object locale(Method method, Object[] args) {
        if (method.getName().equals("setApplicationLocales") && Hidden.self().equals(args[0])) {
            Class<?> display = sim("wm.DisplayController");
            Handler handler = (Handler) Hidden.get(display, "mHandler", Hidden.call(display, "get", null, NONE));
            handler.post(() -> speak(((LocaleList) args[2]).toLanguageTags()));
        }
        return null;
    }

    /** Again, as the phone's language has changed. */
    static void speak() {
        String language = "";
        if (own("language").exists()) try {
            language = new String(Files.readAllBytes(own("language").toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            Bridge.log("the app's language is lost", e);
        }
        speak(language);
    }

    private static synchronized void speak(String language) {
        Class<?> device = sim("am.DeviceConfiguration"), properties = Hidden.type("android.os.SystemProperties");
        String now = ((LocaleList) Hidden.call(device, "locales", null, NONE)).toLanguageTags();
        system = Choices.language(system == null ? now : system);
        String next = language.isEmpty() ? system : language + "," + system;
        if (!next.equals(now)) {
            try {
                if (language.isEmpty()) own("language").delete();
                else Notes.replace(own("language"), language.getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                Bridge.log("the language will not be kept", e);
            }
            Hidden.call(properties, "set", null, new Class<?>[] {String.class, String.class}, "persist.sys.locale", next);
        }
        configure("app language");
    }

    /** Gives the app the configuration for apksim's settings of now, unless it has it. */
    static void configure(String why) {
        Class<?> device = sim("am.DeviceConfiguration"), display = sim("wm.DisplayController");
        Configuration old = (Configuration) Hidden.call(device, "global", null, NONE), changed = (Configuration) Hidden.call(device, "build", null, NONE);
        if (changed.getLocales().equals(old.getLocales()) && changed.fontScale == old.fontScale) return;
        Hidden.set(Configuration.class, "seq", changed, (Integer) Hidden.get(Configuration.class, "seq", old) + 1);
        Hidden.set(device, "sGlobal", null, changed);
        Hidden.call(display, "applyConfiguration", Hidden.call(display, "get", null, NONE), new Class<?>[] {Configuration.class, String.class}, new Configuration(changed), why);
    }
}
