package com.sinyalpusula.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sinyalpusula.app.SimSignal
import com.sinyalpusula.app.UiState
import com.sinyalpusula.app.data.ConnEvent
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val tr = Locale.forLanguageTag("tr")

/**
 * Ev içi modu: GPS gerekmez. Telefonu odada gezdirirken o ana kadarki en iyi değere göre
 * ne kadar yakın olduğunu sıcak/soğuk olarak söyler.
 */
@Composable
fun IndoorScreen(state: UiState, onClose: () -> Unit, onReset: () -> Unit, onBeep: () -> Unit) {
    val serving = state.cells.firstOrNull { it.isServing && it.dbm != 0 }
    val dbm = serving?.dbm
    val best = state.indoorBest
    val gap = if (dbm != null && best != null) best - dbm else null
    val (word, color) = when {
        dbm == null -> "Sinyal yok" to K.muted
        gap == null || gap <= 1 -> "En iyi yer" to K.green
        gap <= 3 -> "Çok yakın" to K.green
        gap <= 6 -> "Sıcak" to K.orange
        gap <= 10 -> "Ilık" to Color(0xFFFFC400)
        else -> "Soğuk" to K.blue
    }
    // Son 3 ölçüm ile önceki 3 ölçümü karşılaştır
    val h = state.history.map { it.dbm }
    val trend = if (h.size >= 6) h.takeLast(3).average() - h.dropLast(3).takeLast(3).average() else 0.0
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }

    Column(
        Modifier.fillMaxSize().background(K.bg).safeDrawingPadding().padding(horizontal = 16.dp, vertical = 12.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("EV İÇİ", color = K.text, fontSize = 30.sp, fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic, letterSpacing = (-1).sp)
            Spacer(Modifier.width(12.dp))
            KPill("En iyi yeri bul", K.orange)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Kapat", tint = K.muted) }
        }
        Spacer(Modifier.height(12.dp))

        KCard(Modifier.fillMaxWidth(), tint = color) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(word.uppercase(tr), color = color, fontSize = 34.sp, fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic)
                Spacer(Modifier.height(4.dp))
                Text(
                    when {
                        gap == null -> "Telefonu yavaşça gezdir"
                        gap <= 1 -> "Şu an ölçülen en iyi değerdesin"
                        else -> "En iyinin $gap dB altında"
                    },
                    color = K.muted, fontSize = 13.sp
                )
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(dbm?.toString() ?: "—", color = color, fontSize = 64.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace)
                    Text(" dBm", color = K.muted, fontSize = 16.sp, modifier = Modifier.padding(bottom = 14.dp))
                }
                Text(
                    when {
                        trend >= 2 -> "▲ Güçleniyor"
                        trend <= -2 -> "▼ Zayıflıyor"
                        else -> "● Sabit"
                    },
                    color = if (trend >= 2) K.green else if (trend <= -2) K.red else K.muted,
                    fontSize = 13.sp, fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(12.dp))
                // Sıcaklık çubuğu: en iyi değerden 15 dB aşağısı boş, en iyide dolu
                val fill = if (gap == null) 0f else (1f - gap.coerceIn(0, 15) / 15f)
                Box(Modifier.fillMaxWidth().height(10.dp).background(K.stat, RoundedCornerShape(5.dp))) {
                    Box(Modifier.fillMaxWidth(fill.coerceAtLeast(0.02f)).height(10.dp).background(color, RoundedCornerShape(5.dp)))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val ago = if (state.indoorBestAt == 0L) "" else ((now - state.indoorBestAt) / 1000).let { if (it < 60) "$it sn önce" else "${it / 60} dk önce" }
            KBox("En iyi", best?.let { "$it dBm" } ?: "—", K.green, Modifier.weight(1f).heightIn(min = 66.dp))
            KBox("Ne zaman", ago.ifEmpty { "—" }, K.muted, Modifier.weight(1f).heightIn(min = 66.dp), size = 14.sp, mono = false)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            KBox("Kalite (SINR)", serving?.sinr?.let { "$it dB" } ?: "—", K.blue, Modifier.weight(1f).heightIn(min = 66.dp))
            KBox("Bant", serving?.band?.name ?: serving?.tech ?: "—", K.blue, Modifier.weight(1f).heightIn(min = 66.dp))
        }
        SignalChart(state.history, Modifier.fillMaxWidth().padding(top = 10.dp), chartHeight = 70.dp)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Sıfırla", K.muted, Modifier.weight(1f), onReset)
            BigButton(if (state.beep) "Ses açık" else "Ses", if (state.beep) K.green else K.muted, Modifier.weight(1f), onBeep)
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "Telefonu odada yavaşça gezdir, her noktada 3–4 saniye bekle (ölçüm 2 saniyede bir yenilenir). " +
                "Pencere kenarları ve üst katlar genelde daha iyidir. Başka odaya geçince Sıfırla'ya bas.",
            color = K.muted, fontSize = 12.sp
        )
    }
}

