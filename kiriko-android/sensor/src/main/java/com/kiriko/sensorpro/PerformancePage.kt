package com.kiriko.sensorpro

import android.content.Context
import android.location.Location
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** 0–100 / 100–0 ölçümünün ekran durumu, son sonuçlar ve kalıcı en iyi dereceler. */
internal class PerformanceMonitor(context: Context, private val alarms: MotionAlarms) {
    private val prefs = context.getSharedPreferences("kiriko_performance", Context.MODE_PRIVATE)
    private val timer = PerformanceTimer()

    var accelPhase by mutableStateOf(AccelPhase.WAITING)
        private set
    var brakePhase by mutableStateOf(BrakePhase.IDLE)
        private set
    var accelStart by mutableStateOf<Long?>(null)
        private set
    var brakeStart by mutableStateOf<Long?>(null)
        private set
    var brakeMeters by mutableFloatStateOf(0f)
        private set
    var split by mutableFloatStateOf(Float.NaN)
        private set
    val accelRuns = mutableStateListOf<AccelRun>()
    val brakeRuns = mutableStateListOf<BrakeRun>()
    var best100 by mutableFloatStateOf(prefs.getFloat("best_0_100", Float.NaN))
        private set
    var best50 by mutableFloatStateOf(prefs.getFloat("best_0_50", Float.NaN))
        private set
    var bestBrake by mutableFloatStateOf(prefs.getFloat("best_100_0_m", Float.NaN))
        private set

    fun feed(location: Location) {
        if (!location.hasSpeed()) return
        val (accel, brake) = timer.feed(location.elapsedRealtimeNanos, location.speed * 3.6f)
        accelPhase = timer.accelPhase
        brakePhase = timer.brakePhase
        accelStart = timer.accelStart
        brakeStart = timer.brakeStart
        brakeMeters = timer.brakeMeters
        split = timer.split
        if (accel != null) {
            accelRuns.add(0, accel)
            if (accelRuns.size > 5) accelRuns.removeAt(accelRuns.lastIndex)
            if (!(accel.to100 >= best100)) best100 = accel.to100
            if (accel.to50.isFinite() && !(accel.to50 >= best50)) best50 = accel.to50
            save()
            alarms.pulse()
        }
        if (brake != null) {
            brakeRuns.add(0, brake)
            if (brakeRuns.size > 5) brakeRuns.removeAt(brakeRuns.lastIndex)
            if (!(brake.meters >= bestBrake)) bestBrake = brake.meters
            save()
            alarms.pulse()
        }
    }

    fun resetBests() {
        best100 = Float.NaN; best50 = Float.NaN; bestBrake = Float.NaN
        accelRuns.clear(); brakeRuns.clear()
        save()
    }

    private fun save() {
        prefs.edit().putFloat("best_0_100", best100).putFloat("best_0_50", best50)
            .putFloat("best_100_0_m", bestBrake).apply()
    }
}

