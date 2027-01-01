package it.gbmeteo.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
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
        int code = c.getResponseCode();
        // busy or over-limit servers are as temporary as a missing network; other codes are faults to report
        if (code == 403 || code == 408 || code == 429 || code >= 500) throw new IOException("HTTP " + code);
        if (code != 200) throw new Exception("HTTP " + code);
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

    /** Called from the job thread. An IOException means no network or a busy server: nothing to report, the job tries again. */
    static void run(Context c) throws Exception {
        SharedPreferences p = prefs(c);
        String name = p.getString("home_name", null);
        if (name == null) return;
        String lat = p.getString("home_lat", "0"), lon = p.getString("home_lon", "0");
        JSONObject j = new JSONObject(get("https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon
                + "&current=temperature_2m,apparent_temperature,weather_code&hourly=temperature_2m,weather_code,precipitation_probability,wind_gusts_10m,snowfall,is_day&daily=sunrise,sunset,uv_index_max"
                + "&minutely_15=precipitation&forecast_hours=72&forecast_minutely_15=12&timezone=auto"));
        if (!sameHome(p, lat, lon)) return;  // the place changed meanwhile: another run follows
        storeNowcast(p, j);
        storeSun(p, j);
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
        long off = j.optLong("utc_offset_seconds", 0), h0 = hourStart(off);
        JSONArray hs = new JSONArray(), hwc = h.optJSONArray("weather_code"), hday = h.optJSONArray("is_day");
        for (int i = 0; i < ht.length() && i <= 12; i++) {
            if (htemp.isNull(i)) continue;
            hs.put(hour(ht.getString(i), h0 + i * Widgets.HOUR, htemp.optDouble(i), catOf(hwc == null ? 3 : hwc.optInt(i, 3)),
                    hday != null && hday.optInt(i, 1) == 0, hp == null ? 0 : hp.optInt(i, 0)));
        }
        // Widget: same multi-model average as the app; the single-model values above are only a fallback.
        JSONObject w = null;
        IOException retry = null;
        try { w = averaged(lat, lon, j.getJSONObject("minutely_15").optJSONArray("precipitation")); }
        catch (IOException e) { retry = e; }
        catch (Exception e) { logError(c, "media widget", e); }
        boolean keep = w == null && recentAverage(p);  // better than replacing it with a single model
        if (w == null) {
            w = new JSONObject();
            w.put("temp", t + "°").put("desc", d).put("cat", catOf(cur.optInt("weather_code", 3))).put("night", hday != null && hday.optInt(0, 1) == 0)
                    .put("feel", "Percepita " + feel + "°").put("hours", hours.toString()).put("rain", "").put("hs", hs);
        }
        if (!sameHome(p, lat, lon)) return;
        long now = System.currentTimeMillis();
        try { extras(c, p, lat, lon, now); } catch (IOException e) { retry = e; }
        catch (Exception e) { logError(c, "dati widget", e); }
        if (!sameHome(p, lat, lon)) return;
        if (!keep) storeWidget(c, w);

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
        if ((p.getBoolean("notify_alerts", false) || Widgets.has(c, Widgets.WAlert.class))
                && (p.getString("dpc", null) == null || now - p.getLong("last_alert_check", 0) > 3 * 3600_000L)) {
            p.edit().putLong("last_alert_check", now).apply();
            try { checkAlerts(c, name, Double.parseDouble(lat), Double.parseDouble(lon)); }
            catch (Exception e) {
                p.edit().putLong("last_alert_check", now - 3 * 3600_000L + 20 * 60_000L).apply();  // try again at the next round
                throw e;
            }
            Widgets.redraw(c);
        }
        if (retry != null) throw retry;
    }

    /** True if the widgets show a multi-model average less than three hours old. */
    static boolean recentAverage(SharedPreferences p) throws Exception {
        String s = p.getString("widget", null);
        if (s == null) return false;
        JSONObject o = new JSONObject(s);
        return o.optInt("n", 0) > 1 && System.currentTimeMillis() - o.optLong("at", 0) < 3 * 3600_000L;
    }

    static boolean sameHome(SharedPreferences p, String lat, String lon) {
        return lat.equals(p.getString("home_lat", "0")) && lon.equals(p.getString("home_lon", "0"));
    }

    /** Start of the current hour at a place with this offset from GMT (some zones are not on the full hour). */
    static long hourStart(long off) {
        long ms = System.currentTimeMillis() + off * 1000L;
        return ms - ms % Widgets.HOUR - off * 1000L;
    }

    static JSONObject hour(String time, long epoch, double t, int cat, boolean night, long wet) throws Exception {
        return new JSONObject().put("h", time.substring(11, 13)).put("e", epoch).put("t", Math.round(t)).put("c", cat).put("n", night).put("w", wet);
    }

    static void storeNowcast(SharedPreferences p, JSONObject j) throws Exception {
        JSONObject m = j.optJSONObject("minutely_15");
        if (m == null || m.optJSONArray("time") == null || m.getJSONArray("time").length() == 0) return;
        long off = j.optLong("utc_offset_seconds", 0);
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.ITALY);
        f.setTimeZone(TimeZone.getTimeZone("GMT"));
        long e = f.parse(m.getJSONArray("time").getString(0)).getTime() - off * 1000L;
        p.edit().putString("nowcast", new JSONObject().put("at", System.currentTimeMillis()).put("off", off).put("e", e)
                .put("v", m.getJSONArray("precipitation")).toString()).apply();
    }

    static void storeSun(SharedPreferences p, JSONObject j) throws Exception {
        JSONObject d = j.optJSONObject("daily");
        if (d == null) return;
        JSONArray t = d.getJSONArray("time"), sr = d.getJSONArray("sunrise"), ss = d.getJSONArray("sunset"), uv = d.optJSONArray("uv_index_max");
        JSONObject days = new JSONObject();
        for (int i = 0; i < t.length(); i++) {
            JSONObject o = new JSONObject();
            if (sr.optString(i).length() >= 16) o.put("sr", sr.getString(i).substring(11, 16));
            if (ss.optString(i).length() >= 16) o.put("ss", ss.getString(i).substring(11, 16));
            if (uv != null && !uv.isNull(i)) o.put("uv", Math.round(uv.getDouble(i)));
            days.put(t.getString(i), o);
        }
        p.edit().putString("sun", new JSONObject().put("at", System.currentTimeMillis()).put("off", j.optLong("utc_offset_seconds", 0)).put("days", days).toString()).apply();
    }

    static long savedAt(SharedPreferences p, String key) throws Exception {
        String s = p.getString(key, null);
        return s == null ? 0 : new JSONObject(s).optLong("at", 0);
    }

    /** Data that only some widgets show: downloaded only if they are on the home screen, and less often. */
    static void extras(Context c, SharedPreferences p, String lat, String lon, long now) throws Exception {
        if ((Widgets.has(c, Widgets.WWeek.class) || Widgets.has(c, Widgets.WNow.class)) && now - savedAt(p, "week") > 2 * 3600_000L) {
            JSONObject w = week(lat, lon);
            if (w != null && sameHome(p, lat, lon)) p.edit().putString("week", w.toString()).apply();
        }
        if (Widgets.has(c, Widgets.WSun.class) && now - savedAt(p, "air") > 3600_000L) {
            JSONObject a = new JSONObject(get("https://air-quality-api.open-meteo.com/v1/air-quality?latitude=" + lat + "&longitude=" + lon + "&current=european_aqi&timezone=auto")).getJSONObject("current");
            if (!a.isNull("european_aqi") && sameHome(p, lat, lon))
                p.edit().putString("air", new JSONObject().put("at", now).put("aqi", Math.round(a.getDouble("european_aqi"))).toString()).apply();
        }
    }

    /** The place of widgets and notifications; what was saved for the previous place is dropped. */
    static void setHome(Context c, String name, String lat, String lon) {
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor e = p.edit();
        if (!sameHome(p, lat, lon)) {
            for (String k : new String[]{"widget", "week", "nowcast", "sun", "air", "dpc", "last_alert_check"}) e.remove(k);
        }
        e.putString("home_name", name).putString("home_lat", lat).putString("home_lon", lon).apply();
        redrawWidgets(c);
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

    static final String[] MODELS = {"ecmwf_ifs025", "ecmwf_aifs025_single", "icon_seamless", "italia_meteo_arpae_icon_2i",
            "meteoswiss_icon_ch2", "meteofrance_seamless", "knmi_harmonie_arome_europe", "dmi_harmonie_arome_europe",
            "chmi_aladin_central_europe_2km", "ukmo_seamless", "gfs_seamless", "ncep_aigfs025", "gem_seamless", "jma_seamless",
            "cma_grapes_global"};
    static final String CORE = "ecmwf_ifs025,icon_seamless,italia_meteo_arpae_icon_2i,meteofrance_seamless,gfs_seamless,ukmo_seamless,gem_seamless";
    static final String[] CAT = {"Sereno", "Poco nuvoloso", "Parzialmente nuvoloso", "Coperto", "Nebbia", "Pioggerella", "Pioggia", "Neve", "Temporale"};

    /** Same categories as the app (wmoCat). */
    static int catOf(int c) {
        if (c >= 0 && c <= 3) return c;
        if (c == 45 || c == 48) return 4;
        if (c >= 51 && c <= 57) return 5;
        if ((c >= 61 && c <= 67) || (c >= 80 && c <= 82)) return 6;
        if ((c >= 71 && c <= 77) || c == 85 || c == 86) return 7;
        if (c >= 95) return 8;
        return 3;
    }

    /** One hour averaged over the models, as the app's hourAgg does (without the reliability weights). */
    static final class Agg { double t = Double.NaN, at = Double.NaN, wet; int cat = 3, n; boolean night; }

    static Agg agg(JSONObject h, int i) {
        Agg a = new Agg();
        double st = 0, sa = 0; int na = 0, np = 0, wet = 0;
        int[] cats = new int[MODELS.length];
        int nc = 0, dayVotes = 0, dayN = 0;
        for (int m = 0; m < MODELS.length; m++) {
            JSONArray t = h.optJSONArray("temperature_2m_" + MODELS[m]);
            if (t == null || t.isNull(i)) continue;
            st += t.optDouble(i); a.n++;
            JSONArray at = h.optJSONArray("apparent_temperature_" + MODELS[m]);
            if (at != null && !at.isNull(i)) { sa += at.optDouble(i); na++; }
            JSONArray pr = h.optJSONArray("precipitation_" + MODELS[m]);
            if (pr != null && !pr.isNull(i)) { np++; if (pr.optDouble(i) >= 0.1) wet++; }
            JSONArray wc = h.optJSONArray("weather_code_" + MODELS[m]);
            if (wc != null && !wc.isNull(i)) { cats[nc++] = catOf(wc.optInt(i)); }
            JSONArray dy = h.optJSONArray("is_day_" + MODELS[m]);
            if (dy != null && !dy.isNull(i)) { dayN++; dayVotes += dy.optInt(i); }
        }
        if (a.n == 0) return null;
        JSONArray dy0 = h.optJSONArray("is_day");
        if (dayN == 0 && dy0 != null && !dy0.isNull(i)) { dayN = 1; dayVotes = dy0.optInt(i); }
        a.t = st / a.n;
        if (na > 0) a.at = sa / na;
        a.wet = np > 0 ? (double) wet / np : 0;
        a.night = dayN > 0 && dayVotes * 2 < dayN;
        a.cat = vote(cats, nc, a.wet);
        return a;
    }

    /** Wet categories win when at least half the models expect rain; ties go to the worse weather, as in the app. */
    static int vote(int[] cats, int nc, double wet) {
        boolean anyWet = false, anyDry = false;
        for (int k = 0; k < nc; k++) { if (cats[k] >= 5) anyWet = true; else anyDry = true; }
        boolean useWet = (wet >= 0.5 && anyWet) || !anyDry;
        int[] count = new int[9];
        for (int k = 0; k < nc; k++) if ((cats[k] >= 5) == useWet) count[cats[k]]++;
        int best = -1;
        for (int k = 0; k < 9; k++) if (count[k] > 0 && (best < 0 || count[k] >= count[best])) best = k;
        return best < 0 ? 3 : best;
    }

    /** The multi-model hourly forecast, with the same fallback to the core models as the app. */
    static JSONObject models(String lat, String lon, String vars, String span) throws Exception {
        StringBuilder ms = new StringBuilder();
        for (String m : MODELS) { if (ms.length() > 0) ms.append(','); ms.append(m); }
        String base = "https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon
                + "&hourly=" + vars + "&" + span + "&timezone=auto&models=";
        try { return new JSONObject(get(base + ms)); }
        catch (Exception e) { return new JSONObject(get(base + CORE)); }
    }

    static JSONObject week(String lat, String lon) throws Exception {
        return weekOf(models(lat, lon, "temperature_2m,weather_code,precipitation", "forecast_days=7"), System.currentTimeMillis());
    }

    /** Days averaged over the models, as the app's srcDay and dayAgg do (without ARPAV and the reliability weights). */
    static JSONObject weekOf(JSONObject j, long now) throws Exception {
        JSONObject h = j.getJSONObject("hourly");
        JSONArray time = h.getJSONArray("time"), ds = new JSONArray();
        long off = j.optLong("utc_offset_seconds", 0);
        String today = Widgets.local("yyyy-MM-dd", now, off);
        int hourNow = Integer.parseInt(Widgets.local("HH", now, off));
        for (int from = 0; from < time.length(); ) {
            String day = time.getString(from).substring(0, 10);
            int to = from;
            while (to < time.length() && time.getString(to).startsWith(day)) to++;
            int need = day.equals(today) ? Math.max(1, Math.min(20, 23 - hourNow)) : 20;
            double lo = 0, hi = 0;
            int n = 0, wet = 0;
            int[] cats = new int[MODELS.length];
            for (String m : MODELS) {
                JSONArray t = h.optJSONArray("temperature_2m_" + m), pr = h.optJSONArray("precipitation_" + m), wc = h.optJSONArray("weather_code_" + m);
                if (t == null) continue;
                double mn = Double.MAX_VALUE, mx = -Double.MAX_VALUE, mm = 0;
                int[] all = new int[to - from], lit = new int[to - from], rainy = new int[to - from];
                int seen = 0, na = 0, nl = 0, nr = 0;
                boolean storm = false;
                for (int i = from; i < to; i++) {
                    if (t.isNull(i)) continue;
                    seen++;
                    mn = Math.min(mn, t.getDouble(i)); mx = Math.max(mx, t.getDouble(i));
                    if (pr != null && !pr.isNull(i)) mm += pr.getDouble(i);
                    if (wc == null || wc.isNull(i)) continue;
                    int cat = catOf(wc.getInt(i)), hh = Integer.parseInt(time.getString(i).substring(11, 13));
                    if (cat >= 5) { rainy[nr++] = cat; storm |= cat == 8; }
                    else { all[na++] = cat; if (hh >= 8 && hh <= 17) lit[nl++] = cat; }
                }
                if (seen < need) continue;
                cats[n++] = mm >= 1 ? (storm ? 8 : nr > 0 ? vote(rainy, nr, 1) : 6) : nl > 0 ? vote(lit, nl, 0) : vote(all, na, 0);
                if (mm >= 1) wet++;
                lo += mn; hi += mx;
            }
            if (n > 0) {
                double w = (double) wet / n;
                ds.put(new JSONObject().put("d", day).put("lo", Math.round(lo / n)).put("hi", Math.round(hi / n)).put("c", vote(cats, n, w)).put("w", Math.round(w * 100)));
            }
            from = to;
        }
        return ds.length() == 0 ? null : new JSONObject().put("at", now).put("off", off).put("ds", ds);
    }

    static JSONObject averaged(String lat, String lon, JSONArray minutely) throws Exception {
        return averagedOf(models(lat, lon, "temperature_2m,apparent_temperature,weather_code,precipitation,is_day", "past_hours=1&forecast_hours=14"), minutely);
    }

    static JSONObject averagedOf(JSONObject j, JSONArray minutely) throws Exception {
        JSONObject h = j.getJSONObject("hourly");
        JSONArray time = h.getJSONArray("time");
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH", Locale.ITALY);
        f.setTimeZone(TimeZone.getTimeZone("GMT"));
        String nowKey = f.format(new Date(System.currentTimeMillis() + j.optLong("utc_offset_seconds", 0) * 1000L));
        int i0 = -1;
        for (int i = 0; i < time.length(); i++) if (time.getString(i).startsWith(nowKey)) { i0 = i; break; }
        if (i0 < 0) return null;
        Agg c = agg(h, i0);
        if (c == null) return null;
        StringBuilder hours = new StringBuilder();
        String rain = null;
        long h0 = hourStart(j.optLong("utc_offset_seconds", 0));
        JSONArray hs = new JSONArray();
        for (int k = 0; k <= 12 && i0 + k < time.length(); k++) {
            Agg a = agg(h, i0 + k);
            if (a != null) hs.put(hour(time.getString(i0 + k), h0 + k * Widgets.HOUR, a.t, a.cat, a.night, Math.round(a.wet * 100)));
        }
        for (int k = 1; k <= 6 && i0 + k < time.length(); k++) {
            Agg a = agg(h, i0 + k);
            if (a == null) continue;
            String hh = time.getString(i0 + k).substring(11, 13);
            if (k <= 5) {
                if (hours.length() > 0) hours.append("   ");
                hours.append(hh).append(": ").append(Math.round(a.t)).append("°");
                if (a.wet >= 0.3) hours.append(" ").append(Math.round(a.wet * 100)).append("%");
            }
            if (rain == null && a.wet >= 0.5) rain = "Pioggia probabile verso le " + hh;
        }
        // the next two hours: 15-minute precipitation is more precise than the hourly vote
        if (minutely != null) {
            boolean now = minutely.optDouble(0, 0) >= 0.1;
            int hit = -1;
            for (int k = 1; k < minutely.length() && k < 8; k++) if (minutely.optDouble(k, 0) >= 0.2) { hit = k; break; }
            if (!now && hit > 0) rain = "Pioggia tra circa " + (hit * 15) + " minuti";
        }
        if (c.wet >= 0.5) rain = c.cat == 7 ? "Nevica ora" : "Piove ora";
        JSONObject w = new JSONObject();
        w.put("temp", Math.round(c.t) + "°").put("desc", CAT[c.cat]).put("cat", c.cat).put("night", c.night)
                .put("feel", Double.isNaN(c.at) ? "" : "Percepita " + Math.round(c.at) + "°")
                .put("hours", hours.toString()).put("rain", rain == null ? "Niente pioggia nelle prossime 6 ore" : rain)
                .put("n", c.n).put("hs", hs);
        return w;
    }

    /** From the page: what the app has just shown, if it is the home location. */
    static void widgetFromApp(Context c, double lat, double lon, String json) throws Exception {
        SharedPreferences p = prefs(c);
        String hl = p.getString("home_lat", null), ho = p.getString("home_lon", null);
        if (hl == null || ho == null) return;
        if (Math.abs(Double.parseDouble(hl) - lat) > 0.01 || Math.abs(Double.parseDouble(ho) - lon) > 0.01) return;
        JSONObject w = new JSONObject(json), week = w.optJSONObject("week");
        w.remove("week");
        if (week != null && week.optJSONArray("ds") != null && week.getJSONArray("ds").length() > 0)
            p.edit().putString("week", week.put("at", System.currentTimeMillis()).toString()).apply();
        storeWidget(c, w);
    }

    static void storeWidget(Context c, JSONObject w) throws Exception {
        w.put("at", System.currentTimeMillis());
        prefs(c).edit().putString("widget", w.toString()).apply();
        redrawWidgets(c);
    }

    static int iconOf(int cat, boolean night) {
        switch (cat) {
            case 0: return night ? R.drawable.ic_w_moon : R.drawable.ic_w_sun;
            case 1: case 2: return night ? R.drawable.ic_w_partly_night : R.drawable.ic_w_partly;
            case 4: return R.drawable.ic_w_fog;
            case 5: case 6: return R.drawable.ic_w_rain;
            case 7: return R.drawable.ic_w_snow;
            case 8: return R.drawable.ic_w_storm;
            default: return R.drawable.ic_w_cloud;
        }
    }

    static void redrawWidgets(Context c) { Widgets.redraw(c); }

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
        long nowMs = System.currentTimeMillis();
        String today = f.format(new Date(nowMs)), yesterday = f.format(new Date(nowMs - 86400_000L)),
                tomorrow = f.format(new Date(nowMs + 86400_000L));
        String sd = stamp.substring(0, 8);
        JSONObject days = new JSONObject();
        // the bulletin covers its own day ("today") and the next ("tomorrow")
        if (sd.equals(today)) {
            alertFor(c, place, lat, lon, stamp, "today", today, "Oggi", 2, days);
            alertFor(c, place, lat, lon, stamp, "tomorrow", tomorrow, "Domani", 3, days);
        } else if (sd.equals(yesterday)) {
            alertFor(c, place, lat, lon, stamp, "tomorrow", today, "Oggi", 2, days);
        }
        prefs(c).edit().putString("dpc", new JSONObject().put("at", nowMs).put("days", days).toString()).apply();
    }

    static void alertFor(Context c, String place, double lat, double lon, String stamp, String part, String date, String label, int nid, JSONObject days) throws Exception {
        JSONArray feats = new JSONObject(get("https://raw.githubusercontent.com/" + DPC + "/master/files/geojson/" + stamp + "_" + part + ".json")).getJSONArray("features");
        days.put(date, new JSONObject().put("out", true));  // replaced below when the place is inside a zone
        for (int i = 0; i < feats.length(); i++) {
            JSONObject ft1 = feats.getJSONObject(i);
            if (!contains(ft1.optJSONObject("geometry"), lon, lat)) continue;
            JSONObject pr = ft1.optJSONObject("properties");
            if (pr == null) return;
            int lt = level(pr.optString("Per rischio temporali")), lg = level(pr.optString("Per rischio idrogeologico")), li = level(pr.optString("Per rischio idraulico"));
            days.put(date, new JSONObject().put("lt", lt).put("lg", lg).put("li", li));
            if (!prefs(c).getBoolean("notify_alerts", false)) return;  // only the widget asked for it
            int mx = Math.max(lt, Math.max(lg, li));
            SharedPreferences p = prefs(c);
            // one notification per day, again only if a later bulletin raises the level
            if (mx >= 1 && mx > p.getInt("alert_" + date, 0)) {
                StringBuilder sb = new StringBuilder(label + " a " + place + ":");
                if (lt > 0) sb.append(" allerta ").append(NAMES[lt]).append(" per temporali.");
                if (lg > 0) sb.append(" allerta ").append(NAMES[lg]).append(" per frane e piogge.");
                if (li > 0) sb.append(" allerta ").append(NAMES[li]).append(" per i fiumi.");
                notify(c, nid, label + ": allerta " + NAMES[mx] + " della Protezione Civile", sb.toString());
                p.edit().putInt("alert_" + date, mx).apply();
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
