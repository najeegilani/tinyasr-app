package io.github.najeegilani.voicetyping;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** The hourly look for a new version. */
public class UpdateJob extends JobService {
    @Override public boolean onStartJob(final JobParameters p) {
        Updater.run(this, false, new Updater.Done() {
            @Override public void onDone() { jobFinished(p, false); }
        });
        return true;
    }

    /** Cut short, for example without network: the next hour tries again. */
    @Override public boolean onStopJob(JobParameters p) { return false; }
}
