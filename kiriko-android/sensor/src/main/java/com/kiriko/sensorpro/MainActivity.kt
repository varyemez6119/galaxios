package com.kiriko.sensorpro

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

private val BG = Color(0xFF05090E)
private val PANEL = Color(0xFF0C1A24)
private val CYAN = Color(0xFF00E5FF)
private val ORANGE = Color(0xFFFF6018)
private val GREEN = Color(0xFF00FF6A)
private val WHITE = Color.White

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                KirikoApp()
            }
        }
    }
}

private class KirikoSensors(context: Context) :
    SensorEventListener {

    private val manager =
        context.getSystemService(Context.SENSOR_SERVICE)
                as SensorManager

    private val battery =
        context.getSystemService(Context.BATTERY_SERVICE)
                as BatteryManager

    private val prefs = context.getSharedPreferences(
        "kiriko_calibration",
        Context.MODE_PRIVATE
    )

    private val rotationSensor =
        manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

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
    var batteryLevel by mutableIntStateOf(0)
        private set
    var calibrated by mutableStateOf(false)
        private set
    var sensorReady by mutableStateOf(false)
        private set

    val hasRotation = rotationSensor != null
    val hasPressure = pressureSensor != null

    var referenceAltitude by mutableFloatStateOf(
        prefs.getFloat("known_altitude", 22f)
    )
        private set

    private var seaLevelPressure =
        prefs.getFloat("sea_level_pressure", 1013.25f)

    private val currentMatrix = FloatArray(9)
    private var referenceMatrix: FloatArray? = null

    private var filteredRoll = 0f
    private var filteredPitch = 0f
    private var filteredHeading = 0f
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

        batteryLevel = battery.getIntProperty(
            BatteryManager.BATTERY_PROPERTY_CAPACITY
        ).coerceIn(0, 100)
    }

    fun stop() {
        manager.unregisterListener(this)
    }

    fun calibrateMount() {
        if (!sensorReady) return

        referenceMatrix = currentMatrix.copyOf()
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
        calibrated = false
        firstReading = true

        prefs.edit()
            .putBoolean("mount_saved", false)
            .apply()
    }

    fun calibrateAltitude(knownAltitude: Float) {
        if (!pressure.isFinite() || pressure <= 0f) return
        if (knownAltitude !in -500f..8000f) return

        referenceAltitude = knownAltitude

        val base = 1.0 -
                knownAltitude.toDouble() / 44330.0

        seaLevelPressure = (
                pressure.toDouble() / base.pow(5.255)
                ).toFloat()

        altitude = SensorManager.getAltitude(
            seaLevelPressure,
            pressure
        )

        prefs.edit()
            .putFloat("known_altitude", knownAltitude)
            .putFloat("sea_level_pressure", seaLevelPressure)
            .apply()
    }

    private fun relativeMatrix(
        reference: FloatArray,
        current: FloatArray
    ): FloatArray {
        val result = FloatArray(9)

        for (row in 0..2) {
            for (col in 0..2) {
                var sum = 0f
                for (k in 0..2) {
                    sum += reference[k * 3 + row] *
                            current[k * 3 + col]
                }
                result[row * 3 + col] = sum
            }
        }
        return result
    }

    private fun wrapAngle(value: Float): Float {
        return ((value + 180f) % 360f + 360f) %
                360f - 180f
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(
                    currentMatrix,
                    event.values
                )

                sensorReady = true

                val absoluteAngles = FloatArray(3)
                SensorManager.getOrientation(
                    currentMatrix,
                    absoluteAngles
                )

                val rawHeading = (
                        Math.toDegrees(
                            absoluteAngles[0].toDouble()
                        ).toFloat() + 360f
                        ) % 360f

                val relative = referenceMatrix?.let {
                    relativeMatrix(it, currentMatrix)
                } ?: currentMatrix

                val relativeAngles = FloatArray(3)
                SensorManager.getOrientation(
                    relative,
                    relativeAngles
                )

                val rawPitch = Math.toDegrees(
                    relativeAngles[1].toDouble()
                ).toFloat()

                val rawRoll = Math.toDegrees(
                    relativeAngles[2].toDouble()
                ).toFloat()

                val alpha = 0.18f

                if (firstReading) {
                    filteredRoll = rawRoll
                    filteredPitch = rawPitch
                    filteredHeading = rawHeading
                    firstReading = false
                } else {
                    filteredRoll += alpha *
                            wrapAngle(rawRoll - filteredRoll)

                    filteredPitch += alpha *
                            (rawPitch - filteredPitch)

                    filteredHeading = (
                            filteredHeading + alpha *
                                    wrapAngle(
                                        rawHeading - filteredHeading
                                    ) + 360f
                            ) % 360f
                }

                roll = wrapAngle(filteredRoll)
                pitch = filteredPitch
                heading = filteredHeading
            }

            Sensor.TYPE_PRESSURE -> {
                pressure = event.values[0]

                if (pressure > 0f) {
                    altitude = SensorManager.getAltitude(
                        seaLevelPressure,
                        pressure
                    )
                }
            }
        }
    }

    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int
    ) {}
}

