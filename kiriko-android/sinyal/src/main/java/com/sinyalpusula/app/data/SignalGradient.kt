package com.sinyalpusula.app.data

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

/** Sinyalin güçlendiği yön ve 100 m'de kaç dB arttığı. */
data class Gradient(val bearingDeg: Float, val dbPer100m: Float)

/**
 * Son yürünen yoldaki ölçümlere düzlem oturtur (dBm = a + b·doğu + c·kuzey) ve sinyalin
 * hangi yönde arttığını bulur. Kule konumu bilinmese de "o tarafa yürü" demeye yeter.
 * Yalnızca yürünen yön boyunca bilgi verir: düz bir yolda yolun iki yanını ayırt edemez.
 */
object SignalGradient {

    const val MIN_POINTS = 6
    const val MIN_SPREAD_M = 25.0
    /** Bundan zayıf eğimler gürültü sayılır. */
    const val MIN_SLOPE = 1.5

    fun fit(points: List<SignalPoint>): Gradient? {
        if (points.size < MIN_POINTS) return null
        val lat0 = points.map { it.lat }.average()
        val lon0 = points.map { it.lon }.average()
        val mLon = 111_320.0 * cos(lat0 * PI / 180)
        val x = points.map { (it.lon - lon0) * mLon }
        val y = points.map { (it.lat - lat0) * 111_320.0 }
        val z = points.map { it.dbm.toDouble() }

        var spread = 0.0
        for (i in x.indices) for (j in i + 1 until x.size) spread = maxOf(spread, hypot(x[i] - x[j], y[i] - y[j]))
        if (spread < MIN_SPREAD_M) return null

        // Merkezlenmiş en küçük kareler: [Sxx Sxy; Sxy Syy]·[b c] = [Sxz Syz]
        val zm = z.average()
        var sxx = 0.0; var sxy = 0.0; var syy = 0.0; var sxz = 0.0; var syz = 0.0
        for (i in x.indices) {
            sxx += x[i] * x[i]; sxy += x[i] * y[i]; syy += y[i] * y[i]
            sxz += x[i] * (z[i] - zm); syz += y[i] * (z[i] - zm)
        }
        val det = sxx * syy - sxy * sxy
        val (b, c) = if (det > 1e-6 * (sxx * syy).coerceAtLeast(1.0)) {
            ((sxz * syy - syz * sxy) / det) to ((syz * sxx - sxz * sxy) / det)
        } else {
            // Neredeyse düz bir çizgide yürünmüş: yalnızca o doğrultudaki eğim bulunabilir
            val len = sxx + syy
            if (len <= 0) return null
            val dx = if (sxx >= syy) 1.0 else sxy / syy
            val dy = if (sxx >= syy) sxy / sxx else 1.0
            val n = hypot(dx, dy)
            val ux = dx / n; val uy = dy / n
            var sp = 0.0; var spz = 0.0
            for (i in x.indices) { val p = x[i] * ux + y[i] * uy; sp += p * p; spz += p * (z[i] - zm) }
            val g = spz / sp
            (g * ux) to (g * uy)
        }
        val slope = hypot(b, c) * 100
        if (slope < MIN_SLOPE) return null
        val bearing = ((Math.toDegrees(atan2(b, c)) + 360) % 360).toFloat()
        return Gradient(bearing, slope.toFloat())
    }
}
