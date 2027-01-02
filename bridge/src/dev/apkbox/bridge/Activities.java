package dev.apkbox.bridge;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.MessageQueue;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Starts activities of other apps, and activities here for other apps. apksim keeps one stack of activities per
 * process, so an activity of another app runs in that app's process: the phone shows its window, and shows this app
 * again when it finishes. Its result comes back over the link and goes on through apksim as one of its own.
 */
final class Activities {
    static final String SHELL = "com.android.shell";    // the caller of what comes from outside, as with adb
    // What ActivityTaskManager returns; Instrumentation turns them into the exceptions that apps get.
    private static final int STARTED = 0, DELIVERED = 3, ABORTED = 102, NOT_FOUND = -91, NO_CLASS = -92, CONFLICT = -93;
    private static final int CANCELED = android.app.Activity.RESULT_CANCELED;
    static final Object tasks = Hidden.run(Hidden.type("com.droidsim.am.ActivityTasks"), "get");
    private static final Class<?> record = Hidden.type("com.droidsim.am.ActivityRecord");

    /** Starts in other apps happen one after the other, in the order in which the app asked for them. */
    private static final ExecutorService starting = thread("apkbox-start"), returning = thread("apkbox-return");

    private static ExecutorService thread(String name) {
        return Executors.newSingleThreadExecutor(work -> {
            Thread thread = new Thread(work, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    static void install() {
        // An app that ends still delivers its last result.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            returning.shutdown();
            try {
                returning.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                // then it ends now
            }
        }));
        Class<?> manager = Hidden.type("android.app.ActivityTaskManager");
        Object own = Hidden.run(manager, "getService");
        Hidden.set(Hidden.type("android.util.Singleton"), "mInstance", Hidden.get(manager, "IActivityTaskManagerSingleton", null),
                Hooks.front("android.app.IActivityTaskManager", (method, args) -> handle(own, method, args)));
    }

    private static Object handle(Object own, Method method, Object[] args) {
        switch (method.getName()) {
            case "startActivity":
            case "startActivityAsUser": // caller, package, feature, intent, type, source, who, code, flags, profiler, options
                return start((String) args[1], (Intent) args[3], (String) args[4], (IBinder) args[5], (String) args[6], (Integer) args[7], (Bundle) args[10]);
            case "startActivities": return start((String) args[1], (Intent[]) args[3], (String[]) args[4], (IBinder) args[5], (Bundle) args[6]);
            case "startActivityIntentSender": // caller, sender, token, intent, type, source, who, code, mask, flags, options
                return Pending.send(args[1], 0, (Intent) args[3], (String) args[4], null, (IBinder) args[5], (String) args[6], (Integer) args[7], (Integer) args[8], (Integer) args[9], (Bundle) args[10]);
            case "startNextMatchingActivity":
                return next((IBinder) args[0], (Intent) args[1], (Bundle) args[2]);
        }
        Object answer = Tasks.ask(method, args);
        return answer != Tasks.NOTHING ? answer : Hidden.invoke(method, own, args);
    }

    // Starting

    private static final ThreadLocal<Boolean> more = ThreadLocal.withInitial(() -> false);

    /** Several at once, the last one on top. The others are created when the user comes back to them, if they are of the same app. */
    static int start(String from, Intent[] intents, String[] types, IBinder source, Bundle options) {
        IBinder by = source;
        int how = STARTED;
        for (int i = 0; i < intents.length && how >= 0; i++) {
            boolean last = i == intents.length - 1;
            Intent each = new Intent(intents[i]);
            // The one before is another app's, which has it in the caller's task or in its own.
            if (i > 0 && by == source && (source == null || (intents[0].getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0)) each.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            String app = app(each);
            Tasks.started.remove();
            more.set(!last && app != null && app.equals(app(intents[i + 1])));
            try {
                how = start(from, each, types == null ? null : types[i], by, null, -1, last ? options : null);
            } finally {
                more.remove();
            }
            IBinder started = Tasks.started.get();
            by = started == null ? source : started;
        }
        if (how >= 0 && source == null && by != null) starting.execute(() -> Phone.ask("show", Bridge.instance)); // see here()
        return how;
    }

    private static String app(Intent intent) { return intent.getComponent() != null ? intent.getComponent().getPackageName() : intent.getPackage(); }

    /** As ActivityTaskManager.startActivity: decides which app and activity it is, and starts it there. */
    static int start(String from, Intent wanted, String type, IBinder source, String who, int code, Bundle options) {
        if (wanted.hasFileDescriptors()) throw new IllegalArgumentException("File descriptors passed in Intent");
        Intent intent = Photos.picker(new Intent(wanted));
        if (!java.util.Objects.equals(intent.getAction(), wanted.getAction())) type = intent.getType();
        String sheet = intent.getComponent() != null && intent.getComponent().getClassName().equals(android.app.Activity.class.getName()) ? intent.getStringExtra(Chooser.KEY) : null;
        if (sheet != null && Chooser.sheets.containsKey(sheet)) {
            Chooser.watch();
            return sheet(from, source, who, code, sheet);
        }
        if ("android.content.pm.action.REQUEST_PERMISSIONS".equals(intent.getAction())) return Permits.on() ? Permits.ask(from, intent, source, who, code) : here(from, intent, type, source, who, code, options);
        Permits.check(intent);
        if (Intent.ACTION_CHOOSER.equals(intent.getAction()) && intent.getComponent() == null) return Chooser.share(from, intent, source, who, code);
        Intent voices = Speech.check(intent);
        if (voices != null) {
            waiting(intent, source, who, code).answer(android.speech.tts.TextToSpeech.Engine.CHECK_VOICE_DATA_PASS, voices);
            return STARTED;
        }
        if (Finger.takes(intent)) return Finger.confirm(from, intent, source, who, code);
        if (Permits.settled(intent)) {
            Request request = waiting(intent, source, who, code);
            starting.execute(() -> request.answer(CANCELED, null));
            return STARTED;
        }
        if (Installer.takes(intent, type)) {
            Installer.start(intent, source, who, code);
            return STARTED;
        }
        if (Picker.takes(intent, type)) return Picker.start(from, intent, type, source, who, code);
        if (intent.getComponent() != null) {
            ActivityInfo info = (ActivityInfo) Apps.component(Apps.ACTIVITY, intent.getComponent());
            if (info != null) return start(from, intent, type, info, source, who, code, options);
            return intent.getComponent().equals(browser) ? browse(intent) : NO_CLASS;
        }
        if (intent.hasCategory(Intent.CATEGORY_HOME)) return Phone.ask("home", true) == null ? ABORTED : STARTED;
        List<ResolveInfo> found = candidates(from, intent, type);
        if (found.isEmpty()) return isWeb(intent) && intent.getPackage() == null && (intent.getFlags() & Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER) == 0 ? browse(intent) : NOT_FOUND;
        ResolveInfo one = best(intent, type, found);
        if (one != null) return start(from, intent.setComponent(name(one.activityInfo)), type, one.activityInfo, source, who, code, options);
        if ((intent.getFlags() & Intent.FLAG_ACTIVITY_REQUIRE_DEFAULT) != 0) return NOT_FOUND;
        return Chooser.openWith(from, intent, type, found, source, who, code);
    }

    /** The one that opens without asking the user, or null. A web page belongs to the apps that name its host, before those that take any. */
    static ResolveInfo best(Intent intent, String type, List<ResolveInfo> found) {
        if (isWeb(intent) && found.stream().anyMatch(each -> !takesAnyPage(each))) found.removeIf(Activities::takesAnyPage);
        return found.isEmpty() ? null : found.size() == 1 || clear(found) ? found.get(0) : Chooser.always(intent, type, found);
    }

    /** The activities that take an intent and that the caller may start, the best first. */
    static List<ResolveInfo> candidates(String from, Intent intent, String type) {
        List<ResolveInfo> found = Apps.query(true, Apps.ACTIVITY, intent, type, Apps.DEFAULT);
        found.removeIf(each -> !Apps.allowed(from, each.activityInfo));
        return found;
    }

    /** Whether the first one is better than the others, so that Android would not ask. An app cannot claim a priority over other apps. */
    private static boolean clear(List<ResolveInfo> found) {
        ResolveInfo first = found.get(0), second = found.get(1);
        for (ResolveInfo each : found) if (!each.activityInfo.packageName.equals(first.activityInfo.packageName)) return false;
        return first.priority != second.priority || first.preferredOrder != second.preferredOrder || first.isDefault != second.isDefault;
    }

    static ComponentName name(ActivityInfo info) { return new ComponentName(info.packageName, info.name); }

    static int start(String from, Intent intent, String type, ActivityInfo info, IBinder source, String who, int code, Bundle options) {
        intent.setComponent(name(info));
        if (info.packageName.equals(Hidden.self())) return here(from, intent, type, source, who, code, options);
        Apps.check(from, "starting " + intent, info, info.permission);
        if (code >= 0 && source != null && (intent.getFlags() & Intent.FLAG_ACTIVITY_FORWARD_RESULT) != 0) return CONFLICT;
        Apps.App app = Apps.get(info.packageName);
        Request request = waiting(intent, source, who, code);
        request.app = app;
        request.shown = more.get();     // the last one of several does that
        boolean quiet = request.shown;
        int task = task(source);
        request.grants = Grants.give(intent, app.name);
        ComponentName asking = request.record == null ? null : (ComponentName) Hidden.get(record, "component", request.record);
        starting.execute(() -> {
            try {
                request.link = Phone.ask(app, Desk.ACTIVITY, data -> {
                    data.writeString(from);
                    data.writeString(type);
                    data.writeTypedObject(asking, 0);
                    data.writeStrongBinder(request);
                    intent.writeToParcel(data, 0);
                    data.writeInt(task);
                    data.writeInt(quiet ? 1 : 0);
                }, reply -> Bridge.bus.to(app.name));
                open.add(request);
                if (!quiet) request.show();
            } catch (RemoteException | RuntimeException e) {
                Bridge.log("could not start " + intent, e);
                request.finish(CANCELED, null);
            }
        });
        return STARTED;
    }

    /** The holder of a remote activity PendingIntent gets its result, but the owner decides what to launch. */
    static int remotePending(Remote sender, int code, Intent fill, String type, IBinder source, String who, int requestCode, int mask, int flags) {
        Request request = waiting(new Intent(), source, who, requestCode);
        if (request.record == null) return Pending.CANCELED;
        request.app = Apps.get(sender.link.peer);
        if (request.app == null) return Pending.CANCELED;
        request.link = sender.link;
        ComponentName asking = (ComponentName) Hidden.get(record, "component", request.record);
        int task = task(source);
        open.add(request);
        int how;
        try {
            how = Hooks.ask(sender.link, Desk.SEND_RESULT, data -> {
                data.writeStrongBinder(sender);
                data.writeInt(code);
                data.writeTypedObject(fill, 0);
                data.writeString(type);
                data.writeInt(mask);
                data.writeInt(flags);
                data.writeTypedObject(asking, 0);
                data.writeStrongBinder(request);
                data.writeInt(task);
            }, Parcel::readInt);
        } catch (RemoteException | RuntimeException e) {
            open.remove(request);
            return Pending.CANCELED;
        }
        if (how < 0) open.remove(request);
        else starting.execute(request::show);
        return how;
    }

    /** Use the same activity-result plumbing for a system credential selector, not the public app callback. */
    static int credentialPending(Link link, IBinder source, Hooks.Fill selection, java.util.function.BiConsumer<Integer, Intent> result) {
        Request request = waiting(new Intent(), source, null, 0);
        if (request.record == null) return Pending.CANCELED;
        request.app = Apps.get(link.peer);
        if (request.app == null) return Pending.CANCELED;
        request.link = link;
        request.resultHandler = result;
        ComponentName asking = (ComponentName) Hidden.get(record, "component", request.record);
        int task = task(source);
        open.add(request);
        int how;
        try {
            how = Hooks.ask(link, Desk.CREDENTIAL_SELECT, data -> {
                data.writeTypedObject(asking, 0);
                data.writeStrongBinder(request);
                data.writeInt(task);
                selection.in(data);
            }, Parcel::readInt);
        } catch (RemoteException | RuntimeException e) {
            open.remove(request);
            return Pending.CANCELED;
        }
        if (how < 0) open.remove(request);
        else starting.execute(request::show);
        return how;
    }

    /** A PendingIntent is permission to start only the activity chosen by its creator, even if not exported.
     *  The remote holder cannot provide an arbitrary intent or claim to be another caller. */
    static int openPending(Link caller, Intent intent, String type, ComponentName asking, IBinder request, int task) {
        if (asking == null || !caller.peer.equals(asking.getPackageName()) || request == null
                || intent.hasFileDescriptors() || (intent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
            return Pending.CANCELED;
        ActivityInfo info;
        if (intent.getComponent() != null) {
            info = (ActivityInfo) Apps.component(Apps.ACTIVITY, intent.getComponent());
        } else {
            ResolveInfo found = Hidden.app().getPackageManager().resolveActivity(intent, (int) Apps.DEFAULT);
            info = found == null ? null : found.activityInfo;
        }
        if (info == null || !Hidden.self().equals(info.packageName)) return Pending.CANCELED;
        intent.setComponent(name(info));
        java.util.concurrent.atomic.AtomicInteger result = new java.util.concurrent.atomic.AtomicInteger(Pending.CANCELED);
        onMain(() -> {
            stay();
            synchronized (tasks) {
                Object[] out = (Object[]) Array.newInstance(record, 1);
                int how = Tasks.start(intent, new ActivityInfo(info), android.os.Process.myUid(), Hidden.self(), null, null, -1, null, caller.peer, task, task != 0, false, out);
                if (how == DELIVERED) {
                    // A reused activity cannot acquire a second result recipient.
                    result.set(Pending.CANCELED);
                    return;
                }
                if (how < 0 || out[0] == null) return;
                Hidden.set(record, "resultTo", out[0], stand(caller, asking, request));
                Hidden.set(record, "requestCode", out[0], 0);
                result.set(how);
            }
        });
        return result.get();
    }

    /** Which activity gets the result of an intent that something outside this app answers. */
    static Request waiting(Intent intent, IBinder source, String who, int code) {
        Request request = new Request();
        synchronized (tasks) {
            Object caller = source == null ? null : Hidden.run(tasks, "forToken", source);
            if (caller != null && (intent.getFlags() & Intent.FLAG_ACTIVITY_FORWARD_RESULT) != 0) {
                request.record = Hidden.get(record, "resultTo", caller); // whoever waits for the caller's result waits for this one now
                request.who = (String) Hidden.get(record, "resultWho", caller);
                request.code = (Integer) Hidden.get(record, "requestCode", caller);
                Hidden.set(record, "resultTo", caller, null);
            } else if (caller != null && code >= 0) {
                request.record = caller;
                request.who = who;
                request.code = code;
            }
        }
        if (request.record != null && (intent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0) { // Android does not pass results between tasks
            request.answer(CANCELED, null);
            request.record = null;
        }
        return request;
    }

    /** Something covered this app for a moment, such as the installer's sheet: the activity pauses and resumes, as on Android. */
    static void again() {
        synchronized (tasks) {
            Object top = Hidden.run(tasks, "resumed");
            if (top != null && Hidden.get(tasks.getClass(), "mPausing", tasks) == null) Hidden.run(tasks, "startPausing", top, false, "covered for a moment");
        }
    }

    /** The number of an activity's task, or 0. */
    private static int task(IBinder activity) {
        synchronized (tasks) {
            Object it = activity == null ? null : Hidden.run(tasks, "forToken", activity);
            return it == null ? 0 : Tasks.task(it).id;
        }
    }

    private static int here(String from, Intent intent, String type, IBinder source, String who, int code, Bundle options) {
        ResolveInfo found = "android.content.pm.action.REQUEST_PERMISSIONS".equals(intent.getAction()) ? null
                : (ResolveInfo) Hidden.run(Hidden.run(Hidden.type("com.droidsim.pm.InstalledPackages"), "current"), "resolveActivity", intent, type, 66560L);
        int how = found == null || found.activityInfo == null
                ? (Integer) Hidden.run(tasks, "startActivity", null, from, intent, type, source, who, code, 0, options)
                : Tasks.start(intent, new ActivityInfo(found.activityInfo), android.os.Process.myUid(), from, source, who, code, options, null, 0, false, more.get(), null);
        // From outside, or for a notification: this app may not be the one that is shown.
        if (how >= 0 && source == null && !more.get()) starting.execute(() -> Phone.ask("show", Bridge.instance));
        return how;
    }

    /** Shows one of our own sheets over the activity, with an empty activity to hold it; its choice takes over the result. */
    static int sheet(String from, IBinder source, String who, int code, String key) { return sheet(from, source, who, code, key, 0); }

    static int sheet(String from, IBinder source, String who, int code, String key, int flags) {
        ActivityInfo info = new ActivityInfo();
        info.applicationInfo = Hidden.info();
        info.packageName = Hidden.self();
        info.name = android.app.Activity.class.getName();
        info.processName = info.applicationInfo.processName;
        info.theme = android.R.style.Theme_Translucent_NoTitleBar;
        info.configChanges = ~0;    // it draws itself again when it needs to
        info.flags = ActivityInfo.FLAG_HARDWARE_ACCELERATED;    // as Android's own default. Studio inspects no app with a window that is not
        info.enabled = true;
        info.screenOrientation = ActivityInfo.SCREEN_ORIENTATION_BEHIND;
        Intent intent = new Intent().setComponent(name(info)).putExtra(Chooser.KEY, key).setFlags(flags);
        int how;
        synchronized (tasks) {
            Object[] out = (Object[]) Array.newInstance(record, 1);
            info.taskAffinity = info.applicationInfo.taskAffinity;
            how = Tasks.start(intent, info, android.os.Process.myUid(), from, source, who, code, null, null, 0, false, false, out);
            if (out[0] != null) Hidden.set(record, "occludesParent", out[0], false); // the app stays visible behind it
        }
        if (how >= 0 && source == null) starting.execute(() -> Phone.ask("show", Bridge.instance));
        return how;
    }

    /** The activity leaves its intent to the next one that takes it. */
    private static boolean next(IBinder source, Intent wanted, Bundle options) {
        Object caller = Hidden.run(tasks, "forToken", source);
        if (caller == null) return false;
        ComponentName self = (ComponentName) Hidden.get(record, "component", caller);
        Intent intent = new Intent(wanted).setComponent(null);
        List<ResolveInfo> all = candidates(Hidden.self(), intent, intent.getType());
        for (int i = 0; i + 1 < all.size(); i++) {
            if (!name(all.get(i).activityInfo).equals(self)) continue;
            return start(Hidden.self(), intent.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT), intent.getType(), all.get(i + 1).activityInfo, source, null, -1, options) >= 0;
        }
        return false;
    }

    // Web pages that no app takes

    private static final ComponentName browser = new ComponentName("dev.apkbox.browser", "dev.apkbox.browser.Browser");

    static boolean isWeb(Intent intent) {
        Uri data = intent.getData();
        String scheme = data == null || data.getScheme() == null ? "" : data.getScheme().toLowerCase();
        return Intent.ACTION_VIEW.equals(intent.getAction()) && (scheme.equals("http") || scheme.equals("https"));
    }

    static boolean takesAnyPage(ResolveInfo info) { return (Boolean) Hidden.get(ResolveInfo.class, "handleAllWebDataURI", info); }

    /** The Mac's browser, for apps that look for one before they open a page. */
    static ResolveInfo browser() {
        ResolveInfo it = new ResolveInfo();
        it.activityInfo = new ActivityInfo();
        it.activityInfo.packageName = browser.getPackageName();
        it.activityInfo.name = browser.getClassName();
        it.activityInfo.exported = it.activityInfo.enabled = true;
        it.activityInfo.nonLocalizedLabel = "Browser";
        ApplicationInfo app = it.activityInfo.applicationInfo = new ApplicationInfo();
        app.packageName = browser.getPackageName();
        app.nonLocalizedLabel = "Browser";
        app.enabled = true;
        it.isDefault = true;
        Hidden.set(ResolveInfo.class, "handleAllWebDataURI", it, true);
        return it;
    }

    private static int browse(Intent intent) {
        if (!isWeb(intent)) return NOT_FOUND;
        starting.execute(() -> Phone.ask("browse", intent.getDataString()));
        return STARTED;
    }

    // The app that asked

    private static final Set<Request> open = ConcurrentHashMap.newKeySet();

    /** An activity of another app that this one started. The other app calls it when the activity has finished. */
    static final class Request extends Binder {
        static final int ANSWER = 1, FINISHED = 2;
        Apps.App app;
        Link link;
        Object record;      // the activity that gets the result, if one waits for it
        String who;
        int code;
        List<Grants.Grant> grants;
        java.util.function.BiConsumer<Integer, Intent> resultHandler;
        private boolean shown, finished;

        /** Shows the other app, unless its activity has already finished. */
        synchronized void show() { if (!finished) shown = Phone.ask("show", app.instance) != null; }

        @Override protected boolean onTransact(int what, Parcel data, Parcel reply, int flags) {
            int result = data.readInt();
            Intent intent = data.readTypedObject(Intent.CREATOR);
            Grants.taken(intent);
            boolean goesOn = data.dataAvail() >= 4 && data.readInt() == 1;
            synchronized (this) {
                finished |= what == FINISHED && !goesOn; // it may have started another one in its place
                reply.writeInt(shown ? 1 : 0);
            }
            if (what == FINISHED) finish(result, intent);
            else answer(result, intent);
            return true;
        }

        void finish(int result, Intent data) {
            open.remove(this);
            Grants.end(grants);
            answer(result, data);
        }

        void answer(int result, Intent data) {
            synchronized (tasks) {
                if (record == null || (Boolean) Hidden.run(record, "finishing")) return;
                if (resultHandler != null) {
                    java.util.function.BiConsumer<Integer, Intent> handler = resultHandler;
                    record = null;
                    Hidden.app().getMainExecutor().execute(() -> handler.accept(result, data));
                    return;
                }
                Object info = Hidden.make(Hidden.type("android.app.ResultInfo"), who, code, result, data, new Binder());
                @SuppressWarnings("unchecked") List<Object> results = (List<Object>) Hidden.get(Activities.record, "results", record);
                results.add(info);
                // An activity gets its results when it resumes. This one may not have paused; if so it does now, briefly.
                if (record == Hidden.run(tasks, "resumed") && Hidden.get(tasks.getClass(), "mPausing", tasks) == null) Hidden.run(tasks, "startPausing", record, false, "result from another app");
                record = null;
            }
        }
    }

    /** An app is gone, so the activities it had open for this one do not answer any more. */
    static void ended(Link link) {
        Apps.App shown = null;
        for (Request each : open) {
            if (each.link != link) continue;
            each.finish(CANCELED, null);
            if (each.shown) shown = each.app;
        }
        if (shown == null) return;
        String gone = shown.instance;
        returning.execute(() -> Phone.back(Bridge.instance, gone));
    }

    // The app that is asked

    /** Starts an activity of this app for another app, on the main thread: see stay(). */
    static void open(Link caller, Parcel data) { onMain(() -> launch(caller, data)); }

    private static void onMain(Runnable work) {
        CompletableFuture<Void> done = CompletableFuture.runAsync(work, Hidden.app().getMainExecutor());
        try {
            done.get(20, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            Link.<RuntimeException>sneak(e.getCause());
        } catch (InterruptedException | TimeoutException e) {
            throw new IllegalStateException(Hidden.self() + " is busy");
        }
    }

    /**
     * After its last activity, apksim ends the app as soon as the main thread has nothing to do. This takes that back
     * for an activity that comes in the meantime.
     */
    private static void stay() {
        MessageQueue queue = Looper.getMainLooper().getQueue();
        for (Object each : new ArrayList<>((List<?>) Hidden.get(MessageQueue.class, "mIdleHandlers", queue))) {
            if (Hidden.of(each, "com.droidsim.am.AppProcess")) queue.removeIdleHandler((MessageQueue.IdleHandler) each);
        }
    }

    private static void launch(Link caller, Parcel data) {
        String from = data.readString().equals(SHELL) ? SHELL : caller.peer, type = data.readString();
        ComponentName asking = data.readTypedObject(ComponentName.CREATOR);
        IBinder request = data.readStrongBinder();
        Intent intent = Intent.CREATOR.createFromParcel(data);
        Grants.taken(intent);
        ActivityInfo info = (ActivityInfo) Apps.component(Apps.ACTIVITY, intent.getComponent());
        if (info == null || !info.packageName.equals(Hidden.self())) throw new IllegalArgumentException("no activity " + intent.getComponent());
        if (!Apps.allowed(from, info)) throw new SecurityException(from + " may not start " + intent.getComponent());
        int task = data.dataAvail() >= 8 ? data.readInt() : 0;
        boolean quiet = data.dataAvail() >= 4 && data.readInt() == 1;
        boolean ownTask = task == 0 || (intent.getFlags() & (Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NEW_DOCUMENT)) != 0 || info.documentLaunchMode > ActivityInfo.DOCUMENT_LAUNCH_NONE
                && info.documentLaunchMode != ActivityInfo.DOCUMENT_LAUNCH_NEVER || info.launchMode == ActivityInfo.LAUNCH_SINGLE_INSTANCE_PER_TASK
                || asking == null && (info.launchMode == ActivityInfo.LAUNCH_SINGLE_TASK || info.launchMode == ActivityInfo.LAUNCH_SINGLE_INSTANCE);
        stay();
        synchronized (tasks) {
            Object[] out = (Object[]) Array.newInstance(record, 1);
            int how = Tasks.start(intent, new ActivityInfo(info), caller.uid, from, null, null, -1, null, caller.peer, task, !ownTask, quiet, out);
            if (how == DELIVERED) { // it was there already, and whoever started it hears about its end
                if (asking != null) tell(request, Request.ANSWER, CANCELED, null);
                if (Hidden.get(record, "resultTo", out[0]) != null) return;
                asking = null;
            }
            Hidden.set(record, "resultTo", out[0], stand(caller, asking, request));
            Hidden.set(record, "requestCode", out[0], 0);
        }
    }

    /**
     * Stands for the activity in the other app that waits for the result. apksim asks it who called, and adds the
     * result to its list, which here goes back over the link.
     */
    private static Object stand(Link caller, ComponentName asking, IBinder request) {
        ActivityInfo info = new ActivityInfo();
        info.packageName = asking == null ? caller.peer : asking.getPackageName();
        info.name = asking == null ? "its activity" : asking.getClassName();
        Object it = Hidden.make(record, 0, new Intent(), info, null, null, caller.uid, caller.peer);
        Hidden.set(record, "results", it, new ArrayList<Object>() {
            @Override public boolean add(Object result) {
                int code = (Integer) Hidden.get(result.getClass(), "mResultCode", result);
                Intent data = (Intent) Hidden.get(result.getClass(), "mData", result);
                returning.execute(() -> back(caller, request, code, data));
                return true;
            }
        });
        if (asking == null) {   // it does not wait for a result, so the activity must not see who called
            Hidden.set(record, "component", it, null);
            info.packageName = null;
        }
        return it;
    }

    private static void back(Link caller, IBinder request, int code, Intent data) {
        if (data != null) Grants.give(data, caller.peer);
        tell(request, Request.FINISHED, code, data);
    }

    /** What was opened for another app has ended, so that one is shown again; Home if it is gone. Results go first. */
    static void back(String caller) {
        returning.execute(() -> {
            Apps.App app = Apps.get(caller);
            if (app == null || Bridge.bus.to(caller) == null) Phone.ask("home", true);
            else Phone.back(app.instance, Bridge.instance);
        });
    }

    /** Returns whether this app was shown for the caller, so that the caller is to be shown again. */
    private static boolean tell(IBinder request, int what, int code, Intent data) {
        Parcel parcel = Parcel.obtain(), reply = Parcel.obtain();
        try {
            parcel.writeInt(code);
            parcel.writeTypedObject(data, 0);
            synchronized (tasks) { parcel.writeInt(Hidden.run(tasks, "topRunning") != null && !(Boolean) Hidden.get(tasks.getClass(), "mInBackground", tasks) ? 1 : 0); }
            request.transact(what, parcel, reply, 0);
            return reply.readInt() == 1;
        } catch (RemoteException e) {
            Log.i("apkbox-bridge", "the app that waited for a result is gone");
            return false;
        } finally {
            parcel.recycle();
            reply.recycle();
        }
    }

    /** The user opens this app, which so far ran without a screen. */
    static void main() {
        Object entry = Hidden.run(Hidden.type("com.droidsim.am.EntryActivity"), "resolve", Hidden.self(), null);
        Object process = Hidden.run(Hidden.type("com.droidsim.am.AppProcess"), "current");
        Object component = Hidden.get(entry.getClass(), "component", entry);
        if (component == null) throw new IllegalStateException(Hidden.self() + " has no activity to open");
        onMain(() -> {
            stay();
            if (Hidden.run(tasks, "topRunning") == null) Hidden.run(tasks, "startEntry", process, component, Hidden.get(entry.getClass(), "launchCategory", entry));
        });
    }
}
