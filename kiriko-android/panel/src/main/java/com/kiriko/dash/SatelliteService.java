package com.kiriko.dash;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Keeps SOS and position tracking going with the screen off: a foreground service
 * (location type) with a partial wake lock. The work itself lives in {@link SatelliteLink}.
 */
public final class SatelliteService extends Service {
    private static final String CHANNEL = "satellite";
    private PowerManager.WakeLock wake;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        SatelliteLink link = SatelliteLink.get(this);
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "Uydu SOS ve konum takibi", NotificationManager.IMPORTANCE_DEFAULT);
            channel.setDescription("SOS veya uydu konum takibi açıkken gösterilir.");
            channel.setSound(null, null);
            manager.createNotificationChannel(channel);
        }
        PendingIntent open = PendingIntent.getActivity(this, 1,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Notification notification = builder.setSmallIcon(R.drawable.ic_stat_ride)
                .setContentTitle(link.sosActive() ? "Kiriko Panel · SOS AKTİF" : "Kiriko Panel · Uydu konum takibi")
                .setContentText(link.serviceText())
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(2, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            else startForeground(2, notification);
        } catch (RuntimeException ex) {   // location permission missing / started from background
            stopSelf();
            return START_NOT_STICKY;
        }
        if (wake == null) {
            wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kiriko:satellite");
            wake.setReferenceCounted(false);
            wake.acquire(24 * 60 * 60 * 1000L);
        }
        if (!link.needsService()) stopSelf();
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        if (wake != null && wake.isHeld()) wake.release();
        wake = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
