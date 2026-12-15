package com.kiriko.hudpro.hud

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.ToneGenerator
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.Surface
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.kiriko.hudpro.overlay.HudNotificationListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sqrt

/** HUD'un gösterdiği anlık veriler. Açılar derece cinsinden, ekran (display) eksenlerine göre. */
data class HudData(
    val speedKmh: Float? = null,
    val gpsAccuracy: Float? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val gpsAltitude: Float? = null,
    val baroAltitude: Float? = null,
    val pressureHpa: Float? = null,
    val satellitesUsed: Int? = null,
    val satellitesSeen: Int? = null,
    /** Kameranın baktığı yön (kuzey = 0). Pusula güvenilmezse null. */
    val heading: Float? = null,
    /** Kamera ekseninin ufka göre açısı (kalibrasyon uygulanmış); dik tutup ileri bakarken 0. */
    val pitch: Float = 0f,
    /** Sağ taraf aşağı pozitif (kalibrasyon uygulanmış). */
    val roll: Float = 0f,
    val hasOrientation: Boolean = false,
    val gLateral: Float = 0f,
    val gLongitudinal: Float = 0f,
    val battery: Int? = null,
    val charging: Boolean = false,
    /** Ekran eksenlerine yeniden eşlenmiş döndürme matrisi (cihaz -> dünya: Doğu, Kuzey, Yukarı). */
    val rotation: FloatArray? = null,
    val locationPermission: Boolean = false,
    val maxSpeed: Float = 0f,
    val maxG: Float = 0f,
    val maxLeanLeft: Float = 0f,
    val maxLeanRight: Float = 0f,
    val night: Boolean = false,
    val lux: Float? = null,
    val speedLimit: Int = 0,
    val mediaTitle: String? = null,
    val mediaArtist: String? = null,
    val mediaPlaying: Boolean = false,
    val mediaAccess: Boolean = false,
    /** Sonradan HUD basılan videolarda saat göstergesi kayıt anını göstersin diye; canlıda null. */
    val timeMs: Long? = null,
    // ---- OBD-II (araçtan) ----
    val obdConnected: Boolean = false,
    val obdStatus: String = "Bağlı değil",
    val rpm: Float? = null,
    val obdSpeed: Float? = null,
    val coolantC: Float? = null,
    val intakeC: Float? = null,
    val engineLoad: Float? = null,
    val throttle: Float? = null,
    val fuelPct: Float? = null,
    val voltage: Float? = null,
    val useObdSpeed: Boolean = true,
    val rpmMax: Int = 7000,
    /** Telefonun işlemci/bellek/depolama/ağ verileri (görev yöneticisi gibi). */
    val sys: SysInfo? = null
) {
    val altitude: Float? get() = gpsAltitude ?: baroAltitude
    val altitudeSource: String get() = if (gpsAltitude != null) "GPS" else if (baroAltitude != null) "BARO" else ""
    /** Göstergelerde kullanılan hız: OBD bağlı ve seçiliyse araçtan, değilse GPS'ten. */
    val displaySpeed: Float? get() = if (useObdSpeed && obdConnected && obdSpeed != null) obdSpeed else speedKmh
    val speedSource: String get() = if (useObdSpeed && obdConnected && obdSpeed != null) "OBD" else "GPS"
    val overLimit: Boolean get() = speedLimit > 0 && (displaySpeed ?: 0f) > speedLimit
}

/**
 * Telefonun kendi sensörlerini tek yerden okur. Ekranlar ve overlay servisi [acquire]/[release] ile kullanır;
 * son kullanıcı bırakınca tüm dinleyiciler kapanır. Yalnızca ana iş parçacığından çağrılmalı.
 */
object HudSensors : SensorEventListener, LocationListener {
    /** Maksimum G ve yatış yalnızca bu hızın üstünde sayılır (elde sallamak rekor kırmasın). */
    private const val MOTION_THRESHOLD_KMH = 8f

    private val mutableState = MutableStateFlow(HudData())
    val state: StateFlow<HudData> = mutableState

    private var users = 0
    private var app: Context? = null
    private var sensorManager: SensorManager? = null
    private var locationManager: LocationManager? = null
    private var locationActive = false
    private val handler = Handler(Looper.getMainLooper())

