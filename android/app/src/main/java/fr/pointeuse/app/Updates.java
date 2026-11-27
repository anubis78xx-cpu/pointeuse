package fr.pointeuse.app;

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
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.os.Build;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * New versions published from the PC (build_apk.py --publish) to your own server.
 * Android runs this job every few hours, even with the app closed: when version.json
 * announces a higher versionCode, it posts a notification; touching it opens the app,
 * which offers to install the update.
 */
public class Updates extends JobService {

    static final String CHANNEL = "maj";
    static final String EXTRA_UPDATE = "fr.pointeuse.app.UPDATE";
    private static final int JOB_ID = 42;
    private static final int NOTIF_ID = 2;
    private static final long EVERY = 3 * 60 * 60 * 1000L;

    static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toString("UTF-8");
    }

    /** Address of the update folder, written into assets/config.json at build time. */
    static String baseUrl(Context c) {
        try (InputStream in = c.getAssets().open("config.json")) {
            return new JSONObject(readAll(in)).optString("update_url", "").replaceAll("/+$", "");
        } catch (Exception e) {
            return "";
        }
    }

    static long installedCode(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    static String installedName(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** {available, code, name, notes, url, current} from the server; throws when offline. */
    static JSONObject fetch(Context c) throws Exception {
        String base = baseUrl(c);
        if (base.isEmpty()) throw new Exception("adresse des mises à jour inconnue");
        HttpURLConnection h = (HttpURLConnection) new URL(base + "/version.json?t=" + System.currentTimeMillis()).openConnection();
        try {
            h.setConnectTimeout(15000);
            h.setReadTimeout(20000);
            h.setRequestProperty("Cache-Control", "no-cache");
            if (h.getResponseCode() != 200) throw new Exception("serveur " + h.getResponseCode());
            JSONObject v = new JSONObject(readAll(h.getInputStream()));
            JSONObject out = new JSONObject();
            out.put("code", v.optLong("code"));
            out.put("name", v.optString("name"));
            out.put("notes", v.optString("notes"));
            out.put("url", base + "/" + v.optString("apk"));
            out.put("current", installedName(c));
            out.put("available", v.optLong("code") > installedCode(c));
            return out;
        } finally {
            h.disconnect();
        }
    }

    static void createChannel(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Mises à jour", NotificationManager.IMPORTANCE_DEFAULT);
            c.getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
    }

    /** One notification per new version, not one every check. */
    static void notifyIfNew(Context c, JSONObject info) {
        if (!info.optBoolean("available")) return;
        SharedPreferences prefs = c.getSharedPreferences("maj", MODE_PRIVATE);
        long code = info.optLong("code");
        if (prefs.getLong("notified", 0) >= code) return;
        createChannel(c);
        Intent open = new Intent(c, MainActivity.class).putExtra(EXTRA_UPDATE, true)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String notes = info.optString("notes");
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c);
        b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Pointeuse " + info.optString("name") + " disponible")
                .setContentText(notes.isEmpty() ? "Touchez pour installer la mise à jour" : notes)
                .setStyle(new Notification.BigTextStyle().bigText((notes.isEmpty() ? "" : notes + "\n") + "Touchez pour installer la mise à jour."))
                .setColor(Color.parseColor("#7c5cff"))
                .setAutoCancel(true)
                .setContentIntent(pi);
        try {
            ((NotificationManager) c.getSystemService(NOTIFICATION_SERVICE)).notify(NOTIF_ID, b.build());
            prefs.edit().putLong("notified", code).apply();
        } catch (SecurityException ignored) {
            // notifications refused: the banner in the app still shows the update
        }
    }

    static void cancelNotification(Context c) {
        ((NotificationManager) c.getSystemService(NOTIFICATION_SERVICE)).cancel(NOTIF_ID);
    }

    static void schedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        try {
            if (js.getPendingJob(JOB_ID) != null) return;
            js.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(c, Updates.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(EVERY)
                    .setPersisted(true)
                    .build());
        } catch (RuntimeException e) {
            // a refused job must never stop the app: the check at each opening still works
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            try {
                notifyIfNew(this, fetch(this));
            } catch (Exception ignored) {
                // offline or server down: next run
            }
            jobFinished(params, false);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
