package no.grotbekklia.vaer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;

import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Sjekker GitHub for nyere versjon av appen. Finnes det, sier appen fra og åpner nedlastingen
 * i nettleseren. (Å installere fra appen selv blir stoppet av Play Protect.)
 */
public final class Updater {
    static final String LATEST = "https://github.com/seriksso-maker/vaerappen/releases/latest";

    static class Release { int build; String url; }

    static String apkName() {
        String id = BuildConfig.APPLICATION_ID;
        if (id.endsWith("brattskog")) return "BrattskogVaer.apk";
        if (id.endsWith("fjellvaer")) return "FjellVaer.apk";
        return "SjekkVaeret.apk";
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
                        .setMessage("Det finnes en ny versjon av appen. Trykk «Last ned», åpne filen når den er lastet ned, og trykk Installer.")
                        .setPositiveButton("Last ned", (d, w) -> start(a, r))
                        .setNegativeButton("Senere", (d, w) -> prefs(a).edit().putLong("later", System.currentTimeMillis()).apply())
                        .show();
            });
        }).start();
    }

    /** Åpner nedlastingen i nettleseren. Du installerer filen derfra, som første gang. */
    static void start(Activity a, Release r) {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(r.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {}
    }

    static void resume(Activity a) {}
}
