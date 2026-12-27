package it.gbmeteo.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/** Draws the home-screen widgets from what WeatherCore saved in the preferences. No network here. */
public final class Widgets {
    /** Android needs one provider class per widget in the picker. */
    public static class WNow extends GBWidget { }
    public static class WHours extends GBWidget { }
    public static class WWeek extends GBWidget { }
    public static class WRain extends GBWidget { }
    public static class WAlert extends GBWidget { }
    public static class WSun extends GBWidget { }

    static final Class<?>[] ALL = {GBWidget.class, WNow.class, WHours.class, WWeek.class, WRain.class, WAlert.class, WSun.class};
    static final String[] KEYS = {"all", "now", "hours", "week", "rain", "alert", "sun"};
    private static final int[] LAYOUTS = {R.layout.widget, R.layout.w_now, R.layout.w_hours, R.layout.w_week, R.layout.w_rain, R.layout.w_alert, R.layout.w_sun};
    /** The tab of the app opened by a tap. */
    private static final String[] VIEWS = {"oggi", "oggi", "oggi", "oggi", "mappa", "mappa", "aria"};
    static final long HOUR = 3600_000L;

    private Widgets() { }

    static int[] ids(Context c, Class<?> cls) {
        int[] ids = AppWidgetManager.getInstance(c).getAppWidgetIds(new ComponentName(c, cls));
        return ids == null ? new int[0] : ids;
    }

    static boolean has(Context c, Class<?> cls) { return ids(c, cls).length > 0; }

    static void showUpdating(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        for (int k = 0; k < ALL.length; k++) {
            if (ALL[k] == WNow.class) continue;  // no room for the update time there
            RemoteViews rv = new RemoteViews(c.getPackageName(), LAYOUTS[k]);
            rv.setTextViewText(R.id.w_upd, "Aggiorno…");
            for (int id : ids(c, ALL[k])) m.partiallyUpdateAppWidget(id, rv);
        }
    }

    static void redraw(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        for (int k = 0; k < ALL.length; k++) {
            try {
                for (int id : ids(c, ALL[k])) {
                    Bundle o = m.getAppWidgetOptions(id);
                    // in portrait the launcher gives the minimum width and the maximum height
                    int w = o == null ? 0 : o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
                    int h = o == null ? 0 : o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
                    m.updateAppWidget(id, build(c, k, w, h, System.currentTimeMillis()));
                }
            } catch (Exception e) { WeatherCore.logError(c, "widget " + KEYS[k], e); }
        }
    }

