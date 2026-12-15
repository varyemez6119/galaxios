package com.kiriko.sensorpro

import android.content.Context
import android.location.Location
import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.Writer
import java.time.Instant
import kotlin.math.abs

internal data class Ride(
    val file: File, val started: Long, val ended: Long,
    val distance: Double = 0.0, val ascent: Float = 0f, val descent: Float = 0f,
    val topSpeed: Float = Float.NaN, val highAltitude: Float = Float.NaN,
    val maxRoll: Float = Float.NaN, val maxPitch: Float = Float.NaN,
    val lowPressure: Float = Float.NaN, val highPressure: Float = Float.NaN,
    val hasAltitude: Boolean = false, val hasDistance: Boolean = false,
    val leanLeft: Float = Float.NaN, val leanRight: Float = Float.NaN,
    val lateralG: Float = Float.NaN, val accelG: Float = Float.NaN, val brakeG: Float = Float.NaN
)

internal class RideStore(private val context: Context) {
    private val folder = File(context.filesDir, "rides")
    var history by mutableStateOf(emptyList<Ride>())
        private set
    var active by mutableStateOf<Ride?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    private var previousFix: Location? = null
    private var altitudeAnchor = Float.NaN
    private var writer: Writer? = null

    /** Geçmiş kayıtları ana iş parçacığını bloke etmeden okur. */
    fun load(scope: CoroutineScope) {
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                folder.listFiles { file -> file.extension == "csv" }.orEmpty().mapNotNull(::readRide)
            }
            val current = active?.file
            history = (history + loaded.filter { it.file != current })
                .distinctBy { it.file }.sortedByDescending { it.started }
        }
    }

    fun start() {
        if (active != null) return
        val now = System.currentTimeMillis()
        val file = File(folder, "kiriko-" + now + ".csv")
        try {
            folder.mkdirs()
            writer = FileOutputStream(file, false).bufferedWriter(Charsets.UTF_8).apply {
                write(HEADER)
                flush()
            }
            active = Ride(file, now, now)
            previousFix = null
            altitudeAnchor = Float.NaN
            message = null
        } catch (_: IOException) {
            closeWriter()
            message = "Kayıt başlatılamadı."
        }
    }

    fun stop() {
        val ride = active ?: return
        active = null
        closeWriter()
        if (ride.file.length() > HEADER.length) {
            history = listOf(ride) + history.filterNot { it.file == ride.file }
        } else ride.file.delete()
    }

    private fun closeWriter() {
        runCatching { writer?.close() }
        writer = null
    }

    fun rebaseAltitude() { altitudeAnchor = Float.NaN }

    fun record(sample: Sample) {
        val ride = active ?: return
        val fix = sample.fix?.takeIf { it.hasAccuracy() && it.accuracy <= 30f }
        val oldFix = previousFix
        val timeDelta = if (fix != null && oldFix != null) {
            fix.elapsedRealtimeNanos - oldFix.elapsedRealtimeNanos
        } else 0L
        val hasSegment = timeDelta in 1..6_000_000_000L
        val distance = if (hasSegment && fix != null && oldFix != null) {
            val step = oldFix.distanceTo(fix)
            val moving = fix.hasSpeed() && fix.speed >= 0.8f
            if (moving || step >= maxOf(4f, fix.accuracy, oldFix.accuracy)) step.toDouble() else 0.0
        } else 0.0
        previousFix = fix

        if (!altitudeAnchor.isFinite()) altitudeAnchor = sample.altitude
        val difference = sample.altitude - altitudeAnchor
        val change = if (difference.isFinite() && abs(difference) >= 1f) difference else 0f
        if (change != 0f) altitudeAnchor = sample.altitude
        val next = ride.copy(
            ended = sample.time, distance = ride.distance + distance,
            ascent = ride.ascent + change.coerceAtLeast(0f),
            descent = ride.descent + (-change).coerceAtLeast(0f),
            topSpeed = maximum(ride.topSpeed, sample.speed),
            highAltitude = maximum(ride.highAltitude, sample.altitude),
            maxRoll = maximum(maximum(maximum(ride.maxRoll, abs(sample.roll)),
                sample.peaks.leanLeft), sample.peaks.leanRight),
            leanLeft = maximum(ride.leanLeft, sample.peaks.leanLeft),
            leanRight = maximum(ride.leanRight, sample.peaks.leanRight),
            lateralG = maximum(ride.lateralG, sample.peaks.lateralG),
            accelG = maximum(ride.accelG, sample.peaks.accelG),
            brakeG = maximum(ride.brakeG, sample.peaks.brakeG),
            maxPitch = maximum(ride.maxPitch, abs(sample.pitch)),
            lowPressure = -maximum(-ride.lowPressure, -sample.pressure),
            highPressure = maximum(ride.highPressure, sample.pressure),
            hasAltitude = ride.hasAltitude || sample.altitude.isFinite(),
            hasDistance = ride.hasDistance || hasSegment
        )
        try {
            val row = listOf(Instant.ofEpochMilli(sample.time), sample.roll, sample.pitch, sample.heading,
                sample.speed, sample.fix?.latitude, sample.fix?.longitude,
                sample.fix?.takeIf { it.hasAltitude() }?.altitude,
                sample.fix?.takeIf { it.hasAccuracy() }?.accuracy, sample.satellites,
                sample.pressure, sample.barometricAltitude, next.distance, next.ascent, next.descent,
                next.topSpeed, next.highAltitude, next.maxRoll, next.maxPitch, next.lowPressure,
                next.highPressure, next.hasAltitude, next.hasDistance,
                sample.lateralG, sample.longitudinalG, next.leanLeft, next.leanRight,
                next.lateralG, next.accelG, next.brakeG)
            val out = writer ?: throw IOException("Kayıt dosyası açık değil")
            out.write(row.joinToString(",") { value ->
                when (value) {
                    null -> ""
                    is Float -> if (value.isFinite()) value.toString() else ""
                    is Double -> if (value.isFinite()) value.toString() else ""
                    else -> value.toString()
                }
            } + "\n")
            // Her satırı diske indir: uygulama beklenmedik kapanırsa en fazla bir örnek kaybolur.
            out.flush()
            active = next
        } catch (_: IOException) {
            stop()
            message = "Depolama hatası nedeniyle kayıt durdu."
        }
    }

    fun delete(ride: Ride) {
        if (ride.file.delete() || !ride.file.exists()) {
            history = history.filterNot { it.file == ride.file }
            message = null
        } else message = "Kayıt silinemedi."
    }

    fun export(ride: Ride, uri: Uri): Boolean = try {
        context.contentResolver.openOutputStream(uri, "w")?.use { output ->
            ride.file.inputStream().use { it.copyTo(output) }
        } != null
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    /** Kaydı GPX 1.1 olarak dışa aktarır (Strava, Google Earth vb.). Konum yoksa false. */
    fun exportGpx(ride: Ride, uri: Uri): Boolean = try {
        val points = readRoute(ride.file)
        points.isNotEmpty() && context.contentResolver.openOutputStream(uri, "w")?.use { output ->
            output.bufferedWriter(Charsets.UTF_8).use { writer ->
                writeGpx(points, "KIRIKO " + ride.file.nameWithoutExtension, writer)
            }
        } != null
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun readRide(file: File): Ride? = runCatching {
        file.useLines { lines ->
            // 23 sütun: 1.6 ve öncesi kayıtlar. 30 sütun: G-kuvveti ve sağ/sol yatış eklenmiş kayıtlar.
            val rows = lines.drop(1).map { it.split(',') }
                .filter { it.size == LEGACY_COLUMNS || it.size == COLUMNS }.iterator()
            if (!rows.hasNext()) return@useLines null
            val first = rows.next()
            var last = first
            while (rows.hasNext()) last = rows.next()
            fun number(index: Int) = last.getOrNull(index)?.toFloatOrNull() ?: Float.NaN
            Ride(file, file.nameWithoutExtension.removePrefix("kiriko-").toLongOrNull()
                ?: Instant.parse(first[0]).toEpochMilli(), Instant.parse(last[0]).toEpochMilli(),
                last[12].toDouble(), number(13), number(14), number(15), number(16),
                number(17), number(18), number(19), number(20), last[21].toBoolean(), last[22].toBoolean(),
                number(25), number(26), number(27), number(28), number(29))
        }
    }.getOrNull()

    private fun maximum(old: Float, value: Float): Float = when {
        !value.isFinite() -> old
        !old.isFinite() -> value
        else -> maxOf(old, value)
    }

    private companion object {
        const val HEADER = "utc,roll_deg,pitch_deg,mag_heading_deg,speed_kmh,latitude,longitude," +
            "gps_altitude_m,gps_accuracy_m,satellites_used,pressure_hpa,barometric_altitude_m," +
            "distance_m,ascent_m,descent_m,max_speed_kmh,max_altitude_m,max_abs_roll_deg," +
            "max_abs_pitch_deg,min_pressure_hpa,max_pressure_hpa,has_altitude,has_distance," +
            "lateral_g,longitudinal_g,max_lean_left_deg,max_lean_right_deg,max_lateral_g," +
            "max_accel_g,max_brake_g\n"
        const val LEGACY_COLUMNS = 23
        const val COLUMNS = 30
    }
}
