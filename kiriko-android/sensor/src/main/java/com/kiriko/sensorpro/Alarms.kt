package com.kiriko.sensorpro

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs

internal data class AlarmSettings(
    val enabled: Boolean = false,
    val sound: Boolean = true,
    val lean: Float = 45f,
    val lateralG: Float = 0.8f,
    val brakeG: Float = 0.8f
)

/** Eşik aşma mantığı: aşınca bir kez çalar, değer eşiğin %85'inin altına inince yeniden kurulur. */
internal class Threshold(private val cooldownMs: Long = 2_000L) {
    private var armed = true
    private var lastFired = Long.MIN_VALUE / 2

    fun shouldFire(value: Float, limit: Float, now: Long): Boolean {
        if (!value.isFinite() || !limit.isFinite() || limit <= 0f) return false
        if (value < limit * REARM) {
            armed = true
            return false
        }
        if (value < limit || !armed || now - lastFired < cooldownMs) return false
        armed = false
        lastFired = now
        return true
    }

    fun reset() {
        armed = true
        lastFired = Long.MIN_VALUE / 2
    }

    private companion object {
        const val REARM = 0.85f
    }
}

/** Yatış ve G-kuvveti alarmları: titreşim, isteğe bağlı ses ve ekranda uyarı. */
internal class MotionAlarms(private val context: Context) {
    private val prefs = context.getSharedPreferences("kiriko_alarms", Context.MODE_PRIVATE)

    var settings by mutableStateOf(load())
        private set
    /** Son uyarının metni; [serial] her uyarıda artar, ekran bunu izler. */
    var alert by mutableStateOf<String?>(null)
        private set
    var serial by mutableIntStateOf(0)
        private set

    private val lean = Threshold()
    private val lateral = Threshold()
    private val brake = Threshold()
    private var tone: ToneGenerator? = null

    private val vibrator: Vibrator? = try {
        if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }
    } catch (_: RuntimeException) {
        null
    }

    fun update(next: AlarmSettings) {
        settings = next
        lean.reset(); lateral.reset(); brake.reset()
        prefs.edit()
            .putBoolean("enabled", next.enabled)
            .putBoolean("sound", next.sound)
            .putFloat("lean", next.lean)
            .putFloat("lateral_g", next.lateralG)
            .putFloat("brake_g", next.brakeG)
            .apply()
    }

    fun checkLean(roll: Float) {
        val s = settings
        if (!s.enabled) return
        val value = abs(roll)
        if (lean.shouldFire(value, s.lean, SystemClock.elapsedRealtime())) {
            fire((if (roll < 0f) "◀ SOL YATIŞ " else "SAĞ YATIŞ ▶ ") + "%.0f°".format(value))
        }
    }

    fun checkG(lateralG: Float, longitudinalG: Float) {
        val s = settings
        if (!s.enabled) return
        val now = SystemClock.elapsedRealtime()
        if (lateral.shouldFire(abs(lateralG), s.lateralG, now)) {
            fire("YÜKSEK YANAL G  %.2f g".format(abs(lateralG)))
        }
        if (brake.shouldFire(-longitudinalG, s.brakeG, now)) {
            fire("SERT FREN  %.2f g".format(-longitudinalG))
        }
    }

    fun test() = fire("ALARM TESTİ", force = true)

    fun release() {
        tone?.release()
        tone = null
    }

    /** Kısa onay titreşimi (ör. ölçüm tamamlandı). */
    fun pulse() {
        try {
            vibrator?.takeIf { it.hasVibrator() }?.vibrate(VibrationEffect.createOneShot(120, 255))
        } catch (_: RuntimeException) { }
    }

    private fun fire(text: String, force: Boolean = false) {
        alert = text
        serial++
        try {
            vibrator?.takeIf { it.hasVibrator() }
                ?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 180, 90, 180), -1))
        } catch (_: RuntimeException) { }
        if (settings.sound || force) {
            try {
                val generator = tone ?: ToneGenerator(AudioManager.STREAM_ALARM, 90).also { tone = it }
                generator.startTone(ToneGenerator.TONE_PROP_BEEP2, 350)
            } catch (_: RuntimeException) {
                tone = null
            }
        }
    }

    private fun load() = AlarmSettings(
        enabled = prefs.getBoolean("enabled", false),
        sound = prefs.getBoolean("sound", true),
        lean = prefs.getFloat("lean", 45f),
        lateralG = prefs.getFloat("lateral_g", 0.8f),
        brakeG = prefs.getFloat("brake_g", 0.8f)
    )
}