@Composable
private fun KirikoApp() {
    val context = LocalContext.current
    val sensors = remember {
        KirikoSensors(context.applicationContext)
    }

    var page by remember { mutableIntStateOf(0) }

    DisposableEffect(sensors) {
        sensors.start()
        onDispose { sensors.stop() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BG)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(PANEL)
                .padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                "KIRIKO SENSOR PRO",
                color = ORANGE,
                fontSize = 24.sp,
                fontWeight = FontWeight.Black
            )

            Text(
                "TELEFON SENSÖR PANELİ",
                color = CYAN,
                fontSize = 11.sp
            )
        }

        val pages = listOf(
            "Gösterge", "GPS", "Barometre",
            "Grafik", "Kayıtlar"
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement =
                Arrangement.spacedBy(3.dp)
        ) {
            pages.forEachIndexed { index, name ->
                Button(
                    onClick = { page = index },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(1.dp),
                    shape = RoundedCornerShape(7.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor =
                            if (page == index) ORANGE
                            else PANEL
                    )
                ) {
                    Text(
                        name,
                        color = WHITE,
                        fontSize = 10.sp,
                        maxLines = 1
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement =
                Arrangement.spacedBy(10.dp)
        ) {
            when (page) {
                0 -> Dashboard(sensors)
                1 -> PlaceholderPage(
                    "GPS / UYDU BİLGİSİ",
                    "GPS modülü henüz eklenmedi."
                )
                2 -> BarometerPage(sensors)
                3 -> PlaceholderPage(
                    "CANLI GRAFİKLER",
                    "Grafik modülü henüz eklenmedi."
                )
                4 -> PlaceholderPage(
                    "SÜRÜŞ / UÇUŞ KAYITLARI",
                    "Kayıt modülü henüz eklenmedi."
                )
            }
        }
    }
}

@Composable
private fun Dashboard(data: KirikoSensors) {
    Text(
        if (data.calibrated)
            "MONTAJ REFERANSI AKTİF"
        else "MONTAJ REFERANSI AYARLANMADI",
        color = if (data.calibrated) GREEN else ORANGE,
        fontSize = 11.sp
    )

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        ArtificialHorizon(
            roll = data.roll,
            pitch = data.pitch,
            modifier = Modifier.size(220.dp)
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoBox(
            "ROLL",
            if (data.hasRotation)
                "%.1f°".format(data.roll)
            else "SENSÖR YOK",
            ORANGE,
            Modifier.weight(1f)
        )

        InfoBox(
            "PITCH",
            if (data.hasRotation)
                "%.1f°".format(data.pitch)
            else "SENSÖR YOK",
            CYAN,
            Modifier.weight(1f)
        )
    }

    Button(
        onClick = { data.calibrateMount() },
        enabled = data.sensorReady,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(
            containerColor = ORANGE
        )
    ) {
        Text("REFERANS KONUMU AYARLA")
    }

    if (data.calibrated) {
        OutlinedButton(
            onClick = { data.resetMount() },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("MONTAJ REFERANSINI SIFIRLA")
        }
    }

    Compass(
        heading = data.heading,
        available = data.hasRotation
    )

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoBox(
            "HIZ (GPS)",
            "—",
            ORANGE,
            Modifier.weight(1f)
        )

        InfoBox(
            "RAKIM",
            if (data.altitude.isFinite())
                "%.0f m".format(data.altitude)
            else "YOK",
            CYAN,
            Modifier.weight(1f)
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoBox(
            "BASINÇ",
            if (data.pressure.isFinite())
                "%.1f hPa".format(data.pressure)
            else "YOK",
            CYAN,
            Modifier.weight(1f)
        )

        InfoBox(
            "PİL",
            "${data.batteryLevel}%",
            ORANGE,
            Modifier.weight(1f)
        )
    }
}

@Composable
private fun ArtificialHorizon(
    roll: Float,
    pitch: Float,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val center = Offset(
            size.width / 2f,
            size.height / 2f
        )

        val radius = size.minDimension / 2f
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
                    color = Color(0xFF0878DA),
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
                    color = Color(0xFF914819),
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
                    textSize = 19f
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
                        if (major) 33f else 15f

                    drawLine(
                        WHITE,
                        Offset(center.x - halfLength, y),
                        Offset(center.x + halfLength, y),
                        strokeWidth =
                            if (major) 2.5f else 1.3f
                    )

                    if (major) {
                        drawContext.canvas.nativeCanvas.drawText(
                            abs(degree).toString(),
                            center.x - halfLength - 9f,
                            y + 6f,
                            paint
                        )
                    }
                }
            }
        }

        drawLine(
            ORANGE,
            Offset(center.x - 55f, center.y),
            Offset(center.x - 12f, center.y),
            strokeWidth = 5f,
            cap = StrokeCap.Round
        )

        drawLine(
            ORANGE,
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
            style = Stroke(width = 5f)
        )

        // Üstte sabit turuncu referans
        val marker = Path().apply {
            moveTo(center.x, 8f)
            lineTo(center.x - 10f, 26f)
            lineTo(center.x + 10f, 26f)
            close()
        }
        drawPath(marker, ORANGE)
    }
}

