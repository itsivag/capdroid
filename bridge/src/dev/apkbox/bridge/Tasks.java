package dev.apkbox.bridge;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Android's tasks. apksim has one list of activities, the oldest first, and resumes the last one. Here that list is made
 * of tasks that lie on each other, each a run of activities, the one in front last. Which task an activity goes to, and
 * what happens to the others in it, follows Android's ActivityStarter.
 *
 * An activity that another app started without a task of its own belongs to that app's task. Here it is a guest: when the
 * last one of them ends, the other app is shown, and this app's own activities stay stopped.
 */
final class Tasks {
    private static final int STARTED = 0, DELIVERED = 3, CONFLICT = -93;
    private static final int NEW = Intent.FLAG_ACTIVITY_NEW_TASK, MULTIPLE = Intent.FLAG_ACTIVITY_MULTIPLE_TASK, DOCUMENT = Intent.FLAG_ACTIVITY_NEW_DOCUMENT;
    private static final int TOP = ActivityInfo.LAUNCH_SINGLE_TOP, TASK = ActivityInfo.LAUNCH_SINGLE_TASK, ONE = ActivityInfo.LAUNCH_SINGLE_INSTANCE,
            PER_TASK = ActivityInfo.LAUNCH_SINGLE_INSTANCE_PER_TASK;
    private static final String HOME = "";
    private static final int MARK = 0x6b736174;
    static final Object NOTHING = new Object();
    private static final Object tasks = Activities.tasks;
    private static final Class<?> type = tasks.getClass(), record = Hidden.type("com.droidsim.am.ActivityRecord");

    /** The activity that this thread started last in this app, if it did. */
    static final ThreadLocal<IBinder> started = new ThreadLocal<>();

    private static Task several;     // where the first ones of several went

    static final class Task {
        int id;
        boolean guest;          // of a task that began in another app
        String affinity;
        ComponentName real;     // the activity that it began with
        Intent intent;
        boolean excluded;       // from Recents
        String over;            // what is below it: HOME, another app's package, or null for this app's next task
        long active = System.currentTimeMillis();
        ActivityManager.TaskDescription look;
    }

    private static final Map<Object, Task> of = Collections.synchronizedMap(new WeakHashMap<>());

    @SuppressWarnings("unchecked") private static List<Object> all() { return (List<Object>) Hidden.get(type, "mActivities", tasks); }
    private static Object get(Object it, String field) { return Hidden.get(record, field, it); }
    private static ActivityInfo info(Object it) { return (ActivityInfo) get(it, "info"); }
    private static boolean finishing(Object it) { return (Boolean) get(it, "mFinishing"); }
    private static Object find(Object token) { return token == null ? null : Hidden.run(tasks, "forToken", token); }
    private static boolean away() { return (Boolean) Hidden.get(type, "mInBackground", tasks); }
    private static void mark(Object it, String why) { Hidden.run(tasks, "markFinishing", it, 0, null, why); }
    private static void resume(String why, boolean left) { Hidden.run(tasks, "resumeTop", why, left); }
    private static String affinity(ActivityInfo info) { return info.taskAffinity == null || info.taskAffinity.isEmpty() ? null : info.taskAffinity; }

    /** The activity itself, also for an alias. */
    private static ComponentName real(ActivityInfo info) { return new ComponentName(info.packageName, info.targetActivity != null ? info.targetActivity : info.name); }

    private static int nextId() {
        int id = (Integer) Hidden.get(type, "mNextTaskId", tasks);
        Hidden.set(type, "mNextTaskId", tasks, id + 1);
        return id;
    }

    /** Before the first activity: no two apps give a task the same number. */
    static void begin() {
        if (Bridge.bus != null) Hidden.set(type, "mNextTaskId", tasks, (Bridge.bus.uidOf(Hidden.self()) - 20000) * 1000 + 1);
    }

    private static Task make(Intent intent, ActivityInfo info, int id) {
        Task it = new Task();
        it.id = id;
        it.affinity = affinity(info);
        it.real = real(info);
        it.intent = intent;
        it.excluded = (intent.getFlags() & Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS) != 0 || (info.flags & ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS) != 0;
        return it;
    }

