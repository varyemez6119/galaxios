package com.kiriko.sensorpro

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.*

internal val HUD = GenericShape { size, _ ->
    val cut = minOf(size.width, size.height, 24f) * 0.48f
    moveTo(cut, 0f)
    lineTo(size.width - cut, 0f)
    lineTo(size.width, cut)
    lineTo(size.width, size.height - cut)
    lineTo(size.width - cut, size.height)
    lineTo(cut, size.height)
    lineTo(0f, size.height - cut)
    lineTo(0f, cut)
    close()
}

internal fun Float.display(pattern: String): String {
    if (!isFinite()) return "—"
    val text = pattern.format(this)
    // Yuvarlanınca sıfır olan küçük negatifler "-0,0" yerine "0,0" / "+0,0" görünsün.
    return if (text.startsWith("-") && text.none { it in '1'..'9' }) pattern.format(0f) else text
}

/** Bazı cihazlarda ayar ekranları veya dosya seçici bulunmayabilir; uygulama çökmemeli. */
internal fun android.content.Context.openSafely(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: android.content.ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

@Composable
internal fun PageTitle(title: String) {
    Text(title, color = WHITE, fontSize = 18.sp, fontWeight = FontWeight.Black,
        modifier = Modifier.fillMaxWidth().neonFrame()
            .padding(horizontal = 12.dp, vertical = 3.dp))
}

@Composable
internal fun HudButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    accent: Color = CYAN, action: () -> Unit) {
    Button(onClick = action, modifier = modifier.neonFrame(accent.copy(alpha = if (enabled) 1f else 0.35f)),
        enabled = enabled, shape = HUD, contentPadding = PaddingValues(horizontal = 9.dp, vertical = 7.dp),
        colors = ButtonDefaults.buttonColors(containerColor = accent.copy(alpha = 0.08f),
            contentColor = WHITE, disabledContainerColor = Color.Transparent, disabledContentColor = Color.Gray)) {
        Text(label, fontSize = 12.sp)
    }
}

