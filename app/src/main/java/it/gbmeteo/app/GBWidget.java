package it.gbmeteo.app;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;

/** Home-screen widget: the data comes from WeatherCore. */
public class GBWidget extends AppWidgetProvider {
    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        WeatherCore.schedule(c);
        WeatherCore.runNow(c);
    }

    @Override
    public void onEnabled(Context c) {
        WeatherCore.schedule(c);
        WeatherCore.runNow(c);
    }
}
