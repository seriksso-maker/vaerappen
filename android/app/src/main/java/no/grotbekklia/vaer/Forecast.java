package no.grotbekklia.vaer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Henter varselet for widgeten: Yr/MET og modellene fra Open-Meteo (samme som i appen),
 * og regner ut snittet for temperatur neste hele time og nysnø de neste 24 timene.
 */
final class Forecast {
    static final String UA = "SjekkVaeret-Android/1.0 github.com/seriksso-maker/vaerappen";
    static final double SNOW_RATIO = 0.7; // cm nysnø per mm nedbør, som i appen
    static final long H = 3600_000L;
    static final String OM_MODELS = "ecmwf_ifs025,icon_seamless,gfs_seamless,meteofrance_seamless,ukmo_seamless,dmi_seamless";

    double temp = Double.NaN;   // snitt, °C
    double snow = Double.NaN;   // snitt, cm neste 24 t
    String symbol;              // MET-symbolkode, f.eks. "lightsnow"
    double minTemp = Double.NaN; // snitt av laveste temperatur neste 24 t

    private static class Src { Double temp; Double snow; String symbol; Double minTemp; }

    static long nextHour(long now) { return (now / H + 1) * H; }

    static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept", "application/json");
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        } finally {
            c.disconnect();
        }
    }

    static Forecast fetch(double lat, double lon) {
        final String la = String.format(Locale.US, "%.4f", lat), lo = String.format(Locale.US, "%.4f", lon);
        final long t0 = nextHour(System.currentTimeMillis());
        ExecutorService ex = Executors.newFixedThreadPool(2);
        Future<Src> met = ex.submit(() -> met(la, lo, t0));
        Future<List<Src>> om = ex.submit(() -> openMeteo(la, lo, t0));
        List<Src> all = new ArrayList<>();
        Forecast f = new Forecast();
        try {
            Src m = met.get(20, TimeUnit.SECONDS);
            if (m != null) { all.add(m); f.symbol = m.symbol; }
        } catch (Exception ignored) {}
        try {
            List<Src> l = om.get(20, TimeUnit.SECONDS);
            if (l != null) all.addAll(l);
        } catch (Exception ignored) {}
        ex.shutdownNow();
        double ts = 0, ss = 0, ms = 0; int tn = 0, sn = 0, mn = 0;
        for (Src s : all) {
            if (s.minTemp != null) { ms += s.minTemp; mn++; }
            if (s.temp != null) { ts += s.temp; tn++; }
            if (s.snow != null) { ss += s.snow; sn++; }
        }
        if (tn > 0) f.temp = ts / tn;
        if (sn > 0) f.snow = ss / sn;
        if (mn > 0) f.minTemp = ms / mn;
        return f;
    }

    private static double frozen(String sym) {
        if (sym == null) return 0;
        if (sym.contains("snow")) return 1;
        if (sym.contains("sleet")) return 0.5;
        return 0;
    }

    private static Src met(String la, String lo, long t0) throws Exception {
        JSONObject d = new JSONObject(get("https://api.met.no/weatherapi/locationforecast/2.0/compact?lat=" + la + "&lon=" + lo));
        JSONArray ts = d.getJSONObject("properties").getJSONArray("timeseries");
        Src s = new Src();
        double snow = 0, min = Double.POSITIVE_INFINITY; int hours = 0;
        for (int i = 0; i < ts.length(); i++) {
            JSONObject e = ts.getJSONObject(i);
            long t = Instant.parse(e.getString("time")).toEpochMilli();
            JSONObject data = e.getJSONObject("data");
            JSONObject n1 = data.optJSONObject("next_1_hours");
            if (t == t0) {
                s.temp = data.getJSONObject("instant").getJSONObject("details").getDouble("air_temperature");
                if (n1 != null) s.symbol = n1.getJSONObject("summary").optString("symbol_code", null);
            }
            if (t >= t0 && t < t0 + 24 * H) {
                double at = data.getJSONObject("instant").getJSONObject("details").optDouble("air_temperature", Double.NaN);
                if (!Double.isNaN(at)) min = Math.min(min, at);
            }
            if (t >= t0 && t < t0 + 24 * H && n1 != null) {
                String sym = n1.getJSONObject("summary").optString("symbol_code", "");
                double mm = n1.getJSONObject("details").optDouble("precipitation_amount", 0);
                snow += mm * frozen(sym) * SNOW_RATIO;
                hours++;
            }
        }
        if (s.symbol == null && ts.length() > 0) {
            JSONObject n1 = ts.getJSONObject(0).getJSONObject("data").optJSONObject("next_1_hours");
            if (n1 != null) s.symbol = n1.getJSONObject("summary").optString("symbol_code", null);
        }
        if (hours >= 20) s.snow = snow;
        if (min != Double.POSITIVE_INFINITY) s.minTemp = min;
        return s;
    }

    private static List<Src> openMeteo(String la, String lo, long t0) throws Exception {
        JSONObject d = new JSONObject(get("https://api.open-meteo.com/v1/forecast?latitude=" + la + "&longitude=" + lo
                + "&hourly=temperature_2m,snowfall&timezone=GMT&forecast_days=3&models=" + OM_MODELS));
        JSONObject h = d.getJSONObject("hourly");
        JSONArray time = h.getJSONArray("time");
        long[] tt = new long[time.length()];
        for (int i = 0; i < tt.length; i++) tt[i] = Instant.parse(time.getString(i) + ":00Z").toEpochMilli();
        List<Src> out = new ArrayList<>();
        for (String m : OM_MODELS.split(",")) {
            JSONArray T = h.optJSONArray("temperature_2m_" + m), S = h.optJSONArray("snowfall_" + m);
            Src s = new Src();
            double snow = 0, min = Double.POSITIVE_INFINITY; int hours = 0;
            for (int i = 0; i < tt.length; i++) {
                if (T != null && tt[i] == t0 && !T.isNull(i)) s.temp = T.getDouble(i);
                if (T != null && tt[i] >= t0 && tt[i] < t0 + 24 * H && !T.isNull(i)) min = Math.min(min, T.getDouble(i));
                // snowfall gjelder timen før tidspunktet
                if (S != null && tt[i] > t0 && tt[i] <= t0 + 24 * H && !S.isNull(i)) { snow += S.getDouble(i); hours++; }
            }
            if (hours >= 20) s.snow = snow;
            if (min != Double.POSITIVE_INFINITY) s.minTemp = min;
            if (s.temp != null || s.snow != null) out.add(s);
        }
        return out;
    }

    /** Stedsnavn fra BigDataCloud, som i appen. */
    static String placeName(double lat, double lon) {
        try {
            JSONObject j = new JSONObject(get(String.format(Locale.US,
                    "https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=%.4f&longitude=%.4f&localityLanguage=nb", lat, lon)));
            String n = j.optString("locality", "");
            if (n.isEmpty()) n = j.optString("city", "");
            if (n.isEmpty()) n = j.optString("principalSubdivision", "");
            return n.isEmpty() ? null : n;
        } catch (Exception e) {
            return null;
        }
    }

    static String emoji(String sym) {
        if (sym == null) return "";
        boolean night = sym.contains("night");
        if (sym.contains("thunder")) return "⛈️";
        if (sym.contains("snow") || sym.contains("sleet")) return "🌨️";
        if (sym.contains("rain")) return "🌧️";
        if (sym.startsWith("fog")) return "🌫️";
        if (sym.startsWith("cloudy")) return "☁️";
        if (sym.startsWith("partlycloudy")) return night ? "☁️" : "⛅";
        if (sym.startsWith("fair")) return night ? "🌙" : "🌤️";
        if (sym.startsWith("clearsky")) return night ? "🌙" : "☀️";
        return "";
    }
}
