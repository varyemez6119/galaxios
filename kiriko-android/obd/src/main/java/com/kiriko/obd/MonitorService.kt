package com.kiriko.obd

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Ekran kapalıyken bağlantıyı ve uyarıları canlı tutar: ön plan bildirimi (canlı değerler),
 * uyarılar için ayrı yüksek öncelikli bildirim. Bağlantı kesilince kendini kapatır.
 */
class MonitorService : Service() {
    companion object {
        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running
        private const val CH_LIVE = "live"
        private const val CH_ALERT = "alerts"
        private const val ID_LIVE = 1
        private const val ID_ALERT = 2
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private var lastText = ""
    private var lastUpdate = 0L
    private var shown = emptySet<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CH_LIVE, "Canlı izleme", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Araç uyarıları", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true); vibrationPattern = longArrayOf(0, 400, 200, 400)
            })
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(this, ID_LIVE, live("Bağlanıyor…"),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        if (wake == null) {
            wake = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kiriko:obd").apply { acquire(6 * 3600_000L) }
            @Suppress("DEPRECATION")
            wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF, "kiriko:obd").apply { acquire() }
        }
        _running.value = true
        scope.launch {
            ObdEngine.state.collect { s ->
                if (s.conn == Conn.IDLE) { stopSelf(); return@collect }
                val now = System.currentTimeMillis()
                val text = summary(s)
                if (text != lastText && now - lastUpdate > 2000) {
                    lastText = text; lastUpdate = now
                    getSystemService(NotificationManager::class.java).notify(ID_LIVE, live(text))
                }
                val fresh = s.alerts.toSet() - shown
                shown = s.alerts.toSet()
                if (fresh.isNotEmpty() && !MainActivity.visible) alert(fresh.joinToString(" · "))
            }
        }
        return START_NOT_STICKY
    }

    private fun summary(s: ObdState): String {
        fun d(v: Double?) = v?.roundToInt()?.toString() ?: "—"
        val parts = mutableListOf("${d(s.values[Pids.RPM])} rpm", "${d(s.values[Pids.SPEED])} km/sa", "${d(s.values[Pids.COOLANT])} °C")
        s.voltage?.let { parts += String.format(Locale.forLanguageTag("tr"), "%.1f V", it) }
        if (s.alerts.isNotEmpty()) parts.add(0, "⚠ " + s.alerts.first())
        return parts.joinToString(" · ")
    }

    private fun open(): PendingIntent = PendingIntent.getActivity(this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)

    private fun live(text: String): Notification = NotificationCompat.Builder(this, CH_LIVE)
        .setSmallIcon(R.drawable.ic_launcher).setContentTitle("Kiriko OBD izliyor").setContentText(text)
        .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open()).build()

    private fun alert(text: String) {
        val n = NotificationCompat.Builder(this, CH_ALERT)
            .setSmallIcon(R.drawable.ic_launcher).setContentTitle("Araç uyarısı").setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_ALARM)
            .setDefaults(if (ObdEngine.alertConfig.sound) Notification.DEFAULT_ALL else 0)
            .setAutoCancel(true).setContentIntent(open()).build()
        getSystemService(NotificationManager::class.java).notify(ID_ALERT, n)
    }

    override fun onDestroy() {
        scope.cancel()
        try { wake?.release() } catch (_: RuntimeException) {}
        try { wifi?.release() } catch (_: RuntimeException) {}
        wake = null; wifi = null
        _running.value = false
        super.onDestroy()
    }
}
