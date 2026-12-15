package com.kiriko.hudpro.record

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.kiriko.hudpro.MainActivity
import com.kiriko.hudpro.R
import com.kiriko.hudpro.hud.HudSensors
import com.kiriko.hudpro.hud.TelemetryRecorder
import com.kiriko.hudpro.ui.granted
import com.kiriko.hudpro.ui.timestampName
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Kayıt sürerken uygulamayı ayakta tutan ön plan servisi. İki iş yapar:
 * - VIDEO: kamera oturumu (CameraSession) ekran kapalıyken / uygulama arka plandayken de kaydetmeye devam eder.
 * - RIDE: videosuz sürüş kaydı; yalnızca GPS ve sensör verisi (pil dostu).
 * Sensörleri kendisi de tuttuğu için ekran kapanınca GPS durmaz.
 */
class RecordingService : LifecycleService() {
    companion object {
        /** Videosuz sürüş kaydı sürüyor mu. */
        val rideActive = MutableStateFlow(false)
        val rideStartedAt = MutableStateFlow(0L)
        private const val ACTION_VIDEO = "video"
        private const val ACTION_RIDE = "ride"
        private const val ACTION_STOP_RIDE = "stop_ride"
        private const val ACTION_STOP_ALL = "stop_all"
        private const val ACTION_RELEASE = "release"
        private const val CHANNEL = "hud_recording"
        private const val NOTIFICATION_ID = 11

        fun startVideo(context: Context) = send(context, ACTION_VIDEO, foreground = true)
        fun startRide(context: Context) = send(context, ACTION_RIDE, foreground = true)
        fun stopRide(context: Context) = send(context, ACTION_STOP_RIDE)
        /** Video bittiğinde çağrılır; başka kayıt yoksa servis kapanır. */
        fun videoFinished(context: Context) = send(context, ACTION_RELEASE)

        private fun send(context: Context, action: String, foreground: Boolean = false) {
            val intent = Intent(context, RecordingService::class.java).setAction(action)
            if (foreground) ContextCompat.startForegroundService(context, intent) else context.startService(intent)
        }
    }

    private var sensorsHeld = false
    private var ride: TelemetryRecorder? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Kayıt", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_VIDEO -> {
                goForeground()
                holdSensors()
            }
            ACTION_RIDE -> {
                goForeground()
                holdSensors()
                if (ride == null) {
                    ride = TelemetryRecorder(this, timestampName("Surus")).also { it.start() }
                    rideActive.value = true
                    rideStartedAt.value = System.currentTimeMillis()
                    updateNotification()
                }
            }
            ACTION_STOP_RIDE -> {
                finishRide()
                stopIfIdle()
            }
            ACTION_STOP_ALL -> {
                finishRide()
                CameraSession.stopRecording()
                stopIfIdle()
            }
            ACTION_RELEASE -> stopIfIdle()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        finishRide()
        if (sensorsHeld) HudSensors.release()
        sensorsHeld = false
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun holdSensors() {
        if (!sensorsHeld) {
            HudSensors.acquire(this)
            sensorsHeld = true
        }
        // Ekran kapalıyken işlemci uyumasın; GPS ve kayıt kesintisiz sürsün.
        if (wakeLock == null) {
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KirikoHUD:recording").apply { acquire(6 * 60 * 60 * 1000L) }
        }
    }

    private fun finishRide() {
        ride?.stop()
        ride = null
        rideActive.value = false
    }

    private fun stopIfIdle() {
        if (ride == null && !CameraSession.isRecording()) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else updateNotification()
    }

    private fun goForeground() {
        var type = 0
        if (Build.VERSION.SDK_INT >= 30) {
            if (granted(Manifest.permission.CAMERA)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (granted(Manifest.permission.RECORD_AUDIO)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        if (Build.VERSION.SDK_INT >= 29 && granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP_ALL), flags)
        val video = CameraSession.isRecording()
        val text = listOfNotNull(
            "Video kaydı sürüyor".takeIf { video },
            "Sürüş kaydı sürüyor".takeIf { ride != null }
        ).joinToString(" · ").ifEmpty { "Kayıt hazırlanıyor" }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Kiriko HUD kayıt")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setUsesChronometer(true)
            .addAction(0, "Durdur", stop)
            .build()
    }
}
