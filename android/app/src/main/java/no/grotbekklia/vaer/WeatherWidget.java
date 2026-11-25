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
    static void requestUpdate(Context ctx) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        int[] ids = mgr.getAppWidgetIds(new ComponentName(ctx, WeatherWidget.class));
        if (ids.length == 0) return;
        Intent i = new Intent(ctx, WeatherWidget.class);
        i.setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE);
        i.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids);
        ctx.sendBroadcast(i);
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

    static void render(Context ctx) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        int[] ids = mgr.getAppWidgetIds(new ComponentName(ctx, WeatherWidget.class));
        if (ids.length == 0) return;

        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget);
        String name = Store.name(ctx);
        v.setTextViewText(R.id.place, name != null ? name : BuildConfig.APP_NAME);

        double t = Store.temp(ctx), s = Store.snow(ctx);
        long when = Store.when(ctx);
        if (!Double.isNaN(t)) {
            v.setTextViewText(R.id.temp, fmt1(t) + "°");
            v.setTextColor(R.id.temp, t > 0 ? 0xFFF08A73 : 0xFF6FB3E8);
        } else {
            v.setTextViewText(R.id.temp, "–°");
            v.setTextColor(R.id.temp, 0xFFFFFFFF);
        }
        v.setTextViewText(R.id.symbol, Forecast.emoji(Store.symbol(ctx)));
        v.setTextViewText(R.id.snow, "❄ " + (Double.isNaN(s) ? "–" : fmt1(s)) + " cm neste 24 t");
        if (when > 0) {
            v.setTextViewText(R.id.updated, "Oppdatert kl " + new SimpleDateFormat("HH:mm", Locale.forLanguageTag("nb-NO")).format(new Date(when)));
        } else if (!Store.hasPlace(ctx)) {
            v.setTextViewText(R.id.updated, "Åpne appen én gang");
        } else {
            v.setTextViewText(R.id.updated, "Henter varsel …");
        }

        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(ctx, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        v.setOnClickPendingIntent(R.id.root, pi);

        mgr.updateAppWidget(ids, v);
    }
}
