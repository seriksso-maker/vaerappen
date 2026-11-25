package no.grotbekklia.vaer;

import android.Manifest;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Widget på hjemskjermen: sted, temperatur, vær og nysnø neste 24 timer. Oppdateres hver halvtime. */
public class WeatherWidget extends AppWidgetProvider {

    /** Data fra appen regnes som ferske så lenge. Da beholdes appens snitt. */
    static final long APP_FRESH_MS = 20 * 60_000L;

    @Override
    public void onUpdate(Context ctx, AppWidgetManager mgr, int[] ids) {
        render(ctx);
        final PendingResult pr = goAsync();
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                refresh(app);
            } finally {
                pr.finish();
            }
        }).start();
    }

    /** Ber alle widgetene oppdatere seg (brukes når appen har sendt nye data). */
    static final Class<?>[] KINDS = { WeatherWidget.class, WidgetSmall.class, WidgetWide.class, WidgetLarge.class };

    static void requestUpdate(Context ctx) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        for (Class<?> k : KINDS) {
            int[] ids = mgr.getAppWidgetIds(new ComponentName(ctx, k));
            if (ids.length == 0) continue;
            Intent i = new Intent(ctx, k);
            i.setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE);
            i.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids);
            ctx.sendBroadcast(i);
            return; // én oppdatering tegner alle typene
        }
    }

    static void refresh(Context ctx) {
        if (!Store.hasPlace(ctx)) {
            Location l = lastKnown(ctx);
            if (l == null) return;
            String n = Forecast.placeName(l.getLatitude(), l.getLongitude());
            Store.savePlace(ctx, n != null ? n : "Din posisjon", l.getLatitude(), l.getLongitude(), false);
        }
        // Ikke hent på nytt oftere enn hvert 10. minutt for samme sted
        if (System.currentTimeMillis() - Store.fetchedAt(ctx) < 10 * 60_000L) { render(ctx); return; }
        double lat = Store.lat(ctx), lon = Store.lon(ctx);
        Forecast f = Forecast.fetch(lat, lon);
        if (Double.isNaN(f.temp) && f.symbol == null) return; // ingen nett: behold det vi har
        Store.markFetched(ctx);
        boolean appFresh = Store.weatherFromApp(ctx) && System.currentTimeMillis() - Store.when(ctx) < APP_FRESH_MS;
        if (appFresh) {
            // Behold temperaturen og snøen appen regnet ut (alle kildene), hent bare værsymbolet.
            Store.saveWeather(ctx, Store.temp(ctx), Store.snow(ctx), f.symbol, Store.when(ctx), true);
        } else {
            Store.saveWeather(ctx, f.temp, f.snow, f.symbol, System.currentTimeMillis(), false);
        }
        Store.saveDetail(ctx, f.hours.toString(), f.days.toString());
        render(ctx);
    }

    static Location lastKnown(Context ctx) {
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null;
        try {
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            Location best = null;
            for (String p : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    static String fmt1(double v) {
        String s = String.format(Locale.forLanguageTag("nb-NO"), "%.1f", v);
        if (s.equals("-0,0")) s = "0,0";
        return s.replace('-', '−');
    }

    static final int[][] HOUR_IDS = {
            { R.id.h1_time, R.id.h1_sym, R.id.h1_temp }, { R.id.h2_time, R.id.h2_sym, R.id.h2_temp },
            { R.id.h3_time, R.id.h3_sym, R.id.h3_temp }, { R.id.h4_time, R.id.h4_sym, R.id.h4_temp } };
    static final int[][] DAY_IDS = {
            { R.id.d1_name, R.id.d1_sym, R.id.d1_temp, R.id.d1_snow }, { R.id.d2_name, R.id.d2_sym, R.id.d2_temp, R.id.d2_snow },
            { R.id.d3_name, R.id.d3_sym, R.id.d3_temp, R.id.d3_snow }, { R.id.d4_name, R.id.d4_sym, R.id.d4_temp, R.id.d4_snow },
            { R.id.d5_name, R.id.d5_sym, R.id.d5_temp, R.id.d5_snow } };

    static int tempColor(double t) { return t > 0 ? 0xFFF08A73 : 0xFF6FB3E8; }

    static String fmt0(double v) {
        long r = Math.round(v);
        return (r < 0 ? "−" : "") + Math.abs(r);
    }

    static void render(Context ctx) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        Locale nb = Locale.forLanguageTag("nb-NO");
        String name = Store.name(ctx);
        double t = Store.temp(ctx), s = Store.snow(ctx);
        long when = Store.when(ctx);
        String sym = Forecast.emoji(Store.symbol(ctx));
        String updated = when > 0 ? "Oppdatert kl " + new SimpleDateFormat("HH:mm", nb).format(new Date(when))
                : !Store.hasPlace(ctx) ? "Åpne appen én gang" : "Henter varsel …";
        JSONArray hours, days;
        try { hours = new JSONArray(Store.hours(ctx)); days = new JSONArray(Store.days(ctx)); }
        catch (Exception e) { hours = new JSONArray(); days = new JSONArray(); }

        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(ctx, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        int[] layouts = { R.layout.widget, R.layout.widget_small, R.layout.widget_wide, R.layout.widget_large };
        for (int k = 0; k < KINDS.length; k++) {
            int[] ids = mgr.getAppWidgetIds(new ComponentName(ctx, KINDS[k]));
            if (ids.length == 0) continue;
            RemoteViews v = new RemoteViews(ctx.getPackageName(), layouts[k]);
            boolean small = k == 1;
            if (!small) v.setTextViewText(R.id.place, name != null ? name : BuildConfig.APP_NAME);
            if (!Double.isNaN(t)) {
                v.setTextViewText(R.id.temp, (small ? fmt0(t) : fmt1(t)) + "°");
                v.setTextColor(R.id.temp, tempColor(t));
            } else {
                v.setTextViewText(R.id.temp, "–°");
                v.setTextColor(R.id.temp, 0xFFFFFFFF);
            }
            v.setTextViewText(R.id.symbol, sym);
            String sv = Double.isNaN(s) ? "–" : fmt1(s);
            v.setTextViewText(R.id.snow, small ? "❄ " + sv : "❄ " + sv + " cm 24 t");
            if (k == 0 || k == 3) v.setTextViewText(R.id.updated, updated);
            if (k == 2 || k == 3) {
                for (int i = 0; i < HOUR_IDS.length; i++) {
                    JSONObject h = hours.optJSONObject(i);
                    if (h == null) { for (int id : HOUR_IDS[i]) v.setTextViewText(id, ""); continue; }
                    double ht = h.optDouble("temp");
                    v.setTextViewText(HOUR_IDS[i][0], new SimpleDateFormat("HH", nb).format(new Date(h.optLong("t"))));
                    v.setTextViewText(HOUR_IDS[i][1], Forecast.emoji(h.optString("sym")));
                    v.setTextViewText(HOUR_IDS[i][2], fmt0(ht) + "°");
                    v.setTextColor(HOUR_IDS[i][2], tempColor(ht));
                }
            }
            if (k == 3) {
                for (int i = 0; i < DAY_IDS.length; i++) {
                    JSONObject d = days.optJSONObject(i);
                    if (d == null) { for (int id : DAY_IDS[i]) v.setTextViewText(id, ""); continue; }
                    String dn = i == 0 ? "I dag" : new SimpleDateFormat("EEE", nb).format(new Date(d.optLong("d"))).replace(".", "");
                    if (!dn.isEmpty()) dn = Character.toUpperCase(dn.charAt(0)) + dn.substring(1);
                    v.setTextViewText(DAY_IDS[i][0], dn);
                    v.setTextViewText(DAY_IDS[i][1], Forecast.emoji(d.optString("sym")));
                    v.setTextViewText(DAY_IDS[i][2], fmt0(d.optDouble("max")) + "° " + fmt0(d.optDouble("min")) + "°");
                    double sn = d.optDouble("snow", Double.NaN);
                    v.setTextViewText(DAY_IDS[i][3], Double.isNaN(sn) || sn < 0.05 ? "" : "❄" + fmt1(sn));
                }
            }
            v.setOnClickPendingIntent(R.id.root, pi);
            mgr.updateAppWidget(ids, v);
        }
    }
}
