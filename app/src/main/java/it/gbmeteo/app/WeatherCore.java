package it.gbmeteo.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.widget.RemoteViews;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/** Background work shared by the periodic job and the widget: refresh the widget, rain and alert notifications. */
public final class WeatherCore {
    static final int JOB_PERIODIC = 42, JOB_NOW = 43;
    static final String CH = "gbmeteo_avvisi";
    private static final String DPC = "pcm-dpc/DPC-Bollettini-Criticita-Idrogeologica-Idraulica";

    private WeatherCore() { }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("gbmeteo", Context.MODE_PRIVATE); }

    /** Keeps the last error (with time and stack) so the app can show it and GB can send it. */
    static void logError(Context c, String where, Throwable t) {
        StringBuilder sb = new StringBuilder(new SimpleDateFormat("dd/MM HH:mm", Locale.ITALY).format(new Date()))
                .append(" v").append(BuildConfig.VERSION_NAME).append(" Android ").append(Build.VERSION.RELEASE)
                .append(" ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n").append(where);
        if (t != null) {
            java.io.StringWriter w = new java.io.StringWriter();
            t.printStackTrace(new java.io.PrintWriter(w));
            String st = w.toString();
            sb.append("\n").append(st.length() > 3000 ? st.substring(0, 3000) : st);
        }
        prefs(c).edit().putString("last_error", sb.toString()).commit();
    }

    static void schedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null || js.getPendingJob(JOB_PERIODIC) != null) return;
        js.schedule(new JobInfo.Builder(JOB_PERIODIC, new ComponentName(c, WeatherJob.class))
                .setPeriodic(30 * 60 * 1000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build());
    }

    static void runNow(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        js.schedule(new JobInfo.Builder(JOB_NOW, new ComponentName(c, WeatherJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setOverrideDeadline(2000)
                .build());
    }

    static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "GBMeteo/" + BuildConfig.VERSION_NAME + " (Android)");
        if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
        InputStream in = c.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[32768];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toString("UTF-8");
    }

    static String desc(int code) {
        if (code == 0) return "Sereno";
        if (code == 1) return "Poco nuvoloso";
        if (code == 2) return "Parzialmente nuvoloso";
        if (code == 3) return "Coperto";
        if (code == 45 || code == 48) return "Nebbia";
        if (code >= 51 && code <= 57) return "Pioggerella";
        if ((code >= 61 && code <= 67) || (code >= 80 && code <= 82)) return "Pioggia";
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return "Neve";
        if (code >= 95) return "Temporale";
        return "Nuvoloso";
    }

    /** Called from the job thread. */
    static void run(Context c) throws Exception {
        SharedPreferences p = prefs(c);
        String name = p.getString("home_name", null);
        if (name == null) return;
        String lat = p.getString("home_lat", "0"), lon = p.getString("home_lon", "0");
        JSONObject j = new JSONObject(get("https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon
                + "&current=temperature_2m,apparent_temperature,weather_code&hourly=temperature_2m,weather_code,precipitation_probability,wind_gusts_10m,snowfall"
                + "&minutely_15=precipitation&forecast_hours=72&forecast_minutely_15=8&timezone=auto"));
        JSONObject cur = j.getJSONObject("current");
        long t = Math.round(cur.optDouble("temperature_2m", 0));
        long feel = Math.round(cur.optDouble("apparent_temperature", 0));
        String d = desc(cur.optInt("weather_code", 3));
        StringBuilder hours = new StringBuilder();
        JSONObject h = j.getJSONObject("hourly");
        JSONArray ht = h.getJSONArray("time"), htemp = h.getJSONArray("temperature_2m"), hp = h.optJSONArray("precipitation_probability");
        for (int i = 1; i < ht.length() && i <= 5; i++) {
            if (hours.length() > 0) hours.append("   ");
            hours.append(ht.getString(i).substring(11, 13)).append(": ").append(Math.round(htemp.optDouble(i, 0))).append("°");
            if (hp != null && hp.optInt(i, 0) >= 30) hours.append(" ").append(hp.optInt(i, 0)).append("%");
        }
        String upd = new SimpleDateFormat("HH:mm", Locale.ITALY).format(new Date());
        updateWidgets(c, name, t + "°", d, "Percepita " + feel + "°", hours.toString(), "Aggiornato alle " + upd);

        long now = System.currentTimeMillis();
        if (p.getBoolean("notify_rain", false)) {
            JSONArray mp = j.getJSONObject("minutely_15").getJSONArray("precipitation");
            double first = mp.optDouble(0, 0);
            int hit = -1;
            for (int i = 1; i < mp.length() && i <= 4; i++) if (mp.optDouble(i, 0) >= 0.2) { hit = i; break; }
            if (first < 0.1 && hit > 0 && now - p.getLong("last_rain", 0) > 2 * 3600_000L) {
                notify(c, 1, "Pioggia in arrivo", "A " + name + " inizia a piovere tra circa " + (hit * 15) + " minuti.");
                p.edit().putLong("last_rain", now).apply();
            }
        }
        if (p.getBoolean("notify_rain", false) || p.getBoolean("notify_alerts", false)) {
            try { checkThresholds(c, name, j); } catch (Exception e) { logError(c, "soglie", e); }
        }
        if (p.getBoolean("notify_alerts", false) && now - p.getLong("last_alert_check", 0) > 3 * 3600_000L) {
            p.edit().putLong("last_alert_check", now).apply();
            checkAlerts(c, name, Double.parseDouble(lat), Double.parseDouble(lon));
        }
    }

    /** Personal thresholds set in the app (frost, heat, wind, snow): one notification per type and day. */
    static void checkThresholds(Context c, String place, JSONObject j) throws Exception {
        String raw = prefs(c).getString("thresholds", null);
        JSONObject th = raw == null ? new JSONObject("{\"frost\":{\"on\":true,\"v\":0},\"heat\":{\"on\":true,\"v\":33},\"wind\":{\"on\":true,\"v\":60},\"snow\":{\"on\":true}}") : new JSONObject(raw);
        JSONObject h = j.getJSONObject("hourly");
        JSONArray time = h.getJSONArray("time"), t = h.getJSONArray("temperature_2m");
        JSONArray g = h.optJSONArray("wind_gusts_10m"), sn = h.optJSONArray("snowfall"), wc = h.optJSONArray("weather_code");
        String[][] types = {{"frost", "Gelo"}, {"heat", "Caldo"}, {"wind", "Vento forte"}, {"snow", "Neve"}};
        SharedPreferences p = prefs(c);
        for (int k = 0; k < types.length; k++) {
            JSONObject o = th.optJSONObject(types[k][0]);
            if (o == null || !o.optBoolean("on", false)) continue;
            double v = o.optDouble("v", 0);
            for (int i = 0; i < time.length() && i < 48; i++) {
                String msg = null;
                double ti = t.optDouble(i, Double.NaN);
                if (k == 0 && ti <= v) msg = "Temperatura fino a " + Math.round(ti) + "°";
                if (k == 1 && ti >= v) msg = "Temperatura fino a " + Math.round(ti) + "°";
                if (k == 2 && g != null && g.optDouble(i, 0) >= v) msg = "Raffiche fino a " + Math.round(g.optDouble(i, 0)) + " km/h";
                if (k == 3 && ((sn != null && sn.optDouble(i, 0) >= 0.2) || (wc != null && ((wc.optInt(i, 0) >= 71 && wc.optInt(i, 0) <= 77) || wc.optInt(i, 0) == 85 || wc.optInt(i, 0) == 86)))) msg = "Prevista neve";
                if (msg == null) continue;
                String ts = time.getString(i), day = ts.substring(0, 10), key = "th_" + types[k][0];
                if (day.equals(p.getString(key, ""))) break;
                notify(c, 10 + k, types[k][1] + " a " + place, msg + " il " + day.substring(8, 10) + "/" + day.substring(5, 7) + " alle " + ts.substring(11, 16) + ".");
                p.edit().putString(key, day).apply();
                break;
            }
        }
    }

    static void updateWidgets(Context c, String place, String temp, String desc, String feel, String hours, String upd) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, GBWidget.class));
        if (ids == null || ids.length == 0) return;
        RemoteViews rv = new RemoteViews(c.getPackageName(), R.layout.widget);
        rv.setTextViewText(R.id.w_place, place);
        rv.setTextViewText(R.id.w_temp, temp);
        rv.setTextViewText(R.id.w_desc, desc);
        rv.setTextViewText(R.id.w_feel, feel);
        rv.setTextViewText(R.id.w_hours, hours);
        rv.setTextViewText(R.id.w_upd, upd);
        rv.setOnClickPendingIntent(R.id.w_root, openApp(c));
        m.updateAppWidget(ids, rv);
    }

    static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void notify(Context c, int id, String title, String text) {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CH, "Pioggia e allerte", NotificationManager.IMPORTANCE_DEFAULT));
        Notification n = new Notification.Builder(c, CH)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(openApp(c))
                .setAutoCancel(true)
                .build();
        nm.notify(id, n);
    }

    static int level(String t) {
        if (t == null) return 0;
        String s = t.toLowerCase(Locale.ITALY);
        if (s.contains("allerta rossa")) return 3;
        if (s.contains("allerta arancione")) return 2;
        if (s.contains("allerta gialla")) return 1;
        return 0;
    }

    static final String[] NAMES = {"", "gialla", "arancione", "rossa"};

    static void checkAlerts(Context c, String place, double lat, double lon) throws Exception {
        JSONArray root = new JSONObject(get("https://api.github.com/repos/" + DPC + "/git/trees/master")).getJSONArray("tree");
        String filesUrl = null;
        for (int i = 0; i < root.length(); i++) if ("files".equals(root.getJSONObject(i).optString("path"))) filesUrl = root.getJSONObject(i).optString("url");
        if (filesUrl == null) return;
        JSONArray ft = new JSONObject(get(filesUrl)).getJSONArray("tree");
        String stamp = null;
        for (int i = 0; i < ft.length(); i++) {
            String pth = ft.getJSONObject(i).optString("path");
            if (pth.matches("\\d{8}_\\d{4}\\.json")) { String s = pth.substring(0, 13); if (stamp == null || s.compareTo(stamp) > 0) stamp = s; }
        }
        if (stamp == null) return;
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.ITALY);
        f.setTimeZone(TimeZone.getTimeZone("Europe/Rome"));
        String today = f.format(new Date());
        String day;
        if (stamp.startsWith(today)) day = "today";
        else if (stamp.substring(0, 8).equals(f.format(new Date(System.currentTimeMillis() - 86400_000L)))) day = "tomorrow";
        else return;
        JSONArray feats = new JSONObject(get("https://raw.githubusercontent.com/" + DPC + "/master/files/geojson/" + stamp + "_" + day + ".json")).getJSONArray("features");
        for (int i = 0; i < feats.length(); i++) {
            JSONObject ft1 = feats.getJSONObject(i);
            if (!contains(ft1.optJSONObject("geometry"), lon, lat)) continue;
            JSONObject pr = ft1.optJSONObject("properties");
            if (pr == null) return;
            int lt = level(pr.optString("Per rischio temporali")), lg = level(pr.optString("Per rischio idrogeologico")), li = level(pr.optString("Per rischio idraulico"));
            int mx = Math.max(lt, Math.max(lg, li));
            String key = stamp + day + mx;
            SharedPreferences p = prefs(c);
            if (mx >= 1 && !key.equals(p.getString("last_alert", ""))) {
                StringBuilder sb = new StringBuilder("Oggi a " + place + ":");
                if (lt > 0) sb.append(" allerta ").append(NAMES[lt]).append(" per temporali.");
                if (lg > 0) sb.append(" allerta ").append(NAMES[lg]).append(" per frane e piogge.");
                if (li > 0) sb.append(" allerta ").append(NAMES[li]).append(" per i fiumi.");
                notify(c, 2, "Allerta " + NAMES[mx] + " della Protezione Civile", sb.toString());
                p.edit().putString("last_alert", key).apply();
            }
            return;
        }
    }

    static boolean contains(JSONObject g, double x, double y) throws Exception {
        if (g == null) return false;
        String type = g.optString("type");
        JSONArray co = g.optJSONArray("coordinates");
        if (co == null) return false;
        if ("Polygon".equals(type)) return inPoly(co, x, y);
        if ("MultiPolygon".equals(type)) { for (int i = 0; i < co.length(); i++) if (inPoly(co.getJSONArray(i), x, y)) return true; }
        return false;
    }

    static boolean inPoly(JSONArray poly, double x, double y) throws Exception {
        if (poly.length() == 0 || !inRing(poly.getJSONArray(0), x, y)) return false;
        for (int i = 1; i < poly.length(); i++) if (inRing(poly.getJSONArray(i), x, y)) return false;
        return true;
    }

    static boolean inRing(JSONArray r, double x, double y) throws Exception {
        boolean in = false;
        for (int i = 0, j = r.length() - 1; i < r.length(); j = i++) {
            double xi = r.getJSONArray(i).getDouble(0), yi = r.getJSONArray(i).getDouble(1);
            double xj = r.getJSONArray(j).getDouble(0), yj = r.getJSONArray(j).getDouble(1);
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) in = !in;
        }
        return in;
    }
}
