package com.kiriko.sensorpro

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** G dairesinin dış halkası (g). */
private const val G_SCALE = 1.5f

/** Sağ/sol yatış rekorları. */
@Composable
internal fun LeanRecords(sensors: KirikoSensors) {
    val peaks = sensors.peaks
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoBox("◀  SOL MAKS. YATIŞ", peaks.leanLeft.display("%.1f°"), ORANGE, Modifier.weight(1f))
        InfoBox("SAĞ MAKS. YATIŞ  ▶", peaks.leanRight.display("%.1f°"), ORANGE, Modifier.weight(1f))
    }
}

/** Sürtünme dairesi biçiminde G-kuvveti göstergesi, anlık değerler ve rekorlar. */
@Composable
internal fun GForcePanel(sensors: KirikoSensors) {
    // "-0,00 g" yerine "+0,00 g" görünsün.
    val lateral = sensors.lateralG.let { if (abs(it) < 0.005f) 0f else it }
    val longitudinal = sensors.longitudinalG.let { if (abs(it) < 0.005f) 0f else it }
    val peaks = sensors.peaks
    Column(Modifier.fillMaxWidth().neonFrame().padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text("G-KUVVETİ", color = WHITE, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        if (!sensors.hasAcceleration) {
            Text("Bu telefonda doğrusal ivme sensörü yok.", color = ORANGE, fontSize = 12.sp)
            return@Column
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            GCircle(lateral, longitudinal, peaks, Modifier.weight(1f).aspectRatio(1f))
            Column(Modifier.width(118.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                InfoBox("YANAL", lateral.display("%+.2f g"), CYAN, Modifier.fillMaxWidth())
                InfoBox(if (longitudinal < 0f) "FREN" else "HIZLANMA",
                    longitudinal.display("%+.2f g"), ORANGE, Modifier.fillMaxWidth())
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            InfoBox("MAKS. YANAL", peaks.lateralG.display("%.2f g"), CYAN, Modifier.weight(1f))
            InfoBox("MAKS. GAZ", peaks.accelG.display("%.2f g"), GREEN, Modifier.weight(1f))
            InfoBox("MAKS. FREN", peaks.brakeG.display("%.2f g"), ORANGE, Modifier.weight(1f))
        }
        if (!sensors.calibrated) {
            Text("Doğru yön için telefonu araca sabitleyip sol üst menüden montajı kalibre et.",
                color = Color.LightGray, fontSize = 11.sp, lineHeight = 13.sp,
                modifier = Modifier.padding(top = 4.dp))
        }
    }
    var showAlarms by rememberSaveable { mutableStateOf(false) }
    val alarmOn = sensors.alarms.settings.enabled
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        HudButton("↺  Rekorları sıfırla", Modifier.weight(1f)) { sensors.resetPeaks() }
        HudButton(if (alarmOn) "🔔  Alarm: AÇIK" else "🔕  Alarm: KAPALI", Modifier.weight(1f),
            accent = if (alarmOn) ORANGE else CYAN) { showAlarms = true }
    }
    if (showAlarms) AlarmDialog(sensors) { showAlarms = false }
}

@Composable
private fun AlarmDialog(sensors: KirikoSensors, close: () -> Unit) {
    val alarms = sensors.alarms
    var draft by remember { mutableStateOf(alarms.settings) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Yatış ve G alarmları") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SwitchRow("Alarmlar", draft.enabled) { draft = draft.copy(enabled = it) }
                SwitchRow("Sesli uyarı", draft.sound) { draft = draft.copy(sound = it) }
                LimitSlider("Yatış limiti", "%.0f°".format(draft.lean), draft.lean, 15f..65f, 49) {
                    draft = draft.copy(lean = it.roundToInt().toFloat())
                }
                LimitSlider("Yanal G limiti", "%.2f g".format(draft.lateralG), draft.lateralG, 0.3f..1.5f, 23) {
                    draft = draft.copy(lateralG = (it * 20).roundToInt() / 20f)
                }
                LimitSlider("Fren G limiti", "%.2f g".format(draft.brakeG), draft.brakeG, 0.3f..1.5f, 23) {
                    draft = draft.copy(brakeG = (it * 20).roundToInt() / 20f)
                }
                Text("Limit aşılınca telefon titrer" + (if (draft.sound) " ve bip sesi çalar" else "") +
                    ". Alarmlar yalnızca montaj kalibre edildiğinde çalışır; ekran kapalıyken kayıt " +
                    "sürüyorsa da çalışır.", fontSize = 12.sp, lineHeight = 15.sp, color = Color.LightGray)
                if (!sensors.calibrated) Text("Montaj henüz kalibre edilmedi.", color = ORANGE, fontSize = 12.sp)
                HudButton("Alarmı test et", Modifier.fillMaxWidth()) { alarms.test() }
            }
        },
        confirmButton = { TextButton(onClick = { alarms.update(draft); close() }) { Text("Kaydet") } },
        dismissButton = { TextButton(onClick = close) { Text("Vazgeç") } }
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 15.sp)
        Switch(checked = checked, onCheckedChange = change)
    }
}

