package it.gbmeteo.app;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Runs WeatherCore off the main thread every 30 minutes, and once on demand. */
public class WeatherJob extends JobService {
    @Override
    public boolean onStartJob(final JobParameters params) {
        new Thread(() -> {
            try { WeatherCore.run(getApplicationContext()); } catch (Exception ignored) { }
            jobFinished(params, false);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) { return true; }
}
