package com.kiriko.sensorpro

import kotlin.math.cos
import kotlin.math.sin

internal const val STANDARD_GRAVITY = 9.80665f

/**
 * Aracın telefon (cihaz) eksenlerindeki ileri ve sağ yönleri. Telefon araca sabit olduğu için
 * bu vektörler araç döndükçe değişmez; yalnızca montaj kalibrasyonunda yeniden hesaplanır.
 */
internal class VehicleAxes(val forward: FloatArray, val right: FloatArray)

/** [reference] cihazdan dünyaya dönüşüm matrisidir (SensorManager.getRotationMatrixFromVector). */
internal fun vehicleAxes(reference: FloatArray): VehicleAxes {
    val heading = mountHeading(reference)
    val s = sin(heading)
    val c = cos(heading)
    // Dünya eksenindeki yönü cihaz eksenine çevir: d = Rᵀ · w
    val forward = FloatArray(3) { i -> reference[i] * s + reference[3 + i] * c }
    val right = FloatArray(3) { i -> reference[i] * c - reference[3 + i] * s }
    return VehicleAxes(forward, right)
}

internal data class GForce(val lateral: Float, val longitudinal: Float)

/**
 * Yerçekimi çıkarılmış ivmeyi (m/s², cihaz ekseni) araç eksenine çevirir.
 * lateral > 0: sağa doğru ivme (sağa dönüş). longitudinal > 0: hızlanma, < 0: fren.
 */
internal fun vehicleG(axes: VehicleAxes, x: Float, y: Float, z: Float): GForce {
    val f = axes.forward
    val r = axes.right
    return GForce(
        (x * r[0] + y * r[1] + z * r[2]) / STANDARD_GRAVITY,
        (x * f[0] + y * f[1] + z * f[2]) / STANDARD_GRAVITY
    )
}

/** Örnekler arasında kaçırılmasın diye sensör hızında toplanan tepe değerler. */
internal data class MotionPeaks(
    val leanLeft: Float = Float.NaN,
    val leanRight: Float = Float.NaN,
    val lateralG: Float = Float.NaN,
    val accelG: Float = Float.NaN,
    val brakeG: Float = Float.NaN
)

/** NaN'i "değer yok" kabul eden maksimum. */
internal fun peak(old: Float, value: Float): Float = when {
    !value.isFinite() -> old
    !old.isFinite() -> value
    else -> maxOf(old, value)
}
