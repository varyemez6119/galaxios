package com.sinyalpusula.app.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.sinyalpusula.app.R
import com.sinyalpusula.app.model.CellRecord

/** Uyarı ayarları (Ayarlar penceresinden değişir). */
data class AlertSettings(val onDrop: Boolean, val thresholdDbm: Int, val onHandover: Boolean)

/**
 * Sinyal belirlenen seviyenin altına düşünce ve bağlı kule değişince titreşim + bildirim verir.
 * Aynı uyarı 30 saniyede bir kereden sık gelmez; düşüş uyarısı sinyal 3 dB toparlanınca yeniden kurulur.
 */
object Alerts {

    const val CHANNEL = "uyarilar"
    private const val PREFS = "sinyalpusula"
    private const val GAP_MS = 30_000L

    private var lastSite: String? = null
    private var below = false
    private var lastDropAt = 0L
    private var lastHandoverAt = 0L

    fun settings(context: Context): AlertSettings {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return AlertSettings(
            onDrop = p.getBoolean("alert_drop", false),
            thresholdDbm = p.getInt("alert_threshold", -105),
            onHandover = p.getBoolean("alert_handover", false),
        )
    }

    fun save(context: Context, s: AlertSettings) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("alert_drop", s.onDrop)
            .putInt("alert_threshold", s.thresholdDbm)
            .putBoolean("alert_handover", s.onHandover)
            .apply()
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Sinyal uyarıları", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "Sinyal düşünce ve kule değişince" }
            )
        }
    }

    @Synchronized
    fun check(context: Context, cells: List<CellRecord>) {
        val serving = cells.firstOrNull { it.isServing && it.dbm != 0 } ?: return
        val s = settings(context)
        val now = System.currentTimeMillis()

        if (s.onDrop) {
            if (!below && serving.dbm < s.thresholdDbm) {
                below = true
                if (now - lastDropAt > GAP_MS) {
                    lastDropAt = now
                    fire(context, 1, "Sinyal düştü: ${serving.dbm} dBm", "Sınır ${s.thresholdDbm} dBm · ${serving.tech}", longArrayOf(0, 400, 150, 400))
                }
            } else if (below && serving.dbm >= s.thresholdDbm + 3) {
                below = false
            }
        }

        val site = serving.siteKey()
        if (site != null) {
            val prev = lastSite
            lastSite = site
            if (s.onHandover && prev != null && prev != site && now - lastHandoverAt > GAP_MS) {
                lastHandoverAt = now
                fire(context, 2, "Kule değişti", "${serving.tech} · ${serving.dbm} dBm", longArrayOf(0, 150))
            }
        }
    }

    private fun fire(context: Context, id: Int, title: String, text: String, pattern: LongArray) {
        vibrate(context, pattern)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannel(context)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_signal)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        NotificationManagerCompat.from(context).notify(id, n)
    }

    @Suppress("DEPRECATION")
    private fun vibrate(context: Context, pattern: LongArray) {
        val v: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        if (v == null || !v.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pattern, -1)) else v.vibrate(pattern, -1)
    }
}
