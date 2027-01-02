package capdroid.engine;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.ActivityThread;
import android.app.IActivityClientController;
import android.app.IActivityTaskManager;
import android.app.IApplicationThread;
import android.app.ResultInfo;
import android.app.servertransaction.ActivityConfigurationChangeItem;
import android.app.servertransaction.ActivityRelaunchItem;
import android.app.servertransaction.ActivityResultItem;
import android.app.servertransaction.ClientTransaction;
import android.app.servertransaction.ClientTransactionItem;
import android.app.servertransaction.ConfigurationChangeItem;
import android.app.servertransaction.DestroyActivityItem;
import android.app.servertransaction.LaunchActivityItem;
import android.app.servertransaction.NewIntentItem;
import android.app.servertransaction.PauseActivityItem;
import android.app.servertransaction.ResumeActivityItem;
import android.app.servertransaction.StartActivityItem;
import android.app.servertransaction.StopActivityItem;
import android.app.servertransaction.TopResumedActivityChangeItem;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ConfigurationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PersistableBundle;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;
import android.util.MergedConfiguration;
import android.window.ActivityWindowInfo;
import android.window.SizeConfigurationBuckets;
import capdroid.engine.ActivityRecord.State;
import com.android.internal.content.ReferrerIntent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * The app's activities, in the order in which they lie on each other, and Android's rules for which of them runs: one
 * at a time is resumed, the one before it is paused first, and stops once the new one is there. The object is the lock
 * for all of this. CapDroid's bridge uses it by these names.
 */
class ActivityTasks {
    static final int START_SUCCESS = 0;
    private static final ActivityTasks one = new ActivityTasks();

    final List<ActivityRecord> mActivities = new ArrayList<>();
    /** Paused, and to be stopped once nobody sees them. */
    final List<ActivityRecord> mStopping = new ArrayList<>();
    ActivityRecord mResumed, mPausing;
    boolean mInBackground;
    int mNextTaskId = 1;
    /** What is opened first, if anything is. */
    boolean mLaunchOnBind;
    ComponentName mEntry;
    Intent entry;
    /** Activities get it when they start, and report to it. */
    IActivityClientController mClientController;
    final Service client, service;
    private final Map<ActivityRecord, SizeConfigurationBuckets> sizes = new WeakHashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private int idents = 1;

    static ActivityTasks get() {
        return one;
    }

