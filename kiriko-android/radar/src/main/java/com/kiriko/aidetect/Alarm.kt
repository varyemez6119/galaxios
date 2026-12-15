package com.kiriko.aidetect

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** Sesli + titresimli + bildirimli alarm. */
class Alarm(private val ctx: Context) {
    private var tone: ToneGenerator? = try { ToneGenerator(AudioManager.STREAM_ALARM, 100) } catch (_: Exception) { null }
    private var notifId = 100

    init {
        val ch = NotificationChannel(CHANNEL, "Kiriko Radar alarmları", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Aranan plaka ve güvenlik alanı alarmları"
            enableVibration(true)
        }
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    fun canNotify() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun fire(title: String, text: String, sound: Boolean = true) {
        if (sound) tone?.startTone(ToneGenerator.TONE_CDMA_HIGH_PBX_L, 1500)
        vibrate()
        if (canNotify()) {
            val open = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE
            )
            val n = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(title)
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            try { NotificationManagerCompat.from(ctx).notify(notifId++, n) } catch (_: SecurityException) {}
        }
    }

    private fun vibrate() {
        val v: Vibrator = if (Build.VERSION.SDK_INT >= 31)
            ctx.getSystemService(VibratorManager::class.java).defaultVibrator
        else @Suppress("DEPRECATION") ctx.getSystemService(Vibrator::class.java)
        v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 350, 150, 350, 150, 350), -1))
    }

    fun close() { tone?.release(); tone = null }

    companion object { const val CHANNEL = "kiriko_alarm" }
}

/** Aranan plaka listesi. Plakalar bosluksuz buyuk harf saklanir. */
object Watchlist {
    fun normalize(s: String) = s.uppercase().filter { it.isLetterOrDigit() }

    fun parse(text: String): Set<String> =
        text.split('\n', ',', ';').map { normalize(it) }.filter { it.length >= 4 }.toSet()

    /** Esleseni dondurur. Ayni uzunlukta tek karakter farki da (OCR hatasi) kabul edilir. */
    fun match(plate: String, list: Set<String>): Pair<String, Boolean>? {
        val p = normalize(plate)
        if (p in list) return p to true
        for (w in list) {
            if (w.length == p.length && w.indices.count { w[it] != p[it] } == 1) return w to false
        }
        return null
    }
}
