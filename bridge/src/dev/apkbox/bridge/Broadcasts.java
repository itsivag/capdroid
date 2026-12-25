package dev.apkbox.bridge;

import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PermissionInfo;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;

/**
 * Broadcasts between apps. The sender finds the receivers: those in manifests from the list of apps, those that running
 * apps registered by asking them. Each app delivers to its own receivers through apksim's queue. A broadcast that goes
 * to one receiver after the other goes from app to app in the order of their priorities, with the result so far.
 */
final class Broadcasts {
    private static final Object queue = Hidden.run(Hidden.type("com.droidsim.am.BroadcastQueue"), "get");
    private static final Class<?> record = Hidden.type("com.droidsim.am.BroadcastQueue$Record"), target = Hidden.type("com.droidsim.am.BroadcastQueue$Target"),
            registration = Hidden.type("com.droidsim.am.BroadcastQueue$Registration");
    private static final int EXCLUDE_BACKGROUND = 0x00800000, INCLUDE_BACKGROUND = 0x01000000; // hidden in Intent
    private static final long TIMEOUT = 15; // a little more than apksim gives a receiver
    private static final ExecutorService sending = Executors.newSingleThreadExecutor(Broadcasts::thread), ordered = Executors.newCachedThreadPool(Broadcasts::thread);

    private static Thread thread(Runnable work) {
        Thread thread = new Thread(work, "apkbox-broadcast");
        thread.setDaemon(true);
        return thread;
    }

    static boolean active() { return Hidden.get(queue.getClass(), "mActive", queue) != null; }

    /** One receiver somewhere: registered ones have a number in their app, others a class. */
    private static final class Receiver {
        String app, name;
        int id, priority;
    }

    // Sending

    private static String named(Intent intent) { return intent.getComponent() != null ? intent.getComponent().getPackageName() : intent.getPackage(); }

    static boolean leaves(Intent intent) {
        String named = named(intent);
        return !Hidden.self().equals(named) && (named == null || Apps.get(named) != null) && !Apps.others().isEmpty();
    }

    /** Throws if an app may not send this, not even to itself. */
    static void check(Intent intent) {
        if (guarded(intent.getAction())) throw new SecurityException("Permission Denial: not allowed to send broadcast " + intent.getAction() + " from " + Hidden.self());
    }

    /** As ActivityManager.broadcastIntent. */
    static void send(Intent wanted, String type, Object last, int code, String data, Bundle extras, String[] permissions, boolean inOrder, boolean sticky) {
        if (wanted.hasFileDescriptors()) throw new IllegalArgumentException("File descriptors passed in Intent");
        Intent intent = new Intent(wanted);
        check(intent);
        String named = named(intent);
        if (inOrder) {
            ordered.execute(() -> inOrder(intent, type, last, code, data, extras, permissions));
            if (sticky) apksim(intent, type, null, true);
            return;
        }
        if (named == null) apksim(intent, type, permissions, sticky);
        for (Apps.App app : Apps.others().values()) {
            if (named != null && !named.equals(app.name)) continue;
            List<Receiver> found = manifest(app.name, intent, type, permissions);
            Grants.give(intent, app.name);
            sending.execute(() -> {
                if (found.isEmpty() && Bridge.bus.to(app.name) == null) return; // it is not running, and nothing in its manifest takes this
                try {
                    Phone.ask(app, Desk.BROADCAST, parcel -> {
                        write(parcel, intent, type, permissions);
                        parcel.writeInt(found.size());
                        for (Receiver each : found) parcel.writeString(each.name);
                    }, reply -> null);
                } catch (RemoteException e) {
                    Bridge.log("a broadcast did not reach " + app.name, e);
                }
            });
        }
    }

    /** In this app, as before. */
    private static void apksim(Intent intent, String type, String[] permissions, boolean sticky) {
        for (String each : permissions == null ? new String[0] : permissions) {
            if (Apps.holds(Hidden.self(), each)) continue;
            Log.w("apkbox-bridge", "Permission Denial: receiving " + intent + " in " + Hidden.self() + " requires " + each);
            return;
        }
        Hidden.run(queue, "broadcast", intent, type, null, 0, null, null, false, sticky, false);
    }