    private ActivityTasks() {
        client = new Service(IActivityClientController.class)
                .on("activityIdle", a -> idle((IBinder) a[0]))
                .on("activityResumed", a -> null)
                .on("activityRefreshed", a -> null)
                .on("activityTopResumedStateLost", a -> null)
                .on("activityPaused", a -> paused((IBinder) a[0]))
                .on("activityStopped", a -> stopped((IBinder) a[0], (Bundle) a[1], (PersistableBundle) a[2]))
                .on("activityDestroyed", a -> destroyed((IBinder) a[0]))
                .on("activityRelaunched", a -> null)
                .on("activityLocalRelaunch", a -> null)
                .on("reportSizeConfigurations", a -> {
                    synchronized (this) {
                        sizes.put(forToken((IBinder) a[0]), (SizeConfigurationBuckets) a[1]);
                    }
                    return null;
                })
                .on("reportActivityFullyDrawn", a -> null)
                .on("setTaskDescription", a -> null)
                .on("setTaskDescriptionOneWay", a -> null)
                .on("overrideActivityTransition", a -> null)
                .on("clearOverrideActivityTransition", a -> null)
                .on("overridePendingTransition", a -> null)
                .on("finishActivity", a -> finish((IBinder) a[0], (Integer) a[1], (Intent) a[2], (Integer) a[3]))
                .on("finishActivityAffinity", a -> finishAll("finishAffinity"))
                .on("finishSubActivity", a -> finishSub((IBinder) a[0], (String) a[1], (Integer) a[2]))
                .on("releaseActivityInstance", a -> false)
                .on("onBackPressed", a -> back((IBinder) a[0], (android.app.IRequestFinishCallback) a[1]))
                .on("moveActivityTaskToBack", a -> moveActivityTaskToBack((IBinder) a[0], (Boolean) a[1]))
                .on("isTopOfTask", a -> topRunning() != null && topRunning().token == a[0])
                .on("willActivityBeVisible", a -> willBeVisible((IBinder) a[0]))
                .on("getDisplayId", a -> 0)
                .on("getTaskForActivity", a -> {
                    ActivityRecord r = forToken((IBinder) a[0]);
                    return r == null || (Boolean) a[1] && mActivities.indexOf(r) != 0 ? -1 : r.taskId;
                })
                .on("getTaskConfiguration", a -> new Configuration(DeviceConfiguration.global()))
                .on("getCallingActivity", a -> caller((IBinder) a[0]) == null ? null : caller((IBinder) a[0]).component)
                .on("getCallingPackage", a -> caller((IBinder) a[0]) == null ? null : caller((IBinder) a[0]).info.packageName)
                .on("getLaunchedFromUid", a -> forToken((IBinder) a[0]) == null ? -1 : forToken((IBinder) a[0]).launchedFromUid)
                .on("getLaunchedFromPackage", a -> forToken((IBinder) a[0]) == null ? null : forToken((IBinder) a[0]).launchedFromPackage)
                .on("getRequestedOrientation", a -> forToken((IBinder) a[0]) == null ? ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED : forToken((IBinder) a[0]).orientation)
                .on("setRequestedOrientation", a -> orient((IBinder) a[0], (Integer) a[1]))
                .on("convertToTranslucent", a -> seeThrough((IBinder) a[0], true))
                .on("convertFromTranslucent", a -> seeThrough((IBinder) a[0], false));
        mClientController = client.as();
        service = new Service(IActivityTaskManager.class)
                .on("getActivityClientController", a -> mClientController)
                .on("startActivity", a -> startActivity((IApplicationThread) a[0], (String) a[1], (Intent) a[3], (String) a[4], (IBinder) a[5], (String) a[6], (Integer) a[7], (Integer) a[8], (Bundle) a[10]))
                .on("startActivityAsUser", a -> startActivity((IApplicationThread) a[0], (String) a[1], (Intent) a[3], (String) a[4], (IBinder) a[5], (String) a[6], (Integer) a[7], (Integer) a[8], (Bundle) a[10]))
                .on("startActivities", a -> {
                    int how = START_SUCCESS;
                    Intent[] all = (Intent[]) a[3];
                    for (int i = 0; i < all.length && how >= 0; i++) {
                        how = startActivity(null, (String) a[1], all[i], a[4] == null ? null : ((String[]) a[4])[i], (IBinder) a[5], null, -1, 0, i == all.length - 1 ? (Bundle) a[6] : null);
                    }
                    return how;
                })
                .on("startActivityIntentSender", a -> PendingIntents.get().sendWithFlags((android.content.IIntentSender) a[1], 0, (Intent) a[3], (String) a[4], null,
                        (IBinder) a[5], (String) a[6], (Integer) a[7], (Integer) a[8], (Integer) a[9], (Bundle) a[10]))
                .on("getTasks", a -> new ArrayList<>())
                .on("getFocusedRootTaskInfo", a -> null)
                .on("getLockTaskModeState", a -> 0)
                .on("getLastResumedActivityUserId", a -> 0)
                .on("getDeviceConfigurationInfo", a -> {
                    ConfigurationInfo info = new ConfigurationInfo();
                    info.reqGlEsVersion = 0x00030000;
                    return info;
                });
    }

    // ---- the list ----------------------------------------------------------------------------------------------------------------

    synchronized List<ActivityRecord> activities() {
        return new ArrayList<>(mActivities);
    }

    ActivityRecord resumed() {
        return mResumed;
    }

    synchronized ActivityRecord topRunning() {
        for (int i = mActivities.size() - 1; i >= 0; i--) {
            if (!mActivities.get(i).mFinishing) {
                return mActivities.get(i);
            }
        }
        return null;
    }

    synchronized ActivityRecord forToken(IBinder token) {
        for (ActivityRecord r : mActivities) {
            if (r.token == token) {
                return r;
            }
        }
        return null;
    }

    private ActivityRecord caller(IBinder token) {
        ActivityRecord r = forToken(token);
        return r == null ? null : r.resultTo;
    }

    /** Whether one sees it: the app is on the screen, and nothing above it hides it. */
    private boolean visible(ActivityRecord r) {
        if (mInBackground || r.mFinishing) {
            return false;
        }
        for (int i = mActivities.size() - 1; i >= 0; i--) {
            ActivityRecord above = mActivities.get(i);
            if (above == r) {
                return true;
            }
            if (!above.mFinishing && above.occludesParent) {
                return false;
            }
        }
        return false;
    }

