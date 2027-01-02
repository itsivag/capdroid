package capdroid.engine;

import android.app.IServiceConnection;
import android.app.Notification;
import android.app.job.IJobCallback;
import android.app.job.IJobScheduler;
import android.app.job.IJobService;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.app.job.JobWorkItem;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ParceledListSlice;
import android.content.pm.ServiceInfo;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** The app's jobs. The object is the lock. CapDroid's bridge uses it by these names. */
class JobRunner {
    static class Job {
        final String namespace, packageName;
        JobInfo info;
        final int uid;
        /** Of the clock that also runs while the Mac sleeps; 0 is at once, and Long.MAX_VALUE never. */
        long earliest, latest = Long.MAX_VALUE;
        int numFailures, numSystemStops, nextWorkId = 1;
        final ArrayDeque<JobWorkItem> pendingWork = new ArrayDeque<>();
        final List<JobWorkItem> executingWork = new ArrayList<>();
        Run run;

        Job(String namespace, JobInfo info, String packageName, int uid) {
            this.namespace = namespace;
            this.info = info;
            this.packageName = packageName;
            this.uid = uid;
        }

        String key() {
            return JobRunner.key(namespace, info.getId());
        }
    }

    private static final JobRunner one = new JobRunner();
    private static final long LOOK = 30_000, LIMIT = 10 * 60_000;
    final Map<String, Job> mJobs = new LinkedHashMap<>();
    /** The app is there and can run jobs. */
    boolean mProcessReady;
    private File file;
    private final Handler handler = DisplayController.get().mHandler;
    private final Runnable evaluate = this::evaluate;
    final Service service = new Service(IJobScheduler.class)
            .on("schedule", a -> schedule((String) a[0], (JobInfo) a[1], null))
            .on("enqueue", a -> schedule((String) a[0], (JobInfo) a[1], (JobWorkItem) a[2]))
            .on("cancel", a -> cancel(key((String) a[0], (Integer) a[1])))
            .on("cancelAll", a -> cancelAll(j -> true))
            .on("cancelAllInNamespace", a -> cancelAll(j -> Objects.equals(j.namespace, a[0])))
            .on("getAllPendingJobs", a -> pending())
            .on("getAllPendingJobsInNamespace", a -> new ParceledListSlice<>(infos((String) a[0])))
            .on("getPendingJob", a -> {
                synchronized (this) {
                    Job j = mJobs.get(key((String) a[0], (Integer) a[1]));
                    return j == null ? null : j.info;
                }
            })
            .on("getPendingJobReason", a -> reason(key((String) a[0], (Integer) a[1])))
            .on("getPendingJobReasons", a -> new int[] {reason(key((String) a[0], (Integer) a[1]))})
            .on("canRunUserInitiatedJobs", a -> true)
            .on("hasRunUserInitiatedJobsPermission", a -> true);

    static JobRunner get() {
        return one;
    }

    private static String key(String namespace, int id) {
        return (namespace == null ? "" : namespace) + "/" + id;
    }

    // ---- what is to be done ------------------------------------------------------------------------------------------------------

