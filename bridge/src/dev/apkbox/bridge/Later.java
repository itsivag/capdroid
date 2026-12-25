package dev.apkbox.bridge;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobWorkItem;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import java.io.File;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * Lets alarms and jobs outlive the app's process, as on Android, where the system holds them. apksim's own are part of
 * the process. NAME.later in the bus folder has them for the next process, until the phone is closed. NAME.wake tells
 * capdroid when to start the app for them: {"alarm": time or 0, "job": time or 0, "busy": whether to leave it running}.
 */
final class Later {
    private static final Class<?> ALARMS = Hidden.type("com.droidsim.am.AlarmScheduler"), ALARM = Hidden.type("com.droidsim.am.AlarmScheduler$Alarm");
    private static final Class<?> JOBS = Hidden.type("com.droidsim.am.JobRunner"), JOB = Hidden.type("com.droidsim.am.JobRunner$Job");
    private static final Class<?> INTENTS = Hidden.type("com.droidsim.am.PendingIntents"), KEY = Hidden.type("com.droidsim.am.PendingIntents$Key");
    private static final Class<?> SENDER = Hidden.type("android.content.IIntentSender");
    private static final long NOT_YET = Long.MAX_VALUE / 4;

    private static final Semaphore changed = new Semaphore(0);
    private static final Object alarms = one(ALARMS), jobs = one(JOBS);

    private static Object one(Class<?> of) { return Hidden.call(of, "get", null, new Class<?>[0]); }
    private static Object of(Class<?> type, String field, Object it) { return Hidden.get(type, field, it); }
    private static long time(Class<?> type, String field, Object it) { return (Long) Hidden.get(type, field, it); }

    /** Before the app runs. */
    static void watch(File folder, String name) {
        File file = new File(folder, name + ".later");
        List<Object[]> waiting = new ArrayList<>();
        try {
            if (file.exists()) restore(Files.readAllBytes(file.toPath()), waiting);
        } catch (Exception e) {
            Bridge.log("cannot restore alarms and jobs", e);
        }
        for (String[] each : new String[][] {{"alarm", "android.app.IAlarmManager"}, {"jobscheduler", "android.app.job.IJobScheduler"}}) {
            Hooks.service(each[0], each[1], (method, args) -> {
                if (method.getName().equals("canScheduleExactAlarms") && Permits.refused(android.Manifest.permission.SCHEDULE_EXACT_ALARM) && !Permits.declares(android.Manifest.permission.USE_EXACT_ALARM)) return false;
                changed.release();
                return null;
            });
        }
        Notes.thread("apkbox-later", () -> {
            while (!(Boolean) of(JOBS, "mProcessReady", jobs)) Thread.sleep(10);
            start(waiting);
            String before = "";
            while (true) {
                String now = summary();
                if (!now.equals(before)) {
                    Notes.replace(file, save());
                    Notes.replace(new File(folder, name + ".wake"), wake().getBytes(StandardCharsets.UTF_8));
                    before = now;
                }
                changed.tryAcquire(2, TimeUnit.SECONDS);
                Thread.sleep(50);
                changed.drainPermits();
            }
        });
    }

    // Pending intents

    static void write(Parcel to, PendingIntent intent) {
        Object target = intent == null ? null : Hidden.call(PendingIntent.class, "getTarget", intent, new Class<?>[0]);
        Object record = target == null ? null : Hidden.call(INTENTS, "record", null, new Class<?>[] {SENDER}, target);
        Object key = record == null ? null : of(record.getClass(), "key", record);
        int type = key == null ? 0 : (Integer) of(KEY, "type", key);
        if (key == null || type == 3 || of(KEY, "activity", key) != null) type = 0; // a result for an activity ends with it
        int start = to.dataPosition();
        to.writeInt(type);
        if (type == 0) return;
        to.writeString((String) of(KEY, "packageName", key));
        to.writeString((String) of(KEY, "featureId", key));
        to.writeInt((Integer) of(KEY, "requestCode", key));
        int intents = to.dataPosition();
        to.writeTypedArray((Intent[]) of(KEY, "allIntents", key), 0);
        to.writeStringArray((String[]) of(KEY, "allResolvedTypes", key));
        to.writeInt((Integer) of(KEY, "flags", key));
        if (Hidden.hasBinders(to, intents, to.dataPosition() - intents)) { // cannot be kept in a file
            to.setDataSize(start);
            to.setDataPosition(start);
            to.writeInt(0);
        }
    }

