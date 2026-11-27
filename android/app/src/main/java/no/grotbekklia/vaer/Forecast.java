package no.grotbekklia.vaer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Henter varselet for widgetene og varslene: Yr/MET og modellene fra Open-Meteo (samme som i appen),
 * og regner ut snittet: temperatur neste hele time, nysnø neste 24 t, laveste temperatur neste 24 t,
 * de neste timene og de neste dagene.
 */
final class Forecast {
    static final String UA = "SjekkVaeret-Android/1.0 github.com/seriksso-maker/vaerappen";
    static final double SNOW_RATIO = 0.7; // cm nysnø per mm nedbør, som i appen
    static final long H = 3600_000L;
    static final String OM_MODELS = "ecmwf_ifs025,icon_seamless,gfs_seamless,meteofrance_seamless,ukmo_seamless,dmi_seamless";

    double temp = Double.NaN;    // snitt, °C, neste hele time
    double snow = Double.NaN;    // snitt, cm neste 24 t
    double minTemp = Double.NaN; // snitt av laveste temperatur neste 24 t
    String symbol;               // MET-symbolkode, f.eks. "lightsnow"
    JSONArray hours = new JSONArray(); // [{t, temp, sym}] hver 3. time
    JSONArray days = new JSONArray();  // [{d, max, min, snow, sym}]

    private static class Src {
        Double temp, snow, minTemp;
        String symbol;
        final Map<Long, Double> temps = new HashMap<>();  // time -> °C
        final Map<Long, Double> snowH = new HashMap<>();  // timen som starter her -> cm
        final Map<Long, String> sym1 = new HashMap<>(), sym6 = new HashMap<>();
    }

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
        ExecutorService ex = Executors.newFixedThreadPool(4);
        Future<Src> met = ex.submit(() -> met(la, lo, t0));
        Future<List<Src>> om = ex.submit(() -> openMeteo(la, lo, t0));
        Future<Src> fmi = ex.submit(() -> fmi(la, lo, t0, false));
        Future<Src> fmih = ex.submit(() -> fmi(la, lo, t0, true));
        List<Src> all = new ArrayList<>();
        Src metSrc = null;
        Forecast f = new Forecast();
        try {
            metSrc = met.get(20, TimeUnit.SECONDS);
            if (metSrc != null) { all.add(metSrc); f.symbol = metSrc.symbol; }
        } catch (Exception ignored) {}
        List<Src> omList = new ArrayList<>();
        try {
            List<Src> l = om.get(20, TimeUnit.SECONDS);
            if (l != null) { all.addAll(l); omList.addAll(l); }
        } catch (Exception ignored) {}
        for (Future<Src> fu : new Future[]{ fmi, fmih }) {
            try {
                Src x = fu.get(20, TimeUnit.SECONDS);
                if (x != null && (x.temp != null || x.snow != null)) { all.add(x); omList.add(x); }
            } catch (Exception ignored) {}
        }
        ex.shutdownNow();

        double ts = 0, ss = 0, ms = 0; int tn = 0, sn = 0, mn = 0;
        for (Src s : all) {
            if (s.temp != null) { ts += s.temp; tn++; }
            if (s.snow != null) { ss += s.snow; sn++; }
            if (s.minTemp != null) { ms += s.minTemp; mn++; }
        }
        if (tn > 0) f.temp = ts / tn;
        if (sn > 0) f.snow = ss / sn;
        if (mn > 0) f.minTemp = ms / mn;

