package io.github.najeegilani.voicetyping;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.util.Log;
import java.io.File;

/** What came of an install; and the first run of a new version. */
public class UpdateReceiver extends BroadcastReceiver {
    static final String STATUS = "io.github.najeegilani.voicetyping.INSTALL_STATUS";

    @Override public void onReceive(Context c, Intent i) {
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) {
            new File(c.getCacheDir(), "VoiceTyping.apk").delete();
            c.getSystemService(NotificationManager.class).cancelAll();
            Updater.schedule(c);
            return;
        }
        if (!STATUS.equals(i.getAction())) return;
        int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Updater.show(Updater.State.CURRENT);
        } else if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // before Android 12, or when Android wants to ask anyway
            Updater.show(Updater.State.AVAILABLE);
            Intent ask = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (Updater.screenOpen && ask != null) c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            else tell(c);
        } else {
            Log.w("Updater", "install " + status + ": " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
            Updater.show(status == PackageInstaller.STATUS_FAILURE_ABORTED ? Updater.State.AVAILABLE : Updater.State.FAILED);
        }
    }

    private static void tell(Context c) {
        NotificationManager m = c.getSystemService(NotificationManager.class);
        m.createNotificationChannel(new NotificationChannel("updates", c.getString(R.string.updates), NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        m.notify(1, new Notification.Builder(c, "updates").setSmallIcon(R.drawable.ic_mic).setContentTitle(c.getString(R.string.update_ready))
                .setContentText(c.getString(R.string.update_ready_text)).setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).build());
    }
}
