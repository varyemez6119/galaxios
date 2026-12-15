package com.kiriko.sensorpro

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.content.res.Configuration
import android.view.Surface
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

internal val BG = Color(0xFF02090B)
internal val PANEL = Color(0xFF06171B)
internal val CYAN = Color(0xFF00E5FF)
internal val ORANGE = Color(0xFFFF8B00)
internal val GREEN = Color(0xFF00FF6A)
internal val WHITE = Color.White

class MainActivity : ComponentActivity() {
    private val session get() = (application as SensorApp).session
    private var recordsRequest by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        if (intent.getBooleanExtra("open_records", false)) recordsRequest++
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = CYAN, secondary = ORANGE,
                background = BG, surface = PANEL, onSurface = WHITE)) {
                KirikoApp(session, recordsRequest)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        updateCompassRotation()
        session.attachScreen()
    }

    override fun onStop() {
        session.detachScreen()
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateCompassRotation()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) updateCompassRotation()
    }

    private fun updateCompassRotation() {
        @Suppress("DEPRECATION")
        val rotation = windowManager.defaultDisplay.rotation
        session.telemetry.sensors.screenRotation = when (rotation) {
            Surface.ROTATION_90 -> 1
            Surface.ROTATION_180 -> 2
            Surface.ROTATION_270 -> 3
            else -> 0
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("open_records", false)) recordsRequest++
    }
}
internal class KirikoSensors(private val context: Context) :
    SensorEventListener {

    private val manager =
        context.getSystemService(Context.SENSOR_SERVICE)
                as SensorManager

    private val prefs = context.getSharedPreferences(
        "kiriko_calibration",
        Context.MODE_PRIVATE
    )

    private val rotationSensor =
        manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: manager.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
            ?: manager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)

    private val pressureSensor =
        manager.getDefaultSensor(Sensor.TYPE_PRESSURE)

    var roll by mutableFloatStateOf(0f)
        private set
    var pitch by mutableFloatStateOf(0f)
        private set
    var heading by mutableFloatStateOf(0f)
        private set
    var pressure by mutableFloatStateOf(Float.NaN)
        private set
    var altitude by mutableFloatStateOf(Float.NaN)
        private set
    var calibrated by mutableStateOf(false)
        private set
    var sensorReady by mutableStateOf(false)
        private set

    val hasRotation = rotationSensor != null
    val hasCompass = hasRotation && rotationSensor?.type != Sensor.TYPE_GAME_ROTATION_VECTOR
    var headingReady by mutableStateOf(false)
        private set
    private val temperatureSensor = manager.getDefaultSensor(Sensor.TYPE_AMBIENT_TEMPERATURE)
    var temperature by mutableFloatStateOf(Float.NaN)
        private set
    val hasPressure = pressureSensor != null

    var batteryTemperature by mutableFloatStateOf(Float.NaN)
        private set
    private var batteryReceiverRegistered = false
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            updateBatteryTemperature(intent)
        }
    }
    private var altitudeOffset = Float.NaN
    val hasGpsAltitudeReference get() = altitudeOffset.isFinite()

    // ---- G-kuvveti ve yatış rekorları ----
    private val linearSensor = manager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    val hasAcceleration = linearSensor != null && hasRotation
    /** Yanal G (+ sağa dönüş) ve boylamsal G (+ hızlanma, − fren), filtrelenmiş. */
    var lateralG by mutableFloatStateOf(Float.NaN)
        private set
    var longitudinalG by mutableFloatStateOf(Float.NaN)
        private set
    /** Ekranda gösterilen oturum rekorları; [resetPeaks] ile sıfırlanır. */
    var peaks by mutableStateOf(MotionPeaks())
        private set
    private var window = MotionPeaks()
    val alarms = MotionAlarms(context)
    private var mountAxes: VehicleAxes? = null
    private var filteredLateral = Float.NaN
    private var filteredLongitudinal = Float.NaN

    fun resetPeaks() {
        peaks = MotionPeaks()
        window = MotionPeaks()
    }

    /** Son çağrıdan bu yana sensör hızında toplanan tepe değerleri verir ve sıfırlar. */
    fun drainWindow(): MotionPeaks = window.also { window = MotionPeaks() }

    private fun recordPeaks(update: (MotionPeaks) -> MotionPeaks) {
        window = update(window)
        val next = update(peaks)
        if (next != peaks) peaks = next
    }

    private fun updateBatteryTemperature(intent: Intent?) {
        val value = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        batteryTemperature = if (value != null && value in -500..1200) value / 10f else Float.NaN
    }

    fun useGpsAltitude(gpsAltitude: Float): Boolean {
        if (altitudeOffset.isFinite() || !pressure.isFinite() || !gpsAltitude.isFinite()) return false
        altitudeOffset = gpsAltitude - SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, pressure)
        altitude = gpsAltitude
        return true
    }

    /**
     * Hava basıncı değiştikçe barometrik rakım kayar. GPS referansını küçük adımlarla
     * düzelterek uzun sürüşlerde sapmayı önler. Uygulanan düzeltmeyi (m) döndürür.
     */
    fun nudgeGpsAltitude(error: Float): Float {
        if (!altitudeOffset.isFinite() || !error.isFinite() || !pressure.isFinite()) return 0f
        val step = (error * DRIFT_GAIN).coerceIn(-MAX_DRIFT_STEP, MAX_DRIFT_STEP)
        if (abs(step) < 0.3f) return 0f
        altitudeOffset += step
        altitude += step
        return step
    }
    private val currentMatrix = FloatArray(9)
    private val absoluteAngles = FloatArray(3)
    private var filteredPressure = Float.NaN
    private var referenceMatrix: FloatArray? = null

    private var filteredRoll = 0f
    private var filteredPitch = 0f
    var screenRotation = 0
    private var filteredHeading = Float.NaN
    private var firstReading = true

    init {
        if (prefs.getBoolean("mount_saved", false)) {
            referenceMatrix = FloatArray(9) { i ->
                prefs.getFloat(
                    "matrix_$i",
                    if (i % 4 == 0) 1f else 0f
                )
            }
            calibrated = true
        }
        mountAxes = referenceMatrix?.let(::vehicleAxes)
    }

    fun start() {
        rotationSensor?.let {
            manager.registerListener(
                this,
                it,
                SensorManager.SENSOR_DELAY_GAME
            )
        }

        pressureSensor?.let {
            manager.registerListener(
                this,
                it,
                SensorManager.SENSOR_DELAY_NORMAL
            )
        }

        temperatureSensor?.let { manager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        linearSensor?.let { manager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        if (!batteryReceiverRegistered) {
            val battery = ContextCompat.registerReceiver(context, batteryReceiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_EXPORTED)
            batteryReceiverRegistered = true
            updateBatteryTemperature(battery)
        }

    }

    fun stop() {
        manager.unregisterListener(this)
        if (batteryReceiverRegistered) {
            context.unregisterReceiver(batteryReceiver)
            batteryReceiverRegistered = false
        }
        altitudeOffset = Float.NaN
        filteredPressure = Float.NaN
        sensorReady = false
        headingReady = false
        filteredHeading = Float.NaN
        firstReading = true
        pressure = Float.NaN
        altitude = Float.NaN
        temperature = Float.NaN
        filteredLateral = Float.NaN
        filteredLongitudinal = Float.NaN
        lateralG = Float.NaN
        longitudinalG = Float.NaN
        window = MotionPeaks()
        alarms.release()
    }

    fun calibrateMount() {
        if (!sensorReady) return

        referenceMatrix = currentMatrix.copyOf()
        mountAxes = vehicleAxes(currentMatrix)
        calibrated = true
        firstReading = true
        filteredRoll = 0f
        filteredPitch = 0f
        roll = 0f
        pitch = 0f

        prefs.edit().apply {
            putBoolean("mount_saved", true)
            currentMatrix.forEachIndexed { i, value ->
                putFloat("matrix_$i", value)
            }
            apply()
        }
    }

    fun resetMount() {
        referenceMatrix = null
        mountAxes = null
        calibrated = false
        firstReading = true

        prefs.edit()
            .putBoolean("mount_saved", false)
            .apply()
    }

    private fun wrapAngle(value: Float): Float {
        return ((value + 180f) % 360f + 360f) %
                360f - 180f
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR,
            Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(
                    currentMatrix,
                    event.values
                )

                if (currentMatrix.any { !it.isFinite() }) return
                sensorReady = true
                SensorManager.getOrientation(
                    currentMatrix,
                    absoluteAngles
                )

                val rawHeading = screenHeading(currentMatrix, screenRotation)
                headingReady = hasCompass && rawHeading.isFinite() &&
                    event.accuracy != SensorManager.SENSOR_STATUS_UNRELIABLE
                if (headingReady) {
                    filteredHeading = if (filteredHeading.isFinite()) {
                        normalizeHeading(filteredHeading + .18f * wrapAngle(rawHeading - filteredHeading))
                    } else rawHeading
                    heading = filteredHeading
                } else filteredHeading = Float.NaN
                val tilt = referenceMatrix?.let { mountedTilt(it, currentMatrix) }
                val rawPitch = tilt?.pitch ?: Math.toDegrees(absoluteAngles[1].toDouble()).toFloat()
                val rawRoll = tilt?.roll ?: Math.toDegrees(absoluteAngles[2].toDouble()).toFloat()
                val alpha = 0.18f

                if (firstReading) {
                    filteredRoll = rawRoll
                    filteredPitch = rawPitch
                    firstReading = false
                } else {
                    filteredRoll += alpha *
                            wrapAngle(rawRoll - filteredRoll)

                    filteredPitch += alpha *
                            (rawPitch - filteredPitch)

                }

                roll = wrapAngle(filteredRoll)
                pitch = filteredPitch
                // Negatif yatış sola, pozitif sağa (yapay ufuk halkasıyla aynı kural).
                val lean = roll
                // 1°'nin altı titreşimdir; rekor sayılmaz.
                if (abs(lean) >= MIN_LEAN) recordPeaks {
                    if (lean < 0f) it.copy(leanLeft = peak(it.leanLeft, -lean))
                    else it.copy(leanRight = peak(it.leanRight, lean))
                }
                // Alarmlar yalnızca telefon araca sabitlenip kalibre edildiyse çalışır.
                if (calibrated) alarms.checkLean(lean)
            }

            Sensor.TYPE_LINEAR_ACCELERATION -> {
                if (!sensorReady) return
                val v = event.values
                if (!v[0].isFinite() || !v[1].isFinite() || !v[2].isFinite()) return
                // Montaj kalibre edilmemişse telefonun o anki duruşu araç ekseni kabul edilir.
                val axes = mountAxes ?: vehicleAxes(currentMatrix)
                val g = vehicleG(axes, v[0], v[1], v[2])
                // Yol titreşimini ve tek darbeleri bastır (~2 Hz alçak geçiren filtre).
                filteredLateral = if (filteredLateral.isFinite())
                    filteredLateral + G_ALPHA * (g.lateral - filteredLateral) else g.lateral
                filteredLongitudinal = if (filteredLongitudinal.isFinite())
                    filteredLongitudinal + G_ALPHA * (g.longitudinal - filteredLongitudinal) else g.longitudinal
                lateralG = filteredLateral
                longitudinalG = filteredLongitudinal
                val lateral = abs(filteredLateral)
                val longitudinal = filteredLongitudinal
                // 0,05 g'nin altı sensör gürültüsüdür; rekor sayılmaz.
                if (lateral >= MIN_G || abs(longitudinal) >= MIN_G) recordPeaks {
                    it.copy(
                        lateralG = if (lateral >= MIN_G) peak(it.lateralG, lateral) else it.lateralG,
                        accelG = if (longitudinal >= MIN_G) peak(it.accelG, longitudinal) else it.accelG,
                        brakeG = if (longitudinal <= -MIN_G) peak(it.brakeG, -longitudinal) else it.brakeG
                    )
                }
                if (calibrated) alarms.checkG(filteredLateral, filteredLongitudinal)
            }

            Sensor.TYPE_AMBIENT_TEMPERATURE -> {
                temperature = event.values[0].takeIf { it in -100f..100f } ?: Float.NaN
            }
            Sensor.TYPE_PRESSURE -> {
                val raw = event.values[0].takeIf { it.isFinite() && it in 100f..1300f }
                if (raw == null) {
                    filteredPressure = Float.NaN
                    pressure = Float.NaN
                    altitude = Float.NaN
                    return
                }
                // Barometre gürültüsünü yumuşat: rakım ve dikey hız göstergesi titremesin.
                filteredPressure = if (filteredPressure.isFinite())
                    filteredPressure + PRESSURE_ALPHA * (raw - filteredPressure) else raw
                pressure = filteredPressure
                altitude = SensorManager.getAltitude(
                    SensorManager.PRESSURE_STANDARD_ATMOSPHERE,
                    pressure
                ) + (if (altitudeOffset.isFinite()) altitudeOffset else 0f)
            }
        }
    }

    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int
    ) {}

    private companion object {
        const val PRESSURE_ALPHA = 0.15f
        const val DRIFT_GAIN = 0.25f
        const val MAX_DRIFT_STEP = 3f
        const val G_ALPHA = 0.2f
        const val MIN_LEAN = 1f
        const val MIN_G = 0.05f
    }
}