@Composable
internal fun GpsPage(gps: PhoneGps) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        gps.refresh()
    }
    val fix = gps.fix
    val satellites = gps.satellites
    val hdop = remember(satellites) {
        horizontalDop(satellites.filter { it.used && it.azimuth.isFinite() && it.elevation in 0f..90f }
            .map { SkyDirection(it.azimuth, it.elevation) })
    }
    PageTitle("GPS / UYDU BİLGİSİ")
    val status = when {
        !gps.supported -> "GPS donanımı yok"
        !gps.permitted -> "Kesin konum izni gerekli"
        !gps.enabled -> "Telefonun konum ayarı kapalı"
        fix == null -> "GPS sinyali bekleniyor"
        else -> "GPS aktif · Konum alındı"
    }
    Text("●  " + status, color = if (fix != null) GREEN else ORANGE, fontWeight = FontWeight.Bold)
    if (gps.supported && !gps.permitted) {
        HudButton("KESİN KONUMA İZİN VER", Modifier.fillMaxWidth()) {
            permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
        Text("İzin penceresi açılmazsa uygulama ayarlarından kesin konumu etkinleştir.",
            color = Color.LightGray, fontSize = 12.sp)
        HudButton("UYGULAMA AYARLARI") {
            context.openSafely(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package", context.packageName, null)))
        }
    } else if (gps.supported && !gps.enabled) {
        HudButton("KONUM AYARLARINI AÇ") {
            if (!context.openSafely(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))) {
                context.openSafely(Intent(Settings.ACTION_SETTINGS))
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.weight(1f).height(164.dp)) {
            val r = size.minDimension * .43f
            val grid = CYAN.copy(alpha = .35f)
            for (i in 1..4) drawCircle(grid, r * i / 4f, style = Stroke(1.dp.toPx()))
            for (angle in 0 until 360 step 45) {
                val a = Math.toRadians(angle.toDouble())
                val end = center + Offset(sin(a).toFloat() * r, -cos(a).toFloat() * r)
                drawLine(grid, center, end)
            }
            label("N", center + Offset(0f, -r - 7.dp.toPx()), ORANGE)
            label("E", center + Offset(r + 9.dp.toPx(), 0f), WHITE)
            label("S", center + Offset(0f, r + 10.dp.toPx()), WHITE)
            label("W", center + Offset(-r - 9.dp.toPx(), 0f), WHITE)
            satellites.filter { it.elevation in 0f..90f && it.azimuth.isFinite() }.forEach {
                val a = Math.toRadians(it.azimuth.toDouble())
                val d = r * (1f - it.elevation / 90f)
                val point = center + Offset(sin(a).toFloat() * d, -cos(a).toFloat() * d)
                val color = if (it.used) GREEN else CYAN.copy(alpha = .65f)
                drawCircle(color, 3.dp.toPx(), point)
                label(it.id.toString(), point + Offset(0f, -9.dp.toPx()), color, 9f)
            }
        }
        Column(Modifier.width(105.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            InfoBox("UYDU", if (satellites.isEmpty()) "—" else satellites.size.toString(), ORANGE, Modifier.fillMaxWidth())
            InfoBox("HDOP", hdop.display("%.1f"), CYAN, Modifier.fillMaxWidth())
            InfoBox("HASSASİYET", (fix?.takeIf { it.hasAccuracy() }?.accuracy ?: Float.NaN).display("±%.1f m"),
                ORANGE, Modifier.fillMaxWidth())
        }
    }
    run {
        Canvas(Modifier.fillMaxWidth().height(43.dp).neonFrame().padding(6.dp)) {
            val bars = satellites.sortedByDescending { it.strength }.take(24)
            val step = size.width / bars.size.coerceAtLeast(1)
            for (i in 1..3) {
                val y = size.height * i / 4f
                drawLine(CYAN.copy(alpha = .2f), Offset(0f, y), Offset(size.width, y))
            }
            bars.forEachIndexed { index, sat ->
                val height = size.height * sat.strength.coerceIn(0f, 55f) / 55f
                drawRect(if (sat.used) GREEN else CYAN.copy(alpha = .55f),
                    Offset(step * index + 1.dp.toPx(), size.height - height),
                    androidx.compose.ui.geometry.Size((step - 2.dp.toPx()).coerceAtLeast(0f), height))
            }
        }
    }
    InfoBox("KOORDİNATLAR (WGS84)", fix?.let {
        "%.6f° %s\n%.6f° %s".format(abs(it.latitude), if (it.latitude < 0) "S" else "N",
            abs(it.longitude), if (it.longitude < 0) "W" else "E")
    } ?: "—", CYAN, Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoBox("HIZ", fix.speedKmh.display("%.1f km/h"), ORANGE, Modifier.weight(1f))
        InfoBox("HAREKET YÖNÜ", (fix?.takeIf { it.hasBearing() }?.bearing ?: Float.NaN).display("%.0f°"),
            CYAN, Modifier.weight(1f))
    }
    val msl = gps.seaLevelFix.seaLevelMeters
    val raw = fix?.takeIf { it.hasAltitude() }?.altitude?.toFloat() ?: Float.NaN
    InfoBox(if (msl.isFinite()) "GPS · DENİZ SEVİYESİ" else "GPS · ELLİPSOİT YÜKSEKLİĞİ",
        (if (msl.isFinite()) msl else raw).display("%.1f m"), CYAN, Modifier.fillMaxWidth())
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.label(
    text: String, point: Offset, color: Color, sp: Float = 12f
) {
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color.toArgb()
        textSize = sp.dp.toPx()
        textAlign = android.graphics.Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    drawContext.canvas.nativeCanvas.drawText(text, point.x, point.y - (paint.ascent() + paint.descent()) / 2f, paint)
}

@Composable
internal fun PressureGauge(pressure: Float, modifier: Modifier = Modifier.fillMaxWidth().height(157.dp)) {
    Canvas(modifier) {
        // Tüm ölçüler yarıçapa göre ölçeklenir: gösterge tam genişlikte de yarım genişlikte de okunur.
        val r = minOf(size.width / 2f - 6.dp.toPx(), size.height * .62f)
        val u = r / 100f
        val unitDp = u / density
        val origin = Offset(center.x, size.height * .66f)
        fun point(angle: Float, radius: Float): Offset {
            val a = Math.toRadians(angle.toDouble())
            return origin + Offset(cos(a).toFloat() * radius, sin(a).toFloat() * radius)
        }
        val arcStart = 192f
        val sweep = 156f
        val lower = if (pressure.isFinite()) minOf(960, (floor(pressure / 10) * 10).toInt()) else 960
        val upper = if (pressure.isFinite()) maxOf(1060, (ceil(pressure / 10) * 10).toInt()) else 1060
        val count = 10
        // Dar alanda etiketler üst üste binmesin: her ikinci ana çizgiyi etiketle.
        val labelEvery = if (unitDp < 1.1f) 2 else 1
        listOf(10f, 5f, 1.6f).zip(listOf(.12f, .30f, 1f)).forEach { (width, alpha) ->
            drawArc(CYAN.copy(alpha = alpha), arcStart, sweep, false,
                origin - Offset(r, r), androidx.compose.ui.geometry.Size(2 * r, 2 * r),
                style = Stroke(width * u))
        }
        for (i in 0..count * 5) {
            val a = arcStart + sweep * i / (count * 5)
            val major = i % 5 == 0
            drawLine(WHITE, point(a, r - 3f * u), point(a, r - (if (major) 11f else 6f) * u),
                strokeWidth = (if (major) 1.6f else 1f) * u)
            if (major && (i / 5) % labelEvery == 0) {
                label((lower + (upper - lower) * i / (count * 5)).toString(),
                    point(a, r - 22f * u), WHITE, 9.5f * unitDp)
            }
        }
        if (pressure.isFinite()) {
            val a = arcStart + sweep * (pressure - lower) / (upper - lower)
            // İbre ucu rakam halkasının içinde biter; etiketlerin üstünden geçmez.
            drawLine(ORANGE, origin - Offset(0f, 26f * u), point(a, r - 33f * u),
                strokeWidth = 3.5f * u, cap = StrokeCap.Round)
        }
        label(pressure.display("%.1f hPa"), origin - Offset(0f, 9f * u), WHITE, 19f * unitDp)
        label("Atmosfer Basıncı", origin + Offset(0f, 13f * u), CYAN, 10f * unitDp)
    }
}

@Composable
internal fun GraphsPage(samples: List<Sample>) {
    PageTitle("CANLI GRAFİKLER")
    Trend("ROLL (°)", samples, ORANGE, "%+.1f°") { it.roll }
    Trend("PITCH (°)", samples, CYAN, "%+.1f°") { it.pitch }
    Trend("YANAL G", samples, CYAN, "%+.2f g") { it.lateralG }
    Trend("HIZLANMA / FREN G", samples, ORANGE, "%+.2f g") { it.longitudinalG }
    Trend("RAKIM (m)", samples, CYAN, "%.1f m") { it.altitude }
    Trend("BASINÇ (hPa)", samples, ORANGE, "%.1f hPa") { it.pressure }
}

@Composable
internal fun Trend(name: String, samples: List<Sample>, accent: Color, pattern: String,
    read: (Sample) -> Float) {
    val values = samples.map(read)
    val latest = values.lastOrNull() ?: Float.NaN
    Column(Modifier.fillMaxWidth().neonFrame(CYAN.copy(alpha = .58f))
        .padding(horizontal = 10.dp, vertical = 3.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("●  " + name, color = WHITE, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(latest.display(pattern), color = accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Canvas(Modifier.fillMaxWidth().height(65.dp)) {
            val finite = values.filter { it.isFinite() }
            val lowest = finite.minOrNull() ?: -1f
            val highest = finite.maxOrNull() ?: 1f
            val padding = maxOf(.5f, (highest - lowest) * .12f)
            val lo = lowest - padding
            val hi = highest + padding
            val left = 33.dp.toPx()
            val top = 8.dp.toPx()
            val height = size.height - 2 * top
            val width = size.width - left - 4.dp.toPx()
            if (width <= 0f) return@Canvas
            for (i in 0..4) {
                val y = top + i * height / 4
                val x = left + i * width / 4
                val grid = CYAN.copy(alpha = .22f)
                drawLine(grid, Offset(left, y), Offset(left + width, y))
                drawLine(grid, Offset(x, top), Offset(x, top + height))
                if (finite.isNotEmpty()) {
                    label("%.0f".format(hi - (hi - lo) * i / 4), Offset(left / 2, y), WHITE, 9f)
                }
            }
            var prior: Offset? = null
            var latestPoint: Offset? = null
            values.forEachIndexed { index, value ->
                if (!value.isFinite()) {
                    prior = null
                    latestPoint = null
                } else {
                    val x = left + (60 - values.lastIndex + index) * width / 60f
                    val y = top + (hi - value) / (hi - lo) * height
                    val p = Offset(x, y)
                    prior?.let { start ->
                        val fill = Path().apply {
                            moveTo(start.x, start.y); lineTo(p.x, p.y)
                            lineTo(p.x, top + height); lineTo(start.x, top + height); close()
                        }
                        drawPath(fill, Brush.verticalGradient(listOf(accent.copy(alpha = .30f), Color.Transparent),
                            startY = top, endY = top + height))
                        drawLine(accent, start, p, 2.dp.toPx(), StrokeCap.Round)
                    }
                    prior = p
                    latestPoint = p
                }
            }
            latestPoint?.let { drawCircle(accent, 3.dp.toPx(), it) }
        }
        Row(Modifier.fillMaxWidth().padding(start = 33.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("−60 sn", "−45", "−30", "−15", "Şimdi").forEach { Text(it, color = Color.LightGray, fontSize = 9.sp) }
        }
    }
}

@Composable
internal fun RecordsPage(session: MeasurementSession) {
    val store = session.telemetry.rides
    val context = LocalContext.current
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { session.requestRecording() }
    val scope = rememberCoroutineScope()
    var pendingFile by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedFile by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<Ride?>(null) }
    var exportStatus by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val ride = store.history.firstOrNull { it.file.name == pendingFile }
        pendingFile = null
        if (uri != null && ride != null) {
            exporting = true
            scope.launch {
                val result = withContext(Dispatchers.IO) { store.export(ride, uri) }
                exporting = false
                exportStatus = if (result) "CSV kaydedildi." else "CSV kaydedilemedi."
            }
        }
    }
    var pendingGpx by rememberSaveable { mutableStateOf<String?>(null) }
    val gpxLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
        val ride = store.history.firstOrNull { it.file.name == pendingGpx }
        pendingGpx = null
        if (uri != null && ride != null) {
            exporting = true
            scope.launch {
                val result = withContext(Dispatchers.IO) { store.exportGpx(ride, uri) }
                exporting = false
                exportStatus = if (result) "GPX kaydedildi." else "GPX kaydedilemedi (kayıtta konum yok olabilir)."
            }
        }
    }
    PageTitle("SÜRÜŞ / UÇUŞ KAYITLARI")
    val active = store.active
    val selected = store.history.firstOrNull { it.file.name == selectedFile } ?: store.history.firstOrNull()
    val displayed = active ?: selected
    if (displayed == null) Text("Henüz sürüş kaydı yok.", color = WHITE)
    displayed?.let { ride ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InfoBox("◴  Maks. Hız", ride.topSpeed.display("%.1f km/h"), ORANGE, Modifier.weight(1f))
            InfoBox("△  Maks. Rakım", ride.highAltitude.display("%.1f m"), CYAN, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InfoBox("↔  Maks. Yatış (Roll)", ride.maxRoll.display("%.1f°"), ORANGE, Modifier.weight(1f))
            InfoBox("↕  Maks. Eğim (Pitch)", ride.maxPitch.display("%.1f°"), CYAN, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InfoBox("◀  Sol Yatış", ride.leanLeft.display("%.1f°"), ORANGE, Modifier.weight(1f))
            InfoBox("Sağ Yatış  ▶", ride.leanRight.display("%.1f°"), ORANGE, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            InfoBox("Maks. Yanal", ride.lateralG.display("%.2f g"), CYAN, Modifier.weight(1f))
            InfoBox("Maks. Gaz", ride.accelG.display("%.2f g"), GREEN, Modifier.weight(1f))
            InfoBox("Maks. Fren", ride.brakeG.display("%.2f g"), ORANGE, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InfoBox("↓  Min. Basınç", ride.lowPressure.display("%.1f hPa"), CYAN, Modifier.weight(1f))
            InfoBox("↑  Maks. Basınç", ride.highPressure.display("%.1f hPa"), ORANGE, Modifier.weight(1f))
        }
        val elapsed = ((ride.ended - ride.started) / 1000).coerceAtLeast(0)
        Column(Modifier.fillMaxWidth().neonFrame().padding(10.dp)) {
            Readout("Süre", "%02d:%02d:%02d".format(elapsed / 3600, elapsed / 60 % 60, elapsed % 60))
            Readout("Mesafe (GPS)", if (ride.hasDistance) "%.2f km".format(ride.distance / 1000) else "—")
            Readout("Toplam yükselme", if (ride.hasAltitude) "+%.0f m".format(ride.ascent) else "—")
            Readout("Toplam alçalma", if (ride.hasAltitude) "−%.0f m".format(ride.descent) else "—")
            Readout("Başlangıç", date(ride.started))
            Readout("Bitiş", if (active != null) "Kayıt sürüyor" else date(ride.ended))
        }
        RouteMap(ride, live = active != null)
    }
    HudButton(when {
        session.starting -> "KAYIT BAŞLATILIYOR"
        active == null -> "KAYDI BAŞLAT"
        else -> "KAYDI DURDUR"
    }, Modifier.fillMaxWidth(), enabled = !session.starting, accent = ORANGE) {
        exportStatus = null
        if (active == null) {
            selectedFile = null
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) {
                try {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } catch (_: android.content.ActivityNotFoundException) {
                    session.requestRecording()
                }
            } else session.requestRecording()
        } else session.requestStop()
    }
    Text("Kayıt ekran kilitliyken de sürer. Uygulamadan veya bildirimden durdurabilirsin.",
        color = Color.LightGray, fontSize = 12.sp)
    if (active == null && selected != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HudButton("Temizle", Modifier.weight(1f), enabled = !exporting, accent = ORANGE) { deleting = selected }
            HudButton("GPX", Modifier.weight(1f), enabled = !exporting) {
                pendingGpx = selected.file.name
                try {
                    gpxLauncher.launch(selected.file.nameWithoutExtension + ".gpx")
                } catch (_: android.content.ActivityNotFoundException) {
                    pendingGpx = null
                    exportStatus = "Bu cihazda dosya seçici bulunamadı."
                }
            }
            HudButton("CSV", Modifier.weight(1f), enabled = !exporting) {
                pendingFile = selected.file.name
                try {
                    launcher.launch(selected.file.name)
                } catch (_: android.content.ActivityNotFoundException) {
                    pendingFile = null
                    exportStatus = "Bu cihazda dosya seçici bulunamadı."
                }
            }
        }
        if (store.history.size > 1) {
            PageTitle("GEÇMİŞ KAYITLAR")
            store.history.forEach { ride ->
                HudButton(date(ride.started), Modifier.fillMaxWidth(), enabled = !exporting,
                    accent = if (ride == selected) ORANGE else CYAN) { selectedFile = ride.file.name }
            }
        }
    }
    (session.error ?: store.message ?: exportStatus)?.let { Text(it, color = CYAN) }
    deleting?.let { ride ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Bu kayıt silinsin mi?") },
            text = { Text(date(ride.started)) },
            confirmButton = { TextButton(onClick = { store.delete(ride); deleting = null }) { Text("Sil") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Vazgeç") } })
    }
}

@Composable
private fun Readout(title: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, color = CYAN, fontSize = 13.sp)
        Text(value, color = WHITE, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

private fun date(time: Long) = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(time))