    private static void put(Object activity, Task task) {
        of.put(activity, task);
        Hidden.set(record, "taskId", activity, task.id);
    }

    /** The task of an activity. One that apksim made by itself, such as the first, joins the one below it. */
    static Task task(Object activity) {
        Task known = of.get(activity);
        if (known != null) return known;
        int at = all().indexOf(activity);
        Task it = at > 0 ? task(all().get(at - 1)) : make((Intent) get(activity, "intent"), info(activity), (Integer) get(activity, "taskId"));
        put(activity, it);
        return it;
    }

    /** The activities of a task that are not finishing, the oldest first. */
    private static List<Object> in(Task task) {
        List<Object> found = new ArrayList<>();
        for (Object each : all()) if (!finishing(each) && task(each) == task) found.add(each);
        return found;
    }

    private static Object top(Task task) {
        List<Object> found = in(task);
        return found.isEmpty() ? null : found.get(found.size() - 1);
    }

    /** The tasks with activities, the one in front first. */
    private static List<Task> list() {
        Set<Task> found = new LinkedHashSet<>();
        List<Object> all = all();
        for (int i = all.size() - 1; i >= 0; i--) if (!finishing(all.get(i))) found.add(task(all.get(i)));
        return new ArrayList<>(found);
    }

    private static Task front() {
        List<Task> all = list();
        return all.isEmpty() ? null : all.get(0);
    }

    private static void move(Task task, boolean front) {
        List<Object> all = all(), mine = new ArrayList<>();
        for (Object each : new ArrayList<>(all)) if (task(each) == task) mine.add(each);
        all.removeAll(mine);
        all.addAll(front ? all.size() : 0, mine);
        if (front) task.active = System.currentTimeMillis();
    }

    static boolean guest(Object activity) { return task(activity).guest; }

    /** Whether it is the first one of its task. */
    static boolean isRoot(Object activity) {
        if (activity == null) return false;
        Task task = task(activity);
        List<Object> mine = in(task);
        return !task.guest && !mine.isEmpty() && mine.get(0) == activity;
    }

    // Starting

    private static boolean document(Intent intent) { return (intent.getFlags() & DOCUMENT) != 0; }

    /** As RootWindowContainer.findTask: one that began with this activity, or else one with its affinity. */
    private static Task find(Intent intent, ActivityInfo info) {
        Task same = null;
        boolean document = document(intent);
        for (Task each : list()) {
            if (each.guest || info(top(each)).launchMode == ONE) continue;
            boolean theirs = document(each.intent);
            if (each.real.equals(real(info)) && Objects.equals(document ? intent.getData() : null, theirs ? each.intent.getData() : null)) return each;
            if (same == null && !document && !theirs && each.affinity != null && each.affinity.equals(affinity(info))) same = each;
        }
        return same;
    }

    private static Object last(List<Object> in, ComponentName real) {
        for (int i = in.size() - 1; i >= 0; i--) if (real(info(in.get(i))).equals(real)) return in.get(i);
        return null;
    }