@Composable
private fun KirikoApp(session: MeasurementSession, recordsRequest: Int) {
    val telemetry = session.telemetry
    val sensors = telemetry.sensors
    var page by rememberSaveable { mutableIntStateOf(if (recordsRequest > 0) 4 else 0) }
    LaunchedEffect(recordsRequest) { if (recordsRequest > 0) page = 4 }
    var settings by rememberSaveable { mutableStateOf(false) }
    var pages by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(BG).statusBarsPadding().navigationBarsPadding(),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 530.dp).fillMaxHeight().fillMaxWidth()) {
            ReferenceNavigation(page, { page = it }, { settings = true }, { pages = true })
            AlarmBanner(sensors.alarms)
            val scroll = key(page) { rememberScrollState() }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(scroll)
                    .padding(horizontal = 7.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                when (page) {
                    0 -> Dashboard(telemetry)
                    1 -> GpsPage(telemetry.gps)
                    2 -> BarometerPage(telemetry)
                    3 -> GraphsPage(telemetry.samples)
                    4 -> RecordsPage(session)
                    5 -> PerformancePage(session)
                }
            }
        }
    }
    if (settings) {
        AlertDialog(onDismissRequest = { settings = false }, title = { Text("Montaj ayarları") },
            text = {
                Text(if (sensors.calibrated) "Montaj referansı aktif."
                    else "Telefon sabitken aracı düz tut ve montaj referansını kaydet.")
            },
            confirmButton = {
                TextButton(enabled = sensors.sensorReady, onClick = {
                    sensors.calibrateMount()
                    settings = false
                }) { Text("Kalibre Et") }
            },
            dismissButton = {
                TextButton(enabled = sensors.calibrated, onClick = {
                    sensors.resetMount()
                    settings = false
                }) { Text("Sıfırla") }
            })
    }
    if (pages) {
        AlertDialog(onDismissRequest = { pages = false }, title = { Text("Ekran seç") },
            text = {
                Column {
                    tabs.map { if (it == "0–100") "0–100 / 100–0 Performans" else it }
                        .forEachIndexed { index, title ->
                            TextButton(onClick = { page = index; pages = false }) { Text(title) }
                        }
                    val context = androidx.compose.ui.platform.LocalContext.current
                    TextButton(onClick = {
                        pages = false
                        context.startActivity(android.content.Intent(context, com.kiriko.sensorpro.car.CarScreenActivity::class.java))
                    }) { Text("Araç ekranı (Android Auto)…") }
                }
            },
            confirmButton = { TextButton(onClick = { pages = false }) { Text("Kapat") } })
    }
}