    private val deviceMatrix = FloatArray(9)
    private var compassAccuracy = SensorManager.SENSOR_STATUS_ACCURACY_HIGH
    private var gx = 0f
    private var gz = 0f
    private var lastFixAt = 0L
    private var rawPitch = 0f
    private var rawRoll = 0f
    private var darkSince = 0L
    private var brightSince = 0L
    private var autoNight = false
    private var alertArmed = true
    private var tone: ToneGenerator? = null

    private var mediaManager: MediaSessionManager? = null
    private var mediaController: MediaController? = null

    private val staleCheck = object : Runnable {
        override fun run() {
            if (lastFixAt != 0L && SystemClock.elapsedRealtime() - lastFixAt > 6000) {
                mutableState.update { it.copy(speedKmh = null, gpsAccuracy = null) }
            }
            applySettings()
            handler.postDelayed(this, 1000)
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            if (level >= 0 && scale > 0) {
                mutableState.update {
                    it.copy(
                        battery = level * 100 / scale,
                        charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                            status == BatteryManager.BATTERY_STATUS_FULL
                    )
                }
            }
        }
    }

    private val gnssCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            var used = 0
            for (i in 0 until status.satelliteCount) if (status.usedInFix(i)) used++
            mutableState.update { it.copy(satellitesUsed = used, satellitesSeen = status.satelliteCount) }
        }
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list -> pickController(list) }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = publishMedia()
        override fun onPlaybackStateChanged(state: PlaybackState?) = publishMedia()
        override fun onSessionDestroyed() {
            mediaController = null
            publishMedia()
        }
    }

    fun acquire(context: Context) {
        users++
        if (users == 1) start(context.applicationContext)
    }

    fun release() {
        if (users == 0) return
        users--
        if (users == 0) stop()
    }

    /** Konum izni sonradan verildiğinde çağrılır. */
    fun refreshLocation() {
        if (users > 0 && !locationActive) startLocation()
    }

    /** Bildirim erişimi verildiğinde ya da ekrana dönüldüğünde müzik takibini yeniden dener. */
    fun refreshMedia() {
        if (users > 0) startMedia()
    }

    /** Şu anki duruşu sıfır kabul eder (telefon tutucuda tam dik durmasa bile ufuk düz görünür). */
    fun calibrate(context: Context) {
        Settings.update(context) { it.copy(pitchOffset = rawPitch, rollOffset = rawRoll) }
    }

    fun clearCalibration(context: Context) {
        Settings.update(context) { it.copy(pitchOffset = 0f, rollOffset = 0f) }
    }

    fun resetMax() {
        mutableState.update { it.copy(maxSpeed = 0f, maxG = 0f, maxLeanLeft = 0f, maxLeanRight = 0f) }
    }

    private fun start(context: Context) {
        app = context
        Settings.load(context)
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        sensorManager = sensors
        sensors?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        sensors?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        sensors?.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        sensors?.getDefaultSensor(Sensor.TYPE_LIGHT)?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
        ContextCompat.registerReceiver(
            context, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        startLocation()
        startMedia()
        applySettings()
        handler.post(staleCheck)
        SystemStats.start(context) { info -> mutableState.update { it.copy(sys = info) } }
    }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        val context = app ?: return
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        mutableState.update { it.copy(locationPermission = granted) }
        if (!granted) return
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        locationManager = manager
        runCatching {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, this, Looper.getMainLooper())
            manager.registerGnssStatusCallback(gnssCallback, handler)
            locationActive = true
        }
    }

    private fun startMedia() {
        val context = app ?: return
        val access = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
        mutableState.update { it.copy(mediaAccess = access) }
        if (!access || mediaManager != null) return
        val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
        val component = ComponentName(context, HudNotificationListener::class.java)
        runCatching {
            manager.addOnActiveSessionsChangedListener(sessionsListener, component, handler)
            mediaManager = manager
            pickController(manager.getActiveSessions(component))
        }
    }

    private fun pickController(list: List<MediaController>?) {
        val chosen = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list?.firstOrNull()
        if (chosen?.sessionToken == mediaController?.sessionToken) {
            publishMedia()
            return
        }
        mediaController?.unregisterCallback(controllerCallback)
        mediaController = chosen
        chosen?.registerCallback(controllerCallback, handler)
        publishMedia()
    }

    private fun publishMedia() {
        val controller = mediaController
        val metadata = controller?.metadata
        mutableState.update {
            it.copy(
                mediaTitle = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE),
                mediaArtist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                    ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
                mediaPlaying = controller?.playbackState?.state == PlaybackState.STATE_PLAYING
            )
        }
    }

    private fun stop() {
        sensorManager?.unregisterListener(this)
        locationManager?.let { manager ->
            runCatching { manager.removeUpdates(this) }
            runCatching { manager.unregisterGnssStatusCallback(gnssCallback) }
        }
        locationActive = false
        runCatching { app?.unregisterReceiver(batteryReceiver) }
        mediaManager?.let { runCatching { it.removeOnActiveSessionsChangedListener(sessionsListener) } }
        mediaManager = null
        mediaController?.unregisterCallback(controllerCallback)
        mediaController = null
        handler.removeCallbacks(staleCheck)
        SystemStats.stop()
        tone?.release()
        tone = null
        mutableState.update { it.copy(rotation = null, hasOrientation = false) }
    }

    private fun applySettings() {
        val settings = Settings.flow.value
        val night = when (settings.nightMode) {
            NightMode.OFF -> false
            NightMode.ON -> true
            NightMode.AUTO -> autoNight
        }
        mutableState.update {
            it.copy(night = night, speedLimit = settings.speedLimit, useObdSpeed = settings.useObdSpeed, rpmMax = settings.rpmMax)
        }
    }

    /** OBD bağlantısından gelen değerleri HUD verisine işler (herhangi bir iş parçacığından çağrılabilir). */
    fun publishObd(change: (HudData) -> HudData) {
        mutableState.update(change)
    }

    private fun displayRotation(): Int {
        val context = app ?: return Surface.ROTATION_0
        val display = (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
        return display?.rotation ?: Surface.ROTATION_0
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> onRotation(event)
            Sensor.TYPE_LINEAR_ACCELERATION -> onAcceleration(event.values)
            Sensor.TYPE_PRESSURE -> {
                val hpa = event.values.firstOrNull() ?: return
                if (!hpa.isFinite() || hpa <= 0f) return
                mutableState.update {
                    it.copy(pressureHpa = hpa,
                        baroAltitude = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, hpa))
                }
            }
            Sensor.TYPE_LIGHT -> onLight(event.values.firstOrNull() ?: return)
        }
    }

    /** Karanlık 3 sn sürerse gece moduna geçer, aydınlık 3 sn sürerse çıkar (titremesin diye). */
    private fun onLight(lux: Float) {
        val now = SystemClock.elapsedRealtime()
        if (lux < 8f) {
            brightSince = 0L
            if (darkSince == 0L) darkSince = now
            if (!autoNight && now - darkSince > 3000) autoNight = true
        } else if (lux > 25f) {
            darkSince = 0L
            if (brightSince == 0L) brightSince = now
            if (autoNight && now - brightSince > 3000) autoNight = false
        }
        mutableState.update { it.copy(lux = lux) }
        applySettings()
    }

    private fun onRotation(event: SensorEvent) {
        if (event.values.size < 3 || !event.values.all { it.isFinite() }) return
        SensorManager.getRotationMatrixFromVector(deviceMatrix, event.values)
        val (axisX, axisY) = when (displayRotation()) {
            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }
        val r = FloatArray(9)
        if (!SensorManager.remapCoordinateSystem(deviceMatrix, axisX, axisY, r)) return

        // Kamera ekseni (-Z) dünya koordinatlarında: üçüncü sütunun tersi.
        val camEast = -r[2]
        val camNorth = -r[5]
        val camUp = (-r[8]).coerceIn(-1f, 1f)
        rawPitch = Math.toDegrees(asin(camUp.toDouble())).toFloat()
        // Dünya "yukarı" vektörünün ekran eksenlerindeki karşılığı: üçüncü satır.
        rawRoll = -Math.toDegrees(atan2(r[6].toDouble(), r[7].toDouble())).toFloat()
        val heading = if (compassAccuracy == SensorManager.SENSOR_STATUS_UNRELIABLE) null else {
            val horizontal = sqrt(camEast * camEast + camNorth * camNorth)
            val (east, north) = if (horizontal > .35f) camEast to camNorth else r[1] to r[4]
            ((Math.toDegrees(atan2(east.toDouble(), north.toDouble())).toFloat() + 360f) % 360f)
        }
        val settings = Settings.flow.value
        val pitch = rawPitch - settings.pitchOffset
        val roll = wrap(rawRoll - settings.rollOffset)
        mutableState.update {
            val moving = (it.speedKmh ?: 0f) >= MOTION_THRESHOLD_KMH
            it.copy(
                pitch = pitch, roll = roll, heading = heading, hasOrientation = true, rotation = r,
                maxLeanLeft = if (moving && roll < 0) max(it.maxLeanLeft, -roll) else it.maxLeanLeft,
                maxLeanRight = if (moving && roll > 0) max(it.maxLeanRight, roll) else it.maxLeanRight
            )
        }
    }

    private fun wrap(angle: Float): Float {
        var a = angle
        while (a > 180f) a -= 360f
        while (a < -180f) a += 360f
        return a
    }

    private fun onAcceleration(values: FloatArray) {
        if (values.size < 3) return
        val ax = values[0]
        val ay = values[1]
        val az = values[2]
        val lateral = when (displayRotation()) {
            Surface.ROTATION_90 -> ay
            Surface.ROTATION_180 -> -ax
            Surface.ROTATION_270 -> -ay
            else -> ax
        }
        val alpha = .15f
        gx += alpha * (lateral / SensorManager.GRAVITY_EARTH - gx)
        gz += alpha * (-az / SensorManager.GRAVITY_EARTH - gz)
        val total = sqrt(gx * gx + gz * gz)
        mutableState.update {
            val moving = (it.speedKmh ?: 0f) >= MOTION_THRESHOLD_KMH
            it.copy(gLateral = gx, gLongitudinal = gz, maxG = if (moving) max(it.maxG, total) else it.maxG)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
        if (sensor.type == Sensor.TYPE_ROTATION_VECTOR) compassAccuracy = accuracy
    }

    override fun onLocationChanged(location: Location) {
        lastFixAt = SystemClock.elapsedRealtime()
        // Dururken GPS hızı 1-3 km/s arasında oynar: 2 km/s altı sıfır, üstü hafif yumuşatılır.
        val speed = if (location.hasSpeed()) {
            val raw = location.speed * 3.6f
            val previous = state.value.speedKmh ?: raw
            val smooth = previous + .6f * (raw - previous)
            if (raw < 2f) 0f else smooth
        } else null
        mutableState.update {
            it.copy(
                speedKmh = speed ?: it.speedKmh,
                gpsAccuracy = if (location.hasAccuracy()) location.accuracy else null,
                latitude = location.latitude,
                longitude = location.longitude,
                gpsAltitude = if (location.hasAltitude()) location.altitude.toFloat() else null,
                maxSpeed = max(it.maxSpeed, speed ?: 0f)
            )
        }
        // OBD hızı kullanılıyorsa uyarıyı OBD tarafı tetikler.
        if (state.value.speedSource == "GPS") speed?.let { checkSpeedAlert(it) }
    }

    /** OBD'den yeni hız geldi: hız uyarısını ana iş parçacığında kontrol et. */
    fun obdSpeedUpdated(speed: Float) {
        handler.post { if (state.value.speedSource == "OBD") checkSpeedAlert(speed) }
    }

    /** Limit aşıldığında bir kez bip; hız limitin 3 km/s altına inince yeniden kurulur. */
    private fun checkSpeedAlert(speed: Float) {
        val settings = Settings.flow.value
        if (settings.speedLimit <= 0) return
        if (speed > settings.speedLimit && alertArmed) {
            alertArmed = false
            if (settings.speedSound) {
                runCatching {
                    val generator = tone ?: ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90).also { tone = it }
                    generator.startTone(ToneGenerator.TONE_PROP_BEEP2, 400)
                }
            }
        } else if (speed < settings.speedLimit - 3) {
            alertArmed = true
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) {
        mutableState.update { it.copy(speedKmh = null, gpsAccuracy = null) }
    }
}
