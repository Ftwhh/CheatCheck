package cheatcheck.android;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.os.Process;

import java.io.IOException;

import cheatcheck.core.Api;

/** Background check about every 15 minutes. Unchanged files are skipped, so it is short. */
public final class CheckJob extends JobService {
    @Override
    public boolean onStartJob(final JobParameters params) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                try {
                    Checker.scan(getApplicationContext());
                } catch (Api.Refused e) {
                    if (e.status == 401) Checker.forget(getApplicationContext());
                } catch (IOException | RuntimeException e) {
                    // Offline. The next run tries again.
                }
                jobFinished(params, false);
            }
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
