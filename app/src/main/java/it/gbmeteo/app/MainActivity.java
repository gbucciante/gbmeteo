package it.gbmeteo.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.webkit.WebViewAssetLoader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net";
    private WebView web;
    private GeolocationPermissions.Callback geoCallback;
    private String geoOrigin;
    private long lastRebuild;
    private int rebuilds;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        installCrashLog(this);
        buildWeb(savedInstanceState);
        try { WeatherCore.schedule(this); } catch (Throwable t) { WeatherCore.logError(this, "schedule", t); }
    }

    /** Records any crash so the next launch can show what went wrong instead of failing silently. */
    static void installCrashLog(final android.content.Context ctx) {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        if (prev instanceof CrashLog) return;
        Thread.setDefaultUncaughtExceptionHandler(new CrashLog(ctx.getApplicationContext(), prev));
    }

    static final class CrashLog implements Thread.UncaughtExceptionHandler {
        final android.content.Context c; final Thread.UncaughtExceptionHandler prev;
        CrashLog(android.content.Context c, Thread.UncaughtExceptionHandler prev) { this.c = c; this.prev = prev; }
        @Override public void uncaughtException(Thread t, Throwable e) {
            try { WeatherCore.logError(c, "crash " + t.getName(), e); } catch (Throwable ignored) { }
            if (prev != null) prev.uncaughtException(t, e);
        }
    }

    private void buildWeb(Bundle savedInstanceState) {
        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setGeolocationEnabled(true);
        web.addJavascriptInterface(new Bridge(), "GBNative");

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .addPathHandler("/res/", new WebViewAssetLoader.ResourcesPathHandler(this))  // widget previews
                .build();

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return loader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                WeatherCore.logError(MainActivity.this, "webview " + (detail.didCrash() ? "crash" : "memoria esaurita"), null);
                long now = System.currentTimeMillis();
                if (now - lastRebuild < 20000) rebuilds++; else rebuilds = 0;
                lastRebuild = now;
                if (view == web && rebuilds < 3) {
                    ((android.view.ViewGroup) view.getParent()).removeView(view);
                    view.destroy();
                    web = null;
                    buildWeb(null);
                } else if (view == web) {
                    finish();
                }
                return true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (HOST.equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                if (hasLocation()) {
                    callback.invoke(origin, true, false);
                } else {
                    geoCallback = callback;
                    geoOrigin = origin;
                    requestPermissions(new String[]{
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION}, 1);
                }
            }
        });

        if (savedInstanceState != null && web.restoreState(savedInstanceState) != null) return;
        String view = getIntent() == null ? null : getIntent().getStringExtra("view");  // the tab a widget asks for
        web.loadUrl("https://" + HOST + "/assets/index.html" + (view != null && view.matches("[a-z]+") ? "#" + view : ""));
    }

    /** Small bridge for the page: app version, and downloads from sites that block browser pages (CORS). */
    private class Bridge {
        @JavascriptInterface
        public String version() { return BuildConfig.VERSION_NAME; }

        @JavascriptInterface
        public void setHome(String name, double lat, double lon) {
            WeatherCore.setHome(MainActivity.this, name, String.valueOf(lat), String.valueOf(lon));
            safeRun();
        }

        @JavascriptInterface
        public void setNotify(boolean rain, boolean alerts) {
            WeatherCore.prefs(MainActivity.this).edit().putBoolean("notify_rain", rain).putBoolean("notify_alerts", alerts)
                    .putLong("last_alert_check", 0).apply();
            if ((rain || alerts) && android.os.Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2));
            }
            safeRun();
        }

        private void safeRun() {
            try { WeatherCore.schedule(MainActivity.this); WeatherCore.runNow(MainActivity.this); }
            catch (Throwable t) { WeatherCore.logError(MainActivity.this, "job", t); }
        }

        /** The page sends what it shows, so the widget matches the app (only for the home location). */
        @JavascriptInterface
        public void setWidget(double lat, double lon, String json) {
            try { WeatherCore.widgetFromApp(MainActivity.this, lat, lon, json); }
            catch (Throwable t) { WeatherCore.logError(MainActivity.this, "widget", t); }
        }

        /** Asks Android to put a widget of the series on the home screen; false if the launcher cannot. */
        @JavascriptInterface
        public boolean pinWidget(String key) {
            try {
                android.appwidget.AppWidgetManager m = android.appwidget.AppWidgetManager.getInstance(MainActivity.this);
                int k = java.util.Arrays.asList(Widgets.KEYS).indexOf(key);
                return k >= 0 && m.isRequestPinAppWidgetSupported()
                        && m.requestPinAppWidget(new android.content.ComponentName(MainActivity.this, Widgets.ALL[k]), null, null);
            } catch (Throwable t) { WeatherCore.logError(MainActivity.this, "widget", t); return false; }
        }

        @JavascriptInterface
        public void setThresholds(String json) {
            WeatherCore.prefs(MainActivity.this).edit().putString("thresholds", json).apply();
        }

        @JavascriptInterface
        public void shareImage(String base64, String text) {
            try {
                byte[] png = android.util.Base64.decode(base64, android.util.Base64.DEFAULT);
                java.io.File dir = new java.io.File(getCacheDir(), "share");
                dir.mkdirs();
                java.io.File f = new java.io.File(dir, "gbmeteo.png");
                java.io.FileOutputStream o = new java.io.FileOutputStream(f);
                o.write(png);
                o.close();
                final Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("image/png");
                i.putExtra(Intent.EXTRA_STREAM, Uri.parse("content://" + ShareProvider.AUTH + "/gbmeteo.png?t=" + System.currentTimeMillis()));
                i.putExtra(Intent.EXTRA_TEXT, text);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                runOnUiThread(() -> startActivity(Intent.createChooser(i, "Condividi la previsione")));
            } catch (Throwable t) { WeatherCore.logError(MainActivity.this, "share", t); }
        }

        @JavascriptInterface
        public String lastError() { return WeatherCore.prefs(MainActivity.this).getString("last_error", ""); }

        @JavascriptInterface
        public void clearError() { WeatherCore.prefs(MainActivity.this).edit().remove("last_error").apply(); }

        @JavascriptInterface
        public String notifState() {
            android.content.SharedPreferences p = WeatherCore.prefs(MainActivity.this);
            JSONObject o = new JSONObject();
            try {
                o.put("home", p.getString("home_name", ""));
                o.put("rain", p.getBoolean("notify_rain", false));
                o.put("alerts", p.getBoolean("notify_alerts", false));
                o.put("perm", android.os.Build.VERSION.SDK_INT < 33
                        || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED);
            } catch (Exception ignored) { }
            return o.toString();
        }

        @JavascriptInterface
        public void get(final String url, final String callbackId) {
            new Thread(() -> {
                String body = null, error = null;
                try {
                    URL u = new URL(url);
                    String host = u.getHost();
                    boolean radar = host.equals("radar-api.protezionecivile.it");
                    if (!"https".equals(u.getProtocol()) || !(radar || host.equals("aviationweather.gov") || host.equals("dati.venezia.it") || host.equals("webservices.ingv.it") || host.equals("arpa.veneto.it") || host.endsWith(".arpa.veneto.it"))) {
                        throw new Exception("host non permesso");
                    }
                    HttpURLConnection c = (HttpURLConnection) u.openConnection();
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(20000);
                    c.setRequestProperty("User-Agent", "GBMeteo/" + BuildConfig.VERSION_NAME + " (Android)");
                    if (radar) {
                        c.setRequestProperty("Origin", "https://radar.protezionecivile.it");
                        c.setRequestProperty("Referer", "https://radar.protezionecivile.it/");
                    }
                    if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
                    InputStream in = c.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    in.close();
                    byte[] bytes = out.toByteArray();
                    String head = new String(bytes, 0, Math.min(200, bytes.length), "ISO-8859-1");
                    Matcher m = Pattern.compile("encoding=[\"']([A-Za-z0-9_-]+)").matcher(head);
                    String cs = "UTF-8";
                    String ct = c.getContentType();
                    if (m.find()) cs = m.group(1);
                    else if (ct != null && ct.toLowerCase().contains("charset=")) cs = ct.substring(ct.toLowerCase().indexOf("charset=") + 8).trim();
                    body = new String(bytes, Charset.forName(cs));
                } catch (Exception e) {
                    error = e.getMessage() == null ? "errore" : e.getMessage();
                }
                final String js = "window.__gbNative&&window.__gbNative(" + JSONObject.quote(callbackId) + "," +
                        (body == null ? "null" : JSONObject.quote(body)) + "," + (error == null ? "null" : JSONObject.quote(error)) + ")";
                runOnUiThread(() -> { if (web != null) web.evaluateJavascript(js, null); });
            }).start();
        }
    }

    private boolean hasLocation() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 1 && geoCallback != null) {
            geoCallback.invoke(geoOrigin, hasLocation(), false);
            geoCallback = null;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.evaluateJavascript("window.gbResume&&gbResume()", null);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (web != null) web.saveState(outState);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }
}
