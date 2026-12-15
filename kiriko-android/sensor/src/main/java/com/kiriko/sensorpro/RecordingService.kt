package com.kiriko.sensorpro

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

open class SensorApp : Application() {
    internal val session by lazy { MeasurementSession(this) }

    override fun onCreate() {
        super.onCreate()
        com.kiriko.sensorpro.watch.AppWatchSource.ensure(this)   // Galaxy Watch link
    }
}

internal class MeasurementSession(private val context: Context) {
    val telemetry = Telemetry(KirikoSensors(context), PhoneGps(context), RideStore(context))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sampling: Job? = null
    private var visibleScreens = 0
    private var recordingService = false
    private var backgroundGps = false
    var starting by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    val performance = PerformanceMonitor(context, telemetry.sensors.alarms)

    init {
        telemetry.rides.load(scope)
        telemetry.gps.onFix = performance::feed
    }

    fun attachScreen() {
        visibleScreens++
        updateSampling()
    }

    fun detachScreen() {
        visibleScreens = (visibleScreens - 1).coerceAtLeast(0)
        updateSampling()
    }

    fun requestRecording() {
        if (starting || recordingService || telemetry.rides.active != null) return
        starting = true
        error = null
        val locator = context.getSystemService(LocationManager::class.java)
        val location = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED && locator.isProviderEnabled(LocationManager.GPS_PROVIDER)
        try {
            ContextCompat.startForegroundService(context, Intent(context, RecordingService::class.java)
                .setAction(RecordingService.START).putExtra(RecordingService.WITH_GPS, location))
        } catch (_: IllegalStateException) {
            recordingFailed("Kaydı başlatmak için uygulamayı açık tutup tekrar dene.")
        } catch (_: SecurityException) {
            recordingFailed("Android sürüş kaydının başlatılmasına izin vermedi.")
        }
    }

    fun requestStop() {
        if (recordingService) context.stopService(Intent(context, RecordingService::class.java))
    }

    fun beginRecording(location: Boolean): Boolean {
        telemetry.rides.start()
        starting = false
        if (telemetry.rides.active == null) return false
        recordingService = true
        backgroundGps = location
        updateSampling()
        return true
    }

    fun endRecording() {
        telemetry.rides.stop()
        starting = false
        recordingService = false
        backgroundGps = false
        updateSampling()
    }

    fun recordingFailed(message: String) {
        starting = false
        error = message
    }

    private fun updateSampling() {
        if (visibleScreens > 0 || recordingService) {
            if (visibleScreens == 0 && !backgroundGps) telemetry.gps.stop()
            if (sampling != null) return
            telemetry.sensors.start()
            sampling = scope.launch {
                while (true) {
                    telemetry.tick(allowGps = visibleScreens > 0 || backgroundGps)
                    if (recordingService && telemetry.rides.active == null) requestStop()
                    delay(1000)
                }
            }
        } else {
            sampling?.cancel()
            sampling = null
            telemetry.gps.stop()
            telemetry.sensors.stop()
            telemetry.stopMeasurements()
        }
    }
}

class RecordingService : Service() {
    private val session get() = (application as SensorApp).session
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != START) {
            stopSelf()
            return START_NOT_STICKY
        }
        var withGps = intent.getBooleanExtra(WITH_GPS, false)
        try {
            val notification = notification()
            try {
                foreground(notification, withGps)
            } catch (error: SecurityException) {
                if (!withGps) throw error
                withGps = false
                foreground(notification, false)
            }
            if (!session.beginRecording(withGps)) {
                stopSelf()
                return START_NOT_STICKY
            }
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:ride").apply {
                    setReferenceCounted(false)
                    // Unutulan bir kayıt pili sonsuza kadar tüketmesin.
                    acquire(MAX_RECORDING_MS)
                }
        } catch (_: SecurityException) {
            session.recordingFailed("Android sürüş kaydının başlatılmasına izin vermedi.")
            stopSelf()
        } catch (_: IllegalStateException) {
            session.recordingFailed("Kayıt başlatılamadı. Uygulama açıkken tekrar dene.")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun foreground(notification: Notification, withGps: Boolean) {
        if (Build.VERSION.SDK_INT >= 29) {
            val type = when {
                withGps -> ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                else -> 0
            }
            startForeground(NOTIFICATION_ID, notification, type)
        } else startForeground(NOTIFICATION_ID, notification)
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Sürüş kaydı", NotificationManager.IMPORTANCE_LOW))
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("open_records", true), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, RecordingService::class.java)
            .setAction(STOP), flags)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_recording)
            .setContentTitle("KIRIKO SENSOR PRO")
            .setContentText("Sürüş kaydı devam ediyor")
            .setContentIntent(open)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(null, "Kaydı durdur", stop).build())
            .build()
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        session.endRecording()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        const val START = "com.kiriko.sensorpro.START_RECORDING"
        const val WITH_GPS = "with_gps"
        private const val STOP = "com.kiriko.sensorpro.STOP_RECORDING"
        private const val CHANNEL = "ride_recording"
        private const val NOTIFICATION_ID = 34
        private const val MAX_RECORDING_MS = 12 * 60 * 60 * 1000L
    }
}
