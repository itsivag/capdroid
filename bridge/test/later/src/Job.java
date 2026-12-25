package dev.apkbox.latertest;

import android.app.job.*;

public class Job extends JobService {
    @Override public boolean onStartJob(JobParameters it) {
        JobWorkItem work = it.getJobId() == 2 ? it.dequeueWork() : null;
        App.say("job " + it.getJobId() + (work == null ? "" : " " + work.getIntent().getAction()) + " in run " + App.run);
        if (work != null) it.completeWork(work);
        return it.getJobId() == 3 && App.run == 1;
    }
    @Override public boolean onStopJob(JobParameters it) { return true; }
}