@Composable
private fun LimitSlider(label: String, value: String, current: Float,
    range: ClosedFloatingPointRange<Float>, steps: Int, change: (Float) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 14.sp)
            Text(value, color = ORANGE, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Slider(value = current.coerceIn(range), onValueChange = change, valueRange = range, steps = steps)
    }
}

/** Alarm çaldığında tüm ekranların üstünde 2,5 sn görünen uyarı şeridi. */
@Composable
internal fun AlarmBanner(alarms: MotionAlarms) {
    var visible by remember { mutableStateOf(false) }
    val serial = alarms.serial
    // Ekran yeniden açıldığında eski uyarıyı tekrar gösterme.
    val initial = remember { serial }
    LaunchedEffect(serial) {
        if (serial == initial) return@LaunchedEffect
        visible = true
        delay(2_500)
        visible = false
    }
    if (visible) {
        Text(alarms.alert ?: "", color = WHITE, fontSize = 18.sp, fontWeight = FontWeight.Black,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 7.dp, vertical = 3.dp)
                .background(Color(0xFFB3261E), HUD).padding(vertical = 8.dp))
    }
}

@Composable
private fun GCircle(lateral: Float, longitudinal: Float, peaks: MotionPeaks, modifier: Modifier) {
    Canvas(modifier.padding(4.dp)) {
        val radius = size.minDimension / 2f - 14.dp.toPx()
        val c = center
        fun at(x: Float, y: Float) = c + Offset(x / G_SCALE * radius, -y / G_SCALE * radius)
        drawCircle(Color(0xFF020A10), radius)
        // 0.5 g, 1.0 g ve 1.5 g halkaları
        listOf(.5f, 1f, 1.5f).forEach { ring ->
            drawCircle(CYAN.copy(alpha = if (ring == 1f) .55f else .25f), ring / G_SCALE * radius,
                style = Stroke(1.dp.toPx(), pathEffect = if (ring == 1f) null
                    else PathEffect.dashPathEffect(floatArrayOf(6f, 6f))))
        }
        drawLine(CYAN.copy(alpha = .3f), c - Offset(radius, 0f), c + Offset(radius, 0f))
        drawLine(CYAN.copy(alpha = .3f), c - Offset(0f, radius), c + Offset(0f, radius))
        val tag = 10.dp.toPx() + 4.dp.toPx()
        drawAxisLabel("GAZ", c + Offset(0f, -radius - tag / 2f), GREEN)
        drawAxisLabel("FREN", c + Offset(0f, radius + tag / 2f), ORANGE)
        drawAxisLabel("SOL", c + Offset(-radius + 14.dp.toPx(), -8.dp.toPx()), WHITE)
        drawAxisLabel("SAĞ", c + Offset(radius - 14.dp.toPx(), -8.dp.toPx()), WHITE)
        // Rekor işaretleri
        val mark = 3.dp.toPx()
        if (peaks.accelG.isFinite()) drawCircle(GREEN.copy(alpha = .7f), mark, at(0f, peaks.accelG.coerceAtMost(G_SCALE)))
        if (peaks.brakeG.isFinite()) drawCircle(ORANGE.copy(alpha = .7f), mark, at(0f, -peaks.brakeG.coerceAtMost(G_SCALE)))
        if (peaks.lateralG.isFinite()) {
            val l = peaks.lateralG.coerceAtMost(G_SCALE)
            drawCircle(CYAN.copy(alpha = .7f), mark, at(-l, 0f))
            drawCircle(CYAN.copy(alpha = .7f), mark, at(l, 0f))
        }
        // Anlık G noktası
        if (lateral.isFinite() && longitudinal.isFinite()) {
            var x = lateral
            var y = longitudinal
            val length = kotlin.math.hypot(x, y)
            if (length > G_SCALE) { x *= G_SCALE / length; y *= G_SCALE / length }
            val p = at(x, y)
            drawLine(ORANGE.copy(alpha = .6f), c, p, 2.dp.toPx())
            drawCircle(ORANGE.copy(alpha = .25f), 12.dp.toPx(), p)
            drawCircle(ORANGE, 6.dp.toPx(), p)
            drawCircle(WHITE, 2.dp.toPx(), p)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawAxisLabel(
    text: String, point: Offset, color: Color
) {
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = android.graphics.Color.argb((color.alpha * 255).toInt(),
            (color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt())
        textSize = 10.dp.toPx()
        textAlign = android.graphics.Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    drawContext.canvas.nativeCanvas.drawText(text, point.x,
        point.y - (paint.ascent() + paint.descent()) / 2f, paint)
}
