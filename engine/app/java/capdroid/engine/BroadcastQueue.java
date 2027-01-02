package capdroid.engine;

import android.app.ActivityManager;
import android.app.IApplicationThread;
import android.content.Context;
import android.content.IIntentReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.res.CompatibilityInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Broadcasts to the app: receivers that it registered get one all at once, those in its manifest and ordered ones one after the other. */
class BroadcastQueue {
    /** A receiver that the app has registered. */
    static class Registration {
        final int id;
        final IIntentReceiver receiver;
        final IntentFilter filter;
        final String requiredPermission;
        final boolean exported, exportedExplicit;

        Registration(int id, IIntentReceiver receiver, IntentFilter filter, String permission, int flags) {
            this.id = id;
            this.receiver = receiver;
            this.filter = filter;
            requiredPermission = permission;
            exportedExplicit = (flags & (Context.RECEIVER_EXPORTED | Context.RECEIVER_NOT_EXPORTED)) != 0;
            exported = (flags & Context.RECEIVER_NOT_EXPORTED) == 0;
        }
    }

    /** One receiver of a broadcast: registered, or from the manifest. */
    static class Target {
        final Registration registration;
        final ActivityInfo info;
        final int priority;

        Target(Registration registration, ActivityInfo info, int priority) {
            this.registration = registration;
            this.info = info;
            this.priority = priority;
        }
    }

    /** A broadcast on its way. */
    static class Record {
        final int seq, uid;
        final Intent intent;
        final String type, from;
        final boolean sticky, ordered;
        final IIntentReceiver last;
        final List<Target> serial = new ArrayList<>();
        int code, next;
        String data;
        Bundle extras;
        boolean aborted;

        Record(int seq, Intent intent, String type, int uid, String from, boolean sticky, boolean ordered, IIntentReceiver last, int code, String data, Bundle extras) {
            this.seq = seq;
            this.intent = intent;
            this.type = type;
            this.uid = uid;
            this.from = from;
            this.sticky = sticky;
            this.ordered = ordered;
            this.last = last;
            this.code = code;
            this.data = data;
            this.extras = extras;
        }
    }

    private static final int EXCLUDE_BACKGROUND = Intent.FLAG_RECEIVER_EXCLUDE_BACKGROUND, INCLUDE_BACKGROUND = Intent.FLAG_RECEIVER_INCLUDE_BACKGROUND;
    private static final long LIMIT = 10_000;
    private static final BroadcastQueue one = new BroadcastQueue();

    final Map<Integer, Registration> mRegistered = new LinkedHashMap<>();
    final ArrayDeque<Record> mSerialQueue = new ArrayDeque<>();
    Record mActive;
    int mNextSeq = 1;
    private int nextId = 1;
    private final Map<String, Intent> sticky = new HashMap<>();
    private final Handler timer = DisplayController.get().mHandler;

    static BroadcastQueue get() {
        return one;
    }

    private static IApplicationThread thread() {
        return AppProcess.current().mThread;
    }

    // ---- registering -------------------------------------------------------------------------------------------------------------

    Intent register(IIntentReceiver receiver, IntentFilter filter, String permission, int flags) throws RemoteException {
        List<Intent> known = new ArrayList<>();
        synchronized (this) {
            for (Intent i : sticky.values()) {
                if (filter.match(i.getAction(), i.getType(), i.getScheme(), i.getData(), i.getCategories(), "capdroid") >= 0) {
                    known.add(new Intent(i));
                }
            }
            if (receiver != null) {
                mRegistered.put(nextId, new Registration(nextId++, receiver, filter, permission, flags));
            }
        }
        for (Intent i : receiver == null ? new ArrayList<Intent>() : known) {
            thread().scheduleRegisteredReceiver(receiver, i, 0, null, null, false, true, true, 0, state(), Process.SYSTEM_UID, "android");
        }
        return known.isEmpty() ? null : known.get(0);
    }

    synchronized void unregister(IIntentReceiver receiver) {
        mRegistered.values().removeIf(r -> r.receiver.asBinder() == receiver.asBinder());
    }

    synchronized void putSticky(Intent intent) {
        sticky.put(intent.getAction(), new Intent(intent));
    }

    synchronized Intent sticky(String action) {
        return sticky.get(action);
    }

    synchronized void removeSticky(Intent intent) {
        sticky.remove(intent.getAction());
    }

    // ---- sending -----------------------------------------------------------------------------------------------------------------

    int broadcast(Intent intent, String type, IIntentReceiver last, int code, String data, Bundle extras, boolean ordered, boolean stay, boolean system) {
        return broadcast(intent, type, last, code, data, extras, ordered, stay, system, null);
    }