    /** w and h in dp, 0 when the launcher does not say. */
    static RemoteViews build(Context c, int k, int w, int h, long now) throws Exception {
        RemoteViews rv = new RemoteViews(c.getPackageName(), LAYOUTS[k]);
        SharedPreferences p = WeatherCore.prefs(c);
        rv.setTextViewText(R.id.w_place, p.getString("home_name", "GB Meteo"));
        rv.setOnClickPendingIntent(R.id.w_root, open(c, k));
        if (ALL[k] != WNow.class) {
            Intent r = new Intent(c, GBWidget.class).setAction(GBWidget.REFRESH);
            rv.setOnClickPendingIntent(R.id.w_refresh, PendingIntent.getBroadcast(c, 1, r, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        }
        boolean home = p.getString("home_name", null) != null;
        switch (KEYS[k]) {
            case "all": summary(rv, saved(p, "widget"), home, now); break;
            case "now": now(rv, saved(p, "widget"), saved(p, "week"), home, h, now); break;
            case "hours": hours(c, rv, saved(p, "widget"), home, w, h, now); break;
            case "week": week(c, rv, saved(p, "week"), home, w, h, now); break;
            case "rain": rain(c, rv, saved(p, "nowcast"), home, w, h, now); break;
            case "alert": alerts(rv, saved(p, "dpc"), home, h, now); break;
            default: sun(rv, saved(p, "sun"), saved(p, "air"), now);
        }
        return rv;
    }

    private static JSONObject saved(SharedPreferences p, String key) throws Exception {
        String s = p.getString(key, null);
        return s == null ? null : new JSONObject(s);
    }

    private static PendingIntent open(Context c, int k) {
        Intent i = new Intent(c, MainActivity.class).putExtra("view", VIEWS[k]);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(c, 10 + k, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** "HH:mm" of the phone; with the day in front when the data is older than half a day. */
    private static String updated(JSONObject o, long now) {
        long at = o.optLong("at", now);
        return new SimpleDateFormat(now - at > 12 * HOUR ? "dd/MM HH:mm" : "HH:mm", Locale.ITALY).format(new Date(at));
    }

    /** Formats in the time zone of the place, given as an offset in seconds. */
    static String local(String pattern, long ms, long off) {
        SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.ITALY);
        f.setTimeZone(TimeZone.getTimeZone("GMT"));
        return f.format(new Date(ms + off * 1000L));
    }

    private static void message(RemoteViews rv, boolean home) {
        rv.setViewVisibility(R.id.w_msg, View.VISIBLE);
        rv.setTextViewText(R.id.w_msg, waiting(home));
    }

    private static String waiting(boolean home) {
        return home ? "In attesa dei dati: serve la connessione." : "Apri l'app per scegliere la località.";
    }

    private static void summary(RemoteViews rv, JSONObject w, boolean home, long now) {
        if (w == null) { if (home) rv.setTextViewText(R.id.w_desc, "In attesa dei dati"); return; }
        rv.setTextViewText(R.id.w_temp, w.optString("temp", "--°"));
        rv.setTextViewText(R.id.w_desc, w.optString("desc", ""));
        rv.setTextViewText(R.id.w_feel, w.optString("feel", ""));
        rv.setTextViewText(R.id.w_hours, w.optString("hours", ""));
        rv.setTextViewText(R.id.w_rain, w.optString("rain", ""));
        rv.setImageViewResource(R.id.w_icon, WeatherCore.iconOf(w.optInt("cat", 3), w.optBoolean("night", false)));
        int n = w.optInt("n", 0);
        rv.setTextViewText(R.id.w_upd, "ore " + updated(w, now) + (n > 1 ? " · " + n + " fonti" : ""));
    }

    private static void now(RemoteViews rv, JSONObject w, JSONObject week, boolean home, int h, long now) throws Exception {
        boolean low = h > 0 && h < 100;  // one row of cells: only icon and temperature fit
        rv.setViewVisibility(R.id.w_place, low ? View.GONE : View.VISIBLE);
        rv.setViewVisibility(R.id.w_feel, low ? View.GONE : View.VISIBLE);
        if (w == null) { if (home) rv.setTextViewText(R.id.w_desc, "In attesa dei dati"); return; }
        rv.setTextViewText(R.id.w_temp, w.optString("temp", "--°"));
        rv.setTextViewText(R.id.w_desc, w.optString("desc", ""));
        rv.setImageViewResource(R.id.w_icon, WeatherCore.iconOf(w.optInt("cat", 3), w.optBoolean("night", false)));
        String line = w.optString("feel", "");
        if (week != null) {
            String today = local("yyyy-MM-dd", now, week.optLong("off"));
            JSONArray ds = week.getJSONArray("ds");
            for (int i = 0; i < ds.length(); i++) {
                JSONObject d = ds.getJSONObject(i);
                if (today.equals(d.optString("d"))) line = "Min " + d.optInt("lo") + "°  Max " + d.optInt("hi") + "°";
            }
        }
        // there is no update time here, so old data must say so
        if (now - w.optLong("at", now) > 3 * HOUR) line = "Dati delle " + updated(w, now);
        rv.setTextViewText(R.id.w_feel, line);
    }

    private static void hours(Context c, RemoteViews rv, JSONObject w, boolean home, int width, int height, long now) throws Exception {
        // one row of cells: the hours take the place of the header
        rv.setViewVisibility(R.id.w_head, height > 0 && height < 140 ? View.GONE : View.VISIBLE);
        rv.removeAllViews(R.id.w_list);
        JSONArray hs = w == null ? null : w.optJSONArray("hs");
        int max = width <= 0 ? 7 : Math.max(4, Math.min(12, (width - 20) / 44)), n = 0;
        for (int i = 0; hs != null && i < hs.length() && n < max; i++) {
            JSONObject o = hs.getJSONObject(i);
            long e = o.getLong("e");
            if (e + HOUR <= now) continue;
            RemoteViews it = new RemoteViews(c.getPackageName(), R.layout.w_hour);
            it.setTextViewText(R.id.i_h, e <= now ? "Ora" : o.getString("h"));
            it.setTextViewText(R.id.i_t, o.getInt("t") + "°");
            it.setTextViewText(R.id.i_w, o.optInt("w") >= 30 ? o.optInt("w") + "%" : "");
            it.setImageViewResource(R.id.i_icon, WeatherCore.iconOf(o.optInt("c", 3), o.optBoolean("n")));
            it.setContentDescription(R.id.i_icon, WeatherCore.CAT[o.optInt("c", 3)]);
            rv.addView(R.id.w_list, it);
            n++;
        }
        if (n == 0) message(rv, home); else rv.setTextViewText(R.id.w_upd, "ore " + updated(w, now));
    }

    private static void week(Context c, RemoteViews rv, JSONObject k, boolean home, int width, int height, long now) throws Exception {
        boolean narrow = width > 0 && width < 260;
        rv.removeAllViews(R.id.w_list);
        JSONArray ds = k == null ? null : k.optJSONArray("ds");
        int max = height <= 0 ? 5 : Math.max(2, Math.min(7, (height - 48) / 26)), n = 0;
        SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd", Locale.ITALY), out = new SimpleDateFormat(narrow ? "EEE d" : "EEEE d", Locale.ITALY);
        String today = k == null ? "" : local("yyyy-MM-dd", now, k.optLong("off"));
        for (int i = 0; ds != null && i < ds.length() && n < max; i++) {
            JSONObject o = ds.getJSONObject(i);
            String d = o.getString("d");
            if (d.compareTo(today) < 0) continue;
            String name = out.format(in.parse(d));
            name = d.equals(today) ? "Oggi" : name.substring(0, 1).toUpperCase(Locale.ITALY) + name.substring(1);
            RemoteViews it = new RemoteViews(c.getPackageName(), R.layout.w_day);
            it.setTextViewText(R.id.i_d, name);
            it.setTextViewText(R.id.i_w, o.optInt("w") >= 30 ? o.optInt("w") + "%" : "");
            it.setViewVisibility(R.id.i_w, narrow ? View.GONE : View.VISIBLE);
            it.setTextViewText(R.id.i_lo, o.getInt("lo") + "°");
            it.setTextViewText(R.id.i_hi, o.getInt("hi") + "°");
            it.setImageViewResource(R.id.i_icon, WeatherCore.iconOf(o.optInt("c", 3), false));
            it.setContentDescription(R.id.i_icon, WeatherCore.CAT[o.optInt("c", 3)]);
            rv.addView(R.id.w_list, it);
            n++;
        }
        if (n == 0) message(rv, home); else rv.setTextViewText(R.id.w_upd, "ore " + updated(k, now));
    }

    static final double WET = 0.1;  // mm in 15 minutes

    /** v: mm per quarter of an hour, the first quarter starting at e0. */
    static String rainText(double[] v, long e0, long off) {
        if (v.length == 0) return "Dati non aggiornati";
        boolean wet = v[0] >= WET;
        for (int i = 1; i < v.length; i++) {
            if ((v[i] >= WET) == wet) continue;
            String at = local("HH:mm", e0 + i * 900_000L, off);
            return wet ? "Piove, pausa verso le " + at : "Pioggia verso le " + at;
        }
        String end = local("HH:mm", e0 + v.length * 900_000L, off);
        return (wet ? "Piove almeno fino alle " : "Niente pioggia fino alle ") + end;
    }

    private static void rain(Context c, RemoteViews rv, JSONObject o, boolean home, int w, int h, long now) throws Exception {
        if (o == null) { rv.setTextViewText(R.id.w_desc, waiting(home)); return; }
        JSONArray a = o.getJSONArray("v");
        long e0 = o.getLong("e"), off = o.optLong("off");
        int skip = (int) Math.max(0, Math.min(a.length(), (now - e0) / 900_000L));
        double[] v = new double[a.length() - skip];
        for (int i = 0; i < v.length; i++) v[i] = a.optDouble(i + skip, 0);
        e0 += skip * 900_000L;
        rv.setTextViewText(R.id.w_upd, "ore " + updated(o, now));
        rv.setTextViewText(R.id.w_desc, rainText(v, e0, off));
        float d = c.getResources().getDisplayMetrics().density;
        rv.setImageViewBitmap(R.id.w_chart, rainChart(v, e0, off, d, Math.max(120, (w <= 0 ? 320 : w) - 28), Math.max(36, (h <= 0 ? 130 : h) - 74)));
        rv.setContentDescription(R.id.w_chart, "Grafico della pioggia ogni 15 minuti");
    }

    private static int rainColor(double mm) {  // hourly rate, the same steps as the map
        double r = mm * 4;
        return r >= 25 ? 0xFFFF5A5A : r >= 10 ? 0xFFFF9F40 : r >= 4 ? 0xFFFFE08A : 0xFF8FD0FF;
    }

    private static Bitmap rainChart(double[] v, long e0, long off, float d, int wdp, int hdp) {
        Bitmap b = Bitmap.createBitmap(Math.round(wdp * d), Math.round(hdp * d), Bitmap.Config.ARGB_8888);
        Canvas g = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float base = (hdp - 16) * d, step = v.length == 0 ? 0 : wdp * d / Math.max(4, v.length);
        double top = 1;  // mm in 15 minutes at full height; grows with heavier rain
        for (double x : v) top = Math.max(top, x);
        p.setColor(0x55FFFFFF);
        g.drawRect(0, base, wdp * d, base + d, p);
        p.setTextSize(11 * d);
        for (int i = 0; i < v.length; i++) {
            float x = i * step;
            if (v[i] >= 0.05) {
                p.setColor(rainColor(v[i]));
                float y = base - (float) Math.max(3 * d, v[i] / top * (base - 2 * d));
                g.drawRoundRect(x + 2 * d, y, x + step - 2 * d, base, 2 * d, 2 * d, p);
            }
            if (i % 4 == 0) {
                p.setColor(0xFFD9E2FF);
                g.drawText(local("HH:mm", e0 + i * 900_000L, off), x + 2 * d, (hdp - 3) * d, p);
            }
        }
        return b;
    }

    private static void alerts(RemoteViews rv, JSONObject o, boolean home, int height, long now) throws Exception {
        long day = 24 * HOUR;
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.ITALY);
        f.setTimeZone(TimeZone.getTimeZone("Europe/Rome"));
        int[] box = {R.id.a_0, R.id.a_1}, title = {R.id.a_0_t, R.id.a_1_t}, text = {R.id.a_0_d, R.id.a_1_d};
        int[] bg = {R.drawable.al_0, R.drawable.al_1, R.drawable.al_2, R.drawable.al_3};
        if (o != null) rv.setTextViewText(R.id.w_upd, "ore " + updated(o, now));
        for (int i = 0; i < 2; i++) {
            String label = i == 0 ? "Oggi" : "Domani";
            JSONObject a = o == null ? null : o.getJSONObject("days").optJSONObject(f.format(new Date(now + i * day)));
            int mx = 0;
            String t, s;
            if (o == null) { t = label; s = home ? "In attesa del bollettino" : "Scegli la località nell'app"; }
            else if (a == null) { t = label; s = i == 1 ? "Bollettino non ancora uscito" : "Bollettino non disponibile"; }
            else if (a.optBoolean("out")) { t = label; s = "Zona non coperta"; }
            else {
                int lt = a.optInt("lt"), lg = a.optInt("lg"), li = a.optInt("li");
                mx = Math.max(lt, Math.max(lg, li));
                t = label + (mx == 0 ? ": nessuna allerta" : ": allerta " + WeatherCore.NAMES[mx]);
                StringBuilder sb = new StringBuilder();
                if (lt > 0) sb.append(", temporali");
                if (lg > 0) sb.append(", frane e piogge");
                if (li > 0) sb.append(", fiumi");
                s = mx == 0 ? "Protezione Civile" : Character.toUpperCase(sb.charAt(2)) + sb.substring(3);
            }
            int ink = mx == 1 || mx == 2 ? 0xFF1A1A1A : 0xFFFFFFFF;
            rv.setInt(box[i], "setBackgroundResource", bg[mx]);
            rv.setTextViewText(title[i], t);
            rv.setTextViewText(text[i], s);
            rv.setViewVisibility(text[i], height > 0 && height < 145 ? View.GONE : View.VISIBLE);
            rv.setTextColor(title[i], ink);
            rv.setTextColor(text[i], ink);
        }
    }

    private static String aqi(int v) {  // European index, the same classes as the app
        return v <= 20 ? "Buona" : v <= 40 ? "Discreta" : v <= 60 ? "Moderata" : v <= 80 ? "Scadente" : v <= 100 ? "Molto scad." : "Pessima";
    }

    private static void sun(RemoteViews rv, JSONObject s, JSONObject a, long now) throws Exception {
        JSONObject d = s == null ? null : s.getJSONObject("days").optJSONObject(local("yyyy-MM-dd", now, s.optLong("off")));
        if (s != null) rv.setTextViewText(R.id.w_upd, updated(s, now));
        rv.setTextViewText(R.id.s_up, d == null ? "--" : d.optString("sr", "--"));
        rv.setTextViewText(R.id.s_dn, d == null ? "--" : d.optString("ss", "--"));
        rv.setTextViewText(R.id.s_uv, d == null || !d.has("uv") ? "--" : String.valueOf(d.getInt("uv")));
        rv.setTextViewText(R.id.s_aq, a == null || now - a.optLong("at") > 4 * HOUR ? "--" : aqi(a.getInt("aqi")));
    }
}
