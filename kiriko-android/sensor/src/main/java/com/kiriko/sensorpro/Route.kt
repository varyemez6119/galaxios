package com.kiriko.sensorpro

import java.io.File
import java.io.Writer
import java.time.Instant
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.tan

/** Kayıttaki tek bir konum örneği. */
internal data class RoutePoint(
    val time: Long, val latitude: Double, val longitude: Double,
    val speedKmh: Float, val elevation: Float
)

/** CSV sütunları (RideStore başlığıyla aynı sıra). */
private const val COL_TIME = 0
private const val COL_SPEED = 4
private const val COL_LAT = 5
private const val COL_LON = 6
private const val COL_GPS_ALT = 7
private const val COL_ACCURACY = 8
private const val COL_BARO_ALT = 11

/** Tek bir CSV satırından konum noktası; konum yoksa veya hassasiyet kötüyse null. */
internal fun parseRoutePoint(line: String, maxAccuracy: Float = 30f): RoutePoint? {
    val c = line.split(',')
    if (c.size < 12) return null
    val lat = c[COL_LAT].toDoubleOrNull() ?: return null
    val lon = c[COL_LON].toDoubleOrNull() ?: return null
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || (lat == 0.0 && lon == 0.0)) return null
    val accuracy = c[COL_ACCURACY].toFloatOrNull()
    if (accuracy != null && accuracy > maxAccuracy) return null
    val time = runCatching { Instant.parse(c[COL_TIME]).toEpochMilli() }.getOrNull() ?: return null
    val elevation = c[COL_BARO_ALT].toFloatOrNull()?.takeIf { it.isFinite() }
        ?: c[COL_GPS_ALT].toFloatOrNull() ?: Float.NaN
    return RoutePoint(time, lat, lon, c[COL_SPEED].toFloatOrNull() ?: Float.NaN, elevation)
}

/** Kayıt dosyasındaki rotayı okur; çizim için en fazla [maxPoints] noktaya seyreltir. */
internal fun readRoute(file: File, maxPoints: Int = Int.MAX_VALUE): List<RoutePoint> {
    val points = runCatching {
        file.useLines { lines -> lines.drop(1).mapNotNull { parseRoutePoint(it) }.toList() }
    }.getOrDefault(emptyList())
    if (points.size <= maxPoints) return points
    val step = points.size.toDouble() / maxPoints
    return List(maxPoints) { points[(it * step).toInt()] } + points.last()
}

/** Web Mercator dünya koordinatı (0..1). Harita karolarıyla aynı izdüşüm. */
internal fun mercatorX(longitude: Double): Double = (longitude + 180.0) / 360.0

internal fun mercatorY(latitude: Double): Double {
    val lat = Math.toRadians(latitude.coerceIn(-85.05112878, 85.05112878))
    return (1.0 - ln(tan(lat) + 1.0 / cos(lat)) / PI) / 2.0
}

/** Rotanın sığacağı en büyük yakınlaştırma seviyesi. */
internal fun fitZoom(points: List<RoutePoint>, widthPx: Float, heightPx: Float, tilePx: Float,
    maxZoom: Int = 17): Int {
    if (points.isEmpty()) return 3
    val spanX = points.maxOf { mercatorX(it.longitude) } - points.minOf { mercatorX(it.longitude) }
    val spanY = points.maxOf { mercatorY(it.latitude) } - points.minOf { mercatorY(it.latitude) }
    for (z in maxZoom downTo 2) {
        val world = tilePx * (1 shl z)
        if (spanX * world <= widthPx * 0.84 && spanY * world <= heightPx * 0.84) return z
    }
    return 2
}

/** GPX 1.1 yazar. 10 sn'den uzun sinyal boşluklarında yeni bir parça (trkseg) açar. */
internal fun writeGpx(points: List<RoutePoint>, name: String, out: Writer) {
    out.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
    out.write("<gpx version=\"1.1\" creator=\"KIRIKO SENSOR PRO\" " +
        "xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
    out.write("  <trk>\n    <name>${escapeXml(name)}</name>\n    <trkseg>\n")
    var previous: RoutePoint? = null
    for (p in points) {
        if (previous != null && p.time - previous.time > 10_000L) out.write("    </trkseg>\n    <trkseg>\n")
        out.write("      <trkpt lat=\"%.7f\" lon=\"%.7f\">".format(java.util.Locale.ROOT, p.latitude, p.longitude))
        if (p.elevation.isFinite()) out.write("<ele>%.1f</ele>".format(java.util.Locale.ROOT, p.elevation))
        out.write("<time>${Instant.ofEpochMilli(p.time)}</time></trkpt>\n")
        previous = p
    }
    out.write("    </trkseg>\n  </trk>\n</gpx>\n")
}

private fun escapeXml(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/** Hıza göre renk: yavaş camgöbeği → yeşil → sarı → turuncu → hızlı kırmızı (ARGB). */
internal fun speedColor(speed: Float, topSpeed: Float): Int {
    if (!speed.isFinite() || !topSpeed.isFinite() || topSpeed <= 0f) return 0xFF00E5FF.toInt()
    val stops = intArrayOf(0xFF00E5FF.toInt(), 0xFF00FF6A.toInt(), 0xFFFFE14D.toInt(),
        0xFFFF8B00.toInt(), 0xFFFF2E3A.toInt())
    val t = (speed / max(topSpeed, 1f)).coerceIn(0f, 1f) * (stops.size - 1)
    val i = t.toInt().coerceAtMost(stops.size - 2)
    val f = t - i
    fun mix(shift: Int): Int {
        val a = (stops[i] shr shift) and 0xFF
        val b = (stops[i + 1] shr shift) and 0xFF
        return (a + (b - a) * f).toInt().coerceIn(0, 255)
    }
    return (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
}
