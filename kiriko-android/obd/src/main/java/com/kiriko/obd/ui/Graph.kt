package com.kiriko.obd.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kiriko.obd.ObdEngine
import com.kiriko.obd.ObdState
import com.kiriko.obd.Pids
import com.kiriko.obd.Recording
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val TRG = Locale.forLanguageTag("tr")
val GRAPH_COLORS = listOf(Color(0xFFFF5F1F), Color(0xFF00D1FF), Color(0xFF34C759), Color(0xFFFFCC00))

/**
 * Çok sinyalli çizgi grafik: her sinyal kendi en küçük/en büyük değerine göre ölçeklenir
 * (farklı birimler aynı grafikte okunabilsin). cursor: seçili örnek (oynatma).
 */
@Composable
fun LineGraph(samples: List<ObdEngine.Sample>, keys: List<Int>, modifier: Modifier, cursor: Int? = null, fromT: Long? = null, toT: Long? = null) {
    Canvas(modifier.background(K.stat, RoundedCornerShape(10.dp))) {
        val w = size.width; val h = size.height
        for (i in 1..3) drawLine(K.border, Offset(0f, h * i / 4), Offset(w, h * i / 4), strokeWidth = 1f)
        if (samples.size < 2) return@Canvas
        val t0 = fromT ?: samples.first().t
        val t1 = (toT ?: samples.last().t).coerceAtLeast(t0 + 1)
        fun x(t: Long) = ((t - t0).toFloat() / (t1 - t0)) * w
        keys.forEachIndexed { idx, k ->
            val pts = samples.mapNotNull { s -> s.v[k]?.let { s.t to it } }
            if (pts.size < 2) return@forEachIndexed
            var lo = pts.minOf { it.second }; var hi = pts.maxOf { it.second }
            if (hi - lo < 1e-6) { lo -= 1; hi += 1 }
            val pad = (hi - lo) * 0.08
            lo -= pad; hi += pad
            val path = Path()
            pts.forEachIndexed { i, (t, v) ->
                val px = x(t); val py = (h - ((v - lo) / (hi - lo) * h)).toFloat()
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(path, GRAPH_COLORS[idx % GRAPH_COLORS.size], style = Stroke(width = 4f))
        }
        cursor?.let { c -> samples.getOrNull(c)?.let { s -> drawLine(Color.White.copy(alpha = .7f), Offset(x(s.t), 0f), Offset(x(s.t), h), strokeWidth = 2f) } }
    }
}

@Composable
private fun Legend(samples: List<ObdEngine.Sample>, keys: List<Int>, at: ObdEngine.Sample?) {
    keys.forEachIndexed { i, k ->
        val sig = Recording.signal(k)
        val vals = samples.mapNotNull { it.v[k] }
        val cur = at?.v?.get(k)
        Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(GRAPH_COLORS[i % GRAPH_COLORS.size], RoundedCornerShape(50)))
            Spacer(Modifier.width(8.dp))
            Text(sig.name, color = K.text, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1)
            Text(cur?.let { String.format(TRG, "%.${sig.decimals}f", it) } ?: "—", color = GRAPH_COLORS[i % GRAPH_COLORS.size],
                fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, fontSize = 15.sp)
            Text(" " + sig.unit, color = K.muted, fontSize = 11.sp)
            if (vals.isNotEmpty()) Text(String.format(TRG, "  %.${sig.decimals}f–%.${sig.decimals}f", vals.min(), vals.max()), color = K.muted, fontSize = 11.sp)
        }
    }
}

/** En çok 4 sinyal seçtiren yatay çip dizisi. */
@Composable
private fun SignalPicker(available: List<Int>, selected: List<Int>, onChange: (List<Int>) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        available.forEach { k ->
            val on = k in selected
            Chip(Recording.signal(k).name, on) {
                onChange(if (on) selected - k else if (selected.size >= 4) selected.drop(1) + k else selected + k)
            }
        }
    }
}

