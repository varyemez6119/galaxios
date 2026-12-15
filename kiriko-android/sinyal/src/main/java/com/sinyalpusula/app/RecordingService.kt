package com.sinyalpusula.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.sinyalpusula.app.data.Alerts
import com.sinyalpusula.app.data.CellReader
import com.sinyalpusula.app.data.CoverageRepo
import com.sinyalpusula.app.data.EventLog
import com.sinyalpusula.app.data.LocationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Kapsama kaydını ve sesli yön bulmayı ekran kapalıyken ya da başka uygulamadayken de sürdüren servis.
 * Kayıt ya da ses açıkken çalışır (ayarlar "recording" / "beep"); bildirimdeki DURDUR ikisini de kapatır.
 */
class RecordingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var cells: CellReader
    private lateinit var location: LocationProvider
    private var fix: Location? = null
    private val beeper = com.sinyalpusula.app.data.Beeper()
    @Volatile private var lastDbm: Int? = null
    private val prefs by lazy { getSharedPreferences("sinyalpusula", MODE_PRIVATE) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        cells = CellReader(this)
        location = LocationProvider(this)
        CoverageRepo.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            prefs.edit().putBoolean("recording", false).putBoolean("beep", false).apply()
            stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification("Başlatılıyor…"),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        )
        if (!running) {
            running = true
            location.start { fix = it }
            // Sesli yön bulma: sinyal güçlendikçe bip incelir ve sıklaşır
            scope.launch {
                while (isActive) {
                    val dbm = lastDbm
                    if (dbm == null || !prefs.getBoolean("beep", false)) { delay(1000); continue }
                    beeper.beep(dbm)
                    delay(beeper.intervalMs(dbm))
                }
            }
            scope.launch {
                while (isActive) {
                    val list = cells.read()
                    lastDbm = list.firstOrNull { it.isServing && it.dbm != 0 }?.dbm
                    val rec = prefs.getBoolean("recording", false)
                    if (rec) CoverageRepo.maybeRecord(this@RecordingService, fix, list)
                    EventLog.observe(this@RecordingService, list, fix)
                    Alerts.check(this@RecordingService, list)
                    val serving = list.firstOrNull { it.isServing }
                    // Uygulama açıkken widget'ı ekran günceller (kuleye uzaklıkla birlikte)
                    if (!MainActivity.visible) SignalWidget.push(this@RecordingService, serving, null, false)
                    val gpsOk = fix?.let { System.currentTimeMillis() - it.time < 10_000 && it.accuracy <= CoverageRepo.MAX_ACCURACY_M } == true
                    val text = buildString {
                        if (rec) append("${CoverageRepo.samples.value.size} nokta · ")
                        append(serving?.let { "${it.tech} ${it.dbm} dBm" } ?: "Sinyal yok")
                        if (rec && !gpsOk) append(" · GPS bekleniyor")
                    }
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text, rec))
                    delay(2000)
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        location.stop()
        super.onDestroy()
    }

    private fun notification(text: String, rec: Boolean = prefs.getBoolean("recording", false)): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Kapsama kaydı", NotificationManager.IMPORTANCE_LOW))
            }
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_signal)
            .setContentTitle(when {
                rec && prefs.getBoolean("beep", false) -> "Kapsama kaydı + ses"
                rec -> "Kapsama kaydı"
                else -> "Sesli yön bulma"
            })
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "DURDUR", stop)
            .build()
    }

    companion object {
        private const val CHANNEL = "kayit"
        private const val NOTIFICATION_ID = 10
        private const val ACTION_STOP = "stop"

        private val _running = MutableStateFlow(false)
        /** Servis çalışıyor mu. Bildirimden durdurulunca ekran da bunu görür. */
        val runningState: StateFlow<Boolean> = _running.asStateFlow()
        /** Servis çalışıyorsa uyarıları o verir; ekran ikinci kez vermesin diye. */
        var running: Boolean
            get() = _running.value
            private set(v) { _running.value = v }

        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, RecordingService::class.java))

        fun stop(context: Context) = context.stopService(Intent(context, RecordingService::class.java))

        /** Kayıt ya da ses açıksa servisi başlatır, ikisi de kapalıysa durdurur. */
        fun sync(context: Context) {
            val p = context.getSharedPreferences("sinyalpusula", Context.MODE_PRIVATE)
            val need = p.getBoolean("recording", false) || p.getBoolean("beep", false)
            if (need && !running) start(context) else if (!need && running) stop(context)
        }
    }
}