@Composable
private fun Compass(
    heading: Float,
    available: Boolean
) {
    val direction = when {
        heading < 22.5f || heading >= 337.5f -> "Kuzey"
        heading < 67.5f -> "Kuzeydoğu"
        heading < 112.5f -> "Doğu"
        heading < 157.5f -> "Güneydoğu"
        heading < 202.5f -> "Güney"
        heading < 247.5f -> "Güneybatı"
        heading < 292.5f -> "Batı"
        else -> "Kuzeybatı"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp, CYAN, RoundedCornerShape(12.dp)
            )
            .background(
                PANEL, RoundedCornerShape(12.dp)
            )
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "DİJİTAL PUSULA",
            color = CYAN,
            fontSize = 15.sp
        )

        Spacer(Modifier.height(8.dp))

        Box(
            modifier = Modifier.size(185.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val center = Offset(
                    size.width / 2f,
                    size.height / 2f
                )
                val radius = size.minDimension / 2f - 5f

                drawCircle(
                    CYAN,
                    radius,
                    style = Stroke(width = 3f)
                )

                // Dönen pusula kadranı
                rotate(-heading, pivot = center) {
                    for (degree in 0 until 360 step 5) {
                        val rad = Math.toRadians(
                            degree.toDouble() - 90.0
                        )

                        val outer = radius - 5f
                        val inner = when {
                            degree % 30 == 0 -> radius - 23f
                            degree % 10 == 0 -> radius - 15f
                            else -> radius - 9f
                        }

                        drawLine(
                            if (degree == 0) ORANGE else WHITE,
                            Offset(
                                center.x +
                                        cos(rad).toFloat() * inner,
                                center.y +
                                        sin(rad).toFloat() * inner
                            ),
                            Offset(
                                center.x +
                                        cos(rad).toFloat() * outer,
                                center.y +
                                        sin(rad).toFloat() * outer
                            ),
                            strokeWidth =
                                if (degree % 30 == 0) 3f
                                else 1.5f
                        )
                    }

                    // Kuzey oku, kadranla beraber döner
                    val northArrow = Path().apply {
                        moveTo(center.x, center.y - radius + 27f)
                        lineTo(center.x - 8f, center.y - radius + 49f)
                        lineTo(center.x + 8f, center.y - radius + 49f)
                        close()
                    }
                    drawPath(northArrow, ORANGE)

                    // Harfler kadran üzerinde kalır
                    val letters = listOf(
                        Triple("N", 0f, -radius + 75f),
                        Triple("E", radius - 65f, 8f),
                        Triple("S", 0f, radius - 52f),
                        Triple("W", -radius + 65f, 8f)
                    )

                    val paint = android.graphics.Paint().apply {
                        color = android.graphics.Color.WHITE
                        textSize = 25f
                        isFakeBoldText = true
                        isAntiAlias = true
                        textAlign =
                            android.graphics.Paint.Align.CENTER
                    }

                    letters.forEach { (label, x, y) ->
                        drawContext.canvas.nativeCanvas.drawText(
                            label,
                            center.x + x,
                            center.y + y,
                            paint
                        )
                    }
                }

                // Sabit üst yön işareti
                val pointer = Path().apply {
                    moveTo(center.x, 6f)
                    lineTo(center.x - 9f, 24f)
                    lineTo(center.x + 9f, 24f)
                    close()
                }
                drawPath(pointer, ORANGE)

                drawCircle(
                    ORANGE,
                    radius = 5f,
                    center = center
                )
            }
        }

        Text(
            if (available)
                "%03.0f°".format(heading % 360f)
            else "SENSÖR YOK",
            color = ORANGE,
            fontSize = 34.sp,
            fontWeight = FontWeight.Black
        )

        if (available) {
            Text(direction, color = WHITE)
        }
    }
}