    /**
     * Starts an activity of this app. For another app, `caller` is its package and `theirs` the number of its task, and
     * `guest` says that the activity belongs there. With `more`, others follow at once: only the last one is created,
     * the others when the user comes back to them. out[0] is the activity that got the intent.
     */
    static int start(Intent intent, ActivityInfo info, int uid, String from, IBinder source, String who, int code, Bundle options,
                     String caller, int theirs, boolean guest, boolean more, Object[] out) {
        synchronized (tasks) {
            boolean wasAway = away();
            Object by = find(source), answers = by != null && code >= 0 && !finishing(by) ? by : null;
            int mode = info.launchMode, flags = intent.getFlags();
            if (by != null && (flags & Intent.FLAG_ACTIVITY_FORWARD_RESULT) != 0) {
                if (code >= 0) return CONFLICT;
                answers = get(by, "resultTo");
                who = (String) get(by, "resultWho");
                code = (Integer) get(by, "requestCode");
                Hidden.set(record, "resultTo", by, null);
            }
            if ((flags & DOCUMENT) != 0 && (mode == TASK || mode == ONE) || info.documentLaunchMode == ActivityInfo.DOCUMENT_LAUNCH_NEVER) flags &= ~(DOCUMENT | MULTIPLE);
            else if (info.documentLaunchMode != ActivityInfo.DOCUMENT_LAUNCH_NONE) flags |= DOCUMENT;
            if (mode == PER_TASK) flags |= NEW;
            if (answers != null && (flags & NEW) != 0) { // no results between tasks
                result(answers, who, code);
                answers = null;
            }
            if ((flags & DOCUMENT) != 0 && answers == null) flags |= NEW;
            if (!guest && (by == null || info(by).launchMode == ONE || mode == TASK || mode == ONE)) flags |= NEW;
            if ((flags & NEW) != 0 && info.documentLaunchMode == ActivityInfo.DOCUMENT_LAUNCH_ALWAYS) flags |= MULTIPLE;
            intent.setFlags(flags);

            Task before = front(), reuse = null, target;
            if (guest) {
                target = null;
                for (Task each : list()) if ((!wasAway || each == several) && each.guest && each.id == theirs) target = each;
            } else {
                if (answers == null && ((flags & NEW) != 0 && (flags & MULTIPLE) == 0 || mode == TASK || mode == ONE)) {
                    if (mode == ONE) {
                        Object one = last(all(), real(info));
                        reuse = one == null || finishing(one) ? null : task(one);
                    } else reuse = find(intent, info);
                    if (reuse != null && mode == PER_TASK && !reuse.real.equals(real(info))) reuse = null;
                }
                target = reuse != null ? reuse : answers == null && (flags & NEW) != 0 || by == null ? null : task(by);
            }

            List<Object> old = target == null ? new ArrayList<>() : in(target);
            boolean adds = true;
            Object gets = null;
            if (target != null) {
                Object top = old.get(old.size() - 1), there = last(old, real(info));
                boolean reset = reuse != null && (flags & Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED) != 0;
                boolean single = mode == TASK || mode == ONE || mode == PER_TASK, existing = (flags & (DOCUMENT | MULTIPLE)) == DOCUMENT;
                if ((flags & NEW) != 0 && (flags & Intent.FLAG_ACTIVITY_CLEAR_TASK) != 0) {
                    target.intent = intent; // the others go once the new one is there, so that the list is never empty
                    target.real = real(info);
                } else if ((flags & Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0 || single || existing) {
                    if (there != null) {
                        for (int i = old.size() - 1; old.get(i) != there; i--) mark(old.get(i), "clear-top");
                        if (info(there).launchMode != ActivityInfo.LAUNCH_MULTIPLE || (flags & Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0 || existing) gets = there;
                    }
                    old.clear();
                    if (there != null && gets == null) old.add(there);
                } else {
                    old.clear();
                    if (reuse == null && (flags & Intent.FLAG_ACTIVITY_REORDER_TO_FRONT) != 0 && there != null) {
                        if (there != top) {
                            all().remove(there);
                            all().add(all().indexOf(top) + 1, there);
                        }
                        gets = there;
                    } else if (reuse != null && real(info).equals(target.real)) {
                        boolean onTop = ((flags & Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0 || mode == TOP) && there == top;
                        if (onTop) gets = top;
                        else adds = !intent.filterEquals(target.intent);
                    } else adds = !reset;
                }
                if (gets != null) adds = false;
                if (gets != null && gets == in(target).get(0)) target.intent = intent;
            } else target = guest ? guest(intent, info, theirs, caller) : make(intent, info, nextId());
            several = more ? target : null;
            boolean moved = target != before;
            if (moved && !in(target).isEmpty()) move(target, true);
            // At the front already, whatever the task.
            if (adds && !moved && answers == null && old.isEmpty() && ((flags & Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0 || mode == TOP || mode == TASK)
                    && top(target) != null && real(info(top(target))).equals(real(info))) {
                gets = top(target);
                adds = false;
            }

            if (!guest) {
                if ((flags & Intent.FLAG_ACTIVITY_TASK_ON_HOME) != 0) target.over = HOME;
                else if (caller != null && !(before != null && !wasAway && (before.guest && before.id == theirs || !moved))) target.over = caller;
                else if (wasAway && by == null) target.over = HOME;
                else if (moved) target.over = null;
            }
            if (!more) Hidden.set(type, "mInBackground", tasks, false);
            Object scene = Hidden.run(type, "extractSceneTransitionInfo", options);
            if (adds) {
                Object it = Hidden.run(tasks, "newRecord", intent, info, uid, from);
                put(it, target);
                Hidden.set(record, "pendingSceneTransitionInfo", it, scene);
                Hidden.set(record, "resultTo", it, answers);
                Hidden.set(record, "resultWho", it, who);
                Hidden.set(record, "requestCode", it, answers == null ? -1 : code);
                for (int i = old.size() - 1; i >= 0; i--) mark(old.get(i), "clear-task");
                Hidden.run(tasks, "logStart", it, uid, "task " + target.id);
                gets = it;
            } else if (gets != null) {
                if (answers != null) result(answers, who, code);
                Hidden.run(tasks, "deliverNewIntent", gets, Hidden.make(Hidden.type("com.android.internal.content.ReferrerIntent"), intent, from));
                if (scene != null) Hidden.run(tasks, "scheduleNewSceneTransitionInfo", get(gets, "token"), scene);
            }
            if (!more) resume(adds ? "startActivity" : "new-intent", (flags & Intent.FLAG_ACTIVITY_NO_USER_ACTION) == 0);
            if (gets == null) gets = top(target);
            if (out != null) out[0] = gets;
            started.set((IBinder) get(gets, "token"));
            return adds ? STARTED : DELIVERED;
        }
    }

    private static Task guest(Intent intent, ActivityInfo info, int id, String caller) {
        Task it = make(intent, info, id);
        it.guest = true;
        it.over = caller;
        return it;
    }

    /** An activity that will not get the result it waits for. */
    @SuppressWarnings("unchecked") private static void result(Object to, String who, int code) {
        ((List<Object>) get(to, "results")).add(Hidden.make(Hidden.type("android.app.ResultInfo"), who, code, 0, null, new Binder()));
    }

    // Ending

    private static boolean finish(IBinder token, int code, Intent data, int how) {
        Task was;
        synchronized (tasks) {
            Object it = find(token);
            if (it == null) return true;
            was = front();
            Task task = task(it);
            boolean whole = how == 2 || how == 1 && isRoot(it);
            List<Object> others = in(task);
            Hidden.run(tasks, "markFinishing", it, code, data, "app-request");
            for (int i = others.size() - 1; whole && i >= 0; i--) if (others.get(i) != it) mark(others.get(i), "finish-task");
        }
        next(was, "finish(app-request)");
        return true;
    }

    private static boolean finishAffinity(IBinder token) {
        Task was;
        synchronized (tasks) {
            Object it = find(token);
            if (it == null) return false;
            was = front();
            List<Object> mine = in(task(it));
            for (int i = mine.indexOf(it); i >= 0 && Objects.equals(info(mine.get(i)).taskAffinity, info(it).taskAffinity); i--) mark(mine.get(i), "finish-affinity");
        }
        next(was, "finishAffinity");
        return true;
    }

    private static void remove(Task task) {
        Task was;
        synchronized (tasks) {
            was = front();
            List<Object> mine = in(task);
            for (int i = mine.size() - 1; i >= 0; i--) mark(mine.get(i), "finish-task");
        }
        next(was, "finishAndRemoveTask");
    }

    /** Shows what is below the task that was in front, if that has ended: another task, Home, or the app that opened it. */
    private static void next(Task was, String why) {
        boolean ended, leaves;
        synchronized (tasks) {
            ended = was != null && !away() && in(was).isEmpty();
            leaves = ended && was.over != null && front() != null && Life.shown();
            if (!leaves) resume(why, false);
        }
        Runnable back = ended && was.over != null && !was.over.equals(HOME) ? () -> Activities.back(was.over) : null;
        if (leaves) Life.goBack(back);
        else if (back != null) back.run();
    }

    /** The task goes behind all others. */
    static void toBack(Object activity) {
        Task task = task(activity);
        synchronized (tasks) {
            boolean front = task == front();
            if (!front || task.over == null && list().size() > 1) {
                move(task, false); // behind Home too, which is what the others lie on now
                List<Task> all = list();
                if (all.size() > 1 && all.get(all.size() - 2).over == null) all.get(all.size() - 2).over = HOME;
                resume("task to back", false);
                return;
            }
        }
        Life.goBack(task.guest || task.over == null || task.over.equals(HOME) ? null : () -> Activities.back(task.over));
    }

    // From the phone

    /** The user went Home, so that is below whatever they come back to. */
    static void left() {
        synchronized (tasks) { for (Task each : list()) if (!each.guest) each.over = HOME; }
    }

    /** The task that the user wants to see, or for 0 the one that the app's icon opens. Returns whether that changes anything. */
    static boolean choose(int id) {
        synchronized (tasks) {
            Task wanted = null, was = front();
            if (id != 0) {
                for (Task each : list()) if (each.id == id && !each.guest) wanted = each;
            } else {
                Intent first = Hidden.app().getPackageManager().getLaunchIntentForPackage(Hidden.self());
                ActivityInfo info = first == null ? null : (ActivityInfo) Apps.component(Apps.ACTIVITY, first.getComponent());
                if (info == null) return false;
                wanted = find(first, info);
                if (wanted == null) {
                    start(first.addFlags(NEW | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED), new ActivityInfo(info), 2000, Activities.SHELL, null, null, -1, null, null, 0, false, true, null);
                    wanted = front();
                }
            }
            if (wanted == null) return false;
            wanted.over = HOME;
            if (wanted == was) return false;
            move(wanted, true);
            return true;
        }
    }

    // What the app asks

    /** What an activity asks about its task, or NOTHING if that is not about tasks. */
    static Object hear(Method method, Object[] args) {
        switch (method.getName()) {
            case "finishActivity": return finish((IBinder) args[0], (Integer) args[1], (Intent) args[2], (Integer) args[3]);
            case "finishActivityAffinity": return finishAffinity((IBinder) args[0]);
            case "isTopOfTask": synchronized (tasks) { Object it = find(args[0]); return it != null && top(task(it)) == it; }
            case "getTaskForActivity": synchronized (tasks) {
                Object it = find(args[0]);
                return it == null || (Boolean) args[1] && !isRoot(it) ? -1 : task(it).id;
            }
            case "setTaskDescription":
            case "setTaskDescriptionOneWay": synchronized (tasks) {
                Object it = find(args[0]);
                if (it != null) task(it).look = (ActivityManager.TaskDescription) args[1];
                return NOTHING;
            }
            default: return NOTHING;
        }
    }

    /** The same for the activity task manager. An app sees its own tasks only. */
    static Object ask(Method method, Object[] args) {
        switch (method.getName()) {
            case "getAppTasks": synchronized (tasks) {
                List<IBinder> found = new ArrayList<>();
                for (Task each : list()) if (!each.guest) found.add(handle(each));
                return found;
            }
            case "getTasks": synchronized (tasks) {
                List<Object> found = new ArrayList<>();
                for (Task each : list()) if (!each.guest && found.size() < (Integer) args[0]) found.add(describe(each, new ActivityManager.RunningTaskInfo()));
                return found;
            }
            case "getRecentTasks": synchronized (tasks) {
                List<Object> found = new ArrayList<>();
                for (Task each : list()) if (!each.guest && !each.excluded && found.size() < (Integer) args[0]) found.add(describe(each, new ActivityManager.RecentTaskInfo()));
                return Hidden.make(Hidden.type("android.content.pm.ParceledListSlice"), found);
            }
            case "moveTaskToFront": // caller, package, task, flags, options
                synchronized (tasks) { for (Task each : list()) if (each.id == (Integer) args[2] && !each.guest) toFront(each); }
                return null;
            default: return NOTHING;
        }
    }

    private static void toFront(Task task) {
        synchronized (tasks) {
            if (away() || task == front() || in(task).isEmpty()) return; // not from the background, since Android 10
            move(task, true);
            task.over = null;
            resume("task to front", true);
        }
    }

    /** ActivityManager.AppTask's other end. */
    private static IBinder handle(Task task) {
        String name = "android.app.IAppTask";
        Binder binder = new Binder();
        binder.attachInterface((IInterface) Hooks.front(name, (method, args) -> {
            switch (method.getName()) {
                case "asBinder": return binder;
                case "finishAndRemoveTask": remove(task); return null;
                case "moveToFront": toFront(task); return null;
                case "setExcludeFromRecents": task.excluded = (Boolean) args[0]; return null;
                case "getTaskInfo": synchronized (tasks) {
                    if (in(task).isEmpty()) throw new IllegalArgumentException("Unable to find task ID " + task.id);
                    return describe(task, new ActivityManager.RecentTaskInfo());
                }
                case "startActivity": { // thread, package, feature, intent, type, options
                    Object top;
                    synchronized (tasks) { top = top(task); }
                    if (top == null) throw new IllegalArgumentException("Unable to find task ID " + task.id);
                    toFront(task);
                    return Activities.start(Hidden.self(), (Intent) args[3], (String) args[4], (IBinder) get(top, "token"), null, -1, (Bundle) args[5]);
                }
                default: throw new UnsupportedOperationException(method.getName());
            }
        }), name);
        return binder;
    }

    private static Object describe(Task task, Object info) {
        Class<?> common = Hidden.type("android.app.TaskInfo");
        List<Object> mine = in(task);
        Object top = mine.get(mine.size() - 1);
        boolean shows = !away() && task == front();
        Object[] values = {"taskId", task.id, "baseIntent", new Intent(task.intent), "baseActivity", get(mine.get(0), "component"), "topActivity", get(top, "component"),
                "realActivity", task.real, "origActivity", task.intent.getComponent(), "numActivities", mine.size(), "isRunning", true, "isVisible", shows, "isFocused", shows,
                "lastActiveTime", task.active, "topActivityInfo", info(top), "taskDescription", task.look == null ? new ActivityManager.TaskDescription() : task.look, "displayId", 0};
        for (int i = 0; i < values.length; i += 2) Hidden.set(common, (String) values[i], info, values[i + 1]);
        Hidden.set(info.getClass(), "id", info, task.id);
        if (info instanceof ActivityManager.RecentTaskInfo) Hidden.set(info.getClass(), "persistentId", info, task.id);
        return info;
    }

    // Kept with the activities while the process is gone: see Life

    static void write(Parcel to, List<Object> activities) {
        to.writeInt(MARK);
        for (Object each : activities) {
            Task it = task(each);
            to.writeInt(it.id);
            to.writeString(it.affinity);
            to.writeTypedObject(it.real, 0);
            to.writeTypedObject(it.intent.cloneFilter().setFlags(it.intent.getFlags()), 0);
            to.writeInt(it.excluded ? 1 : 0);
        }
    }

    /** A file from before there were tasks has one of them. */
    static void read(Parcel from, List<Object> activities) {
        if (from.dataAvail() < 4 || from.readInt() != MARK) return;
        Task last = null;
        for (Object each : activities) {
            Task it = new Task();
            it.id = from.readInt();
            it.affinity = from.readString();
            it.real = from.readTypedObject(ComponentName.CREATOR);
            it.intent = from.readTypedObject(Intent.CREATOR);
            it.excluded = from.readInt() == 1;
            it.over = HOME;
            put(each, last = last != null && last.id == it.id ? last : it);
            Hidden.set(type, "mNextTaskId", tasks, Math.max((Integer) Hidden.get(type, "mNextTaskId", tasks), it.id + 1));
        }
    }
}
