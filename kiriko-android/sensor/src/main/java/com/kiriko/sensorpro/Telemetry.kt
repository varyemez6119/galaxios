package com.kiriko.sensorpro

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.location.GnssStatus
import android.location.altitude.AltitudeConverter
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.*
import java.io.IOException
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.*

internal data class Satellite(
    val id: Int, val azimuth: Float, val elevation: Float, val strength: Float, val used: Boolean
)

internal class PhoneGps(private val context: Context) : LocationListener {
    private val manager = context.getSystemService(LocationManager::class.java)
    private val provider = LocationManager.GPS_PROVIDER
    val supported = manager.allProviders.contains(provider)
    var permitted by mutableStateOf(false)
        private set
    var enabled by mutableStateOf(false)
        private set
    var fix by mutableStateOf<Location?>(null)
        private set
    var satellites by mutableStateOf(emptyList<Satellite>())
        private set
    private val conversionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var conversion: Job? = null
    private var lastConvertedNanos = Long.MIN_VALUE
    private val seaLevelConverter = if (Build.VERSION.SDK_INT >= 34) SeaLevelConverter(context) else null
    var seaLevelFix by mutableStateOf<Location?>(null)
        private set
    private var listening = false
    private var registered = false
    private val listener = object : GnssStatus.Callback() {
        override fun onStopped() { satellites = emptyList() }
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            if (!listening || !enabled) return
            satellites = List(status.satelliteCount) { i ->
                Satellite(status.getSvid(i), status.getAzimuthDegrees(i),
                    status.getElevationDegrees(i), status.getCn0DbHz(i), status.usedInFix(i))
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun refresh() {
        permitted = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        enabled = supported && manager.isProviderEnabled(provider)
        if (!permitted || !supported) {
            stop()
            return
        }
        if (listening) return
        try {
            manager.requestLocationUpdates(provider, 1000L, 0f, this, Looper.getMainLooper())
            listening = true
            registered = manager.registerGnssStatusCallback(listener, Handler(Looper.getMainLooper()))
        } catch (_: SecurityException) {
            stop()
            permitted = false
        } catch (_: RuntimeException) {
            // Bazı cihazlarda sağlayıcı geçici olarak kullanılamaz; bir sonraki saniyede yeniden denenir.
            stop()
        }
    }

    fun tick() {
        refresh()
        fix = fix?.takeIf(::fresh)
        seaLevelFix = seaLevelFix?.takeIf(::fresh)
        val candidate = fix ?: return
        val converter = seaLevelConverter ?: return
        if (!candidate.hasAltitude() || conversion != null ||
            candidate.elapsedRealtimeNanos == lastConvertedNanos) return
        lastConvertedNanos = candidate.elapsedRealtimeNanos
        conversion = conversionScope.launch {
            try {
                val converted = withContext(Dispatchers.IO) { converter.convert(candidate) }
                if (listening && enabled && converted != null && fresh(converted)) seaLevelFix = converted
            } finally {
                conversion = null
            }
        }
    }

    private fun fresh(location: Location): Boolean =
        SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos <= 5_000_000_000L

    fun stop() {
        conversion?.cancel()
        lastConvertedNanos = Long.MIN_VALUE
        seaLevelFix = null
        if (listening) runCatching { manager.removeUpdates(this) }
        if (registered) runCatching { manager.unregisterGnssStatusCallback(listener) }
        listening = false
        registered = false
        fix = null
        satellites = emptyList()
    }

    /** Her yeni GPS konumunda çağrılır (ör. 0–100 ölçümü). */
    var onFix: ((Location) -> Unit)? = null

    override fun onLocationChanged(location: Location) {
        if (listening && enabled) {
            fix = location
            onFix?.invoke(location)
        }
    }

    override fun onProviderEnabled(provider: String) { enabled = true }
    override fun onProviderDisabled(provider: String) {
        enabled = false
        seaLevelFix = null
        fix = null
        satellites = emptyList()
    }

    @Deprecated("Required by older Android versions")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
}

@RequiresApi(34)
private class SeaLevelConverter(private val context: Context) {
    private val converter = AltitudeConverter()

    @Synchronized
    fun convert(fix: Location): Location? {
        val copy = Location(fix)
        try {
            if (!copy.hasMslAltitude()) converter.addMslAltitudeToLocation(context, copy)
        } catch (_: IOException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        return copy.takeIf { it.hasMslAltitude() && it.mslAltitudeMeters.isFinite() }
    }
}

internal val Location?.seaLevelMeters: Float
    get() = if (Build.VERSION.SDK_INT >= 34 && this != null && hasMslAltitude()) mslAltitudeMeters.toFloat()
        else Float.NaN

internal val Location?.seaLevelAccuracy: Float
    get() = if (Build.VERSION.SDK_INT >= 34 && this != null && hasMslAltitudeAccuracy()) mslAltitudeAccuracyMeters
        else Float.NaN

internal val Location?.speedKmh: Float
    get() = this?.takeIf { it.hasSpeed() }?.speed?.times(3.6f) ?: Float.NaN

internal data class Sample(
    val time: Long, val roll: Float, val pitch: Float, val heading: Float,
    val pressure: Float, val altitude: Float, val fix: Location?, val satellites: Int?,
    val barometricAltitude: Float,
    val lateralG: Float = Float.NaN, val longitudinalG: Float = Float.NaN,
    /** Bu örnekle bir önceki arasında sensör hızında yakalanan tepe değerler. */
    val peaks: MotionPeaks = MotionPeaks()
) {
    val speed get() = fix.speedKmh
}

internal class Telemetry(val sensors: KirikoSensors, val gps: PhoneGps, val rides: RideStore) {
    val samples = mutableStateListOf<Sample>()
    var relativeAltitude by mutableFloatStateOf(Float.NaN)
        private set
    var verticalSpeed by mutableFloatStateOf(Float.NaN)
        private set
    var altitude by mutableFloatStateOf(Float.NaN)
        private set
    var altitudeStatus by mutableStateOf("Ölçüm bekleniyor")
        private set
    var altitudeSource by mutableStateOf("RAKIM")
        private set
    private var altitudeZero = Float.NaN
    private var declination by mutableFloatStateOf(Float.NaN)
    private var declinationReference: Location? = null
    val usesTrueNorth get() = declination.isFinite()
    val compassHeading get() = normalizeHeading(sensors.heading + (if (usesTrueNorth) declination else 0f))
    private val altitudeOffsets = ArrayDeque<Float>()
    private val driftErrors = ArrayDeque<Float>()
    private var lastAltitudeFix = Long.MIN_VALUE
    private var previous: Sample? = null
    private var previousTime = 0L

    fun zeroAltitude() {
        altitudeZero = altitude
        relativeAltitude = if (altitudeZero.isFinite()) 0f else Float.NaN
    }

    fun stopMeasurements() {
        samples.clear()
        altitudeOffsets.clear()
        driftErrors.clear()
        lastAltitudeFix = Long.MIN_VALUE
        altitude = Float.NaN
        altitudeSource = "RAKIM"
        altitudeStatus = "Ölçüm bekleniyor"
        altitudeZero = Float.NaN
        relativeAltitude = Float.NaN
        previous = null
        verticalSpeed = Float.NaN
    }

    fun tick(allowGps: Boolean = true) {
        if (allowGps) gps.tick() else gps.stop()
        val fix = gps.fix
        if (fix != null && fix.hasAccuracy() && fix.accuracy <= 100f &&
            (declinationReference?.let { it.distanceTo(fix) > 1000f } != false)) {
            val field = GeomagneticField(fix.latitude.toFloat(), fix.longitude.toFloat(),
                fix.altitude.takeIf { fix.hasAltitude() }?.toFloat() ?: 0f, System.currentTimeMillis())
            declination = field.declination
            declinationReference = fix
        }
        val seaLevel = gps.seaLevelFix
        val gpsAltitude = seaLevel.seaLevelMeters
        val accuracy = seaLevel.seaLevelAccuracy
        val reliableGps = accuracy in 0f..15f
        var anchored = false
        if (!sensors.hasGpsAltitudeReference && reliableGps && gpsAltitude.isFinite() &&
            seaLevel != null && seaLevel.elapsedRealtimeNanos != lastAltitudeFix && sensors.altitude.isFinite()) {
            lastAltitudeFix = seaLevel.elapsedRealtimeNanos
            altitudeOffsets.addLast(gpsAltitude - sensors.altitude)
            if (altitudeOffsets.size == 5) {
                anchored = sensors.useGpsAltitude(sensors.altitude + altitudeOffsets.sorted()[2])
                altitudeOffsets.clear()
            }
        } else if (sensors.hasGpsAltitudeReference && reliableGps && gpsAltitude.isFinite() &&
            seaLevel != null && seaLevel.elapsedRealtimeNanos != lastAltitudeFix && sensors.altitude.isFinite()) {
            // Referans alındıktan sonra da GPS ile barometre farkını izle; hava basıncı
            // değiştikçe oluşan kaymayı yaklaşık her 30 sn'de küçük bir adımla düzelt.
            lastAltitudeFix = seaLevel.elapsedRealtimeNanos
            driftErrors.addLast(gpsAltitude - sensors.altitude)
            if (driftErrors.size >= DRIFT_WINDOW) {
                val step = sensors.nudgeGpsAltitude(driftErrors.sorted()[DRIFT_WINDOW / 2])
                driftErrors.clear()
                if (step != 0f) {
                    // Düzeltme sahte tırmanış/iniş veya dikey hız sıçraması üretmesin.
                    if (altitudeZero.isFinite()) altitudeZero += step
                    previous = null
                    rides.rebaseAltitude()
                }
            }
        }
        val barometric = sensors.altitude
        val useBarometer = barometric.isFinite() &&
            (sensors.hasGpsAltitudeReference || !gpsAltitude.isFinite())
        val source = when {
            useBarometer -> "RAKIM (BAROMETRE)"
            gpsAltitude.isFinite() -> "RAKIM (GPS)"
            else -> "RAKIM"
        }
        altitude = if (useBarometer) barometric else gpsAltitude
        if (anchored || source != altitudeSource) {
            previous = null
            altitudeZero = Float.NaN
            rides.rebaseAltitude()
            // Kaynak değişince eski rakım değerleri farklı bir referansa göredir; grafikte
            // sahte sıçrama (ör. −100 m → 9 m) oluşmasın diye geçmişteki rakımları temizle.
            for (i in samples.indices) {
                if (samples[i].altitude.isFinite()) samples[i] = samples[i].copy(altitude = Float.NaN)
            }
        }
        altitudeSource = source
        altitudeStatus = when {
            useBarometer && sensors.hasGpsAltitudeReference -> "Barometre · deniz seviyesi"
            useBarometer -> "Barometre · tahmini"
            gpsAltitude.isFinite() && reliableGps -> "GPS · ±%.0f m".format(accuracy)
            gpsAltitude.isFinite() -> "GPS · hassasiyet düşük veya belirsiz"
            fix?.hasAltitude() == true -> "Deniz seviyesi rakımı bekleniyor"
            gps.enabled && gps.permitted -> "GPS ölçümü bekleniyor"
            else -> "Rakım verisi yok"
        }
        val sample = Sample(System.currentTimeMillis(),
            sensors.roll.takeIf { sensors.sensorReady } ?: Float.NaN,
            sensors.pitch.takeIf { sensors.sensorReady } ?: Float.NaN,
            sensors.heading.takeIf { sensors.headingReady } ?: Float.NaN,
            sensors.pressure, altitude, fix,
            gps.satellites.takeIf { it.isNotEmpty() }?.count { it.used }, barometric,
            sensors.lateralG, sensors.longitudinalG, sensors.drainWindow())
        if (sample.altitude.isFinite()) {
            if (!altitudeZero.isFinite()) altitudeZero = sample.altitude
            relativeAltitude = sample.altitude - altitudeZero
        } else relativeAltitude = Float.NaN
        val now = SystemClock.elapsedRealtime()
        val seconds = (now - previousTime) / 1000f
        val old = previous
        verticalSpeed = if (old != null && seconds in 0.2f..3f &&
            old.altitude.isFinite() && sample.altitude.isFinite()) {
            val rate = (sample.altitude - old.altitude) / seconds
            if (verticalSpeed.isFinite()) verticalSpeed * 0.75f + rate * 0.25f else rate
        } else Float.NaN
        previous = sample
        previousTime = now
        samples.add(sample)
        if (samples.size > 61) samples.removeAt(0)
        rides.record(sample)
    }

    private companion object {
        const val DRIFT_WINDOW = 30
    }
}