@Composable
private fun InfoBox(
    title: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .border(
                1.dp, accent, RoundedCornerShape(10.dp)
            )
            .background(
                PANEL, RoundedCornerShape(10.dp)
            )
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            title,
            color = WHITE,
            fontSize = 12.sp
        )

        Spacer(Modifier.height(7.dp))

        Text(
            value,
            color = accent,
            fontSize = 23.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun BarometerPage(data: KirikoSensors) {
    Text(
        "BAROMETRE / ALTİMETRE",
        color = ORANGE,
        fontSize = 19.sp,
        fontWeight = FontWeight.Bold
    )

    InfoBox(
        "ATMOSFER BASINCI",
        if (data.pressure.isFinite())
            "%.1f hPa".format(data.pressure)
        else "SENSÖR YOK",
        ORANGE,
        Modifier.fillMaxWidth()
    )

    InfoBox(
        "BAROMETRİK RAKIM",
        if (data.altitude.isFinite())
            "%.1f m".format(data.altitude)
        else "SENSÖR YOK",
        CYAN,
        Modifier.fillMaxWidth()
    )

    var altitudeInput by remember {
        mutableStateOf(
            "%.0f".format(data.referenceAltitude)
        )
    }

    OutlinedTextField(
        value = altitudeInput,
        onValueChange = { altitudeInput = it },
        label = { Text("Bilinen rakım (metre)") },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true
    )

    Button(
        onClick = {
            altitudeInput.replace(',', '.')
                .toFloatOrNull()
                ?.let { data.calibrateAltitude(it) }
        },
        enabled = data.pressure.isFinite(),
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(
            containerColor = ORANGE
        )
    ) {
        Text("RAKIM KALİBRE ET")
    }

    Text(
        "Referans rakımını girerek barometrik " +
                "altimetreyi kalibre edebilirsin.",
        color = Color.LightGray,
        fontSize = 12.sp
    )
}

@Composable
private fun PlaceholderPage(
    title: String,
    description: String
) {
    Text(
        title,
        color = ORANGE,
        fontSize = 19.sp,
        fontWeight = FontWeight.Bold
    )

    InfoBox(
        "MODÜL DURUMU",
        "Hazırlanacak",
        CYAN,
        Modifier.fillMaxWidth()
    )

    Text(
        description,
        color = WHITE,
        fontSize = 13.sp
    )
}