    private synchronized boolean willBeVisible(IBinder token) {
        ActivityRecord r = forToken(token);
        return r != null && visible(r);
    }

    ActivityRecord newRecord(Intent intent, ActivityInfo info, int uid, String from) {
        int apart = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NEW_DOCUMENT;
        boolean joins = !mActivities.isEmpty() && (intent.getFlags() & apart) == 0 && info.launchMode != ActivityInfo.LAUNCH_SINGLE_TASK
                && info.launchMode < ActivityInfo.LAUNCH_SINGLE_INSTANCE && info.documentLaunchMode != ActivityInfo.DOCUMENT_LAUNCH_ALWAYS;
        int task = joins ? mActivities.get(mActivities.size() - 1).taskId : mNextTaskId++;
        Configuration override = new Configuration();
        ActivityRecord r = new ActivityRecord(task, intent, info, new Configuration(DeviceConfiguration.global()), override, uid, from);
        synchronized (this) {
            mActivities.add(r);
        }
        return r;
    }

    // ---- telling the app ---------------------------------------------------------------------------------------------------------

    /** Sends an activity what happens to it, in one piece. */
    void schedule(ActivityRecord r, String why, ClientTransactionItem[] items) {
        scheduleProcess(why, items);
    }

    void scheduleProcess(String why, ClientTransactionItem[] items) {
        IApplicationThread thread = AppProcess.current().mThread;
        ClientTransaction all = new ClientTransaction(thread);
        for (ClientTransactionItem item : items) {
            all.addTransactionItem(item);
        }
        try {
            thread.scheduleTransaction(all);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    private void tell(ActivityRecord r, String why, ClientTransactionItem... items) {
        schedule(r, why, items);
    }

    // ---- which one runs ----------------------------------------------------------------------------------------------------------

    /** Lets the activity on top run, once the one before it has paused. */
    synchronized void resumeTop(String why, boolean left) {
        sweep();
        if (mPausing != null) {
            return;     // paused() comes back here
        }
        ActivityRecord top = topRunning();
        if (mInBackground) {
            if (mResumed != null) {
                startPausing(mResumed, left, why);
            }
            return;
        }
        if (mResumed != null && mResumed != top) {
            startPausing(mResumed, left, why);
            return;
        }
        if (top == null || top == mResumed) {
            return;
        }
        if (AppProcess.current().state() != AppProcess.BOUND) {
            return;     // onProcessBound() comes back here
        }
        DisplayController.get().fit(top);
        mResumed = top;
        mStopping.remove(top);
        boolean first = !top.launched;
        top.setState(State.RESUMED);
        if (first) {
            launch(top);
        } else {
            List<ClientTransactionItem> items = new ArrayList<>();
            ClientTransactionItem changed = configItemForResume(top);
            boolean anew = changed instanceof ActivityRelaunchItem;
            if (changed != null) {
                items.add(changed);
            }
            if (!anew && !top.results.isEmpty()) {
                items.add(new ActivityResultItem(top.token, new ArrayList<>(top.results)));
                top.results.clear();
            }
            if (!anew && !top.newIntents.isEmpty()) {
                items.add(new NewIntentItem(top.token, new ArrayList<>(top.newIntents), true));
                top.newIntents.clear();
            }
            items.add(new ResumeActivityItem(top.token, false, false));
            items.add(new TopResumedActivityChangeItem(top.token, true));
            tell(top, "resume " + why, items.toArray(new ClientTransactionItem[0]));
        }
        showBelow(top);
        // Should the app never be idle, for example because something moves all the time
        main.postDelayed(() -> idle(null), 1000);
    }

    /** What one sees through the activity on top starts too. */
    private void showBelow(ActivityRecord top) {
        for (int i = mActivities.indexOf(top) - 1; i >= 0 && !mActivities.get(i + 1).occludesParent; i--) {
            ActivityRecord r = mActivities.get(i);
            if (r.mFinishing || !r.is(State.STOPPED, State.STOPPING)) {
                continue;
            }
            r.setState(State.PAUSED);
            mStopping.add(r);
            tell(r, "restart-visible", new StartActivityItem(r.token, null));
        }
    }

    private void launch(ActivityRecord r) {
        r.occludesParent = r.occludesParent && !seeThrough(r.info);
        r.launched = true;
        r.reportedGlobal = new Configuration(DeviceConfiguration.global());
        r.reportedOverride = new Configuration(r.overrideConfig);
        List<ResultInfo> results = r.results.isEmpty() ? null : new ArrayList<>(r.results);
        List<ReferrerIntent> intents = r.newIntents.isEmpty() ? null : new ArrayList<>(r.newIntents);
        r.results.clear();
        r.newIntents.clear();
        Log.i("ActivityTaskManager", "resumed component=" + r.component.flattenToShortString());
        tell(r, "launch", new LaunchActivityItem(r.token, r.intent, idents++, r.info, r.reportedGlobal, r.reportedOverride, 0, r.launchedFromPackage, null,
                ActivityManager.PROCESS_STATE_TOP, r.mSavedState, r.mPersistentSavedState, results, intents, r.pendingSceneTransitionInfo, true, null, new Binder(),
                mClientController, new Binder(), false, null, new Binder(), window(), 0), new ResumeActivityItem(r.token, true, false), new TopResumedActivityChangeItem(r.token, true));
        r.pendingSceneTransitionInfo = null;
    }

    private static ActivityWindowInfo window() {
        ActivityWindowInfo window = new ActivityWindowInfo();
        window.set(false, DeviceConfiguration.screen(), DeviceConfiguration.screen());
        return window;
    }

    synchronized void startPausing(ActivityRecord r, boolean left, String why) {
        if (r == mResumed) {
            mResumed = null;
        }
        mPausing = r;
        r.setState(State.PAUSING);
        tell(r, "pause " + why, new TopResumedActivityChangeItem(r.token, false), new PauseActivityItem(r.token, r.mFinishing, left, false, false));
    }

    private synchronized Object paused(IBinder token) {
        ActivityRecord r = forToken(token);
        if (r == null) {
            return null;
        }
        if (mPausing == r) {
            mPausing = null;
        }
        if (r.is(State.PAUSING)) {
            r.setState(State.PAUSED);
            if (!mStopping.contains(r)) {
                mStopping.add(r);
            }
        }
        if (mInBackground) {
            stopHidden();
        } else {
            resumeTop("paused", false);
        }
        if (mResumed == null) {     // on a phone the home screen has to show first, and what has just begun gets done meanwhile
            main.postDelayed(() -> idle(null), 100);
        }
        return null;
    }

    /** The app has nothing more to do for now, so whatever is hidden can stop. */
    private synchronized Object idle(IBinder token) {
        ActivityRecord r = token == null ? null : forToken(token);
        if (r != null) {
            Log.i("ActivityTaskManager", "idle component=" + r.component.flattenToShortString());
        }
        stopHidden();
        return null;
    }

    private void stopHidden() {
        for (ActivityRecord r : List.copyOf(mStopping)) {
            if (r == mResumed || r == mPausing || !r.is(State.PAUSED, State.STARTED)) {
                if (r == mResumed) {
                    mStopping.remove(r);
                }
                continue;
            }
            if (r.mFinishing) {
                mStopping.remove(r);
                destroy(r, "finish");
            } else if (!visible(r)) {
                mStopping.remove(r);
                if (!mInBackground && ((r.intent.getFlags() & Intent.FLAG_ACTIVITY_NO_HISTORY) != 0 || (r.info.flags & ActivityInfo.FLAG_NO_HISTORY) != 0)) {
                    markFinishing(r, 0, null, "no-history");
                    mStopping.remove(r);
                    destroy(r, "no-history");
                    continue;
                }
                r.setState(State.STOPPING);
                tell(r, "stop", new StopActivityItem(r.token));
            }
        }
    }

    private synchronized Object stopped(IBinder token, Bundle state, PersistableBundle kept) {
        ActivityRecord r = forToken(token);
        if (r != null) {
            r.setSavedState(state, kept);
            if (r.is(State.STOPPING)) {
                r.setState(State.STOPPED);
            }
            sweep();
        }
        return null;
    }

    /** Ends the activities that finish and that have stopped already. */
    private void sweep() {
        for (ActivityRecord r : List.copyOf(mActivities)) {
            if (r.mFinishing && r.is(State.STOPPED)) {
                destroy(r, "finish");
            }
        }
    }

    private void destroy(ActivityRecord r, String why) {
        r.setState(State.DESTROYING);
        tell(r, "destroy " + why, new DestroyActivityItem(r.token, true));
    }

    private synchronized Object destroyed(IBinder token) {
        ActivityRecord r = forToken(token);
        if (r != null) {
            r.setState(State.DESTROYED);
            remove(r);
        }
        return null;
    }

    private void remove(ActivityRecord r) {
        mActivities.remove(r);
        mStopping.remove(r);
        if (mResumed == r) {
            mResumed = null;
        }
        if (mPausing == r) {
            mPausing = null;
        }
        if (mActivities.isEmpty()) {
            AppProcess.endWhenIdle();
        }
    }

    // ---- ending ------------------------------------------------------------------------------------------------------------------

    /** Says that an activity ends, and hands on its result. What follows from that is up to resumeTop(). */
    synchronized void markFinishing(ActivityRecord r, int code, Intent data, String why) {
        if (r.mFinishing) {
            return;
        }
        r.mFinishing = true;
        if (r.resultTo != null && !r.resultTo.mFinishing) {
            r.resultTo.results.add(new ResultInfo(r.resultWho, r.requestCode, code, data, new Binder()));
        }
        r.resultTo = null;
        if (!r.launched) {
            r.setState(State.DESTROYED);
            remove(r);
        } else if (r.is(State.STOPPED) || mInBackground && r.is(State.PAUSED)) {    // paused: it is the small picture
            destroy(r, why);
        } else if (r.is(State.PAUSED, State.STARTED) && !mStopping.contains(r)) {
            mStopping.add(r);
        }
    }

    private synchronized Object finish(IBinder token, int code, Intent data, int how) {
        ActivityRecord r = forToken(token);
        if (r == null) {
            return true;
        }
        if (how == android.app.Activity.FINISH_TASK_WITH_ACTIVITY || how == android.app.Activity.FINISH_TASK_WITH_ROOT_ACTIVITY && mActivities.indexOf(r) == 0) {
            for (ActivityRecord each : activities()) {
                if (each != r) {
                    markFinishing(each, 0, null, "finish-task");
                }
            }
        }
        markFinishing(r, code, data, "app-request");
        resumeTop("finish", false);
        return true;
    }

    synchronized Object finishAll(String why) {
        List<ActivityRecord> all = activities();
        for (int i = all.size() - 1; i >= 0; i--) {
            markFinishing(all.get(i), 0, null, why);
        }
        resumeTop(why, false);
        return true;
    }

    private synchronized Object finishSub(IBinder token, String who, int code) {
        ActivityRecord to = forToken(token);
        for (ActivityRecord r : activities()) {
            if (to != null && r.resultTo == to && r.requestCode == code && java.util.Objects.equals(r.resultWho, who)) {
                markFinishing(r, 0, null, "request-sub");
            }
        }
        resumeTop("request-sub", false);
        return null;
    }

    private Object back(IBinder token, android.app.IRequestFinishCallback callback) throws RemoteException {
        ActivityRecord r = forToken(token);
        if (r != null && mActivities.indexOf(r) == 0 && Intent.ACTION_MAIN.equals(r.intent.getAction())) {
            moveActivityTaskToBack(token, true);
        } else if (callback != null) {
            callback.requestFinish();
        }
        return null;
    }

    /** The app leaves the screen but keeps running. */
    synchronized boolean moveActivityTaskToBack(IBinder token, boolean notRoot) {
        ActivityRecord r = forToken(token);
        if (r == null || !notRoot && mActivities.indexOf(r) != 0) {
            return false;
        }
        mInBackground = true;
        if (mResumed != null) {
            startPausing(mResumed, true, "background");
        } else if (mPausing == null) {
            stopHidden();
        }
        return true;
    }

    synchronized void bringBack() {
        if (mInBackground) {
            mInBackground = false;
            resumeTop("front", false);
        }
    }

    // ---- starting ----------------------------------------------------------------------------------------------------------------

    /** The app's process is set up: the first activity can come. */
    synchronized void onProcessBound(AppProcess process) {
        if (mLaunchOnBind && topRunning() == null) {
            startEntry(process, mEntry, entry == null || entry.getCategories() == null ? null : entry.getCategories().iterator().next());
        } else {
            resumeTop("bound", false);
        }
    }

    synchronized void startEntry(AppProcess process, ComponentName component, String category) {
        Intent intent = entry != null && component.equals(mEntry) ? new Intent(entry) : new Intent(Intent.ACTION_MAIN).addCategory(category == null ? Intent.CATEGORY_LAUNCHER : category);
        intent.setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int how = startActivity(null, "com.android.shell", intent, intent.getType(), null, null, -1, 0, null);
        if (how < 0) {
            System.err.println("capdroid: cannot start " + intent + " (" + how + ")");
            System.exit(2);
        }
    }

    static ActivityOptions.SceneTransitionInfo extractSceneTransitionInfo(Bundle options) {
        return options == null ? null : ActivityOptions.fromBundle(options).getSceneTransitionInfo();
    }

    void scheduleNewSceneTransitionInfo(IBinder token, ActivityOptions.SceneTransitionInfo info) {
        try {
            AppProcess.current().mThread.scheduleOnNewSceneTransitionInfo(token, info);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    void logStart(ActivityRecord r, int uid, String where) {
        Log.i("ActivityTaskManager", "START u0 {" + r.intent.toShortString(false, true, true, false) + "} from uid " + uid + " (" + where + ")");
    }

    /** It gets the intent when it resumes. If it runs, it pauses for that, as on Android. */
    synchronized void deliverNewIntent(ActivityRecord r, ReferrerIntent intent) {
        r.newIntents.add(intent);
        if (r == mResumed && mPausing == null) {
            startPausing(r, false, "new-intent");
        }
    }

    /** Which activity it is, and in place of what it comes. CapDroid's bridge has all of Android's rules for tasks; this is for the engine alone. */
    synchronized int startActivity(IApplicationThread thread, String from, Intent wanted, String type, IBinder source, String who, int code, int flags0, Bundle options) {
        List<InstalledPackages.Match> found = InstalledPackages.current().find("activity", wanted, type, wanted.getComponent() == null ? PackageManager.MATCH_DEFAULT_ONLY : 0);
        if (found.isEmpty()) {
            return wanted.getComponent() != null ? ActivityManager.START_CLASS_NOT_FOUND : ActivityManager.START_INTENT_NOT_RESOLVED;
        }
        ActivityInfo info = (ActivityInfo) found.get(0).info();
        if (!info.packageName.equals(AppRunner.app)) {
            Main.tell("start " + info.packageName + "/" + info.name + " " + wanted.toUri(Intent.URI_INTENT_SCHEME));
            return START_SUCCESS;
        }
        Intent intent = new Intent(wanted).setComponent(new ComponentName(info.packageName, info.name));
        ActivityRecord by = forToken(source), top = topRunning(), same = null;
        for (ActivityRecord r : mActivities) {
            if (!r.mFinishing && r.info.name.equals(info.name)) {
                same = r;
            }
        }
        int flags = intent.getFlags();
        boolean single = info.launchMode == ActivityInfo.LAUNCH_SINGLE_TASK || info.launchMode == ActivityInfo.LAUNCH_SINGLE_INSTANCE;
        boolean onTop = info.launchMode == ActivityInfo.LAUNCH_SINGLE_TOP || (flags & Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0;
        boolean clear = (flags & Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0, all = (flags & Intent.FLAG_ACTIVITY_CLEAR_TASK) != 0;
        boolean again = !all && same != null && (single || clear && onTop || same == top && onTop);
        List<ActivityRecord> old = new ArrayList<>();
        if (all) {
            old.addAll(mActivities);
        } else if (same != null && (again || clear)) {
            old.addAll(mActivities.subList(mActivities.indexOf(same) + (again ? 1 : 0), mActivities.size()));
        }
        mInBackground = false;
        if (again) {
            deliverNewIntent(same, new ReferrerIntent(intent, from));
        } else {
            ActivityRecord next = newRecord(intent, info, Process.myUid(), from);
            next.pendingSceneTransitionInfo = extractSceneTransitionInfo(options);
            if (by != null && code >= 0) {
                next.resultTo = by;
                next.resultWho = who;
                next.requestCode = code;
            }
            logStart(next, next.launchedFromUid, "task " + next.taskId);
        }
        for (ActivityRecord r : old) {
            markFinishing(r, 0, null, "clear");
        }
        resumeTop("startActivity", (flags & Intent.FLAG_ACTIVITY_NO_USER_ACTION) == 0);
        return again ? ActivityManager.START_DELIVERED_TO_TOP : START_SUCCESS;
    }

    private static boolean seeThrough(ActivityInfo info) {
        android.app.Application app = ActivityThread.currentApplication();
        if (app == null) {
            return false;
        }
        android.content.res.Resources.Theme theme = app.getResources().newTheme();
        theme.applyStyle(info.getThemeResource(), true);
        android.content.res.TypedArray style = theme.obtainStyledAttributes(com.android.internal.R.styleable.Window);
        boolean is = ActivityInfo.isTranslucentOrFloating(style);
        style.recycle();
        return is;
    }

    private synchronized Object seeThrough(IBinder token, boolean on) {
        ActivityRecord r = forToken(token);
        if (r == null || r.occludesParent != on) {
            return false;
        }
        r.occludesParent = !on;
        if (r == mResumed) {
            showBelow(r);
            stopHidden();
        }
        return true;
    }

    // ---- the configuration -------------------------------------------------------------------------------------------------------

    /** What an activity has to know before it runs again: its new configuration, or that it starts anew with that. */
    synchronized ClientTransactionItem configItemForResume(ActivityRecord r) {
        Configuration now = DeviceConfiguration.global(), override = r.overrideConfig;
        Configuration before = new Configuration(r.reportedGlobal), after = new Configuration(now);
        if (r.reportedOverride != null) {
            before.updateFrom(r.reportedOverride);
        }
        after.updateFrom(override);
        int changes = before.diff(after);
        if (changes == 0) {
            return null;
        }
        r.reportedGlobal = new Configuration(now);
        r.reportedOverride = new Configuration(override);
        int matter = SizeConfigurationBuckets.filterDiff(changes, before, after, sizes.get(r)) & ~ActivityInfo.CONFIG_WINDOW_CONFIGURATION;
        if ((matter & ~r.info.getRealConfigChanged()) != 0) {
            List<ResultInfo> results = r.results.isEmpty() ? null : new ArrayList<>(r.results);
            List<ReferrerIntent> intents = r.newIntents.isEmpty() ? null : new ArrayList<>(r.newIntents);
            r.results.clear();
            r.newIntents.clear();
            r.configSeq = 0;
            return new ActivityRelaunchItem(r.token, results, intents, matter, new MergedConfiguration(r.reportedGlobal, r.reportedOverride), false, window(), 0);
        }
        Configuration sent = new Configuration(override);
        sent.seq = r.configSeq + 1;
        return new ActivityConfigurationChangeItem(r.token, sent, window(), 0);
    }

    /** The screen or the user's choices have changed: first the app hears of it, and then every activity that one sees. */
    synchronized void configure(Configuration next, String why) {
        AppProcess process = AppProcess.current();
        if (process == null || process.state() != AppProcess.BOUND) {
            return;
        }
        scheduleProcess("configuration " + why, new ClientTransactionItem[] {new ConfigurationChangeItem(new Configuration(next), 0)});
        // CapDroid's own sheets lie on the app as if they were not there: what is under one learns of the change when it is back
        boolean sheet = mResumed != null && mResumed.info.name.equals(android.app.Activity.class.getName());
        for (ActivityRecord r : activities()) {
            if (!r.launched || r.mFinishing || r != mResumed && (sheet || !(r.is(State.PAUSED, State.STARTED) && visible(r)))) {
                continue;
            }
            ClientTransactionItem item = configItemForResume(r);
            if (item == null) {
                continue;
            }
            if (item instanceof ActivityRelaunchItem) {
                tell(r, "relaunch " + why, item, r == mResumed ? new ResumeActivityItem(r.token, false, false) : new PauseActivityItem(r.token));
            } else {
                tell(r, "configuration " + why, item);
            }
        }
    }

    private synchronized Object orient(IBinder token, int orientation) {
        ActivityRecord r = forToken(token);
        if (r != null) {
            r.orientation = orientation;
            if (r == mResumed) {
                DisplayController.get().fit(r);
            }
        }
        return null;
    }

    synchronized String describe() {
        StringBuilder s = new StringBuilder("ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)\n");
        for (int i = mActivities.size() - 1; i >= 0; i--) {
            s.append("    * Hist #").append(i).append(": ").append(mActivities.get(i)).append(" state=").append(mActivities.get(i).state()).append('\n');
        }
        if (mResumed != null) {
            s.append("  topResumedActivity=").append(mResumed).append('\n');
        }
        return s.toString();
    }
}
