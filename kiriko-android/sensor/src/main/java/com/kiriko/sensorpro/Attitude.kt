package com.kiriko.sensorpro

import kotlin.math.*

internal data class Tilt(val roll: Float, val pitch: Float)

/**
 * Montaj anındaki aracın ileri yönü (radyan, dünya ekseninde). Telefon yatıksa üst kenarı,
 * dik duruyorsa X ekseni sağı gösterecek şekilde ekranın arkası ileri kabul edilir.
 */
internal fun mountHeading(reference: FloatArray): Float =
    if (hypot(reference[1], reference[4]) > 0.08f) atan2(reference[1], reference[4])
    else atan2(-reference[3], reference[0])

internal fun mountedTilt(reference: FloatArray, current: FloatArray): Tilt {
    // Project the measured up vector onto the original world axes of the mount.
    fun projected(row: Int): Float = current[6] * reference[row * 3] +
        current[7] * reference[row * 3 + 1] + current[8] * reference[row * 3 + 2]

    val x = projected(0)
    val y = projected(1)
    val z = projected(2)
    // Preserve the vehicle's initial heading as its forward axis while leveling the mount.
    val heading = mountHeading(reference)
    val right = x * cos(heading) - y * sin(heading)
    val forward = x * sin(heading) + y * cos(heading)
    return Tilt(Math.toDegrees(atan2(-right, z).toDouble()).toFloat(),
        Math.toDegrees(asin(-forward.coerceIn(-1f, 1f)).toDouble()).toFloat())
}
