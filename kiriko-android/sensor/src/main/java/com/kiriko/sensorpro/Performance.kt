package com.kiriko.sensorpro

import kotlin.math.max

internal data class AccelRun(val to50: Float, val to100: Float, val endedAt: Long)
internal data class BrakeRun(val seconds: Float, val meters: Float, val endedAt: Long)

internal enum class AccelPhase { WAITING, READY, RUNNING }
internal enum class BrakePhase { IDLE, ARMED, RUNNING }

/**
 * GPS hızından 0–50 / 0–100 km/h hızlanma ve 100–0 km/h fren ölçümü.
 * Zamanlar Location.elapsedRealtimeNanos ile verilir. GPS saniyede bir ölçtüğü için eşik geçiş
 * anı iki ölçüm arasında doğrusal ara değerle bulunur; fren mesafesi hızın zamana göre
 * integralidir (yamuk kuralı).
 */
internal class PerformanceTimer(
    private val launchKmh: Float = 1.5f,
    private val splitKmh: Float = 50f,
    private val targetKmh: Float = 100f
) {
    var accelPhase = AccelPhase.WAITING
        private set
    var brakePhase = BrakePhase.IDLE
        private set
    /** Süren ölçümün başlangıcı (elapsedRealtimeNanos), yoksa null. */
    var accelStart: Long? = null
        private set
    var brakeStart: Long? = null
        private set
    var brakeMeters = 0f
        private set
    var split = Float.NaN
        private set

    private var previousTime = 0L
    private var previousSpeed = Float.NaN
    private var topSpeed = 0f

    fun reset() {
        accelPhase = AccelPhase.WAITING
        brakePhase = BrakePhase.IDLE
        accelStart = null
        brakeStart = null
        brakeMeters = 0f
        split = Float.NaN
        previousSpeed = Float.NaN
    }

    /** Yeni GPS hızı; tamamlanan ölçümler varsa döner. */
    fun feed(time: Long, speedKmh: Float): Pair<AccelRun?, BrakeRun?> {
        if (!speedKmh.isFinite() || speedKmh < 0f) return null to null
        val hasPrevious = previousSpeed.isFinite() && time > previousTime
        if (hasPrevious && time - previousTime > MAX_GAP_NS) {
            // Sinyal boşluğu: yarım kalan ölçümler güvenilmez.
            accelPhase = AccelPhase.WAITING; accelStart = null
            brakePhase = BrakePhase.IDLE; brakeStart = null
        }
        val connected = hasPrevious && time - previousTime <= MAX_GAP_NS
        val t0 = previousTime
        val v0 = previousSpeed
        fun cross(level: Float): Long = if (!connected || speedKmh == v0) time
            else t0 + ((level - v0) / (speedKmh - v0) * (time - t0)).toLong()

        var accel: AccelRun? = null
        var brake: BrakeRun? = null

        // ---- 0–100 ----
        if (accelPhase == AccelPhase.WAITING && speedKmh <= launchKmh) accelPhase = AccelPhase.READY
        else if (accelPhase == AccelPhase.READY && speedKmh > launchKmh) {
            accelStart = if (connected && v0 <= launchKmh) cross(launchKmh) else time
            accelPhase = AccelPhase.RUNNING
            split = Float.NaN
            topSpeed = 0f
        }
        if (accelPhase == AccelPhase.RUNNING) {
            val start = accelStart ?: time
            if (split.isNaN() && speedKmh >= splitKmh) split = seconds(cross(splitKmh) - start)
            if (speedKmh >= targetKmh) {
                accel = AccelRun(split, seconds(cross(targetKmh) - start), time)
                accelPhase = AccelPhase.WAITING
                accelStart = null
            } else if (speedKmh < topSpeed - ABORT_DROP_KMH || time - start > MAX_ACCEL_NS) {
                // Gaz bırakıldı veya çok uzun sürdü: geçersiz.
                accelPhase = if (speedKmh <= launchKmh) AccelPhase.READY else AccelPhase.WAITING
                accelStart = null
            }
            topSpeed = max(topSpeed, speedKmh)
        }

        // ---- 100–0 ----
        when (brakePhase) {
            BrakePhase.IDLE -> if (speedKmh >= targetKmh) brakePhase = BrakePhase.ARMED
            BrakePhase.ARMED -> if (speedKmh < targetKmh) {
                val start = if (connected && v0 >= targetKmh) cross(targetKmh) else time
                brakeStart = start
                brakeMeters = metres(targetKmh, speedKmh, time - start)
                brakePhase = BrakePhase.RUNNING
                if (speedKmh <= launchKmh) brake = finishBrake(start, time, speedKmh, connected, ::cross)
            }
            BrakePhase.RUNNING -> {
                val start = brakeStart ?: time
                when {
                    speedKmh >= targetKmh -> { brakePhase = BrakePhase.ARMED; brakeStart = null }
                    speedKmh <= launchKmh -> {
                        val end = cross(launchKmh)
                        brakeMeters += metres(v0, launchKmh, end - t0)
                        brake = BrakeRun(seconds(end - start), brakeMeters, time)
                        brakePhase = BrakePhase.IDLE
                        brakeStart = null
                    }
                    time - start > MAX_BRAKE_NS -> { brakePhase = BrakePhase.IDLE; brakeStart = null }
                    else -> brakeMeters += metres(v0, speedKmh, time - t0)
                }
            }
        }

        previousTime = time
        previousSpeed = speedKmh
        return accel to brake
    }

    /** 100'ün altına inip aynı adımda durma (çok sert fren / seyrek GPS). */
    private fun finishBrake(start: Long, time: Long, speed: Float, connected: Boolean,
        cross: (Float) -> Long): BrakeRun {
        val end = if (connected) cross(launchKmh) else time
        brakeMeters = metres(targetKmh, launchKmh, end - start)
        brakePhase = BrakePhase.IDLE
        brakeStart = null
        return BrakeRun(seconds(end - start), brakeMeters, time)
    }

    private companion object {
        const val MAX_GAP_NS = 3_000_000_000L
        const val MAX_ACCEL_NS = 60_000_000_000L
        const val MAX_BRAKE_NS = 30_000_000_000L
        const val ABORT_DROP_KMH = 8f

        fun seconds(nanos: Long) = nanos / 1e9f

        /** İki hız arasında doğrusal değişimle geçen sürede alınan yol (m). */
        fun metres(fromKmh: Float, toKmh: Float, nanos: Long) =
            ((fromKmh + toKmh) / 2f / 3.6f) * seconds(nanos).coerceAtLeast(0f)
    }
}
