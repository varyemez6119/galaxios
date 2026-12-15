package com.kiriko.hudpro.hud

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Bir kayıt anındaki ölçümler. */
data class TelemetrySample(
    val timeMs: Long,
    val latitude: Double?,
    val longitude: Double?,
    val speedKmh: Float?,
    val altitude: Float?,
    val heading: Float?,
    val pitch: Float,
    val roll: Float,
    val gLateral: Float,
    val gLongitudinal: Float
)

data class RideSummary(
    val file: File,
    val name: String,
    val startedAt: Long,
    val durationSec: Int,
    val distanceKm: Float,
    val maxSpeed: Float,
    val avgSpeed: Float,
    val maxLean: Float,
    val samples: List<TelemetrySample>
)

/**
 * Video kaydıyla birlikte yarım saniyede bir hız, konum, yön, eğim ve G değerlerini kaydeder.
 * Bitince uygulama içine CSV ve (GPS varsa) Download/KirikoHUD içine GPX dosyası yazılır.
 */
class TelemetryRecorder(private val context: Context, private val name: String) {
    private val handler = Handler(Looper.getMainLooper())
    private val samples = ArrayList<TelemetrySample>()
    private var startedAt = 0L
    private var wallStart = 0L
    private val tick = object : Runnable {
        override fun run() {
            val d = HudSensors.state.value
            samples += TelemetrySample(
                SystemClock.elapsedRealtime() - startedAt, d.latitude, d.longitude, d.speedKmh, d.altitude,
                d.heading, d.pitch, d.roll, d.gLateral, d.gLongitudinal
            )
            handler.postDelayed(this, 500)
        }
    }

    fun start() {
        startedAt = SystemClock.elapsedRealtime()
        wallStart = System.currentTimeMillis()
        handler.post(tick)
    }

    /** Kaydı bitirir; hiç örnek yoksa dosya yazılmaz. */
    fun stop(): File? {
        handler.removeCallbacks(tick)
        if (samples.size < 2) return null
        val file = File(Rides.dir(context), "$name.csv")
        file.bufferedWriter().use { out ->
            out.write("# start=$wallStart\n")
            out.write("t_ms,lat,lon,speed_kmh,alt_m,heading,pitch,roll,g_lat,g_long\n")
            for (s in samples) {
                out.write(listOf(s.timeMs, s.latitude ?: "", s.longitude ?: "", s.speedKmh ?: "", s.altitude ?: "",
                    s.heading ?: "", s.pitch, s.roll, s.gLateral, s.gLongitudinal).joinToString(","))
                out.write("\n")
            }
        }
        exportGpx()
        return file
    }

    private fun exportGpx() {
        val points = samples.filter { it.latitude != null && it.longitude != null }
        if (points.isEmpty() || Build.VERSION.SDK_INT < 29) return
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val gpx = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<gpx version=\"1.1\" creator=\"Kiriko HUD Pro\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
            append("<trk><name>$name</name><trkseg>\n")
            for (p in points) {
                append("<trkpt lat=\"${p.latitude}\" lon=\"${p.longitude}\">")
                p.altitude?.let { append("<ele>$it</ele>") }
                append("<time>${iso.format(Date(wallStart + p.timeMs))}</time></trkpt>\n")
            }
            append("</trkseg></trk></gpx>\n")
        }
        runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "$name.gpx")
                put(MediaStore.Downloads.MIME_TYPE, "application/gpx+xml")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/KirikoHUD")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
            context.contentResolver.openOutputStream(uri)?.use { it.write(gpx.toByteArray()) }
        }
    }
}

object Rides {
    fun dir(context: Context): File = File(context.filesDir, "rides").apply { mkdirs() }

    fun list(context: Context): List<RideSummary> =
        dir(context).listFiles { f -> f.extension == "csv" }.orEmpty()
            .sortedByDescending { it.lastModified() }
            .mapNotNull { runCatching { load(it) }.getOrNull() }

    fun load(file: File): RideSummary {
        var start = file.lastModified()
        val samples = ArrayList<TelemetrySample>()
        file.forEachLine { line ->
            when {
                line.startsWith("# start=") -> start = line.removePrefix("# start=").toLongOrNull() ?: start
                line.startsWith("#") || line.startsWith("t_ms") || line.isBlank() -> Unit
                else -> {
                    val c = line.split(",")
                    if (c.size >= 10) samples += TelemetrySample(
                        c[0].toLong(), c[1].toDoubleOrNull(), c[2].toDoubleOrNull(), c[3].toFloatOrNull(),
                        c[4].toFloatOrNull(), c[5].toFloatOrNull(), c[6].toFloat(), c[7].toFloat(), c[8].toFloat(), c[9].toFloat()
                    )
                }
            }
        }
        var distance = 0.0
        var previous: TelemetrySample? = null
        val result = FloatArray(1)
        for (s in samples) {
            val prev = previous
            if (s.latitude != null && s.longitude != null) {
                if (prev?.latitude != null && prev.longitude != null) {
                    android.location.Location.distanceBetween(prev.latitude, prev.longitude, s.latitude, s.longitude, result)
                    // GPS sıçramalarını ele: yarım saniyede 50 m'den fazlası (360 km/s) gerçek değil.
                    if (result[0] < 50f) distance += result[0]
                }
                previous = s
            }
        }
        val speeds = samples.mapNotNull { it.speedKmh }
        val moving = samples.filter { (it.speedKmh ?: 0f) >= 8f }
        return RideSummary(
            file = file,
            name = file.nameWithoutExtension,
            startedAt = start,
            durationSec = ((samples.lastOrNull()?.timeMs ?: 0L) / 1000).toInt(),
            distanceKm = (distance / 1000.0).toFloat(),
            maxSpeed = speeds.maxOrNull() ?: 0f,
            avgSpeed = if (speeds.isEmpty()) 0f else speeds.average().toFloat(),
            maxLean = moving.maxOfOrNull { kotlin.math.abs(it.roll) } ?: 0f,
            samples = samples
        )
    }
}
