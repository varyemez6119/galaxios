package com.kiriko.hudpro.hud

import android.content.Context
import android.location.Location
import android.net.Uri
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Zaman damgalı tek ölçüm (epoch ms). */
data class TrackPoint(
    val timeMs: Long,
    val latitude: Double?,
    val longitude: Double?,
    val speedKmh: Float?,
    val altitude: Float?,
    val heading: Float?,
    val pitch: Float?,
    val roll: Float?,
    val gLateral: Float?,
    val gLongitudinal: Float?
)

/**
 * Sonradan videoya basılacak sürüş verisi. Uygulamanın kendi kaydından (CSV) ya da herhangi bir GPX
 * dosyasından okunur; istenen ana göre iki ölçüm arasında doğrusal ara değer üretir.
 */
class TelemetryTrack(val name: String, val points: List<TrackPoint>) {
    val startMs: Long get() = points.firstOrNull()?.timeMs ?: 0L
    val endMs: Long get() = points.lastOrNull()?.timeMs ?: 0L
    val hasOrientation: Boolean get() = points.any { it.roll != null }

    fun at(timeMs: Long): HudData {
        if (points.isEmpty()) return HudData(timeMs = timeMs)
        val index = points.binarySearchBy(timeMs) { it.timeMs }.let { if (it >= 0) it else -it - 1 }
        val a = points[(index - 1).coerceIn(0, points.lastIndex)]
        val b = points[index.coerceIn(0, points.lastIndex)]
        val span = (b.timeMs - a.timeMs).toFloat()
        val t = if (span <= 0f) 0f else ((timeMs - a.timeMs) / span).coerceIn(0f, 1f)
        fun lerp(x: Float?, y: Float?) = if (x == null || y == null) x ?: y else x + (y - x) * t
        fun lerpD(x: Double?, y: Double?) = if (x == null || y == null) x ?: y else x + (y - x) * t
        fun lerpAngle(x: Float?, y: Float?): Float? {
            if (x == null || y == null) return x ?: y
            var d = (y - x) % 360f
            if (d > 180f) d -= 360f
            if (d < -180f) d += 360f
            return (x + d * t + 360f) % 360f
        }
        val outside = timeMs < startMs - 2000 || timeMs > endMs + 2000
        return HudData(
            speedKmh = if (outside) null else lerp(a.speedKmh, b.speedKmh),
            latitude = lerpD(a.latitude, b.latitude),
            longitude = lerpD(a.longitude, b.longitude),
            gpsAltitude = lerp(a.altitude, b.altitude),
            gpsAccuracy = if (outside) null else 3f,
            heading = lerpAngle(a.heading, b.heading),
            pitch = lerp(a.pitch, b.pitch) ?: 0f,
            roll = lerp(a.roll, b.roll) ?: 0f,
            hasOrientation = hasOrientation,
            gLateral = lerp(a.gLateral, b.gLateral) ?: 0f,
            gLongitudinal = lerp(a.gLongitudinal, b.gLongitudinal) ?: 0f,
            maxSpeed = points.filter { it.timeMs <= timeMs }.maxOfOrNull { it.speedKmh ?: 0f } ?: 0f,
            locationPermission = true,
            timeMs = timeMs
        )
    }

    companion object {
        fun fromRide(ride: RideSummary) = TelemetryTrack(
            ride.name,
            ride.samples.map {
                TrackPoint(ride.startedAt + it.timeMs, it.latitude, it.longitude, it.speedKmh, it.altitude,
                    it.heading, it.pitch, it.roll, it.gLateral, it.gLongitudinal)
            }
        )

        /** GPX: konum, yükseklik ve zaman okunur; hız ve yön ardışık noktalardan hesaplanır. */
        fun fromGpx(context: Context, uri: Uri, name: String): TelemetryTrack {
            data class Raw(val lat: Double, val lon: Double, var ele: Float?, var time: Long?, var speed: Float?)
            val raws = ArrayList<Raw>()
            context.contentResolver.openInputStream(uri)?.use { input ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(input, null)
                var current: Raw? = null
                var tag = ""
                while (parser.next() != XmlPullParser.END_DOCUMENT) {
                    when (parser.eventType) {
                        XmlPullParser.START_TAG -> {
                            tag = parser.name.substringAfter(':')
                            if (tag == "trkpt" || tag == "rtept") {
                                val lat = parser.getAttributeValue(null, "lat")?.toDoubleOrNull()
                                val lon = parser.getAttributeValue(null, "lon")?.toDoubleOrNull()
                                current = if (lat != null && lon != null) Raw(lat, lon, null, null, null) else null
                            }
                        }
                        XmlPullParser.TEXT -> {
                            val text = parser.text.trim()
                            val point = current
                            if (point != null && text.isNotEmpty()) when (tag) {
                                "ele" -> point.ele = text.toFloatOrNull()
                                "time" -> point.time = parseIso(text)
                                "speed" -> point.speed = text.toFloatOrNull()?.times(3.6f)
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            val end = parser.name.substringAfter(':')
                            if ((end == "trkpt" || end == "rtept") && current?.time != null) raws += current
                            if (end == "trkpt" || end == "rtept") current = null
                            tag = ""
                        }
                    }
                }
            }
            raws.sortBy { it.time }
            val result = FloatArray(2)
            val points = raws.mapIndexed { i, p ->
                val prev = raws.getOrNull(i - 1)
                val next = raws.getOrNull(i + 1)
                var speed = p.speed
                var heading: Float? = null
                if (prev != null) {
                    Location.distanceBetween(prev.lat, prev.lon, p.lat, p.lon, result)
                    if (result[0] > 1f) heading = (result[1] + 360f) % 360f
                }
                if (speed == null) {
                    // Merkezi fark: önceki ile sonraki nokta arası (tek yönlü fark hızı yarım aralık geç gösterir)
                    val a = prev ?: p
                    val b = next ?: p
                    val dt = (b.time!! - a.time!!) / 1000f
                    if (dt > 0f) {
                        Location.distanceBetween(a.lat, a.lon, b.lat, b.lon, result)
                        speed = result[0] / dt * 3.6f
                    }
                }
                TrackPoint(p.time!!, p.lat, p.lon, speed, p.ele, heading, null, null, null, null)
            }
            // Ardışık iki nokta aynıysa yön boş kalır; bir önceki yönle doldur.
            var lastHeading: Float? = null
            val filled = points.map { pt -> (pt.heading ?: lastHeading).let { h -> lastHeading = h; pt.copy(heading = h) } }
            return TelemetryTrack(name, filled)
        }

        private fun parseIso(text: String): Long? {
            val patterns = listOf("yyyy-MM-dd'T'HH:mm:ss.SSSX", "yyyy-MM-dd'T'HH:mm:ssX", "yyyy-MM-dd'T'HH:mm:ss")
            for (pattern in patterns) {
                val format = SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                runCatching { return format.parse(text)?.time }
            }
            return null
        }
    }
}
