package com.kiriko.hudpro.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kiriko.hudpro.hud.RideSummary
import com.kiriko.hudpro.hud.Rides
import com.kiriko.hudpro.record.RecordingService
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
fun RidesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var rides by remember { mutableStateOf(Rides.list(context)) }
    var open by remember { mutableStateOf<RideSummary?>(null) }
    var confirmDelete by remember { mutableStateOf<RideSummary?>(null) }
    val dateFormat = remember { SimpleDateFormat("d MMM yyyy  HH:mm", Locale.forLanguageTag("tr")) }

    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        val ride = open
        TextButton(onClick = { if (ride != null) open = null else onBack() }) { Text(if (ride != null) "← Liste" else "← Menü") }
        if (ride == null) {
            Text("Sürüş Kayıtları", style = MaterialTheme.typography.headlineMedium)
            RideOnlyCard(onFinished = { rides = Rides.list(context) })
            Text("Canlı Kamera'da video kaydederken hız, konum, yön, eğim ve G değerleri de kaydedilir. " +
                "GPX dosyası Download/KirikoHUD klasörüne çıkarılır (harita uygulamalarında açılabilir).",
                style = MaterialTheme.typography.bodySmall)
            if (rides.isEmpty()) Text("Henüz kayıt yok.")
            rides.forEach { item ->
                Card(onClick = { open = item }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(dateFormat.format(Date(item.startedAt)), style = MaterialTheme.typography.titleMedium)
                        Text("${formatDuration(item.durationSec)}  ·  ${"%.2f".format(item.distanceKm)} km  ·  " +
                            "max ${item.maxSpeed.roundToInt()} km/h", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        } else {
            Text(dateFormat.format(Date(ride.startedAt)), style = MaterialTheme.typography.headlineSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat("Süre", formatDuration(ride.durationSec), Modifier.weight(1f))
                Stat("Mesafe", "%.2f km".format(ride.distanceKm), Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat("Max hız", "${ride.maxSpeed.roundToInt()} km/h", Modifier.weight(1f))
                Stat("Ort. hız", "${ride.avgSpeed.roundToInt()} km/h", Modifier.weight(1f))
                Stat("Max yatış", "${ride.maxLean.roundToInt()}°", Modifier.weight(1f))
            }
            Text("Hız", style = MaterialTheme.typography.titleMedium)
            SpeedChart(ride)
            Text("Rota", style = MaterialTheme.typography.titleMedium)
            RouteView(ride)
            OutlinedButton(onClick = { confirmDelete = ride }) { Text("Bu kaydı sil") }
        }
    }

    confirmDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Kayıt silinsin mi?") },
            text = { Text("Sürüş verisi kalıcı olarak silinir. Video ve GPX dosyası etkilenmez.") },
            confirmButton = {
                TextButton(onClick = {
                    target.file.delete()
                    rides = Rides.list(context)
                    open = null
                    confirmDelete = null
                }) { Text("Sil") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Vazgeç") } }
        )
    }
}

private fun formatDuration(seconds: Int) = "%d:%02d".format(seconds / 60, seconds % 60)

/** Kamera olmadan, yalnızca GPS ve sensörlerle sürüş kaydı. Ekran kapalıyken de sürer. */
@Composable
private fun RideOnlyCard(onFinished: () -> Unit) {
    val context = LocalContext.current
    val active by RecordingService.rideActive.collectAsState()
    val startedAt by RecordingService.rideStartedAt.collectAsState()
    val data by hudData()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(active) {
        if (!active) {
            delay(600)
            onFinished()
        }
        while (active) { now = System.currentTimeMillis(); delay(1000) }
    }
    RequestPermissionsOnce(locationPermissions)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Videosuz sürüş kaydı", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            if (active) {
                val seconds = ((now - startedAt) / 1000).toInt().coerceAtLeast(0)
                Text("● Kayıt sürüyor  ${formatDuration(seconds)}  ·  ${data.speedKmh?.roundToInt() ?: 0} km/h")
                Text("Ekranı kapatabilirsin; bildirimden de durdurabilirsin.", style = MaterialTheme.typography.bodySmall)
                Button(onClick = { RecordingService.stopRide(context) }) { Text("Durdur ve kaydet") }
            } else {
                Text("Kamera kullanmadan hız, rota, yatış ve G kaydeder; pil dostudur.", style = MaterialTheme.typography.bodySmall)
                Button(enabled = data.locationPermission, onClick = { RecordingService.startRide(context) }) {
                    Text(if (data.locationPermission) "Sürüş kaydını başlat" else "Konum izni gerekli")
                }
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    Card(modifier) {
        Column(Modifier.padding(12.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(value, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun SpeedChart(ride: RideSummary) {
    val line = MaterialTheme.colorScheme.primary
    val grid = Color(0x33FFFFFF)
    val points = ride.samples.filter { it.speedKmh != null }
    Box(Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF101826))) {
        if (points.size < 2) {
            Text("Hız verisi yok (GPS yoktu).", Modifier.padding(12.dp))
            return@Box
        }
        val top = max(20f, ((points.maxOf { it.speedKmh!! } / 20f).toInt() + 1) * 20f)
        val end = points.last().timeMs.coerceAtLeast(1L).toFloat()
        Canvas(Modifier.fillMaxSize().padding(12.dp)) {
            for (i in 0..4) {
                val y = size.height * i / 4f
                drawLine(grid, Offset(0f, y), Offset(size.width, y), 1f)
            }
            val path = Path()
            points.forEachIndexed { i, s ->
                val x = s.timeMs / end * size.width
                val y = size.height * (1f - s.speedKmh!! / top)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, line, style = Stroke(4f))
        }
        Text("${top.roundToInt()} km/h", Modifier.padding(6.dp), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun RouteView(ride: RideSummary) {
    val line = MaterialTheme.colorScheme.primary
    val points = ride.samples.filter { it.latitude != null && it.longitude != null }
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)).background(Color(0xFF101826))) {
        if (points.size < 2) {
            Text("Konum verisi yok.", Modifier.padding(12.dp))
            return@Box
        }
        val lat0 = points.map { it.latitude!! }.average()
        val k = cos(Math.toRadians(lat0))
        val xs = points.map { it.longitude!! * k }
        val ys = points.map { it.latitude!! }
        val minX = xs.min()
        val minY = ys.min()
        // En az ~50 m'lik alan: durağanken GPS titremesi koca bir rota gibi görünmesin.
        val span = max(max(xs.max() - minX, ys.max() - minY), 0.00045)
        val top = points.maxOf { it.speedKmh ?: 0f }.coerceAtLeast(1f)
        Canvas(Modifier.fillMaxSize().padding(16.dp)) {
            val scale = size.minDimension / span.toFloat()
            fun at(i: Int) = Offset(((xs[i] - minX) * scale).toFloat(), size.height - ((ys[i] - minY) * scale).toFloat())
            for (i in 1 until points.size) {
                // Renk hıza göre: yavaş mavi, hızlı turuncu.
                val t = ((points[i].speedKmh ?: 0f) / top).coerceIn(0f, 1f)
                val c = Color(red = .16f + .84f * t, green = .74f - .2f * t, blue = 1f - .8f * t)
                drawLine(c, at(i - 1), at(i), 6f)
            }
            drawCircle(Color(0xFF4CFF7A), 10f, at(0))
            drawCircle(line, 10f, at(points.lastIndex))
        }
        Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("●", color = Color(0xFF4CFF7A), style = MaterialTheme.typography.labelSmall)
            Text("başlangıç", style = MaterialTheme.typography.labelSmall)
            Text("●", color = line, style = MaterialTheme.typography.labelSmall)
            Text("bitiş", style = MaterialTheme.typography.labelSmall)
        }
    }
}
