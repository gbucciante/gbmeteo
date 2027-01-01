package it.gbmeteo.app;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Runs WeatherCore off the main thread every 30 minutes, and once on demand. */
public class WeatherJob extends JobService {
    @Override
    public boolean onStartJob(final JobParameters params) {
        new Thread(() -> {
            boolean again = false;
            try { WeatherCore.run(getApplicationContext()); }
            catch (java.io.IOException e) { again = true; }  // no network or busy server: Android retries, waiting longer each time
            catch (Throwable t) { WeatherCore.logError(getApplicationContext(), "job", t); }
            WeatherCore.redrawWidgets(getApplicationContext());  // also after an error, to clear "Aggiorno…"
            try { jobFinished(params, again); } catch (Throwable ignored) { }
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) { return true; }
}
