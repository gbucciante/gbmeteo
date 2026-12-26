package it.gbmeteo.app;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Runs WeatherCore off the main thread every 30 minutes, and once on demand. */
public class WeatherJob extends JobService {
    @Override
    public boolean onStartJob(final JobParameters params) {
        new Thread(() -> {
            try { WeatherCore.run(getApplicationContext()); } catch (Throwable t) { if (!(t instanceof java.io.IOException)) WeatherCore.logError(getApplicationContext(), "job", t); }
            WeatherCore.redrawWidgets(getApplicationContext());  // also after an error, to clear "Aggiorno…"
            try { jobFinished(params, false); } catch (Throwable ignored) { }
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) { return true; }
}