    int broadcast(Intent wanted, String type, IIntentReceiver last, int code, String data, Bundle extras, boolean ordered, boolean stay, boolean system, String[] permissions) {
        Intent intent = new Intent(wanted);
        if ((intent.getFlags() & Intent.FLAG_EXCLUDE_STOPPED_PACKAGES) == 0 && (intent.getFlags() & Intent.FLAG_INCLUDE_STOPPED_PACKAGES) == 0) {
            intent.addFlags(Intent.FLAG_EXCLUDE_STOPPED_PACKAGES);
        }
        if (stay) {
            putSticky(intent);
        }
        String app = AppRunner.app, only = intent.getComponent() != null ? intent.getComponent().getPackageName() : intent.getPackage();
        int uid = system ? Process.SYSTEM_UID : Process.myUid();
        String from = system ? "android" : app;
        boolean own = only == null || only.equals(app);
        for (String p : permissions == null ? new String[0] : permissions) {
            own &= InstalledPackages.current().check(app, p) == 0;
        }
        List<Target> registered = new ArrayList<>(), all = new ArrayList<>();
        synchronized (this) {
            for (Registration r : own && intent.getComponent() == null ? mRegistered.values() : List.<Registration>of()) {
                if (r.filter.match(intent.getAction(), type != null ? type : intent.getType(), intent.getScheme(), intent.getData(), intent.getCategories(), "capdroid") >= 0) {
                    registered.add(new Target(r, null, r.filter.getPriority()));
                }
            }
        }
        if (own && (intent.getFlags() & Intent.FLAG_RECEIVER_REGISTERED_ONLY) == 0) {
            Intent query = intent.getComponent() == null ? new Intent(intent).setPackage(app) : intent;
            for (InstalledPackages.Match m : InstalledPackages.current().find("receiver", query, type, 0)) {
                boolean modern = m.info().applicationInfo.targetSdkVersion >= 26;
                if ((intent.getFlags() & EXCLUDE_BACKGROUND) != 0 || only == null && modern && (intent.getFlags() & INCLUDE_BACKGROUND) == 0) {
                    Log.w("BroadcastQueue", "Background execution not allowed: receiving " + intent + " to " + m.info().getComponentName().flattenToShortString());
                    continue;
                }
                all.add(new Target(null, (ActivityInfo) m.info(), m.filter() == null ? 0 : m.filter().getPriority()));
            }
        }
        if (ordered) {
            all.addAll(0, registered);
            all.sort((x, y) -> Integer.compare(y.priority, x.priority));
        } else {
            for (Target t : registered) {
                deliver(t.registration.receiver, new Intent(intent), code, data, extras, false, stay, true, uid, from);
            }
        }
        synchronized (this) {
            if (!all.isEmpty() || last != null) {
                Record r = new Record(mNextSeq++, intent, type, uid, from, stay, ordered, last, code, data, extras);
                r.serial.addAll(all);
                mSerialQueue.add(r);
                if (mActive == null) {
                    processNext();
                }
            }
        }
        return ActivityManager.BROADCAST_SUCCESS;
    }

    /** What Android itself says. */
    void broadcastFromSystem(Intent intent, boolean stay) {
        broadcast(intent, null, null, 0, null, null, false, stay, true, null);
    }

    void sendBootBroadcasts(String app) {
        for (String action : new String[] {Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED}) {
            broadcastFromSystem(new Intent(action).setPackage(app).addFlags(INCLUDE_BACKGROUND | Intent.FLAG_RECEIVER_FOREGROUND), false);
        }
    }

    private static int state() {
        return ActivityTasks.get().mInBackground ? ActivityManager.PROCESS_STATE_RECEIVER : ActivityManager.PROCESS_STATE_TOP;
    }

    private static void deliver(IIntentReceiver to, Intent intent, int code, String data, Bundle extras, boolean ordered, boolean sticky, boolean sure, int uid, String from) {
        try {
            thread().scheduleRegisteredReceiver(to, intent, code, data, extras, ordered, sticky, sure, 0, state(), uid, from);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    // ---- one after the other -----------------------------------------------------------------------------------------------------

    /** The app's process is there. A broadcast that came a moment before may be with its receiver already, which is not done by this. */
    synchronized void begin() {
        if (mActive == null) {
            processNext();
        }
    }

    /** Goes on with the broadcast in hand, or takes the next one. */
    synchronized void processNext() {
        if (AppProcess.current() == null) {
            return;     // the app's process comes back here once it is there
        }
        while (true) {
            if (mActive == null) {
                mActive = mSerialQueue.poll();
                if (mActive == null) {
                    return;
                }
            }
            Record r = mActive;
            if (r.next < r.serial.size() && !(r.aborted && r.ordered && (r.intent.getFlags() & Intent.FLAG_RECEIVER_NO_ABORT) == 0)) {
                Target t = r.serial.get(r.next++);
                int at = r.next;
                timer.postDelayed(() -> late(r, at), LIMIT);
                try {
                    if (t.registration != null) {
                        deliver(t.registration.receiver, new Intent(r.intent), r.code, r.data, r.extras, r.ordered, r.sticky, false, r.uid, r.from);
                    } else {
                        Intent own = new Intent(r.intent).setComponent(t.info.getComponentName());
                        thread().scheduleReceiver(own, t.info, CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO, r.code, r.data, r.extras, r.ordered, false, 0, state(), r.uid, r.from);
                    }
                } catch (RemoteException e) {
                    throw e.rethrowFromSystemServer();
                }
                return;
            }
            mActive = null;
            if (r.last != null) {
                deliver(r.last, new Intent(r.intent), r.code, r.data, r.extras, false, false, true, r.uid, r.from);
            }
        }
    }

    private synchronized void late(Record r, int at) {
        if (mActive == r && r.next == at) {
            Log.w("BroadcastQueue", "a receiver of " + r.intent + " takes too long");
            processNext();
        }
    }

    /** A receiver has done its work and says what the next one gets. */
    synchronized void finish(int code, String data, Bundle extras, boolean abort) {
        if (mActive != null) {
            if (mActive.ordered) {
                mActive.code = code;
                mActive.data = data;
                mActive.extras = extras;
                mActive.aborted = abort;
            }
            processNext();
        }
    }
}