@Composable
private fun Dashboard(telemetry: Telemetry) {
    val data = telemetry.sensors
    val gps = telemetry.gps
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        ArtificialHorizon(
            roll = data.roll,
            pitch = data.pitch,
            ready = data.sensorReady,
            modifier = Modifier.size(302.dp, 206.dp)
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoBox(
            "ROLL",
            if (data.sensorReady) data.roll.display("%+.1f°") else "—",
            ORANGE,
            Modifier.weight(1f)
        )

        InfoBox(
            "PITCH",
            if (data.sensorReady) data.pitch.display("%+.1f°") else "—",
            CYAN,
            Modifier.weight(1f)
        )
    }

    HudButton("↺  Yapay ufuğu sıfırla", Modifier.fillMaxWidth(),
        enabled = data.sensorReady, accent = ORANGE) {
        data.calibrateMount()
    }

    LeanRecords(data)
    GForcePanel(data)

    Compass(telemetry.compassHeading, data.headingReady, data.hasCompass, telemetry.usesTrueNorth)

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoBox(
            "◴  HIZ (GPS)",
            gps.fix.speedKmh.display("%.0f km/h"),
            ORANGE,
            Modifier.weight(1f)
        )

        InfoBox(
            "△  RAKIM",
            telemetry.altitude.display("%.0f m"),
            CYAN,
            Modifier.weight(1f),
            detail = telemetry.altitudeStatus
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoBox(
            "◴  BASINÇ",
            if (data.pressure.isFinite())
                "%.1f hPa".format(data.pressure)
            else "YOK",
            CYAN,
            Modifier.weight(1f)
        )

        InfoBox(
            if (data.temperature.isFinite()) "♨  ORTAM" else "♨  PİL SICAKLIĞI",
            (if (data.temperature.isFinite()) data.temperature else data.batteryTemperature).display("%.1f °C"),
            ORANGE,
            Modifier.weight(1f)
        )
    }
    if (!data.hasRotation) Text("Bu telefonda yönelim sensörü yok.", color = ORANGE)

}

