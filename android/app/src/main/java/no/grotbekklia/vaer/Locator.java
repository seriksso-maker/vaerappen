package no.grotbekklia.vaer;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Looper;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Finner posisjonen for widgetene. Bruker GPS først, og godtar bare ferske og nøyaktige posisjoner,
 * så widgeten ikke viser et sted langt unna (gamle eller omtrentlige nettverksposisjoner kan bomme med mange mil).
 */
final class Locator {
    static final float GOOD_ACCURACY_M = 300;
    static final float OK_ACCURACY_M = 2000;
    static final long MAX_AGE_MS = 30 * 60_000L;

    static boolean hasFine(Context c) {
        return c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean hasAny(Context c) {
        return hasFine(c) || c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean hasBackground(Context c) {
        return Build.VERSION.SDK_INT < 29
                || c.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean usable(Location l, float maxAcc) {
        if (l == null) return false;
        long age = System.currentTimeMillis() - l.getTime();
        return age < MAX_AGE_MS && (!l.hasAccuracy() || l.getAccuracy() <= maxAcc);
    }

    /** Siste kjente posisjon som er fersk og god nok. GPS foretrekkes. Kan være null. */
    static Location lastGood(Context c) {
        if (!hasAny(c)) return null;
        try {
            LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
            Location best = null;
            String[] order = Build.VERSION.SDK_INT >= 31
                    ? new String[]{ LocationManager.GPS_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER }
                    : new String[]{ LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER };
            for (String p : order) {
                if (!lm.getAllProviders().contains(p)) continue;
                Location l = lm.getLastKnownLocation(p);
                float max = LocationManager.NETWORK_PROVIDER.equals(p) ? OK_ACCURACY_M : GOOD_ACCURACY_M * 3;
                if (!usable(l, max)) continue;
                if (best == null || (l.hasAccuracy() && best.hasAccuracy() && l.getAccuracy() < best.getAccuracy())) best = l;
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    /** Ber om en ny GPS-posisjon og venter opptil timeoutMs. Må kjøres i bakgrunnstråd. Kan være null. */
    static Location fresh(Context c, long timeoutMs) {
        if (!hasFine(c)) return lastGood(c);
        LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        String provider = lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ? LocationManager.GPS_PROVIDER
                : (Build.VERSION.SDK_INT >= 31 && lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) ? LocationManager.FUSED_PROVIDER
                : LocationManager.NETWORK_PROVIDER;
        final AtomicReference<Location> got = new AtomicReference<>();
        final CountDownLatch done = new CountDownLatch(1);
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                CancellationSignal cancel = new CancellationSignal();
                lm.getCurrentLocation(provider, cancel, c.getMainExecutor(), l -> { got.set(l); done.countDown(); });
                if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) cancel.cancel();
            } else {
                LocationListener ll = l -> { got.set(l); done.countDown(); };
                lm.requestSingleUpdate(provider, ll, Looper.getMainLooper());
                if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) lm.removeUpdates(ll);
            }
        } catch (Exception ignored) {}
        Location l = got.get();
        if (l != null && (!l.hasAccuracy() || l.getAccuracy() <= OK_ACCURACY_M)) return l;
        return lastGood(c);
    }

    /**
     * Flytter widgetens sted hvis du har flyttet deg mer enn 1 km. Gjelder bare når stedet følger
     * posisjonen din (ikke når du har søkt opp et annet sted i appen). Kjøres i bakgrunnstråd.
     */
    static boolean follow(Context c, Location l) {
        if (l == null) return false;
        if (Store.hasPlace(c) && !Store.gps(c)) return false;
        if (Store.hasPlace(c)) {
            float[] d = new float[1];
            Location.distanceBetween(Store.lat(c), Store.lon(c), l.getLatitude(), l.getLongitude(), d);
            if (d[0] < 1000) return false;
        }
        String n = Forecast.placeName(l.getLatitude(), l.getLongitude());
        Store.savePlace(c, n != null ? n : "Din posisjon", l.getLatitude(), l.getLongitude(), false);
        Store.setGps(c, true);
        return true;
    }
}
