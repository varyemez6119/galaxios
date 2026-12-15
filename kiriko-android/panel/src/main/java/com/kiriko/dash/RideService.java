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
 * Keeps a ride recording while the screen is off or another app is in front: a
 * foreground service (location type) with a partial wake lock. The recording itself
 * lives in {@link RideEngine}.
 */
public final class RideService extends Service {
    private static final String CHANNEL = "ride";
    private PowerManager.WakeLock wake;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "Sürüş kaydı", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Sürüş kaydedilirken gösterilir.");
            manager.createNotificationChannel(channel);
        }
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Notification notification = builder.setSmallIcon(R.drawable.ic_stat_ride)
                .setContentTitle(RideEngine.get(this).isRiding() ? "Kiriko Panel · Sürüş kaydediliyor" : "Kiriko Panel · Android Auto")
                .setContentText(RideEngine.get(this).isRiding() ? "Ekran kapalıyken de hız, konum ve yatış kaydediliyor."
                        : "Gösterge araç ekranında açık; hız, konum ve yatış ölçülüyor.")
                .setContentIntent(open).setOngoing(true)
                .setWhen(RideEngine.get(this).rideStart()).setUsesChronometer(true).setShowWhen(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        else startForeground(1, notification);
        if (wake == null) {
            wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kiriko:ride");
            wake.setReferenceCounted(false);
            wake.acquire(12 * 60 * 60 * 1000L);
        }
        if (!RideEngine.get(this).isRiding() && !CarBus.carActive) stopSelf();
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        if (wake != null && wake.isHeld()) wake.release();
        wake = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