@Composable
private fun ArtificialHorizon(
    roll: Float,
    pitch: Float,
    ready: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val center = Offset(
            size.width / 2f,
            size.height / 2f
        )

        val radius = size.minDimension / 2f - 23.dp.toPx()
        val pixelsPerDegree = radius / 45f
        val shift = pitch * pixelsPerDegree

        val circle = Path().apply {
            addOval(
                Rect(
                    center = center,
                    radius = radius - 5f
                )
            )
        }

        clipPath(circle) {
            rotate(-roll, pivot = center) {
                drawRect(
                    brush = Brush.verticalGradient(
                        listOf(Color(0xFF052752), Color(0xFF1388F0)),
                        startY = center.y + shift - 2f * radius,
                        endY = center.y + shift
                    ),
                    topLeft = Offset(
                        -size.width * 3f,
                        center.y + shift -
                                size.height * 6f
                    ),
                    size = Size(
                        size.width * 7f,
                        size.height * 6f
                    )
                )

                drawRect(
                    brush = Brush.verticalGradient(
                        listOf(Color(0xFFCC700C), Color(0xFF482000)),
                        startY = center.y + shift,
                        endY = center.y + shift + 2f * radius
                    ),
                    topLeft = Offset(
                        -size.width * 3f,
                        center.y + shift
                    ),
                    size = Size(
                        size.width * 7f,
                        size.height * 6f
                    )
                )

                drawLine(
                    WHITE,
                    Offset(
                        -size.width * 3f,
                        center.y + shift
                    ),
                    Offset(
                        size.width * 4f,
                        center.y + shift
                    ),
                    strokeWidth = 3f
                )

                val paint = android.graphics.Paint().apply {
                    color = android.graphics.Color.WHITE
                    textSize = 10.sp.toPx()
                    isAntiAlias = true
                    textAlign =
                        android.graphics.Paint.Align.RIGHT
                }

                for (degree in -90..90 step 5) {
                    if (degree == 0) continue

                    val y = center.y + shift -
                            degree * pixelsPerDegree

                    val major = degree % 10 == 0
                    val halfLength =
                        if (major) 17.dp.toPx() else 8.dp.toPx()

                    drawLine(
                        WHITE,
                        Offset(center.x - halfLength, y),
                        Offset(center.x + halfLength, y),
                        strokeWidth =
                            if (major) 2.5f else 1.3f
                    )

                    if (major) {
                        drawContext.canvas.nativeCanvas.drawText(
                            degree.toString(),
                            center.x - halfLength - 9f,
                            y + 6f,
                            paint
                        )
                    }
                }
            }
        }

        drawLine(
            Color.Yellow,
            Offset(center.x - 55f, center.y),
            Offset(center.x - 12f, center.y),
            strokeWidth = 5f,
            cap = StrokeCap.Round
        )

        drawLine(
            Color.Yellow,
            Offset(center.x + 12f, center.y),
            Offset(center.x + 55f, center.y),
            strokeWidth = 5f,
            cap = StrokeCap.Round
        )

        drawCircle(
            ORANGE,
            radius = 6f,
            center = center
        )

        drawCircle(
            CYAN,
            radius = radius - 4f,
            style = Stroke(width = 4.dp.toPx())
        )

        drawCircle(WHITE.copy(alpha = .9f), radius + 1.dp.toPx(), style = Stroke(1.dp.toPx()))
        drawCircle(Color(0xFF152A34), radius - 4.dp.toPx(), style = Stroke(2.dp.toPx()))
        val outer = minOf(radius + 25.dp.toPx(), size.width / 2f - 5.dp.toPx())
        val edge = center - Offset(outer, outer)
        val span = Size(outer * 2, outer * 2)
        for (start in listOf(16f, 137f, 196f, 317f)) {
            drawArc(CYAN.copy(alpha = .18f), start, 27f, false, edge, span, style = Stroke(8.dp.toPx()))
            drawArc(CYAN, start, 27f, false, edge, span, style = Stroke(2.dp.toPx()))
        }
        val rollText = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = WHITE.toArgb()
            textSize = 10.sp.toPx()
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        fun radial(degrees: Float): Offset {
            val radians = Math.toRadians(degrees.toDouble())
            return Offset(sin(radians).toFloat(), -cos(radians).toFloat())
        }
        for (degree in -180 until 180 step 15) {
            val direction = radial(degree.toFloat())
            val major = degree % 30 == 0
            drawLine(WHITE, center + direction * (radius + 2.dp.toPx()),
                center + direction * (radius + (if (major) 8 else 5).dp.toPx()), 1.dp.toPx())
            if (major) {
                val point = center + direction * (radius + 16.dp.toPx())
                val label = when {
                    degree == 0 || degree == -180 -> "${abs(degree)}°"
                    degree > 0 -> "+${degree}°"
                    else -> "${degree}°"
                }
                drawContext.canvas.nativeCanvas.drawText(label, point.x,
                    point.y - (rollText.ascent() + rollText.descent()) / 2, rollText)
            }
        }
        if (ready) {
            val direction = radial(roll)
            val side = Offset(-direction.y, direction.x)
            val tip = center + direction * (radius + 8.dp.toPx())
            val base = center + direction * (radius - 2.dp.toPx())
            val marker = Path().apply {
                moveTo(tip.x, tip.y)
                lineTo(base.x - side.x * 5.dp.toPx(), base.y - side.y * 5.dp.toPx())
                lineTo(base.x + side.x * 5.dp.toPx(), base.y + side.y * 5.dp.toPx())
                close()
            }
            drawPath(marker, Color.Yellow)
        }
    }
}

