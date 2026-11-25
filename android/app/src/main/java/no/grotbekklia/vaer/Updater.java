package no.grotbekklia.vaer;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Sjekker GitHub for nyere versjon av appen. Finnes det, spør appen om du vil oppdatere,
 * laster ned APK-en og åpner Androids installasjonsvindu, så du bare trykker «Oppdater».
 */
public final class Updater {
    static final String LATEST = "https://github.com/seriksso-maker/vaerappen/releases/latest";
    static final String ACTION_DONE = "no.grotbekklia.vaer.INSTALL_DONE";

    static class Release { int build; String url; }

    static String apkName() {
        return BuildConfig.APPLICATION_ID.endsWith("brattskog") ? "BrattskogVaer.apk" : "SjekkVaeret.apk";
    }

    /**
     * Nyere versjon på GitHub, eller null. Kjøres i bakgrunnstråd.
     * Leser hvilken utgivelse «latest» peker til (…/releases/tag/android-N), uten GitHub-API-et,
     * som har lav grense for antall kall.
     */
    static Release check() {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(LATEST).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", Forecast.UA);
            c.getResponseCode();
            String loc = c.getHeaderField("Location");
            c.disconnect();
            android.util.Log.i("Updater", "latest -> " + loc + ", denne: " + BuildConfig.VERSION_CODE);
            if (loc == null) return null;
            int i = loc.lastIndexOf("/android-");
            if (i < 0) return null;
            int build = Integer.parseInt(loc.substring(i + "/android-".length()).replaceAll("[^0-9].*$", ""));
            if (build <= BuildConfig.VERSION_CODE) return null;
            Release r = new Release();
            r.build = build;
            r.url = "https://github.com/seriksso-maker/vaerappen/releases/download/android-" + build + "/" + apkName();
            return r;
        } catch (Exception e) {
            android.util.Log.w("Updater", "sjekk feilet", e);
            return null;
        }
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("oppdatering", Context.MODE_PRIVATE); }

    /** Ved oppstart: sjekk og spør. «Senere» venter et døgn før det spørres igjen. */
    static void checkAndAsk(Activity a, boolean force) {
        new Thread(() -> {
            if (!force && System.currentTimeMillis() - prefs(a).getLong("later", 0) < 24 * 3600_000L) return;
            Release r = check();
            if (r == null) return;
            a.runOnUiThread(() -> {
                if (a.isFinishing()) return;
                new AlertDialog.Builder(a)
                        .setTitle("Ny versjon av " + BuildConfig.APP_NAME)
                        .setMessage("Det finnes en ny versjon av appen. Vil du oppdatere nå? Det tar et halvt minutt.")
                        .setPositiveButton("Oppdater", (d, w) -> start(a, r))
                        .setNegativeButton("Senere", (d, w) -> prefs(a).edit().putLong("later", System.currentTimeMillis()).apply())
                        .show();
            });
        }).start();
    }

    static Release pending;

    static void start(Activity a, Release r) {
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            pending = r;
            new AlertDialog.Builder(a)
                    .setTitle("Én gang: gi appen lov")
                    .setMessage("Første gang må du gi " + BuildConfig.APP_NAME + " lov til å installere oppdateringer. "
                            + "Slå på «Tillat fra denne kilden» på neste skjerm, og trykk tilbake-pilen.")
                    .setPositiveButton("Fortsett", (d, w) -> a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + a.getPackageName()))))
                    .setNegativeButton("Avbryt", null)
                    .show();
            return;
        }
        download(a, r);
    }

    /** Kalles fra onResume: fortsett hvis brukeren nettopp ga lov. */
    static void resume(Activity a) {
        if (pending == null) return;
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) return;
        Release r = pending;
        pending = null;
        download(a, r);
    }

    static void download(Activity a, Release r) {
        AlertDialog wait = new AlertDialog.Builder(a)
                .setTitle("Oppdaterer")
                .setMessage("Laster ned ny versjon …")
                .setCancelable(false)
                .show();
        new Thread(() -> {
            String err = null;
            try {
                PackageInstaller pi = a.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                sp.setAppPackageName(a.getPackageName());
                if (Build.VERSION.SDK_INT >= 31) sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
                int id = pi.createSession(sp);
                try (PackageInstaller.Session s = pi.openSession(id)) {
                    HttpURLConnection c = (HttpURLConnection) new URL(r.url).openConnection();
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(30000);
                    c.setRequestProperty("User-Agent", Forecast.UA);
                    c.setInstanceFollowRedirects(true);
                    try (InputStream in = c.getInputStream(); OutputStream out = s.openWrite("app.apk", 0, -1)) {
                        byte[] b = new byte[65536];
                        int n;
                        while ((n = in.read(b)) > 0) out.write(b, 0, n);
                        s.fsync(out);
                    } finally {
                        c.disconnect();
                    }
                    Intent done = new Intent(a, InstallReceiver.class).setAction(ACTION_DONE);
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                    s.commit(PendingIntent.getBroadcast(a, id, done, flags).getIntentSender());
                }
            } catch (Exception e) {
                android.util.Log.w("Updater", "nedlasting feilet", e);
                err = e.getMessage();
            }
            final String fe = err;
            a.runOnUiThread(() -> {
                try { wait.dismiss(); } catch (Exception ignored) {}
                if (fe != null) {
                    new AlertDialog.Builder(a).setTitle("Oppdateringen gikk ikke")
                            .setMessage("Prøv igjen senere, eller last ned appen på nytt fra lenken du fikk. (" + fe + ")")
                            .setPositiveButton("OK", null).show();
                }
            });
        }).start();
    }

    /** Får svar fra Android under installasjonen, og viser bekreftelsesvinduet. */
    public static class InstallReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(confirm);
                }
            }
        }
    }
}