@Composable
private fun BigButton(text: String, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .background(color.copy(alpha = .1f), RoundedCornerShape(14.dp))
            .border(1.dp, color.copy(alpha = .35f), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text.uppercase(tr), color = color, fontSize = 12.sp, fontWeight = FontWeight.Black, letterSpacing = 1.5.sp)
    }
}

/** Bağlantı günlüğü: kopmalar, 4G → 3G düşüşleri, kule değişimleri. En yenisi üstte. */
@Composable
fun EventLogDialog(events: List<ConnEvent>, onDismiss: () -> Unit, onClear: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    val day = SimpleDateFormat("d MMM", tr)
    val time = SimpleDateFormat("HH:mm:ss", tr)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = K.card,
        title = { Text("Bağlantı günlüğü", fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic, color = K.text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (events.isEmpty()) {
                    Text(
                        "Henüz olay yok. Sinyal kopunca, 4G'den 3G'ye düşünce, kule değişince ya da sinyal -110 dBm'in altına inince " +
                            "burada saatiyle yazar. Uygulama açıkken ya da kayıt/ses açıkken izlenir.",
                        color = K.muted, fontSize = 12.sp
                    )
                } else {
                    val lost = events.count { it.kind == ConnEvent.Kind.LOST }
                    val down = events.count { it.kind == ConnEvent.Kind.TECH && it.text.contains("düştü") }
                    Text("${events.size} olay · $lost kopma · $down teknoloji düşüşü", color = K.muted, fontSize = 12.sp)
                    LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(events.asReversed()) { e ->
                            val c = when (e.kind) {
                                ConnEvent.Kind.LOST -> K.red
                                ConnEvent.Kind.WEAK -> K.orange
                                ConnEvent.Kind.TECH -> if (e.text.contains("düştü")) K.orange else K.green
                                ConnEvent.Kind.BACK -> K.green
                                ConnEvent.Kind.HANDOVER -> K.blue
                            }
                            Row(verticalAlignment = Alignment.Top) {
                                Box(Modifier.padding(top = 5.dp).size(8.dp).background(c, CircleShape))
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(e.text, color = K.text, fontSize = 13.sp)
                                    Text(
                                        "${day.format(Date(e.timeMs))} ${time.format(Date(e.timeMs))}" +
                                            (if (e.lat != null) " · konumlu" else ""),
                                        color = K.muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("KAPAT", color = K.orange, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
            }
        },
        dismissButton = {
            if (events.isNotEmpty()) TextButton(onClick = { if (confirm) { onClear(); confirm = false } else confirm = true }) {
                Text(if (confirm) "EMİN MİSİN?" else "TEMİZLE", color = K.red, fontWeight = FontWeight.Black, letterSpacing = 1.sp)
            }
        },
    )
}

/** Diğer SIM'in sinyali, veri SIM'iyle karşılaştırmalı. */
@Composable
fun SimRow(sim: SimSignal, mainDbm: Int?, modifier: Modifier = Modifier) {
    KCard(modifier.fillMaxWidth(), padding = 10.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                KLabel("${sim.name} · diğer SIM", color = K.blue)
                Text(
                    listOfNotNull(sim.tech, sim.band).joinToString(" · ").ifEmpty { "Sinyal yok ya da telefon vermiyor" },
                    color = K.muted, fontSize = 12.sp
                )
            }
            val d = sim.dbm
            if (d != null) {
                Column(horizontalAlignment = Alignment.End) {
                    Text("$d dBm", color = K.text, fontSize = 16.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace)
                    if (mainDbm != null) {
                        val diff = d - mainDbm
                        Text(
                            when {
                                diff >= 3 -> "$diff dB daha iyi"
                                diff <= -3 -> "${-diff} dB daha zayıf"
                                else -> "aynı sayılır"
                            },
                            color = if (diff >= 3) K.green else if (diff <= -3) K.orange else K.muted, fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }
}

/** Derece → "KD" gibi kısa yön adı. */
fun shortDir(deg: Float): String {
    val names = listOf("K", "KD", "D", "GD", "G", "GB", "B", "KB")
    return names[((deg / 45f).roundToInt()) % 8]
}