    private int schedule(String namespace, JobInfo info, JobWorkItem work) {
        ServiceInfo service = (ServiceInfo) InstalledPackages.current().component(info.getService(), "service", 0);
        if (service == null) {
            throw new IllegalArgumentException("No such service " + info.getService());
        }
        if (!android.Manifest.permission.BIND_JOB_SERVICE.equals(service.permission)) {
            throw new IllegalArgumentException("Scheduled service " + info.getService() + " does not require android.permission.BIND_JOB_SERVICE permission");
        }
        if (info.isPersisted() && InstalledPackages.current().check(AppRunner.app, android.Manifest.permission.RECEIVE_BOOT_COMPLETED) != PackageManager.PERMISSION_GRANTED) {
            throw new IllegalArgumentException("Requested job cannot be persisted without holding android.permission.RECEIVE_BOOT_COMPLETED permission");
        }
        synchronized (this) {
            Job known = mJobs.get(key(namespace, info.getId()));
            if (work != null && known != null && known.info.equals(info)) {
                work.setWorkId(known.nextWorkId++);
                known.pendingWork.add(work);
                scheduleEvaluateLocked(0);
                return JobScheduler.RESULT_SUCCESS;
            }
            Job made = new Job(namespace, info, info.getService().getPackageName(), android.os.Process.myUid());
            if (known != null) {
                made.pendingWork.addAll(work == null ? List.of() : known.pendingWork);
                made.nextWorkId = known.nextWorkId;
                stop(known, JobParameters.STOP_REASON_CANCELLED_BY_APP);
            }
            if (work != null) {
                work.setWorkId(made.nextWorkId++);
                made.pendingWork.add(work);
            }
            long now = SystemClock.elapsedRealtime();
            if (info.isPeriodic()) {
                period(made, now);
            } else {
                made.earliest = info.hasEarlyConstraint() ? now + info.getMinLatencyMillis() : 0;
                made.latest = info.hasLateConstraint() ? now + info.getMaxExecutionDelayMillis() : Long.MAX_VALUE;
            }
            mJobs.put(made.key(), made);
            save();
            scheduleEvaluateLocked(0);
        }
        return JobScheduler.RESULT_SUCCESS;
    }

    /** A job that comes again may run at the end of each period, the first time at once. */
    private static void period(Job j, long from) {
        j.latest = from + j.info.getIntervalMillis();
        j.earliest = j.latest - Math.min(j.info.getFlexMillis(), j.info.getIntervalMillis());
    }

    private synchronized Object cancel(String key) {
        Job j = mJobs.remove(key);
        if (j != null) {
            stop(j, JobParameters.STOP_REASON_CANCELLED_BY_APP);
            save();
        }
        return null;
    }

    private synchronized Object cancelAll(java.util.function.Predicate<Job> which) {
        for (Job j : List.copyOf(mJobs.values())) {
            if (which.test(j)) {
                cancel(j.key());
            }
        }
        return null;
    }

    private synchronized List<JobInfo> infos(String namespace) {
        List<JobInfo> all = new ArrayList<>();
        for (Job j : mJobs.values()) {
            if (Objects.equals(j.namespace, namespace)) {
                all.add(j.info);
            }
        }
        return all;
    }

    private synchronized Map<String, ParceledListSlice<JobInfo>> pending() {
        Map<String, ParceledListSlice<JobInfo>> all = new HashMap<>();
        for (Job j : mJobs.values()) {
            all.computeIfAbsent(j.namespace, n -> new ParceledListSlice<>(infos(n)));
        }
        return all;
    }

    private synchronized int reason(String key) {
        Job j = mJobs.get(key);
        return j == null ? JobScheduler.PENDING_JOB_REASON_INVALID_JOB_ID : j.run != null ? JobScheduler.PENDING_JOB_REASON_EXECUTING
                : j.earliest > SystemClock.elapsedRealtime() ? JobScheduler.PENDING_JOB_REASON_CONSTRAINT_MINIMUM_LATENCY : JobScheduler.PENDING_JOB_REASON_UNDEFINED;
    }