    /** Something Android itself says, to the receivers that this app has registered. */
    static void system(String action) { system(new Intent(action).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)); }

    static void system(Intent intent) {
        Hidden.run(queue, "broadcast", intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND), null, null, 0, null, null, false, false, false);
    }

    /** The receivers in an app's manifest that get this, by the rules for the app that sends and the one that receives. */
    private static List<Receiver> manifest(String app, Intent intent, String type, String[] permissions) {
        List<Receiver> out = new ArrayList<>();
        if ((intent.getFlags() & Intent.FLAG_RECEIVER_REGISTERED_ONLY) != 0) return out;
        Intent query = new Intent(intent);
        if (query.getComponent() == null) query.setPackage(app);
        for (ResolveInfo each : Apps.query(true, Apps.RECEIVER, query, type, Apps.MATCH)) {
            ActivityInfo info = each.activityInfo;
            String no = null;
            if ((intent.getFlags() & Intent.FLAG_INCLUDE_STOPPED_PACKAGES) == 0 && Apps.stopped(app)) no = "is stopped";
            else if (!app.equals(Hidden.self()) && !info.exported) no = "is not exported";
            else if (!app.equals(Hidden.self()) && info.permission != null && !Apps.holds(Hidden.self(), info.permission)) no = "requires " + info.permission + " of the sender";
            else if (named(intent) == null && background(intent, permissions, info)) no = "may not run in the background for it";
            for (String wanted : permissions == null ? new String[0] : permissions) if (!Apps.holds(app, wanted)) no = "does not have " + wanted;
            if (no != null) {
                Log.w("apkbox-bridge", "broadcast " + intent.getAction() + ": " + app + "/" + info.name + " " + no);
                continue;
            }
            Receiver it = new Receiver();
            it.app = app;
            it.name = info.name;
            it.priority = each.priority;
            out.add(it);
        }
        return out;
    }

    /** Android 8 does not start apps for broadcasts that name no app, except old apps and those with a signature permission. */
    private static boolean background(Intent intent, String[] permissions, ActivityInfo info) {
        if ((intent.getFlags() & EXCLUDE_BACKGROUND) != 0) return true;
        if ((intent.getFlags() & INCLUDE_BACKGROUND) != 0 || info.applicationInfo.targetSdkVersion < Build.VERSION_CODES.O) return false;
        for (String each : permissions == null ? new String[0] : permissions) if (signature(each)) return false;
        return true;
    }

    private static boolean signature(String permission) {
        PermissionInfo info = Apps.definition(permission);
        return info != null && info.getProtection() == PermissionInfo.PROTECTION_SIGNATURE;
    }

    private static Collection<?> system;

    /** Whether only Android itself may send this, such as BOOT_COMPLETED. */
    private static synchronized boolean guarded(String action) {
        if (action == null || !action.startsWith("android.") && !action.startsWith("com.android.")) return false; // reading Android's own list takes a moment
        if (system == null) {
            Object path = Hidden.run(Hidden.type("com.droidsim.SystemAssets"), "frameworkApkPath");
            system = (Collection<?>) Hidden.run(Hidden.run(Hidden.type("com.droidsim.pm.ApkInstaller"), "parseFull", new java.io.File((String) path)), "getProtectedBroadcasts");
        }
        return system.contains(action);
    }

    // One after the other

    /** As `am broadcast` does it. Returns what the receivers left as the result. */
    static Result fromShell(Intent intent, String[] permissions) {
        if (guarded(intent.getAction())) throw new SecurityException("Permission Denial: not allowed to send broadcast " + intent.getAction() + " from pid=" + android.os.Process.myPid() + ", uid=" + android.os.Process.SHELL_UID);
        return inOrder(intent, null, null, 0, null, null, permissions);
    }

    private static Result inOrder(Intent intent, String type, Object last, int code, String data, Bundle extras, String[] permissions) {
        List<Receiver> all = new ArrayList<>();
        String named = named(intent), self = Hidden.self();
        if (named == null || named.equals(self)) {
            all.addAll(registered(self, self, intent, type, permissions));
            all.addAll(manifest(self, intent, type, permissions));
        }
        for (Apps.App app : Apps.others().values()) {
            if (named != null && !named.equals(app.name)) continue;
            Grants.give(intent, app.name);
            Link link = Bridge.bus.to(app.name);
            try {
                if (link != null) all.addAll(Hooks.ask(link, Desk.RECEIVERS, parcel -> write(parcel, intent, type, permissions), reply -> {
                    List<Receiver> theirs = new ArrayList<>();
                    for (int n = reply.readInt(); n > 0; n--) {
                        Receiver it = new Receiver();
                        it.app = app.name;
                        it.id = reply.readInt();
                        it.priority = reply.readInt();
                        theirs.add(it);
                    }
                    return theirs;
                }));
            } catch (RemoteException e) {
                Bridge.log("cannot ask " + app.name + " for its receivers", e);
            }
            all.addAll(manifest(app.name, intent, type, permissions));
        }
        all.sort((a, b) -> Integer.compare(b.priority, a.priority));    // keeps the order of equal ones: registered first
        Result result = new Result();
        result.code = code;
        result.data = data;
        result.extras = extras;
        for (Receiver each : all) {
            try {
                if (each.app.equals(self)) {
                    deliver(self, Bridge.bus.uid(), intent, type, each.id, each.name, result);
                } else {
                    result = Phone.ask(Apps.get(each.app), Desk.DELIVER, parcel(intent, type, each, result), Result::new);
                }
            } catch (RemoteException | RuntimeException e) {
                Bridge.log("broadcast " + intent.getAction() + " did not reach " + each.app, e);
            }
            if (result.aborted && (intent.getFlags() & Intent.FLAG_RECEIVER_NO_ABORT) == 0) break;
        }
        if (last != null) Hidden.run(thread(), "scheduleRegisteredReceiver", last, new Intent(intent), result.code, result.data, result.extras, false, false, true, 0, 2, Bridge.bus.uid(), self);
        return result;
    }

    private static Hooks.Fill parcel(Intent intent, String type, Receiver to, Result so) {
        return parcel -> {
            write(parcel, intent, type, null);
            parcel.writeInt(to.id);
            parcel.writeString(to.name);
            so.write(parcel);
        };
    }

    private static Object thread() { return Hidden.run(Hidden.process(), "getApplicationThread"); }

    static final class Result {
        int code;
        String data;
        Bundle extras;
        boolean aborted;
        Result() {}
        Result(Parcel in) {
            code = in.readInt();
            data = in.readString();
            extras = in.readBundle(Hidden.app() == null ? null : Hidden.app().getClassLoader());
            aborted = in.readInt() == 1;
        }
        void write(Parcel out) {
            out.writeInt(code);
            out.writeString(data);
            out.writeBundle(extras);
            out.writeInt(aborted ? 1 : 0);
        }
    }

    private static void write(Parcel parcel, Intent intent, String type, String[] permissions) {
        intent.writeToParcel(parcel, 0);
        parcel.writeString(type);
        parcel.writeStringArray(permissions);
    }

    // Receiving

    /** This app's registered receivers for a broadcast of another app. */
    private static List<Receiver> registered(String from, String self, Intent intent, String type, String[] permissions) {
        List<Receiver> out = new ArrayList<>();
        if (intent.getComponent() != null || permissions != null && !Arrays.stream(permissions).allMatch(each -> Apps.holds(self, each))) return out;
        synchronized (queue) {
            for (Object each : ((Map<?, ?>) Hidden.get(queue.getClass(), "mRegistered", queue)).values()) {
                IntentFilter filter = (IntentFilter) Hidden.get(registration, "filter", each);
                String type2 = type != null ? type : intent.getType(), permission = (String) Hidden.get(registration, "requiredPermission", each);
                if (filter.match(intent.getAction(), type2, intent.getScheme(), intent.getData(), intent.getCategories(), "apkbox") < 0) continue;
                if (!from.equals(self)) {
                    // From Android 14 on, an app has to say whether other apps reach a receiver.
                    boolean said = (Boolean) Hidden.get(registration, "exportedExplicit", each), exported = (Boolean) Hidden.get(registration, "exported", each);
                    if (!exported || !said && Hidden.info().targetSdkVersion >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) continue;
                    if (permission != null && !Apps.holds(from, permission)) continue;
                }
                Receiver it = new Receiver();
                it.app = self;
                it.id = (Integer) Hidden.get(registration, "id", each);
                it.priority = filter.getPriority();
                out.add(it);
            }
        }
        return out;
    }

    /** Which of this app's registered receivers take a broadcast. */
    static void receivers(Link caller, Parcel data, Parcel reply) {
        List<Receiver> found = registered(caller.peer, Hidden.self(), Intent.CREATOR.createFromParcel(data), data.readString(), data.createStringArray());
        reply.writeInt(found.size());
        for (Receiver each : found) {
            reply.writeInt(each.id);
            reply.writeInt(each.priority);
        }
    }

    /** A broadcast to all receivers of this app at once; the sender chose those in the manifest, and they are checked here. */
    static void receive(Link caller, Parcel data) {
        Intent intent = Intent.CREATOR.createFromParcel(data);
        String type = data.readString();
        for (Receiver each : registered(caller.peer, Hidden.self(), intent, type, data.createStringArray())) enqueue(caller.peer, caller.uid, intent, type, each.id, null, new Result(), false, null);
        for (int n = data.readInt(); n > 0; n--) enqueue(caller.peer, caller.uid, intent, type, 0, data.readString(), new Result(), false, null);
    }

    static void deliver(Link caller, Parcel data, Parcel reply) {
        Intent intent = Intent.CREATOR.createFromParcel(data);
        String type = data.readString();
        data.createStringArray();
        int id = data.readInt();
        String name = data.readString();
        Result result = new Result(data);
        if (name != null || registered(caller.peer, Hidden.self(), intent, type, null).stream().anyMatch(each -> each.id == id)) deliver(caller.peer, caller.uid, intent, type, id, name, result);
        result.write(reply);
    }

    /** Gives a broadcast to one receiver of this app and waits until it has finished. */
    private static void deliver(String from, int uid, Intent intent, String type, int id, String name, Result result) {
        SynchronousQueue<Boolean> done = new SynchronousQueue<>();
        Object[] sent = new Object[1];
        Object last = Hooks.front("android.content.IIntentReceiver", (method, args) -> { // intent, code, data, extras, …
            result.code = (Integer) args[1];
            result.data = (String) args[2];
            result.extras = (Bundle) args[3];
            done.offer((Boolean) Hidden.get(record, "aborted", sent[0]), 1, TimeUnit.SECONDS);
            return null;
        });
        sent[0] = enqueue(from, uid, intent, type, id, name, result, true, last);
        if (sent[0] == null) return;
        try {
            Boolean aborted = done.poll(TIMEOUT, TimeUnit.SECONDS);
            if (aborted == null) Log.w("apkbox-bridge", "a receiver of " + intent.getAction() + " did not finish in time");
            result.aborted = aborted != null && aborted;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Puts a broadcast for one receiver in apksim's queue. The receiver sees who sent it. */
    private static Object enqueue(String from, int uid, Intent intent, String type, int id, String name, Result result, boolean inOrder, Object last) {
        Object to = null;
        synchronized (queue) {
            if (name != null) {
                ActivityInfo info = (ActivityInfo) Apps.component(Apps.RECEIVER, new ComponentName(Hidden.self(), name));
                if (info != null && Apps.allowed(from, info)) to = Hidden.make(target, null, info, 0);
            } else {
                for (Object each : ((Map<?, ?>) Hidden.get(queue.getClass(), "mRegistered", queue)).values()) if ((Integer) Hidden.get(registration, "id", each) == id) to = Hidden.make(target, each, null, 0);
            }
            if (to == null) return null;
            int number = (Integer) Hidden.get(queue.getClass(), "mNextSeq", queue);
            Hidden.set(queue.getClass(), "mNextSeq", queue, number + 1);
            Object it = Hidden.make(record, number, new Intent(intent).addFlags(Intent.FLAG_RECEIVER_FOREGROUND), type, uid, from, false, inOrder, last, result.code, result.data, result.extras);
            @SuppressWarnings("unchecked") List<Object> serial = (List<Object>) Hidden.get(record, "serial", it);
            serial.add(to);
            @SuppressWarnings("unchecked") Collection<Object> waiting = (Collection<Object>) Hidden.get(queue.getClass(), "mSerialQueue", queue);
            waiting.add(it);
            if (!active()) Hidden.run(queue, "processNext");
            return it;
        }
    }
}
