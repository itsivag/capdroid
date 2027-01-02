package capdroid.engine;

import android.app.AlarmManager;
import android.app.IAlarmCompleteListener;
import android.app.IAlarmListener;
import android.app.IAlarmManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import java.util.ArrayList;
import java.util.List;

/** The app's alarms. The object is the lock. CapDroid's bridge uses it by these names. */
class AlarmScheduler {
    static class Alarm {
        final int id, type, flags;
        final long when, windowLength, repeatInterval;
        final PendingIntent operation;
        IAlarmListener listener;
        final String listenerTag, packageName, exactReason;
        final AlarmManager.AlarmClockInfo alarmClock;
        long whenElapsed, maxWhenElapsed, setElapsed;

        Alarm(int id, int type, long when, long whenElapsed, long maxWhenElapsed, long windowLength, long repeatInterval, int flags, PendingIntent operation, IAlarmListener listener,
                String listenerTag, AlarmManager.AlarmClockInfo alarmClock, String packageName, String exactReason) {
            this.id = id;
            this.type = type;
            this.when = when;
            this.whenElapsed = whenElapsed;
            this.maxWhenElapsed = maxWhenElapsed;
            this.windowLength = windowLength;
            this.repeatInterval = repeatInterval;
            this.flags = flags;
            this.operation = operation;
            this.listener = listener;
            this.listenerTag = listenerTag;
            this.alarmClock = alarmClock;
            this.packageName = packageName;
            this.exactReason = exactReason;
        }
    }

    private static final AlarmScheduler one = new AlarmScheduler();
    /** The Mac may sleep, and then the time that one waits stands still. So nothing waits for longer than this in one go. */
    private static final long LOOK = 30_000;
    final List<Alarm> mAlarms = new ArrayList<>();
    int mNextId = 1;
    private final Handler handler = DisplayController.get().mHandler;
    private final Runnable check = this::check;
    final Service service = new Service(IAlarmManager.class)
            .on("set", a -> set((String) a[0], (Integer) a[1], (Long) a[2], (Long) a[3], (Long) a[4], (Integer) a[5], (PendingIntent) a[6], (IAlarmListener) a[7], (String) a[8],
                    (AlarmManager.AlarmClockInfo) a[10]))
            .on("remove", a -> remove((PendingIntent) a[0], (IAlarmListener) a[1]))
            .on("removeAll", a -> removeAll())
            .on("getNextAlarmClock", a -> nextClock())
            .on("canScheduleExactAlarms", a -> true)
            .on("hasScheduleExactAlarm", a -> true);

    static AlarmScheduler get() {
        return one;
    }

    static boolean isRtc(int type) {
        return type == AlarmManager.RTC || type == AlarmManager.RTC_WAKEUP;
    }

    private synchronized Object set(String app, int type, long when, long window, long every, int flags, PendingIntent operation, IAlarmListener listener, String tag, AlarmManager.AlarmClockInfo clock) {
        remove(operation, listener);
        long now = SystemClock.elapsedRealtime(), at = Math.max(now, isRtc(type) ? when - System.currentTimeMillis() + now : when);
        long most = window == 0 ? at : window > 0 ? at + window : at + Math.max(10_000, (at - now) * 3 / 4);
        Alarm made = new Alarm(mNextId++, type, when, at, most, window, every, flags, operation, listener, tag, clock, app, window == 0 ? "permission" : null);
        made.setElapsed = now;
        mAlarms.add(made);
        rescheduleLocked();
        return null;
    }

    private synchronized Object remove(PendingIntent operation, IAlarmListener listener) {
        mAlarms.removeIf(a -> operation != null && operation.equals(a.operation) || listener != null && a.operation == null && same(a.listener, listener));
        rescheduleLocked();
        return null;
    }

    private static boolean same(IAlarmListener x, IAlarmListener y) {
        return x != null && x.asBinder() == y.asBinder();
    }

    private synchronized Object removeAll() {
        mAlarms.clear();
        return null;
    }

    private synchronized AlarmManager.AlarmClockInfo nextClock() {
        return mAlarms.stream().filter(a -> a.alarmClock != null).min(java.util.Comparator.comparingLong(a -> a.whenElapsed)).map(a -> a.alarmClock).orElse(null);
    }

    void rescheduleLocked() {
        handler.removeCallbacks(check);
        long next = Long.MAX_VALUE;
        for (Alarm a : mAlarms) {
            next = Math.min(next, a.whenElapsed);
        }
        if (next != Long.MAX_VALUE) {
            handler.postDelayed(check, Math.max(0, Math.min(LOOK, next - SystemClock.elapsedRealtime())));
        }
    }

    private void check() {
        List<Alarm> due = new ArrayList<>();
        synchronized (this) {
            long now = SystemClock.elapsedRealtime();
            for (Alarm a : List.copyOf(mAlarms)) {
                if (a.whenElapsed > now) {
                    continue;
                }
                due.add(a);
                if (a.repeatInterval > 0) {
                    long times = (now - a.whenElapsed) / a.repeatInterval + 1;
                    a.whenElapsed += times * a.repeatInterval;
                    a.maxWhenElapsed += times * a.repeatInterval;
                } else {
                    mAlarms.remove(a);
                }
            }
            due.sort(java.util.Comparator.comparingLong(a -> a.when));
            rescheduleLocked();
        }
        for (Alarm a : due) {
            try {
                if (a.listener != null) {
                    a.listener.doAlarm(new IAlarmCompleteListener.Stub() {
                        @Override
                        public void alarmComplete(IBinder who) {}
                    });
                } else {
                    a.operation.send(AppProcess.context(), 0, new Intent().putExtra(Intent.EXTRA_ALARM_COUNT, 1));
                }
            } catch (RemoteException | PendingIntent.CanceledException e) {
                Log.w("AlarmManager", "an alarm of " + a.packageName + " reached nobody", e);
            }
        }
    }
}
