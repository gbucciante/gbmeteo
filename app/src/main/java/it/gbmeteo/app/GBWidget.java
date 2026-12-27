package it.gbmeteo.app;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/** The summary widget, and the behaviour shared by the whole series (see Widgets): the round arrow refreshes them all. */
public class GBWidget extends AppWidgetProvider {
    static final String REFRESH = "it.gbmeteo.app.WIDGET_REFRESH";

    private static void refresh(Context c) {
        try { WeatherCore.schedule(c); WeatherCore.runNow(c); } catch (Throwable t) { WeatherCore.logError(c, "widget", t); }
    }

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        Widgets.redraw(c);
        refresh(c);
    }

    @Override
    public void onEnabled(Context c) { refresh(c); }

    /** Resized: the number of hours or days shown depends on the size. */
    @Override
    public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, Bundle options) { Widgets.redraw(c); }

    @Override
    public void onReceive(Context c, Intent i) {
        if (REFRESH.equals(i.getAction())) {
            try { Widgets.showUpdating(c); } catch (Throwable t) { WeatherCore.logError(c, "widget", t); }
            refresh(c);
            return;
        }
        super.onReceive(c, i);
    }
}
