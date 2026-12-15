package com.kiriko.sensorpro

import kotlin.math.*

internal data class SkyDirection(val azimuth: Float, val elevation: Float)

internal fun horizontalDop(directions: List<SkyDirection>): Float {
    if (directions.size < 4) return Float.NaN
    val augmented = Array(4) { row -> DoubleArray(8).also { it[4 + row] = 1.0 } }
    for ((azimuth, elevation) in directions) {
        val a = Math.toRadians(azimuth.toDouble())
        val e = Math.toRadians(elevation.toDouble())
        val line = doubleArrayOf(cos(e) * sin(a), cos(e) * cos(a), sin(e), 1.0)
        for (i in 0..3) for (j in 0..3) augmented[i][j] += line[i] * line[j]
    }
    for (column in 0..3) {
        val pivot = (column..3).maxBy { abs(augmented[it][column]) }
        val divisor = augmented[pivot][column]
        if (!divisor.isFinite() || abs(divisor) < 1e-9) return Float.NaN
        val swap = augmented[column]
        augmented[column] = augmented[pivot]
        augmented[pivot] = swap
        for (j in 0..7) augmented[column][j] /= divisor
        for (i in 0..3) {
            if (i == column) continue
            val factor = augmented[i][column]
            for (j in 0..7) augmented[i][j] -= factor * augmented[column][j]
        }
    }
    return sqrt(augmented[0][4] + augmented[1][5]).toFloat()
}