    static boolean constraintsOk(JobInfo info) {
        Intent battery = BroadcastQueue.get().sticky(Intent.ACTION_BATTERY_CHANGED);
        battery = battery != null ? battery : BatteryService.stickyIntent();
        int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, 0);
        boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL;
        return (charging || !info.isRequireCharging()) && (charging || !info.isRequireBatteryNotLow() || !battery.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false))
                && !info.isRequireDeviceIdle() && info.getTriggerContentUris() == null && (info.getRequiredNetwork() == null || Connectivity.online());
    }

    // ---- doing it ----------------------------------------------------------------------------------------------------------------

    void ready(File kept) {
        synchronized (this) {
            file = kept;
            load();
            mProcessReady = true;
            scheduleEvaluateLocked(0);
        }
    }

    void scheduleEvaluateLocked(long delay) {
        handler.removeCallbacks(evaluate);
        handler.postDelayed(evaluate, delay);
    }

    private synchronized void evaluate() {
        if (!mProcessReady) {
            return;
        }
        // Persisted jobs can come due before ActivityThread has attached the app process.
        if (AppProcess.current() == null || AppProcess.current().mThread == null) {
            scheduleEvaluateLocked(50);
            return;
        }
        long now = SystemClock.elapsedRealtime(), next = Long.MAX_VALUE;
        for (Job j : List.copyOf(mJobs.values())) {
            if (j.run != null) {
                continue;
            }
            boolean late = j.latest <= now && !j.info.isPeriodic(), fine = constraintsOk(j.info);
            if (late || j.earliest <= now && fine) {
                j.run = new Run(j, late && !fine);
                j.run.start();
            } else {
                next = Math.min(next, Math.min(j.earliest > now ? j.earliest : now + LOOK, j.latest > now ? j.latest : Long.MAX_VALUE));
            }
        }
        if (next != Long.MAX_VALUE) {
            scheduleEvaluateLocked(Math.max(1, Math.min(LOOK, next - now)));
        }
    }

    private void stop(Job j, int why) {
        if (j.run != null) {
            j.run.stop(why);
        }
    }

    private synchronized void done(Run r, boolean again, boolean failed) {
        Job j = r.job;
        if (j.run != r) {
            return;
        }
        j.run = null;
        r.leave();
        if (mJobs.get(j.key()) != j) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (again || !j.pendingWork.isEmpty() || !j.executingWork.isEmpty()) {
            for (int i = j.executingWork.size() - 1; i >= 0; i--) {
                j.pendingWork.addFirst(j.executingWork.get(i));
            }
            j.executingWork.clear();
            if (failed) {
                j.numFailures++;
            } else {
                j.numSystemStops++;
            }
            long wait = j.info.getInitialBackoffMillis();
            int tries = Math.max(1, j.numFailures);
            wait = j.info.getBackoffPolicy() == JobInfo.BACKOFF_POLICY_LINEAR ? wait * tries : (long) Math.scalb((double) wait, Math.min(tries - 1, 20));
            j.earliest = now + (again ? Math.min(wait, JobInfo.MAX_BACKOFF_DELAY_MILLIS) : 0);
            j.latest = Long.MAX_VALUE;
        } else if (j.info.isPeriodic()) {
            j.numFailures = j.numSystemStops = 0;
            period(j, Math.max(now, Math.min(j.latest, now + j.info.getIntervalMillis())));
        } else {
            mJobs.remove(j.key());
        }
        save();
        scheduleEvaluateLocked(0);
    }

    /** A job at work: its service, and what that says. */
    class Run extends IJobCallback.Stub implements IServiceConnection {
        final Job job;
        private final JobParameters parameters;
        private final android.os.Binder connection = new android.os.Binder();
        private IJobService service;
        private boolean stopped;

        Run(Job job, boolean late) {
            this.job = job;
            JobInfo i = job.info;
            parameters = new JobParameters(this, job.namespace, i.getId(), i.getExtras(), i.getTransientExtras(), i.getClipData(), i.getClipGrantFlags(), late, i.isExpedited(),
                    i.isUserInitiated(), null, null, i.getRequiredNetwork() == null ? null : Connectivity.active());
        }

        void start() {
            try {
                Intent intent = new Intent().setComponent(job.info.getService());
                if (ActiveServices.get().bind(intent, null, this, android.content.Context.BIND_AUTO_CREATE) != 1) {
                    done(this, false, true);
                }
                handler.postDelayed(limit, LIMIT);
            } catch (RemoteException e) {
                throw e.rethrowFromSystemServer();
            }
        }

        private final Runnable limit = () -> stop(JobParameters.STOP_REASON_TIMEOUT);

        void stop(int why) {
            if (service == null || stopped) {
                return;
            }
            stopped = true;
            parameters.setStopReason(why, JobParameters.INTERNAL_STOP_REASON_CANCELED, "capdroid");
            try {
                service.stopJob(parameters);
            } catch (RemoteException e) {
                throw e.rethrowFromSystemServer();
            }
            if (why == JobParameters.STOP_REASON_CANCELLED_BY_APP) {
                synchronized (JobRunner.this) {
                    job.run = null;
                }
            }
        }

        void leave() {
            handler.removeCallbacks(limit);
            try {
                ActiveServices.get().unbind(this);
            } catch (RemoteException e) {
                throw e.rethrowFromSystemServer();
            }
        }

        @Override
        public IBinder asBinder() {
            return this;
        }

        @Override
        public void connected(ComponentName name, IBinder binder, android.app.IBinderSession session, boolean dead) throws RemoteException {
            if (binder == null || service != null) {
                return;
            }
            service = IJobService.Stub.asInterface(binder);
            Log.d("JobScheduler", "starting " + job.key() + " " + name.flattenToShortString());
            service.startJob(parameters);
        }

        @Override
        public void acknowledgeStartMessage(int id, boolean ongoing) {
            if (!ongoing) {
                done(this, false, false);
            }
        }

        @Override
        public void acknowledgeStopMessage(int id, boolean again) {
            if (job.run == this) {
                done(this, again, false);
            } else {
                leave();
            }
        }

        @Override
        public void jobFinished(int id, boolean again) {
            done(this, again, true);
        }

        @Override
        public JobWorkItem dequeueWork(int id) {
            synchronized (JobRunner.this) {
                JobWorkItem next = job.pendingWork.poll();
                if (next != null) {
                    next.bumpDeliveryCount();
                    job.executingWork.add(next);
                } else if (job.executingWork.isEmpty()) {
                    handler.post(() -> done(this, false, false));
                }
                return next;
            }
        }

        @Override
        public boolean completeWork(int id, int work) {
            synchronized (JobRunner.this) {
                return job.executingWork.removeIf(w -> w.getWorkId() == work);
            }
        }

        @Override
        public void setNotification(int id, int number, Notification notification, int policy) {
            Notifications.get().post(null, number, notification);
        }

        @Override
        public void handleAbandonedJob(int id) {
            done(this, false, false);
        }

        @Override
        public void acknowledgeGetTransferredDownloadBytesMessage(int id, int work, long bytes) {}

        @Override
        public void acknowledgeGetTransferredUploadBytesMessage(int id, int work, long bytes) {}

        @Override
        public void updateEstimatedNetworkBytes(int id, JobWorkItem item, long down, long up) {}

        @Override
        public void updateTransferredNetworkBytes(int id, JobWorkItem item, long down, long up) {}
    }

    // ---- jobs that outlive the process -------------------------------------------------------------------------------------------

    private void save() {
        if (file == null) {
            return;
        }
        Parcel p = Parcel.obtain();
        long clock = System.currentTimeMillis() - SystemClock.elapsedRealtime();
        for (Job j : mJobs.values()) {
            if (j.info.isPersisted()) {
                p.writeInt(1);
                p.writeString(j.namespace);
                p.writeTypedObject(j.info, 0);
                p.writeLong(j.earliest == 0 ? 0 : j.earliest + clock);
                p.writeLong(j.latest == Long.MAX_VALUE ? j.latest : j.latest + clock);
                p.writeInt(j.numFailures);
            }
        }
        try {
            if (p.dataSize() > 0 || file.exists()) {
                Files.write(file.toPath(), p.marshall());
            }
        } catch (IOException e) {
            Log.w("JobScheduler", "jobs are not kept", e);
        }
        p.recycle();
    }

    private void load() {
        if (!file.exists()) {
            return;
        }
        Parcel p = Parcel.obtain();
        try {
            byte[] bytes = Files.readAllBytes(file.toPath());
            p.unmarshall(bytes, 0, bytes.length);
            p.setDataPosition(0);
            long clock = System.currentTimeMillis() - SystemClock.elapsedRealtime();
            while (p.dataAvail() > 0 && p.readInt() == 1) {
                String namespace = p.readString();
                JobInfo info = p.readTypedObject(JobInfo.CREATOR);
                Job j = new Job(namespace, info, info.getService().getPackageName(), android.os.Process.myUid());
                long earliest = p.readLong(), latest = p.readLong();
                j.earliest = earliest == 0 ? 0 : Math.max(1, earliest - clock);
                j.latest = latest == Long.MAX_VALUE ? latest : latest - clock;
                j.numFailures = p.readInt();
                mJobs.putIfAbsent(j.key(), j);
            }
        } catch (IOException | RuntimeException e) {
            Log.w("JobScheduler", "jobs are lost", e);
        } finally {
            p.recycle();
        }
    }
}