        // Snitt per time for alle kildene
        TreeMap<Long, Double> avg = new TreeMap<>();
        for (long t = t0; t < t0 + 7 * 24 * H; t += H) {
            double sum = 0; int n = 0;
            for (Src s : all) { Double v = s.temps.get(t); if (v != null) { sum += v; n++; } }
            if (n > 0) avg.put(t, sum / n);
        }
        try {
            // De neste timene: hver 3. time
            for (int k = 1; k <= 4; k++) {
                long t = t0 + (3L * k - 1) * H;
                Double v = avg.get(t);
                if (v == null) continue;
                String sym = metSrc != null ? metSrc.sym1.get(t) : null;
                if (sym == null && metSrc != null) sym = nearest(metSrc.sym6, t);
                f.hours.put(new JSONObject().put("t", t).put("temp", v).put("sym", sym == null ? "" : sym));
            }
            // De neste dagene (lokal tid)
            ZoneId z = ZoneId.systemDefault();
            LocalDate today = Instant.ofEpochMilli(t0).atZone(z).toLocalDate();
            for (int d = 0; d < 5; d++) {
                LocalDate day = today.plusDays(d);
                long a = day.atStartOfDay(z).toInstant().toEpochMilli(), b = day.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli();
                double max = Double.NEGATIVE_INFINITY, min = Double.POSITIVE_INFINITY;
                for (Map.Entry<Long, Double> e : avg.subMap(a, b).entrySet()) { max = Math.max(max, e.getValue()); min = Math.min(min, e.getValue()); }
                if (max == Double.NEGATIVE_INFINITY) continue;
                double snowSum = 0; int sources = 0;
                for (Src s : omList) {
                    double v = 0; int hrs = 0;
                    for (long t = a; t < b; t += H) { Double x = s.snowH.get(t); if (x != null) { v += x; hrs++; } }
                    if (hrs >= 12 || (d == 0 && hrs > 0)) { snowSum += v; sources++; }
                }
                String sym = null;
                if (metSrc != null) {
                    long noon = day.atTime(12, 0).atZone(z).toInstant().toEpochMilli();
                    sym = nearest(metSrc.sym6, noon);
                }
                f.days.put(new JSONObject().put("d", a).put("max", max).put("min", min)
                        .put("snow", sources > 0 ? snowSum / sources : JSONObject.NULL).put("sym", sym == null ? "" : sym));
            }
        } catch (Exception ignored) {}
        return f;
    }

    private static String nearest(Map<Long, String> m, long t) {
        String best = null; long bd = Long.MAX_VALUE;
        for (Map.Entry<Long, String> e : m.entrySet()) {
            long d = Math.abs(e.getKey() + 3 * H - t); // 6-timers symbol gjelder midt i perioden
            if (d < bd) { bd = d; best = e.getValue(); }
        }
        return bd <= 4 * H ? best : null;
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
            double at = data.getJSONObject("instant").getJSONObject("details").optDouble("air_temperature", Double.NaN);
            if (!Double.isNaN(at)) s.temps.put(t, at);
            JSONObject n1 = data.optJSONObject("next_1_hours"), n6 = data.optJSONObject("next_6_hours");
            if (n1 != null) s.sym1.put(t, n1.getJSONObject("summary").optString("symbol_code", ""));
            if (n6 != null) s.sym6.put(t, n6.getJSONObject("summary").optString("symbol_code", ""));
            if (t == t0) {
                if (!Double.isNaN(at)) s.temp = at;
                if (n1 != null) s.symbol = n1.getJSONObject("summary").optString("symbol_code", null);
            }
            if (t >= t0 && t < t0 + 24 * H) {
                if (!Double.isNaN(at)) min = Math.min(min, at);
                if (n1 != null) {
                    String sym = n1.getJSONObject("summary").optString("symbol_code", "");
                    snow += n1.getJSONObject("details").optDouble("precipitation_amount", 0) * frozen(sym) * SNOW_RATIO;
                    hours++;
                }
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
                + "&hourly=temperature_2m,snowfall&timezone=GMT&forecast_days=7&models=" + OM_MODELS));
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
                if (T != null && !T.isNull(i)) {
                    double v = T.getDouble(i);
                    s.temps.put(tt[i], v);
                    if (tt[i] == t0) s.temp = v;
                    if (tt[i] >= t0 && tt[i] < t0 + 24 * H) min = Math.min(min, v);
                }
                // snowfall gjelder timen før tidspunktet
                if (S != null && !S.isNull(i)) {
                    s.snowH.put(tt[i] - H, S.getDouble(i));
                    if (tt[i] > t0 && tt[i] <= t0 + 24 * H) { snow += S.getDouble(i); hours++; }
                }
            }
            if (hours >= 20) s.snow = snow;
            if (min != Double.POSITIVE_INFINITY) s.minTemp = min;
            if (s.temp != null || s.snow != null) out.add(s);
        }
        return out;
    }

    /**
     * FMI (Finland) åpne data, som i appen: meteorologvarselet for Skandinavia, eller HARMONIE-modellen.
     * Svaret er XML med én blokk per tid og parameter.
     */
    private static Src fmi(String la, String lo, long t0, boolean harmonie) throws Exception {
        long start = t0 - H, end = start + (harmonie ? 66 : 8 * 24) * H;
        String q = harmonie ? "fmi::forecast::harmonie::surface::point::simple" : "fmi::forecast::edited::weather::scandinavia::point::simple";
        String params = harmonie ? "Temperature,Precipitation1h,PrecipitationForm" : "Temperature,Precipitation1h,WeatherSymbol3";
        String xml = get("https://opendata.fmi.fi/wfs?service=WFS&version=2.0.0&request=getFeature&storedquery_id=" + q
                + "&latlon=" + la + "," + lo + "&parameters=" + params + "&timestep=60"
                + "&starttime=" + Instant.ofEpochMilli(start) + "&endtime=" + Instant.ofEpochMilli(end));
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "<(?:\\w+:)?Time>([^<]+)</(?:\\w+:)?Time>\\s*<(?:\\w+:)?ParameterName>([^<]+)</(?:\\w+:)?ParameterName>\\s*<(?:\\w+:)?ParameterValue>([^<]+)</(?:\\w+:)?ParameterValue>").matcher(xml);
        Map<Long, Map<String, Double>> rows = new TreeMap<>();
        while (m.find()) {
            long t = Instant.parse(m.group(1).trim()).toEpochMilli();
            double v;
            try { v = Double.parseDouble(m.group(3).trim()); } catch (Exception e) { v = Double.NaN; }
            rows.computeIfAbsent(t, k -> new HashMap<>()).put(m.group(2).trim(), v);
        }
        Src s = new Src();
        double snow = 0, min = Double.POSITIVE_INFINITY; int hours = 0;
        for (Map.Entry<Long, Map<String, Double>> e : rows.entrySet()) {
            long t = e.getKey();
            Map<String, Double> r = e.getValue();
            Double T = r.get("Temperature"), P = r.get("Precipitation1h");
            if (T != null && !T.isNaN()) {
                s.temps.put(t, T);
                if (t == t0) s.temp = T;
                if (t >= t0 && t < t0 + 24 * H) min = Math.min(min, T);
            }
            if (P == null || P.isNaN()) continue;
            double share;
            if (harmonie) {
                Double f = r.get("PrecipitationForm");
                share = f != null && f == 3 ? 1 : f != null && f == 2 ? 0.5 : (P > 0 && T != null && T <= 0 ? 1 : 0);
            } else {
                Double w = r.get("WeatherSymbol3");
                int sym = w == null || w.isNaN() ? 0 : (int) (w / 10);
                share = sym == 4 || sym == 5 ? 1 : sym == 7 || sym == 8 ? 0.5 : 0;
            }
            double cm = P * share * SNOW_RATIO;
            s.snowH.put(t - H, cm); // nedbøren gjelder timen før
            if (t > t0 && t <= t0 + 24 * H) { snow += cm; hours++; }
        }
        if (hours >= 20) s.snow = snow;
        if (min != Double.POSITIVE_INFINITY) s.minTemp = min;
        return s;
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
