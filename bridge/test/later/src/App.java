package dev.apkbox.latertest;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.os.*;
import android.util.Log;

/** The first process sets everything up and is killed. The second must get what was set. */
public class App extends Application {
    static void say(String text) { Log.i("LATERTEST", text); }
    static int run;

    static PendingIntent receiver(Context c, String action, int flags) {
        Intent intent = new Intent(action, null, c, Receiver.class).putExtra("text", "é \"" + action + "\"").putExtra("nested", new Intent("inner"));
        return PendingIntent.getBroadcast(c, 0, intent, flags);
    }

    @Override public void onCreate() {
        super.onCreate();
        SharedPreferences memory = getSharedPreferences("m", 0);
        run = memory.getInt("run", 0) + 1;
        memory.edit().putInt("run", run).commit();
        AlarmManager alarms = getSystemService(AlarmManager.class);
        JobScheduler jobs = getSystemService(JobScheduler.class);
        if (run == 1) {
            long now = System.currentTimeMillis();
            int keep = PendingIntent.FLAG_IMMUTABLE;
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, now + 9000, receiver(this, "exact", keep));
            alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 9000, receiver(this, "canceled", keep));
            alarms.setExact(AlarmManager.RTC_WAKEUP, now + 3600_000, receiver(this, "far", keep));
            alarms.setExact(AlarmManager.RTC_WAKEUP, now + 9000, "listener", () -> say("FAIL a listener outlived its process"), new Handler(getMainLooper()));
            ComponentName job = new ComponentName(this, Job.class);
            jobs.schedule(new JobInfo.Builder(1, job).setMinimumLatency(9000).setTransientExtras(new Bundle()).build());
            jobs.forNamespace("space").schedule(new JobInfo.Builder(1, job).setMinimumLatency(3600_000).build());
            jobs.enqueue(new JobInfo.Builder(2, job).setMinimumLatency(9000).build(), new JobWorkItem(new Intent("work")));
            jobs.schedule(new JobInfo.Builder(3, job).setOverrideDeadline(0).build()); // running when the process ends
            NotificationManager notes = getSystemService(NotificationManager.class);
            notes.createNotificationChannel(new NotificationChannel("c", "C", NotificationManager.IMPORTANCE_HIGH));
            for (int i = 1; i <= 5; i++) notes.notify("t" + i, i, note(i));
            say("ready");
        } else {
            say("far alarm " + (receiver(this, "far", PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE) != null ? "known" : "FAIL lost"));
            alarms.cancel(receiver(this, "canceled", PendingIntent.FLAG_IMMUTABLE));
            say("jobs " + jobs.getAllPendingJobs().size() + ", in space " + jobs.forNamespace("space").getAllPendingJobs().size());
            NotificationManager notes = getSystemService(NotificationManager.class);
            notes.cancel("t4", 4);
            notes.notify("t5", 5, note(6));
        }
    }

    Notification note(int i) {
        Notification.Action reply = new Notification.Action.Builder(null, "Reply", receiver(this, "reply" + i, PendingIntent.FLAG_MUTABLE))
                .addRemoteInput(new RemoteInput.Builder("answer").setLabel("Answer").build()).build();
        return new Notification.Builder(this, "c").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Note " + i).setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(this, i, new Intent(this, Opened.class).putExtra("n", i), PendingIntent.FLAG_IMMUTABLE))
                .setDeleteIntent(receiver(this, "delete" + i, PendingIntent.FLAG_IMMUTABLE)).addAction(reply).build();
    }
}
