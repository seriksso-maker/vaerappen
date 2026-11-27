package no.grotbekklia.vaer;

import android.content.Context;
import android.content.SharedPreferences;

/** Lagret sted og siste værdata for widgeten. */
final class Store {
    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("vaer", Context.MODE_PRIVATE);
    }

    static boolean hasPlace(Context c) {
        return prefs(c).contains("lat");
    }

    static void savePlace(Context c, String name, double lat, double lon, boolean fromApp) {
        boolean moved = !hasPlace(c) || Math.abs(lat(c) - lat) > 0.01 || Math.abs(lon(c) - lon) > 0.01;
        SharedPreferences.Editor e = prefs(c).edit();
        if (moved) {
            // Nytt sted: gammelt vær gjelder ikke lenger
            e.remove("temp").remove("snow").remove("symbol").remove("hours").remove("days").putLong("when", 0)
             .putBoolean("weatherFromApp", false).putLong("fetchedAt", 0);
        }
        e
                .putString("name", name)
                .putLong("lat", Double.doubleToRawLongBits(lat))
                .putLong("lon", Double.doubleToRawLongBits(lon))
                .putBoolean("fromApp", fromApp)
                .apply();
    }

    /** Stedet følger GPS-posisjonen (ikke et sted du har søkt opp). Standard: ja. */
    static boolean gps(Context c) { return prefs(c).getBoolean("gps", true); }
    static void setGps(Context c, boolean on) { prefs(c).edit().putBoolean("gps", on).apply(); }

    static double lat(Context c) { return Double.longBitsToDouble(prefs(c).getLong("lat", 0)); }
    static double lon(Context c) { return Double.longBitsToDouble(prefs(c).getLong("lon", 0)); }
    static String name(Context c) { return prefs(c).getString("name", null); }
    static boolean fromApp(Context c) { return prefs(c).getBoolean("fromApp", false); }

    /** temp/snow: NaN betyr ukjent. */
    static void saveWeather(Context c, double temp, double snow, String symbol, long when, boolean fromApp) {
        SharedPreferences.Editor e = prefs(c).edit()
                .putLong("temp", Double.doubleToRawLongBits(temp))
                .putLong("snow", Double.doubleToRawLongBits(snow))
                .putLong("when", when)
                .putBoolean("weatherFromApp", fromApp);
        if (symbol != null) e.putString("symbol", symbol);
        e.apply();
    }

    static void saveDetail(Context c, String hours, String days) {
        prefs(c).edit().putString("hours", hours).putString("days", days).apply();
    }
    static String hours(Context c) { return prefs(c).getString("hours", "[]"); }
    static String days(Context c) { return prefs(c).getString("days", "[]"); }

    static void markFetched(Context c) { prefs(c).edit().putLong("fetchedAt", System.currentTimeMillis()).apply(); }
    static long fetchedAt(Context c) { return prefs(c).getLong("fetchedAt", 0); }

    static double temp(Context c) { return Double.longBitsToDouble(prefs(c).getLong("temp", Double.doubleToRawLongBits(Double.NaN))); }
    static double snow(Context c) { return Double.longBitsToDouble(prefs(c).getLong("snow", Double.doubleToRawLongBits(Double.NaN))); }
    static String symbol(Context c) { return prefs(c).getString("symbol", null); }
    static long when(Context c) { return prefs(c).getLong("when", 0); }
    static boolean weatherFromApp(Context c) { return prefs(c).getBoolean("weatherFromApp", false); }
}