@Composable
internal fun PerformancePage(session: MeasurementSession) {
    val perf = session.performance
    val gps = session.telemetry.gps
    val speed = gps.fix.speedKmh
    // Süren ölçümde saniyeyi akıcı göstermek için 50 ms'lik sayaç.
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtimeNanos()) }
    val running = perf.accelStart != null || perf.brakeStart != null
    LaunchedEffect(running) {
        while (running) {
            now = SystemClock.elapsedRealtimeNanos()
            delay(50)
        }
    }
    var confirmReset by remember { mutableStateOf(false) }

    PageTitle("PERFORMANS · 0–100 / 100–0")
    val (status, color) = when {
        !gps.permitted -> "GPS izni gerekli (GPS ekranından izin ver)" to ORANGE
        !gps.enabled -> "Telefonun konumu kapalı" to ORANGE
        gps.fix == null -> "GPS sinyali bekleniyor…" to ORANGE
        perf.accelStart != null -> "0–100 ÖLÇÜLÜYOR" to GREEN
        perf.brakeStart != null -> "100–0 FREN ÖLÇÜLÜYOR" to Color(0xFFFF2E3A)
        perf.brakePhase == BrakePhase.ARMED -> "100 km/h üstü · fren ölçümü hazır" to CYAN
        perf.accelPhase == AccelPhase.READY -> "HAZIR · kalkışta ölçüm otomatik başlar" to GREEN
        else -> "0–100 için tam dur · 100–0 için 100 km/h üstüne çık" to WHITE
    }
    Column(Modifier.fillMaxWidth().neonFrame(emphasized = running).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(status, color = color, fontSize = 15.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(speed.display("%.0f"), color = WHITE, fontSize = 64.sp, lineHeight = 66.sp, fontWeight = FontWeight.Black)
        Text("km/h (GPS)", color = CYAN, fontSize = 13.sp)
        val start = perf.accelStart ?: perf.brakeStart
        if (start != null) {
            Text("%.2f s".format(((now - start).coerceAtLeast(0L)) / 1e9f), color = ORANGE,
                fontSize = 40.sp, lineHeight = 42.sp, fontWeight = FontWeight.Black)
            if (perf.accelStart != null && perf.split.isFinite()) {
                Text("0–50: %.2f s".format(perf.split), color = WHITE, fontSize = 14.sp)
            }
            if (perf.brakeStart != null) Text("%.1f m".format(perf.brakeMeters), color = WHITE, fontSize = 14.sp)
        }
    }

    val lastAccel = perf.accelRuns.firstOrNull()
    val lastBrake = perf.brakeRuns.firstOrNull()
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        InfoBox("SON 0–50", (lastAccel?.to50 ?: Float.NaN).display("%.2f s"), CYAN, Modifier.weight(1f))
        InfoBox("SON 0–100", (lastAccel?.to100 ?: Float.NaN).display("%.2f s"), GREEN, Modifier.weight(1f))
    }
    InfoBox("SON 100–0 FREN", (lastBrake?.meters ?: Float.NaN).display("%.1f m"), ORANGE,
        Modifier.fillMaxWidth(), detail = lastBrake?.let { "%.2f s".format(it.seconds) })
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        InfoBox("🏆 EN İYİ 0–100", perf.best100.display("%.2f s"), GREEN, Modifier.weight(1f),
            detail = if (perf.best50.isFinite()) "0–50: %.2f s".format(perf.best50) else null)
        InfoBox("🏆 EN KISA FREN", perf.bestBrake.display("%.1f m"), ORANGE, Modifier.weight(1f))
    }
    if (perf.accelRuns.size > 1 || perf.brakeRuns.size > 1) {
        Column(Modifier.fillMaxWidth().neonFrame().padding(10.dp)) {
            Text("SON DENEMELER", color = WHITE, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            perf.accelRuns.forEachIndexed { i, run ->
                Text("${i + 1}. 0–100: %.2f s   (0–50: %s)".format(run.to100, run.to50.display("%.2f s")),
                    color = WHITE, fontSize = 13.sp)
            }
            perf.brakeRuns.forEachIndexed { i, run ->
                Text("${i + 1}. 100–0: %.1f m   %.2f s".format(run.meters, run.seconds), color = WHITE, fontSize = 13.sp)
            }
        }
    }
    HudButton("En iyi dereceleri sıfırla", Modifier.fillMaxWidth(), accent = ORANGE) { confirmReset = true }
    Text("Ölçüm GPS hızıyla otomatik yapılır: 0–100 için aracı tamamen durdur, kalkışta sayaç başlar. " +
        "100–0 için 100 km/h'yi geç; hız 100'ün altına inince fren ölçümü başlar, araç durunca biter. " +
        "GPS saniyede bir ölçtüğü için sonuçlar yaklaşık ±0,2 s hassasiyetlidir.",
        color = Color.LightGray, fontSize = 12.sp, lineHeight = 15.sp)
    Text("⚠ Yalnızca trafiğe kapalı, güvenli bir alanda dene. Sürerken ekrana bakma.",
        color = ORANGE, fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold)
    if (confirmReset) {
        AlertDialog(onDismissRequest = { confirmReset = false },
            title = { Text("En iyi dereceler silinsin mi?") },
            text = { Text("0–100, 0–50 ve fren rekorları ile son denemeler silinir.") },
            confirmButton = { TextButton(onClick = { perf.resetBests(); confirmReset = false }) { Text("Sil") } },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Vazgeç") } })
    }
}