    static PendingIntent read(Parcel from) {
        int type = from.readInt();
        if (type == 0) return null;
        String app = from.readString(), feature = from.readString();
        int code = from.readInt();
        Intent[] intents = from.createTypedArray(Intent.CREATOR);
        String[] types = from.createStringArray();
        int flags = from.readInt();
        Object sender = Hidden.call(INTENTS, "getIntentSender", one(INTENTS), new Class<?>[] {int.class, String.class, String.class, IBinder.class, String.class,
                int.class, Intent[].class, String[].class, int.class, Bundle.class}, type, app, feature, null, null, code, intents, types, flags, null);
        try {
            Constructor<PendingIntent> make = PendingIntent.class.getDeclaredConstructor(SENDER);
            make.setAccessible(true);
            return make.newInstance(sender);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    // Alarms and jobs. Times in the file are of the clock on the wall.

    @SuppressWarnings("unchecked") private static List<Object> allAlarms() { return (List<Object>) of(ALARMS, "mAlarms", alarms); }
    @SuppressWarnings("unchecked") private static Map<String, Object> allJobs() { return (Map<String, Object>) of(JOBS, "mJobs", jobs); }

    private static long clock() { return System.currentTimeMillis() - SystemClock.elapsedRealtime(); }

    private static String summary() {
        StringBuilder all = new StringBuilder();
        synchronized (alarms) {
            for (Object each : allAlarms()) all.append(of(ALARM, "id", each)).append('@').append(of(ALARM, "whenElapsed", each)).append(' ');
        }
        synchronized (jobs) {
            for (Object each : allJobs().values()) {
                all.append(System.identityHashCode(each)).append('@').append(of(JOB, "earliest", each)).append(of(JOB, "run", each) != null)
                        .append(((Collection<?>) of(JOB, "pendingWork", each)).size()).append(' ');
            }
        }
        return all.append(busy()).toString();
    }

    private static byte[] save() {
        Parcel parcel = Parcel.obtain();
        try {
            long clock = clock();
            synchronized (alarms) {
                for (Object each : allAlarms()) {
                    PendingIntent operation = (PendingIntent) of(ALARM, "operation", each);
                    if (operation == null) continue; // a listener ends with its process
                    parcel.writeInt(1);
                    write(parcel, operation);
                    for (String field : new String[] {"type", "flags"}) parcel.writeInt((Integer) of(ALARM, field, each));
                    for (String field : new String[] {"when", "windowLength", "repeatInterval"}) parcel.writeLong(time(ALARM, field, each));
                    parcel.writeLong(time(ALARM, "whenElapsed", each) + clock);
                    parcel.writeLong(time(ALARM, "maxWhenElapsed", each) + clock);
                    parcel.writeString((String) of(ALARM, "packageName", each));
                    parcel.writeString((String) of(ALARM, "exactReason", each));
                    AlarmManager.AlarmClockInfo shown = (AlarmManager.AlarmClockInfo) of(ALARM, "alarmClock", each);
                    parcel.writeLong(shown == null ? 0 : shown.getTriggerTime());
                    write(parcel, shown == null ? null : shown.getShowIntent());
                }
            }
            parcel.writeInt(0);
            synchronized (jobs) {
                for (Object each : allJobs().values()) {
                    JobInfo info = (JobInfo) of(JOB, "info", each);
                    if (info.isPersisted()) continue; // apksim keeps those itself
                    int start = parcel.dataPosition();
                    parcel.writeInt(1);
                    parcel.writeString((String) of(JOB, "namespace", each));
                    parcel.writeTypedObject(info, 0);
                    parcel.writeString((String) of(JOB, "packageName", each));
                    boolean running = of(JOB, "run", each) != null; // if its process ends now, it starts over
                    long earliest = time(JOB, "earliest", each), latest = time(JOB, "latest", each);
                    parcel.writeLong(earliest == 0 || running ? 0 : earliest + clock);
                    parcel.writeLong(latest == Long.MAX_VALUE ? latest : latest + clock);
                    parcel.writeInt((Integer) of(JOB, "numFailures", each));
                    parcel.writeInt((Integer) of(JOB, "numSystemStops", each));
                    List<JobWorkItem> work = new ArrayList<>();
                    for (String field : new String[] {"executingWork", "pendingWork"}) {
                        for (Object item : (Collection<?>) of(JOB, field, each)) work.add((JobWorkItem) item);
                    }
                    parcel.writeTypedList(work);
                    if (Hidden.hasBinders(parcel, start, parcel.dataPosition() - start)) {
                        parcel.setDataSize(start);
                        parcel.setDataPosition(start);
                    }
                }
            }
            parcel.writeInt(0);
            return parcel.marshall();
        } finally {
            parcel.recycle();
        }
    }

    private static void restore(byte[] bytes, List<Object[]> waiting) throws ReflectiveOperationException {
        Parcel parcel = Parcel.obtain();
        try {
            parcel.unmarshall(bytes, 0, bytes.length);
            parcel.setDataPosition(0);
            long clock = clock();
            Constructor<?> alarm = ALARM.getDeclaredConstructors()[0], job = JOB.getDeclaredConstructors()[0];
            alarm.setAccessible(true);
            job.setAccessible(true);
            while (parcel.readInt() == 1) {
                PendingIntent operation = read(parcel);
                int type = parcel.readInt(), flags = parcel.readInt();
                long when = parcel.readLong(), window = parcel.readLong(), repeat = parcel.readLong();
                long at = parcel.readLong() - clock, latest = parcel.readLong() - clock;
                String app = parcel.readString(), reason = parcel.readString();
                long shown = parcel.readLong();
                PendingIntent show = read(parcel);
                if (operation == null) continue;
                synchronized (alarms) {
                    int id = (Integer) of(ALARMS, "mNextId", alarms);
                    Hidden.set(ALARMS, "mNextId", alarms, id + 1);
                    // It is there from the start, so that the app can find, change or cancel it, but waits until the app is ready.
                    Object made = alarm.newInstance(id, type, when, NOT_YET, NOT_YET, window, repeat, flags, operation, null, null,
                            shown == 0 ? null : new AlarmManager.AlarmClockInfo(shown, show), app, reason);
                    Hidden.set(ALARM, "setElapsed", made, SystemClock.elapsedRealtime());
                    allAlarms().add(made);
                    waiting.add(new Object[] {made, at, latest});
                }
            }
            while (parcel.readInt() == 1) {
                String space = parcel.readString();
                JobInfo info = parcel.readTypedObject(JobInfo.CREATOR);
                Object made = job.newInstance(space, info, parcel.readString(), android.os.Process.myUid());
                long earliest = parcel.readLong(), latest = parcel.readLong();
                Hidden.set(JOB, "earliest", made, earliest == 0 ? 0L : Math.max(1, earliest - clock));
                Hidden.set(JOB, "latest", made, latest == Long.MAX_VALUE ? latest : latest - clock);
                Hidden.set(JOB, "numFailures", made, parcel.readInt());
                Hidden.set(JOB, "numSystemStops", made, parcel.readInt());
                @SuppressWarnings("unchecked") Collection<Object> work = (Collection<Object>) of(JOB, "pendingWork", made);
                work.addAll(parcel.createTypedArrayList(JobWorkItem.CREATOR));
                Hidden.set(JOB, "nextWorkId", made, work.size() + 1000);
                synchronized (jobs) {
                    allJobs().putIfAbsent((String) Hidden.call(JOB, "key", made, new Class<?>[0]), made);
                }
            }
        } finally {
            parcel.recycle();
        }
    }

    private static void start(List<Object[]> waiting) {
        synchronized (alarms) {
            for (Object[] each : waiting) {
                Hidden.set(ALARM, "whenElapsed", each[0], each[1]);
                Hidden.set(ALARM, "maxWhenElapsed", each[0], each[2]);
            }
            if (Bridge.bus != null) Alarms.adopt();
            Hidden.call(ALARMS, "rescheduleLocked", alarms, new Class<?>[0]);
        }
        synchronized (jobs) {
            Hidden.call(JOBS, "scheduleEvaluateLocked", jobs, new Class<?>[] {long.class}, 0L);
        }
    }

    /** Android leaves a process without a screen alone while a job or a service in the foreground runs, or another app needs it. */
    static boolean busy() {
        if (Bridge.bus != null && Rest.needed()) return true;
        synchronized (jobs) {
            for (Object each : allJobs().values()) if (of(JOB, "run", each) != null) return true;
        }
        Class<?> all = Hidden.type("com.droidsim.am.ActiveServices"), service = Hidden.type("com.droidsim.am.ActiveServices$ServiceRecord");
        Object services = one(all);
        synchronized (services) {
            for (Object each : ((Map<?, ?>) of(all, "mServices", services)).values()) if ((Boolean) of(service, "foreground", each)) return true;
        }
        return false;
    }

    private static String wake() throws Exception {
        long clock = clock(), now = SystemClock.elapsedRealtime(), alarm = 0, job = 0;
        synchronized (alarms) {
            for (Object each : allAlarms()) {
                if (of(ALARM, "operation", each) == null) continue;
                long at = time(ALARM, "whenElapsed", each) + clock;
                if (alarm == 0 || at < alarm) alarm = at;
            }
        }
        synchronized (jobs) {
            for (Object each : allJobs().values()) {
                JobInfo info = (JobInfo) of(JOB, "info", each);
                long at = Math.max(time(JOB, "earliest", each), of(JOB, "run", each) != null ? now : 1), latest = time(JOB, "latest", each);
                if (!(Boolean) Hidden.call(JOBS, "constraintsOk", null, new Class<?>[] {JobInfo.class}, info)) at = info.isPeriodic() ? Long.MAX_VALUE : latest;
                if (at != Long.MAX_VALUE && (job == 0 || at + clock < job)) job = at + clock;
            }
        }
        return new JSONObject().put("alarm", alarm).put("job", job).put("busy", busy()).toString();
    }
}
