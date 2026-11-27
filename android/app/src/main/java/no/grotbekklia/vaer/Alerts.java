package no.grotbekklia.vaer;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONObject;

/**
 * Varsler om mye snø eller sterk kulde de neste 24 timene. Sjekkes hver time i bakgrunnen
 * (samtidig oppdateres widgeten). Innstillingene kommer fra nettappen.
 */
public class Alerts extends JobService {
    static final int JOB_ID = 4711;
    static final String CHANNEL = "varsler";
    static final long REPEAT_MS = 12 * 3600_000L; // samme type varsel høyst hver 12. time

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("varsler", Context.MODE_PRIVATE); }

    /** Fra nettappen: {on, lat, lon, name, snow, cold} */
    static void configure(Context c, JSONObject j) {
        boolean on = j.optBoolean("on", false);
        SharedPreferences.Editor e = prefs(c).edit().putBoolean("on", on);
        if (on) {
            e.putString("name", j.optString("name", "stedet"))
             .putFloat("lat", (float) j.optDouble("lat"))
             .putFloat("lon", (float) j.optDouble("lon"))
             .putFloat("snow", (float) j.optDouble("snow", 5))
             .putFloat("cold", (float) j.optDouble("cold", -20))
             .putLong("lastSnow", 0).putLong("lastCold", 0);
        }
        e.apply();
        schedule(c);
    }

    static JSONObject config(Context c) {
        SharedPreferences p = prefs(c);
        JSONObject j = new JSONObject();
        try {
            j.put("on", p.getBoolean("on", false));
            if (p.contains("lat")) {
                j.put("name", p.getString("name", "")).put("lat", p.getFloat("lat", 0)).put("lon", p.getFloat("lon", 0))
                 .put("snow", p.getFloat("snow", 5)).put("cold", p.getFloat("cold", -20));
            }
        } catch (Exception ignored) {}
        return j;
    }

    /** Timesjobben kjører alltid (oppdaterer widgeten også); varsler bare når de er slått på. */
    static void schedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js.getPendingJob(JOB_ID) != null) return;
        js.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(c, Alerts.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(3600_000L)
                .setPersisted(true)
                .build());
    }

    static boolean canNotify(Context c) {
        return Build.VERSION.SDK_INT < 33 || c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    static void notify(Context c, int id, String title, String text) {
        if (!canNotify(c)) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Snø- og kuldevarsler", NotificationManager.IMPORTANCE_HIGH));
        Intent open = new Intent(c, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, id, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        nm.notify(id, n);
    }

    static void test(Context c) {
        SharedPreferences p = prefs(c);
        notify(c, 3, BuildConfig.APP_NAME + ": testvarsel",
                "Varslene virker. Du får varsel for " + p.getString("name", "stedet") + " ved mye snø eller sterk kulde.");
    }

    /** Sjekker varselet og sender varsel ved behov. Kjøres i bakgrunnstråd. */
    static void check(Context c) {
        SharedPreferences p = prefs(c);
        if (!p.getBoolean("on", false) || !p.contains("lat")) return;
        Forecast f = Forecast.fetch(p.getFloat("lat", 0), p.getFloat("lon", 0));
        long now = System.currentTimeMillis();
        String name = p.getString("name", "stedet");
        float snowLimit = p.getFloat("snow", 5), coldLimit = p.getFloat("cold", -20);
        if (!Double.isNaN(f.snow) && f.snow >= snowLimit && now - p.getLong("lastSnow", 0) > REPEAT_MS) {
            notify(c, 1, "Mye snø i " + name, "Det ventes " + WeatherWidget.fmt1(f.snow) + " cm nysnø de neste 24 timene.");
            p.edit().putLong("lastSnow", now).apply();
        }
        if (!Double.isNaN(f.minTemp) && f.minTemp <= coldLimit && now - p.getLong("lastCold", 0) > REPEAT_MS) {
            notify(c, 2, "Sterk kulde i " + name, "Det ventes ned mot " + WeatherWidget.fmt1(f.minTemp) + "° de neste 24 timene.");
            p.edit().putLong("lastCold", now).apply();
        }
    }

    /** Si fra med et varsel om ny versjon (én gang per versjon, sjekkes høyst hver 6. time). */
    static void notifyUpdate(Context c) {
        SharedPreferences p = c.getSharedPreferences("oppdatering", Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (now - p.getLong("checked", 0) < 6 * 3600_000L) return;
        p.edit().putLong("checked", now).apply();
        Updater.Release r = Updater.check();
        if (r == null || p.getInt("notified", 0) >= r.build) return;
        if (!canNotify(c)) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("oppdatering", "Ny versjon av appen", NotificationManager.IMPORTANCE_DEFAULT));
        Intent open = new Intent(c, MainActivity.class).putExtra("update", true)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 9, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        nm.notify(9, new Notification.Builder(c, "oppdatering")
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("Ny versjon av " + BuildConfig.APP_NAME)
                .setContentText("Trykk for å oppdatere appen.")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build());
        p.edit().putInt("notified", r.build).apply();
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        final Context c = getApplicationContext();
        new Thread(() -> {
            try { check(c); } catch (Exception ignored) {}
            try { WeatherWidget.refresh(c, true); } catch (Exception ignored) {}
            try { notifyUpdate(c); } catch (Exception ignored) {}
            jobFinished(params, false);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) { return true; }
}
