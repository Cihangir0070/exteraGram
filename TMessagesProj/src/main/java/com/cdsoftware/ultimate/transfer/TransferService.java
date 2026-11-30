/*
 * Montengram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.transfer;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.NotificationsController;

/**
 * Keeps the process alive while a channel transfer runs, so it continues with
 * the app in the background or swiped away. Shows one ongoing notification
 * with the total forwarded so far and stops itself when no job is running.
 * Pattern follows Telegram's own ImportingService (dataSync foreground service).
 */
public class TransferService extends Service implements NotificationCenter.NotificationCenterDelegate {

    private static final int NOTIFICATION_ID = 0x4d47; // "MG"
    private NotificationCompat.Builder builder;

    /** Called by the engine whenever a job starts. */
    public static void ensureRunning() {
        try {
            Intent i = new Intent(ApplicationLoader.applicationContext, TransferService.class);
            ApplicationLoader.applicationContext.startService(i);
        } catch (Throwable e) {
            // Background start not allowed (app not visible): the job still runs while the process lives.
            FileLog.e(e);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.ultimateTransferChanged);
    }

    @Override
    public void onDestroy() {
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.ultimateTransferChanged);
        try {
            stopForeground(true);
        } catch (Throwable ignore) {
        }
        NotificationManagerCompat.from(ApplicationLoader.applicationContext).cancel(NOTIFICATION_ID);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!update(true)) {
            stopSelf();
        }
        return Service.START_NOT_STICKY;
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.ultimateTransferChanged && !update(false)) {
            stopSelf();
        }
    }

    /** @return false when nothing is running any more. */
    private boolean update(boolean first) {
        int running = 0;
        int sent = 0;
        for (ChannelTransferEngine.Job j : ChannelTransferEngine.get().jobs()) {
            if (j.status == ChannelTransferEngine.Status.RUNNING) {
                running++;
                sent += j.sent;
            }
        }
        if (running == 0) return false;
        if (builder == null) {
            NotificationsController.checkOtherNotificationsChannel();
            builder = new NotificationCompat.Builder(ApplicationLoader.applicationContext);
            builder.setSmallIcon(android.R.drawable.stat_sys_upload);
            builder.setChannelId(NotificationsController.OTHER_NOTIFICATIONS_CHANNEL);
            builder.setContentTitle("Montengram · Kanal Aktarma");
            builder.setOngoing(true);
            builder.setOnlyAlertOnce(true);
            builder.setProgress(0, 0, true);
            Intent open = ApplicationLoader.applicationContext.getPackageManager()
                    .getLaunchIntentForPackage(ApplicationLoader.applicationContext.getPackageName());
            if (open != null) {
                builder.setContentIntent(android.app.PendingIntent.getActivity(ApplicationLoader.applicationContext, 0, open,
                        android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT));
            }
        }
        builder.setContentText((running == 1 ? "1 aktarma sürüyor" : running + " aktarma sürüyor") + " · " + sent + " mesaj aktarıldı");
        try {
            if (first) {
                startForeground(NOTIFICATION_ID, builder.build());
            } else {
                NotificationManagerCompat.from(ApplicationLoader.applicationContext).notify(NOTIFICATION_ID, builder.build());
            }
        } catch (Throwable e) {
            // ForegroundServiceStartNotAllowedException or a missing notification permission.
            FileLog.e(e);
        }
        return true;
    }
}
