package com.kiriko.sensorpro

import kotlin.math.atan2
import kotlin.math.hypot

internal fun normalizeHeading(angle: Float): Float = ((angle % 360f) + 360f) % 360f

/** Android's rotation matrix maps device axes to magnetic east, north and up. */
internal fun screenHeading(matrix: FloatArray, quarterTurns: Int): Float {
    val axis = if (quarterTurns % 2 == 0) 1 else 0
    val sign = if (quarterTurns == 1 || quarterTurns == 2) -1f else 1f
    val topEast = sign * matrix[axis]
    val topNorth = sign * matrix[axis + 3]
    val topUp = sign * matrix[axis + 6]
    val blend = ((kotlin.math.abs(topUp) - .55f) / .40f).coerceIn(0f, 1f)
    val normal = if (topUp >= 0f) -blend else blend
    val east = (1f - blend) * topEast + normal * matrix[2]
    val north = (1f - blend) * topNorth + normal * matrix[5]
    if (hypot(east, north) < .08f) return Float.NaN
    return normalizeHeading(Math.toDegrees(atan2(east, north).toDouble()).toFloat())
}
