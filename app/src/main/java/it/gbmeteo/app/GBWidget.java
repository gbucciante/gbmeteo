package it.gbmeteo.app;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/** Home-screen widget: the data comes from WeatherCore; the round arrow refreshes it. */
public class GBWidget extends AppWidgetProvider {
    static final String REFRESH = "it.gbmeteo.app.WIDGET_REFRESH";

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        WeatherCore.redrawWidgets(c);
        try { WeatherCore.schedule(c); WeatherCore.runNow(c); } catch (Throwable t) { WeatherCore.logError(c, "widget", t); }
    }

    @Override
    public void onEnabled(Context c) {
        try { WeatherCore.schedule(c); WeatherCore.runNow(c); } catch (Throwable t) { WeatherCore.logError(c, "widget", t); }
    }

    @Override
    public void onReceive(Context c, Intent i) {
        if (REFRESH.equals(i.getAction())) {
            try {
                AppWidgetManager m = AppWidgetManager.getInstance(c);
                int[] ids = m.getAppWidgetIds(new ComponentName(c, GBWidget.class));
                RemoteViews rv = new RemoteViews(c.getPackageName(), R.layout.widget);
                rv.setTextViewText(R.id.w_upd, "Aggiorno…");
                if (ids != null && ids.length > 0) m.partiallyUpdateAppWidget(ids, rv);
                WeatherCore.runNow(c);
            } catch (Throwable t) { WeatherCore.logError(c, "widget", t); }
            return;
        }
        super.onReceive(c, i);
    }
}
