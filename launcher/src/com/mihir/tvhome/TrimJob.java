package com.mihir.tvhome;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Periodic wake-up that runs one AutoTrim sweep, then lets the process go. */
public class TrimJob extends JobService {
    private volatile Thread worker;

    @Override
    public boolean onStartJob(final JobParameters p) {
        if (!AutoTrim.enabled(this)) return false;
        worker = new Thread(() -> {
            try { AutoTrim.run(getApplicationContext()); } finally { jobFinished(p, false); }
        }, "AutoTrim");
        worker.start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters p) {
        Thread t = worker;
        if (t != null) t.interrupt();
        return true;
    }
}
