package no.grotbekklia.vaer;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.location.Location;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

/** Viser nettappen i fullskjerm, og tar imot sted og værdata fra den til widgeten. */
public class MainActivity extends Activity {
    private static final int REQ_LOC = 1;
    private WebView web;
    private String pendingOrigin;
    private GeolocationPermissions.Callback pendingCallback;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        web = new WebView(this);
        web.setBackgroundColor(Color.TRANSPARENT);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setGeolocationEnabled(true);
        s.setUserAgentString(s.getUserAgentString() + " SjekkVaeretApp/1.0");

        web.addJavascriptInterface(new Bridge(), "AndroidApp");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if ("https".equals(u.getScheme()) && "seriksso-maker.github.io".equals(u.getHost())
                        && u.getPath() != null && u.getPath().startsWith(BuildConfig.APP_PATH)) {
                    return false;
                }
                openExternal(u.toString());
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                if (hasLocation()) {
                    cb.invoke(origin, true, false);
                } else {
                    pendingOrigin = origin;
                    pendingCallback = cb;
                    askLocation();
                }
            }
        });

        if (saved != null) web.restoreState(saved);
        else web.loadUrl(BuildConfig.APP_URL);

        if (!hasLocation()) askLocation();
        else saveDeviceLocationIfNone();
    }

    private void openExternal(String url) {
        try {
            Intent i = url.startsWith("intent:") ? Intent.parseUri(url, Intent.URI_INTENT_SCHEME) : new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception ignored) {}
    }

    private boolean hasLocation() {
        return checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void askLocation() {
        requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOC);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (code != REQ_LOC) return;
        boolean ok = hasLocation();
        if (pendingCallback != null) {
            pendingCallback.invoke(pendingOrigin, ok, false);
            pendingCallback = null;
        }
        if (ok) saveDeviceLocationIfNone();
    }

    /** Hvis appen ikke har sendt noe sted ennå, bruk telefonens siste kjente posisjon for widgeten. */
    private void saveDeviceLocationIfNone() {
        if (Store.hasPlace(this)) return;
        final Location l = WeatherWidget.lastKnown(this);
        if (l == null) return;
        Store.savePlace(this, "Din posisjon", l.getLatitude(), l.getLongitude(), false);
        WeatherWidget.requestUpdate(this);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
    }

    @Override
    protected void onPause() {
        web.onPause();
        super.onPause();
    }

    /** Kalles fra nettappen: window.AndroidApp.update(JSON.stringify({name, lat, lon, temp, snow})) */
    private class Bridge {
        @JavascriptInterface
        public void update(String json) {
            try {
                JSONObject j = new JSONObject(json);
                if (j.has("lat") && j.has("lon")) {
                    Store.savePlace(MainActivity.this, j.optString("name", "Din posisjon"), j.getDouble("lat"), j.getDouble("lon"), true);
                }
                if (j.has("temp") && !j.isNull("temp")) {
                    double snow = j.has("snow") && !j.isNull("snow") ? j.getDouble("snow") : Double.NaN;
                    Store.saveWeather(MainActivity.this, j.getDouble("temp"), snow, null, System.currentTimeMillis(), true);
                }
                WeatherWidget.requestUpdate(MainActivity.this);
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public boolean isApp() { return true; }
    }
}
