package fr.pointeuse.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.widget.Toast;
import org.json.JSONObject;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Pointeuse on the phone. The whole app is assets/index.html; this class gives the page
 * an ongoing notification with a live chronometer while a session runs, a private copy
 * of the data (so clearing the WebView cache loses nothing), files saved to Downloads,
 * the Android share sheet, vibration and the file picker for restoring a backup.
 * It also installs new versions published from the PC (see Updates for the background check).
 */
public class MainActivity extends Activity {

    private static final String BG = "#0b0f1a";
    private static final String CHANNEL = "pointage";
    private static final int NOTIF_ID = 1;
    private static final int PICK_FILE = 7;

    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private final Object fileLock = new Object();
    private static final String INSTALL_DONE = "fr.pointeuse.app.INSTALL_DONE";
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private BroadcastReceiver installReceiver;
    private boolean openedForUpdate;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.parseColor(BG));
        getWindow().setNavigationBarColor(Color.parseColor(BG));

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor(BG));
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor(BG));
        root.addView(web);
        setContentView(root);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        web.addJavascriptInterface(new Bridge(), "Native");
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent i = new Intent(Build.VERSION.SDK_INT >= 26 ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                if (Build.VERSION.SDK_INT >= 26) {  // opens straight on Downloads/Pointeuse, where the backups are
                    i.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(
                            "content://com.android.externalstorage.documents/document/primary%3ADownload%2FPointeuse"));
                }
                try {
                    startActivityForResult(Intent.createChooser(i, "Choisir une sauvegarde"), PICK_FILE);
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });
        web.loadUrl("file:///android_asset/index.html");

        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Pointage en cours", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
        if (!BuildConfig.PLAY) Updates.createChannel(this);
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        }
        if (!BuildConfig.PLAY) Updates.schedule(this);  // Play Store builds are updated by Play
        openedForUpdate = getIntent() != null && getIntent().getBooleanExtra(Updates.EXTRA_UPDATE, false);

        installReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                onInstallStatus(intent);
            }
        };
        IntentFilter filter = new IntentFilter(INSTALL_DONE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(installReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(installReceiver, filter);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra(Updates.EXTRA_UPDATE, false)) js("window.checkUpdate && checkUpdate(true)");
    }

    @Override
    protected void onDestroy() {
        try {
            unregisterReceiver(installReceiver);
        } catch (Exception ignored) {
            // already gone
        }
        pool.shutdownNow();
        super.onDestroy();
    }

    private void js(String code) {
        runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript(code, null);
        });
    }

    /* ------------------------------------------------------------ update */

    private void progress(int pct, String msg) {
        js("window.updateProgress && updateProgress(" + pct + "," + (msg == null ? "null" : JSONObject.quote(msg)) + ")");
    }

    private void downloadAndInstall(String url) {
        File apk = new File(getCacheDir(), "update.apk");
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            if (c.getResponseCode() != 200) throw new Exception("erreur " + c.getResponseCode());
            long total = c.getContentLength();
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(apk)) {
                byte[] buf = new byte[65536];
                long got = 0;
                int n, last = -1;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    got += n;
                    int pct = total > 0 ? (int) (got * 100 / total) : 0;
                    if (pct != last) {
                        last = pct;
                        progress(pct, null);
                    }
                }
            }
        } catch (Exception e) {
            progress(-1, "Téléchargement impossible (" + e.getMessage() + "). Réessayez plus tard.");
            return;
        } finally {
            if (c != null) c.disconnect();
        }
        progress(100, "Installation... confirmez sur l'écran d'Android.");
        try {
            PackageInstaller installer = getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(getPackageName());
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
            int sessionId = installer.createSession(params);
            try (PackageInstaller.Session session = installer.openSession(sessionId)) {
                try (InputStream in = new FileInputStream(apk); OutputStream out = session.openWrite("pointeuse.apk", 0, apk.length())) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    session.fsync(out);
                }
                Intent done = new Intent(INSTALL_DONE).setPackage(getPackageName());
                int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                session.commit(PendingIntent.getBroadcast(this, sessionId, done, flags).getIntentSender());
            }
        } catch (Exception e) {
            progress(-1, "Installation impossible (" + e.getMessage() + ").");
        }
    }

    private void onInstallStatus(Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    startActivity(confirm);
                } catch (Exception e) {
                    progress(-1, "Android refuse d'ouvrir l'installation.");
                }
            }
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            Updates.cancelNotification(this);
            Toast.makeText(this, "Pointeuse est à jour", Toast.LENGTH_LONG).show();
        } else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            progress(-1, "Installation annulée. Si Google Play Protect l'a bloquée, touchez Installer, puis dans la fenêtre de Play Protect « Plus de détails » et « Installer quand même ».");
        } else {
            String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            progress(-1, "Installation impossible" + (msg != null ? " : " + msg : "") + ".");
            new AlertDialog.Builder(this)
                    .setTitle("Mise à jour")
                    .setMessage("Si Android bloque l'installation, autorisez « Installer des applis inconnues » "
                            + "pour Pointeuse dans les réglages du téléphone, puis réessayez.")
                    .setPositiveButton("OK", null)
                    .show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == PICK_FILE && fileCallback != null) {
            Uri uri = (resultCode == RESULT_OK && data != null) ? data.getData() : null;
            fileCallback.onReceiveValue(uri == null ? null : new Uri[]{uri});
            fileCallback = null;
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.evaluateJavascript("window.onNativeResume && onNativeResume()", null);
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.onBack ? onBack() : false", value -> {
            if (!"true".equals(value)) MainActivity.super.onBackPressed();
        });
    }

    private File dataFile() {
        return new File(getFilesDir(), "pointeuse.json");
    }

    /* ------------------------------------------------------------ auto backup */

    static final String AUTO_NAME = "pointeuse_auto.json";
    private final Object autoLock = new Object();

    /**
     * Copy of the data in Downloads/Pointeuse, rewritten on every save. Unlike the app's
     * private storage, it survives an uninstall, so the hours can be restored after a reinstall.
     */
    private void writeAutoBackup(String json) {
        synchronized (autoLock) {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    Uri uri = autoBackupUri();
                    if (uri == null) return;
                    try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                        out.write(bytes);
                    }
                } else {
                    File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Pointeuse");
                    if (!dir.exists() && !dir.mkdirs()) return;
                    File tmp = new File(dir, AUTO_NAME + ".tmp");
                    try (OutputStream out = new FileOutputStream(tmp)) {
                        out.write(bytes);
                    }
                    tmp.renameTo(new File(dir, AUTO_NAME));
                }
            } catch (Exception e) {
                getSharedPreferences("auto", MODE_PRIVATE).edit().remove("uri").apply();  // file deleted by the user: recreate next time
            }
        }
    }

    /** Our own auto-backup entry in MediaStore, created the first time. */
    private Uri autoBackupUri() {
        android.content.SharedPreferences p = getSharedPreferences("auto", MODE_PRIVATE);
        String saved = p.getString("uri", null);
        if (saved != null) return Uri.parse(saved);
        Uri found = null;
        String rel = Environment.DIRECTORY_DOWNLOADS + "/Pointeuse/";
        try (android.database.Cursor c = getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                new String[]{AUTO_NAME, rel}, null)) {
            if (c != null && c.moveToFirst())
                found = android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0));
        } catch (Exception ignored) {
            // not visible: create a new one
        }
        if (found == null) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, AUTO_NAME);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
            found = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
        }
        if (found != null) p.edit().putString("uri", found.toString()).apply();
        return found;
    }

    /** Before Android 10 the old copy can be read back directly; afterwards the user picks it. */
    private String readOldAutoBackup() {
        if (Build.VERSION.SDK_INT >= 29) return "";
        File f = new File(new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Pointeuse"), AUTO_NAME);
        if (!f.exists()) return "";
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) buf.write(b, 0, n);
            return buf.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /** Hours statement as an A4 PDF. Line kinds come from the text built in index.html:
     *  first line = title, "Semaine du" = week header, 3 leading spaces = session detail,
     *  "Total" / "Heures sup" / "Net" = summary, "Relevé fait" = footer, anything else = a day. */
    private static byte[] statementPdf(String text) throws java.io.IOException {
        final int W = 595, H = 842, M = 48;
        android.graphics.pdf.PdfDocument doc = new android.graphics.pdf.PdfDocument();
        android.graphics.Paint title = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        title.setTextSize(18); title.setColor(Color.parseColor("#1f1b3a"));
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        android.graphics.Paint week = new android.graphics.Paint(title);
        week.setTextSize(13); week.setColor(Color.parseColor("#5b3fd6"));
        android.graphics.Paint day = new android.graphics.Paint(title);
        day.setTextSize(11.5f); day.setColor(Color.parseColor("#222222"));
        android.graphics.Paint det = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        det.setTextSize(10.5f); det.setColor(Color.parseColor("#555555"));
        android.graphics.Paint foot = new android.graphics.Paint(det);
        foot.setTextSize(9); foot.setColor(Color.parseColor("#888888"));
        android.graphics.Paint rule = new android.graphics.Paint();
        rule.setColor(Color.parseColor("#d9d4f5")); rule.setStrokeWidth(1);

        String[] lines = text.split("\n", -1);
        int pageNo = 0;
        android.graphics.pdf.PdfDocument.Page page = null;
        android.graphics.Canvas c = null;
        float y = 0;
        for (int i = 0; i < lines.length; i++) {
            String ln = lines[i];
            android.graphics.Paint p; float x = M, gap;
            if (i == 0) { p = title; gap = 26; }
            else if (ln.startsWith("Semaine du")) { p = week; gap = 22; }
            else if (ln.startsWith("   ")) { p = det; x = M + 16; ln = ln.trim(); gap = 15; }
            else if (ln.startsWith("Total") || ln.startsWith("Heures sup") || ln.startsWith("Net estimé")) { p = week; gap = 19; }
            else if (ln.startsWith("Relevé fait")) { p = foot; gap = 16; }
            else if (ln.isEmpty()) { p = det; gap = 8; }
            else { p = day; gap = 18; }
            if (page == null || y + gap > H - M) {
                if (page != null) doc.finishPage(page);
                page = doc.startPage(new android.graphics.pdf.PdfDocument.PageInfo.Builder(W, H, ++pageNo).create());
                c = page.getCanvas();
                y = M;
            }
            y += gap;
            if (ln.isEmpty()) continue;
            // cut long lines (notes) to the page width
            while (p.measureText(ln) > W - M - x) {
                int n = p.breakText(ln, true, W - M - x, null);
                int sp = ln.lastIndexOf(' ', n);
                if (sp > 0) n = sp;
                c.drawText(ln.substring(0, n), x, y, p);
                ln = ln.substring(n).trim();
                y += gap;
            }
            c.drawText(ln, x, y, p);
            if (i == 0) { y += 10; c.drawLine(M, y, W - M, y, rule); }
        }
        if (page != null) doc.finishPage(page);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        doc.writeTo(out);
        doc.close();
        return out.toByteArray();
    }

    private class Bridge {

        @JavascriptInterface
        public String loadAutoBackup() {
            return readOldAutoBackup();
        }

        /** Play Store build: no update check or install in the app. */
        @JavascriptInterface
        public boolean fromPlay() {
            return BuildConfig.PLAY;
        }

        /** Fixed address of the latest APK (the QR code in assets/qr.png points to it); "" in the Play build. */
        @JavascriptInterface
        public String downloadUrl() {
            String base = Updates.baseUrl(MainActivity.this);
            return BuildConfig.PLAY || base.isEmpty() ? "" : base + "/Pointeuse.apk";
        }

        /** Web version for iPhone, published by web/build_web.py (assets/qr-iphone.png points to it). */
        @JavascriptInterface
        public String iphoneUrl() {
            String base = Updates.baseUrl(MainActivity.this);
            return base.isEmpty() ? "" : base + "/web/";
        }

        @JavascriptInterface
        public String appVersion() {
            return Updates.installedName(MainActivity.this);
        }

        /** Asks the server; the answer comes back through window.onUpdateInfo(json). */
        @JavascriptInterface
        public void checkUpdate() {
            if (BuildConfig.PLAY) return;
            pool.execute(() -> {
                String json;
                try {
                    json = Updates.fetch(MainActivity.this).toString();
                } catch (Exception e) {
                    json = "{\"available\":false,\"error\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}";
                }
                js("window.onUpdateInfo && onUpdateInfo(" + json + ")");
            });
        }

        @JavascriptInterface
        public boolean openedForUpdate() {
            boolean v = openedForUpdate;
            openedForUpdate = false;
            return v;
        }

        @JavascriptInterface
        public void installUpdate(String url) {
            if (BuildConfig.PLAY) return;
            pool.execute(() -> downloadAndInstall(url));
        }

        /** Live chronometer in the notification: base = epoch ms the counter starts from. */
        @JavascriptInterface
        public void notifyRunning(long base, String title, String text, boolean chrono) {
            Intent open = new Intent(MainActivity.this, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(MainActivity.this, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(MainActivity.this, CHANNEL)
                    : new Notification.Builder(MainActivity.this);
            b.setSmallIcon(android.R.drawable.ic_menu_recent_history)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(pi)
                    .setColor(Color.parseColor("#7c5cff"));
            if (chrono) b.setWhen(base).setUsesChronometer(true).setShowWhen(true);
            else b.setShowWhen(false);
            try {
                ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTIF_ID, b.build());
            } catch (SecurityException ignored) {
                // notifications refused by the user
            }
        }

        @JavascriptInterface
        public void cancelNotify() {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(NOTIF_ID);
        }

        @JavascriptInterface
        public void vibrate(int ms) {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null) return;
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
            else v.vibrate(ms);
        }

        @JavascriptInterface
        public void saveData(String json) {
            synchronized (fileLock) {
                File tmp = new File(getFilesDir(), "pointeuse.json.tmp");
                try (OutputStream out = new FileOutputStream(tmp)) {
                    out.write(json.getBytes(StandardCharsets.UTF_8));
                } catch (Exception e) {
                    return;
                }
                tmp.renameTo(dataFile());
            }
            pool.execute(() -> writeAutoBackup(json));
        }

        @JavascriptInterface
        public String loadData() {
            synchronized (fileLock) {
                File f = dataFile();
                if (!f.exists()) return "";
                try (InputStream in = new FileInputStream(f)) {
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] b = new byte[8192];
                    int n;
                    while ((n = in.read(b)) > 0) buf.write(b, 0, n);
                    return buf.toString("UTF-8");
                } catch (Exception e) {
                    return "";
                }
            }
        }

        /** Writes a file to the phone's Downloads folder; returns where it went, or "" on failure. */
        @JavascriptInterface
        public String saveFile(String name, String content, String mime) {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                    cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                    cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Pointeuse");
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (uri == null) return "";
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        out.write(bytes);
                    }
                    return "Téléchargements/Pointeuse/" + name;
                }
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Pointeuse");
                if (!dir.exists() && !dir.mkdirs()) dir = getExternalFilesDir(null);
                File f = new File(dir, name);
                try (OutputStream out = new FileOutputStream(f)) {
                    out.write(bytes);
                }
                return f.getAbsolutePath();
            } catch (Exception e) {
                return "";
            }
        }

        /** Builds an A4 PDF from the statement text, saves it to Downloads/Pointeuse and shares it.
         *  Returns where it went, or "" on failure. */
        @JavascriptInterface
        public String sharePdf(String name, String subject, String text) {
            byte[] pdf;
            try {
                pdf = statementPdf(text);
            } catch (Exception e) {
                return "";
            }
            if (Build.VERSION.SDK_INT < 29) {
                // no FileProvider here: the file is saved, and the text goes through the share sheet
                String where = saveBytes(name, pdf);
                share(subject, text);
                return where;
            }
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf");
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Pointeuse");
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) return "";
                try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                    out.write(pdf);
                }
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("application/pdf");
                i.putExtra(Intent.EXTRA_STREAM, uri);
                i.putExtra(Intent.EXTRA_SUBJECT, subject);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                runOnUiThread(() -> startActivity(Intent.createChooser(i, "Envoyer le relevé")));
                return "Téléchargements/Pointeuse/" + name;
            } catch (Exception e) {
                return "";
            }
        }

        private String saveBytes(String name, byte[] bytes) {
            try {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Pointeuse");
                if (!dir.exists() && !dir.mkdirs()) dir = getExternalFilesDir(null);
                File f = new File(dir, name);
                try (OutputStream out = new FileOutputStream(f)) {
                    out.write(bytes);
                }
                return f.getAbsolutePath();
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public void share(String subject, String text) {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_SUBJECT, subject);
            i.putExtra(Intent.EXTRA_TEXT, text);
            runOnUiThread(() -> startActivity(Intent.createChooser(i, "Partager")));
        }
    }
}