@Composable
private fun Compass(heading: Float, available: Boolean, supported: Boolean, trueNorth: Boolean) {
    val direction = if (heading.isFinite()) listOf("Kuzey", "Kuzeydoğu", "Doğu", "Güneydoğu", "Güney",
        "Güneybatı", "Batı", "Kuzeybatı")[(((heading / 45f).roundToInt()) % 8 + 8) % 8] else "—"
    // Kadran kare ve yeterince büyük: ortadaki yazılar N/E/S/W harflerine değmez.
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(236.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val radius = size.minDimension / 2f - 6.dp.toPx()
                fun point(degrees: Float, distance: Float): Offset {
                    val radians = Math.toRadians(degrees.toDouble())
                    return center + Offset(sin(radians).toFloat(), -cos(radians).toFloat()) * distance
                }
                val ring = Brush.sweepGradient(listOf(CYAN, CYAN, ORANGE, ORANGE, CYAN), center)
                drawCircle(Color(0xFF020A10), radius)
                drawCircle(ring, radius, style = Stroke(13.dp.toPx()), alpha = .18f)
                drawCircle(ring, radius, style = Stroke(6.dp.toPx()), alpha = .43f)
                drawCircle(ring, radius, style = Stroke(1.6.dp.toPx()))
                for (degree in 0 until 360 step 5) {
                    val position = degree - if (available) heading else 0f
                    val length = (if (degree % 30 == 0) 10 else if (degree % 10 == 0) 6 else 3).dp.toPx()
                    drawLine(if (degree == 0) ORANGE else WHITE, point(position, radius - 4.dp.toPx()),
                        point(position, radius - 4.dp.toPx() - length), 1.dp.toPx())
                }
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = 17.sp.toPx()
                    textAlign = android.graphics.Paint.Align.CENTER
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                }
                listOf("N", "E", "S", "W").forEachIndexed { index, letter ->
                    val position = index * 90f - if (available) heading else 0f
                    val p = point(position, radius - 27.dp.toPx())
                    paint.color = (if (index == 0) ORANGE else WHITE).toArgb()
                    drawContext.canvas.nativeCanvas.drawText(letter, p.x,
                        p.y - (paint.ascent() + paint.descent()) / 2f, paint)
                }
                val marker = Path().apply {
                    moveTo(center.x, 4.dp.toPx())
                    lineTo(center.x - 5.dp.toPx(), 13.dp.toPx())
                    lineTo(center.x + 5.dp.toPx(), 13.dp.toPx())
                    close()
                }
                drawPath(marker, ORANGE)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (available && heading.isFinite()) "%03d°".format(heading.roundToInt() % 360) else "—",
                    color = WHITE, fontSize = 34.sp, lineHeight = 36.sp, fontWeight = FontWeight.Black)
                Text(if (available) direction else if (supported) "Yön bekleniyor" else "Pusula yok",
                    color = if (available) WHITE else CYAN, fontSize = 13.sp, lineHeight = 15.sp)
            }
        }
        // Kuzey türü kadranın dışında, altında: yön harfleriyle çakışmaz.
        if (available) Text(if (trueNorth) "Coğrafi kuzey" else "Manyetik kuzey",
            color = CYAN, fontSize = 11.sp, lineHeight = 13.sp)
    }
}
@Composable
internal fun InfoBox(
    title: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
    frame: Color = CYAN,
    detail: String? = null
) {
    Column(
        modifier = modifier.neonFrame(frame)
            .defaultMinSize(minHeight = 54.dp)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            title,
            color = WHITE,
            fontFamily = FontFamily.SansSerif,
            fontSize = 13.sp,
            lineHeight = 15.sp
        )

        Spacer(Modifier.height(2.dp))

        Text(
            value,
            color = accent,
            fontSize = 24.sp,
            lineHeight = 26.sp,
            fontWeight = FontWeight.Black,
            textAlign = TextAlign.Center
        )
        if (detail != null) {
            Text(detail, color = WHITE.copy(alpha = .84f), fontSize = 11.sp,
                lineHeight = 13.sp, textAlign = TextAlign.Center)
        }
    }
}

