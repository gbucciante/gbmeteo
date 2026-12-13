package it.gbmeteo.app;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;

/** Home-screen widget: the data comes from WeatherCore. */
public class GBWidget extends AppWidgetProvider {
    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        try { WeatherCore.schedule(c); WeatherCore.runNow(c); } catch (Throwable t) { WeatherCore.logError(c, "widget", t); }
    }

    @Override
    public void onEnabled(Context c) {
        try { WeatherCore.schedule(c); WeatherCore.runNow(c); } catch (Throwable t) { WeatherCore.logError(c, "widget", t); }
    }
}
