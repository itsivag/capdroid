package dev.apkbox.bridge;

import android.app.ActivityManager;
import android.app.ActivityManager.RunningAppProcessInfo;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.util.Log;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Alarms with a pending intent. apksim delivers those only within this app, and drops one that another app made. This
 * gives each a listener, which apksim asks first, and sends the pending intent as every other one: see Pending. An alarm
 * that names a time on the clock also moves when the clock is set.
 */
final class Alarms {
    private static final Class<?> type = Hidden.type("com.droidsim.am.AlarmScheduler"), alarm = Hidden.type("com.droidsim.am.AlarmScheduler$Alarm");
    private static final Object all = Hidden.run(type, "get");
    private static final int CANCELED = -96;
    private static final ExecutorService sending = Executors.newSingleThreadExecutor(work -> { // another app may take its time
        Thread thread = new Thread(work, "apkbox-alarm");
        thread.setDaemon(true);
        return thread;
    });

    static void install() {
        IBinder known = (IBinder) Hidden.run(Hidden.type("android.os.ServiceManager"), "getService", "alarm");
        Object own = Hidden.call(Hidden.type("android.app.IAlarmManager$Stub"), "asInterface", null, new Class<?>[] {IBinder.class}, known);
        Hooks.service("alarm", "android.app.IAlarmManager", (method, args) -> {
            if (!method.getName().equals("set")) return null;
            synchronized (all) { // so that it cannot go off before it has its listener
                Hidden.invoke(method, own, args);
                adopt();
            }
            return Bars.DONE;
        });
    }

    private static List<?> list() { return (List<?>) Hidden.get(type, "mAlarms", all); }
    private static long time(Object of, String field) { return (Long) Hidden.get(alarm, field, of); }

    /** Takes over the alarms that are new, or that Later has brought back. */
    static void adopt() {
        synchronized (all) {
            for (Object each : list()) if (Hidden.get(alarm, "operation", each) != null && Hidden.get(alarm, "listener", each) == null) adopt(each);
        }
    }

    private static void adopt(Object it) {
        PendingIntent operation = (PendingIntent) Hidden.get(alarm, "operation", it);
        IBinder binder = new Binder();
        long[] due = {time(it, "whenElapsed")};
        Hidden.set(alarm, "listener", it, Hooks.front("android.app.IAlarmListener", (method, args) -> {
            if (method.getName().equals("asBinder")) return binder;
            long next = time(it, "whenElapsed"), every = time(it, "repeatInterval"); // of a repeating one, this is the next time already
            int count = every > 0 ? (int) Math.max(1, (next - due[0]) / every) : 1;
            due[0] = next;
            sending.execute(() -> send(it, operation, count));
            return null;
        }));
    }

    private static void send(Object it, PendingIntent operation, int count) {
        try {
            if (operation.isActivity() && !inFront()) { // since Android 10; alarm clocks use a notification for the whole screen
                Log.w("apkbox-bridge", "Background activity launch blocked: an alarm of " + operation.getCreatorPackage());
                return;
            }
            Intent fill = new Intent().putExtra(Intent.EXTRA_ALARM_COUNT, count);
            if (Pending.send(Hidden.run(operation, "getTarget"), 0, fill, null, null, null, null, -1, 0, 0, null) != CANCELED) return;
            Log.w("apkbox-bridge", "the pending intent of an alarm was canceled");
            synchronized (all) {
                list().remove(it);
            }
        } catch (RuntimeException e) { // such as a receiver that this app may not reach
            Bridge.log("an alarm could not be delivered", e);
        }
    }

    private static boolean inFront() {
        RunningAppProcessInfo now = new RunningAppProcessInfo();
        ActivityManager.getMyMemoryState(now);
        return now.importance == RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
    }

    /** The clock was set forward by so many ms, or back. */
    static void shift(long step) {
        synchronized (all) {
            for (Object each : list()) {
                if (!(Boolean) Hidden.run(type, "isRtc", Hidden.get(alarm, "type", each))) continue;
                for (String field : new String[] {"whenElapsed", "maxWhenElapsed"}) Hidden.set(alarm, field, each, time(each, field) - step);
                if (Hidden.get(alarm, "operation", each) != null) adopt(each);
            }
            Hidden.run(all, "rescheduleLocked");
        }
    }
}