private val WINDOWS = listOf("30 sn" to 30_000L, "1 dk" to 60_000L, "5 dk" to 300_000L)

/** Canlı veri sekmesinin grafik görünümü. */
@Composable
fun LiveGraph(s: ObdState) {
    var keys by rememberSaveable { mutableStateOf(listOf(Pids.RPM, Pids.SPEED, Pids.THROTTLE)) }
    var win by rememberSaveable { mutableIntStateOf(0) }
    val all = ObdEngine.history()
    val now = all.lastOrNull()?.t ?: System.currentTimeMillis()
    val from = now - WINDOWS[win].second
    val samples = all.filter { it.t >= from }
    val available = (samples.flatMap { it.v.keys }.toSet()).sortedBy { if (it < 0) 1000 - it else it }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        KCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                KLabel("Canlı grafik", modifier = Modifier.weight(1f))
                WINDOWS.forEachIndexed { i, (n, _) -> Chip(n, i == win) { win = i }; Spacer(Modifier.width(4.dp)) }
            }
            Spacer(Modifier.height(8.dp))
            LineGraph(samples, keys, Modifier.fillMaxWidth().height(220.dp), fromT = from, toT = now)
            Spacer(Modifier.height(8.dp))
            Legend(samples, keys, samples.lastOrNull())
        }
        KCard {
            KLabel("Sinyaller (en çok 4)")
            Spacer(Modifier.height(6.dp))
            SignalPicker(available, keys) { keys = it }
            Text("Her çizgi kendi aralığına göre ölçeklenir; sağdaki rakamlar o penceredeki en düşük–en yüksek değerdir. " +
                "Son 5 dakika bellekte tutulur; kalıcı kayıt için Gösterge → Kayıt (CSV).", color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

/** CSV kaydını grafik olarak oynatır; kaydırıcıyla herhangi bir ana gidilir. */
@Composable
fun PlaybackDialog(file: File, onDismiss: () -> Unit) {
    val samples = remember(file) { try { Recording.parse(file.readText()) } catch (_: Exception) { emptyList() } }
    var keys by remember { mutableStateOf(listOf(Pids.RPM, Pids.SPEED, Pids.COOLANT)) }
    var pos by remember { mutableFloatStateOf(1f) }
    val available = Recording.COLUMNS.filter { k -> samples.any { it.v[k] != null } }
    val idx = if (samples.isEmpty()) null else ((samples.size - 1) * pos).toInt()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(K.bg).verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    KLabel("Kayıt oynatma")
                    Text(file.name, color = K.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                }
                SmallButton("Kapat", K.muted) { onDismiss() }
            }
            if (samples.size < 2) { Text("Kayıtta çizilecek veri yok.", color = K.muted); return@Column }
            val at = samples[idx!!]
            val dur = (samples.last().t - samples.first().t) / 1000
            KCard {
                Row {
                    Text(SimpleDateFormat("HH:mm:ss", TRG).format(Date(at.t)), color = K.text, fontFamily = FontFamily.Monospace, fontSize = 16.sp,
                        fontWeight = FontWeight.Black, modifier = Modifier.weight(1f))
                    Text("${samples.size} satır · ${dur / 60} dk ${dur % 60} sn", color = K.muted, fontSize = 12.sp)
                }
                Spacer(Modifier.height(8.dp))
                LineGraph(samples, keys, Modifier.fillMaxWidth().height(240.dp), cursor = idx)
                Slider(pos, { pos = it }, colors = SliderDefaults.colors(thumbColor = K.orange, activeTrackColor = K.orange, inactiveTrackColor = K.stat))
                Legend(samples, keys, at)
            }
            KCard {
                KLabel("Sinyaller (en çok 4)")
                Spacer(Modifier.height(6.dp))
                SignalPicker(available, keys) { keys = it }
            }
        }
    }
}
