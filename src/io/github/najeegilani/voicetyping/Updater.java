package io.github.najeegilani.voicetyping;

import android.annotation.TargetApi;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Keeps the app up to date from the "download" branch on GitHub: update.json says which version is there. These two
 * downloads are all the app uses the internet for; nothing is sent. Android itself refuses an update that is not
 * signed with this app's key.
 */
final class Updater {
    enum State { IDLE, CHECKING, DOWNLOADING, INSTALLING, CURRENT, AVAILABLE, FAILED }

    private static final String TAG = "Updater", APK = "VoiceTyping.apk";
    private static final int JOB = 1;
    static String base = "https://raw.githubusercontent.com/najeegilani/tinyasr-app/download/";

    /** What the setup screen shows; main thread. */
    static State state = State.IDLE;
    static int percent;
    static String version = "";
    static Runnable observer;

    /** The setup screen or the bubble is on screen: an update would close it under the user's finger. */
    static volatile boolean screenOpen, bubbleOpen;

    /** An update is downloaded and only waits until neither is. */
    private static volatile boolean deferred;

    private static final AtomicBoolean running = new AtomicBoolean();
    private static final Handler main = new Handler(Looper.getMainLooper());

    private Updater() {}

    /** Checks about once an hour from now on, also after a restart of the phone. */
    static void schedule(Context c) {
        JobScheduler jobs = c.getSystemService(JobScheduler.class);
        if (!new Prefs(c).autoUpdate()) {
            jobs.cancel(JOB);
        } else if (jobs.getPendingJob(JOB) == null) { // scheduling again would start the hour again
            jobs.schedule(new JobInfo.Builder(JOB, new ComponentName(c, UpdateJob.class))
                    .setPeriodic(60 * 60 * 1000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build());
        }
    }

    /** The app went off the screen: a moment later, if it stays so, an update that waited for it goes on. */
    static void closed(Context context) {
        final Context c = context.getApplicationContext();
        if (deferred) main.postDelayed(new Runnable() {
            @Override public void run() {
                if (deferred && !screenOpen && !bubbleOpen && new Prefs(c).autoUpdate()) Updater.run(c, false, null);
            }
        }, 10_000);
    }

    interface Done { void onDone(); }

    /**
     * Looks for a new version, downloads it and installs it. asked: the user pressed the button; else the download
     * waits for a network that is not metered, and the install for a moment when the app is not on screen.
     */
    static void run(Context context, final boolean asked, final Done done) {
        final Context c = context.getApplicationContext();
        if (!running.compareAndSet(false, true)) {
            if (done != null) done.onDone();
            return;
        }
        new Thread("updater") {
            @Override public void run() {
                try {
                    update(c, asked);
                } catch (IOException | JSONException | GeneralSecurityException | RuntimeException e) {
                    Log.w(TAG, "update", e);
                    show(asked ? Updater.State.FAILED : Updater.State.IDLE); // offline is no news to someone who did not ask
                } finally {
                    running.set(false);
                    if (done != null) main.post(new Runnable() {
                        @Override public void run() { done.onDone(); }
                    });
                }
            }
        }.start();
    }

    private static void update(Context c, boolean asked) throws IOException, JSONException, GeneralSecurityException {
        show(State.CHECKING);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        copy("update.json", b, null, 0, 1 << 16);
        JSONObject latest = new JSONObject(new String(b.toByteArray(), StandardCharsets.UTF_8));
        File apk = new File(c.getCacheDir(), APK);
        if (latest.getLong("versionCode") <= installed(c)) {
            apk.delete();
            show(State.CURRENT);
            return;
        }
        final String name = latest.getString("versionName");
        main.post(new Runnable() {
            @Override public void run() { version = name; }
        });
        String sha = latest.getString("sha256");
        if (!apk.exists() || !sha.equals(sha256(apk))) {
            if (!asked && c.getSystemService(ConnectivityManager.class).isActiveNetworkMetered()) {
                show(State.AVAILABLE);
                return;
            }
            show(State.DOWNLOADING);
            File part = new File(c.getCacheDir(), APK + ".part");
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            long size = latest.getLong("size");
            try (OutputStream out = new FileOutputStream(part)) {
                copy(APK, out, d, size, size);
            }
            // GitHub may still serve the version before for a few minutes
            if (!hex(d.digest()).equals(sha)) throw new IOException("not the file update.json names");
            if (!part.renameTo(apk)) throw new IOException("rename");
        }
        boolean allowed = c.getPackageManager().canRequestPackageInstalls();
        deferred = allowed && !asked && (screenOpen || bubbleOpen);
        if (!allowed || deferred) {
            show(State.AVAILABLE);
            return;
        }
        show(State.INSTALLING);
        install(c, apk);
    }

    private static void install(Context c, File apk) throws IOException {
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        for (PackageInstaller.SessionInfo old : installer.getMySessions()) {
            try {
                installer.abandonSession(old.getSessionId());
            } catch (RuntimeException e) {
                Log.w(TAG, "old session", e);
            }
        }
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(c.getPackageName());
        p.setSize(apk.length());
        if (Build.VERSION.SDK_INT >= 31) quiet(p);
        int id = installer.createSession(p);
        try (PackageInstaller.Session s = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = s.openWrite("app", 0, apk.length())) {
                byte[] buf = new byte[1 << 16];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                s.fsync(out);
            }
            Intent i = new Intent(c, UpdateReceiver.class).setAction(UpdateReceiver.STATUS);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0); // the installer adds the result
            s.commit(PendingIntent.getBroadcast(c, id, i, flags).getIntentSender());
        }
    }

    /** From Android 12 an app that may install packages can update itself without a question. */
    @TargetApi(31) private static void quiet(PackageInstaller.SessionParams p) {
        p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
    }

    static long installed(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
        } catch (PackageManager.NameNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    static void show(final State s) {
        main.post(new Runnable() {
            @Override public void run() {
                state = s;
                percent = 0;
                if (observer != null) observer.run();
            }
        });
    }

    private static void copy(String name, OutputStream out, MessageDigest digest, long size, long most) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(base + name).openConnection();
        h.setConnectTimeout(20_000);
        h.setReadTimeout(30_000);
        h.setUseCaches(false);
        try {
            if (h.getResponseCode() != 200) throw new IOException(name + ": HTTP " + h.getResponseCode());
            byte[] buf = new byte[1 << 16];
            long at = 0;
            int told = 0;
            try (InputStream in = h.getInputStream()) {
                for (int n; (n = in.read(buf)) > 0; ) {
                    at += n;
                    if (at > most) throw new IOException(name + " is too long");
                    out.write(buf, 0, n);
                    if (digest == null) continue;
                    digest.update(buf, 0, n);
                    final int now = (int) (at * 100 / size);
                    if (now == told) continue;
                    told = now;
                    main.post(new Runnable() {
                        @Override public void run() {
                            percent = now;
                            if (observer != null) observer.run();
                        }
                    });
                }
            }
        } finally {
            h.disconnect();
        }
    }

    private static String sha256(File f) throws IOException, GeneralSecurityException {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[1 << 16];
        try (InputStream in = new FileInputStream(f)) {
            for (int n; (n = in.read(buf)) > 0; ) d.update(buf, 0, n);
        }
        return hex(d.digest());
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(Character.forDigit(x >> 4 & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }
}
