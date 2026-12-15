package com.sinyalpusula.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import com.sinyalpusula.app.data.OpenCelliDUpload
import com.sinyalpusula.app.data.Operators
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.History
import com.sinyalpusula.app.data.EventLog
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import android.content.res.Configuration
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.DisposableEffect
import com.sinyalpusula.app.data.AlertSettings
import androidx.core.content.FileProvider
import android.content.Intent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sinyalpusula.app.MainViewModel
import com.sinyalpusula.app.UiState
import com.sinyalpusula.app.model.CellRecord
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun MainScreen(viewModel: MainViewModel) {
    val state by viewModel.uiState.collectAsState()
    var showKeyDialog by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    val events by EventLog.events.collectAsState()
    val serving = state.cells.firstOrNull { it.isServing }

    if (showLog) EventLogDialog(events, onDismiss = { showLog = false }, onClear = { EventLog.clear() })
    if (state.indoor) {
        // Ev içinde ekran açık kalsın
        val v = LocalView.current
        DisposableEffect(Unit) { v.keepScreenOn = true; onDispose { v.keepScreenOn = false } }
        IndoorScreen(state, onClose = { viewModel.setIndoor(false) }, onReset = { viewModel.resetIndoorBest() },
            onBeep = { viewModel.setBeep(!state.beep) })
        return
    }

    // Kayıt sürerken ekran kendiliğinden kapanmasın
    val view = LocalView.current
    DisposableEffect(state.recording) {
        view.keepScreenOn = state.recording
        onDispose { view.keepScreenOn = false }
    }

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val onKey = { showKeyDialog = true }
    val camera = remember { MapCamera() }
    val map = @Composable { modifier: Modifier ->
        Box(modifier) {
            TowerMap(
                towers = state.towers,
                myLat = state.myLat,
                myLon = state.myLon,
                servingTower = state.servingTower,
                taMeters = serving?.taMeters,
                coverage = state.coverage,
                estimate = state.estimate,
                bestSpot = state.bestSpot,
                antennaAzimuth = state.antennaAzimuth,
                camera = camera,
                modifier = Modifier.fillMaxSize().border(1.dp, K.border, RoundedCornerShape(16.dp))
            )
            RecordButton(state, Modifier.align(Alignment.TopStart).padding(10.dp)) {
                viewModel.setRecording(!state.recording)
            }
            Column(
                Modifier.align(Alignment.TopEnd).padding(10.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val myOp = Operators.name(serving?.mcc?.toIntOrNull(), serving?.mnc?.toIntOrNull()) ?: "Operatörüm"
                MapPill(if (state.allOperators) "Tüm operatörler" else myOp, if (state.allOperators) K.orange else K.blue) {
                    viewModel.setAllOperators(!state.allOperators)
                }
                MapPill(if (state.beep) "Ses açık" else "Ses", if (state.beep) K.green else K.muted, dotOn = state.beep) {
                    viewModel.setBeep(!state.beep)
                }
            }
            if (state.allOperators) OperatorLegend(serving?.mnc?.toIntOrNull(), Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp))
            if (!state.online) {
                Text(
                    "İNTERNET YOK · KAYITLI HARİTA",
                    color = K.orange, fontSize = 9.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp,
                    modifier = Modifier.align(Alignment.TopStart).padding(start = 12.dp, top = 52.dp)
                        .background(K.card.copy(alpha = .92f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 3.dp)
                )
            }
        }
    }

    // Android 15+ uygulamayı kenardan kenara çizer: durum ve gezinme çubuğu için boşluk bırak
    val screen = Modifier
        .fillMaxSize()
        .background(K.bg)
        .safeDrawingPadding()
        .padding(horizontal = 16.dp, vertical = if (landscape) 8.dp else 12.dp)

    if (landscape) {
        // Yatay: solda bilgiler ve hücre listesi, sağda ekran boyu harita
        Row(screen, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Header(state, serving, compact = true, onSettings = onKey, onIndoor = { viewModel.setIndoor(true) }, onLog = { showLog = true }, events = events.size)
                Notices(state, onKey)
                SignalCard(state, serving)
                CellList(state, Modifier.weight(1f).padding(top = 10.dp))
            }
            Column(Modifier.weight(1.2f).fillMaxHeight()) {
                map(Modifier.fillMaxWidth().weight(1f))
                SignalChart(state.history, Modifier.fillMaxWidth().padding(top = 10.dp), chartHeight = 56.dp)
            }
        }
    } else {
        Column(screen) {
            Header(state, serving, compact = false, onSettings = onKey, onIndoor = { viewModel.setIndoor(true) }, onLog = { showLog = true }, events = events.size)
            Notices(state, onKey)
            SignalCard(state, serving)
            SignalChart(state.history, Modifier.fillMaxWidth().padding(top = 10.dp), chartHeight = 60.dp)
            map(Modifier.fillMaxWidth().weight(1.15f).padding(vertical = 10.dp))
            CellList(state, Modifier.weight(0.85f))
        }
    }

    if (showKeyDialog) {
        SettingsDialog(
            state = state,
            onDismiss = { showKeyDialog = false },
            onSaveKey = { key -> viewModel.setApiKey(key) },
            onExport = { gpx -> viewModel.exportCoverage(gpx) },
            onClear = { viewModel.clearCoverage() },
            onUpload = { viewModel.uploadCoverage() },
            onClearTowers = { viewModel.clearSavedTowers() },
            alerts = viewModel.alertSettings(),
            onAlerts = { viewModel.saveAlertSettings(it) },
        )
    }
}

/** Haritanın sağ üstündeki küçük aç/kapa düğmeleri. */
@Composable
private fun MapPill(text: String, color: Color, dotOn: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier
            .background(K.card.copy(alpha = .92f), RoundedCornerShape(50))
            .border(1.dp, color.copy(alpha = .5f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (dotOn) { Box(Modifier.size(7.dp).background(color, CircleShape)); Spacer(Modifier.width(6.dp)) }
        Text(text.uppercase(java.util.Locale.forLanguageTag("tr")), color = color,
            fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp)
    }
}

/** Tüm operatörler gösterilirken renklerin anlamı. */
@Composable
private fun OperatorLegend(myMnc: Int?, modifier: Modifier) {
    Row(
        modifier.background(K.card.copy(alpha = .92f), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        listOf(1, 2, 3).forEach { mnc ->
            val c = if (mnc == myMnc) K.blue else Color(Operators.color(mnc))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(c, CircleShape))
                Spacer(Modifier.width(4.dp))
                Text(Operators.name(286, mnc).orEmpty(), color = K.text, fontSize = 10.sp)
            }
        }
    }
}

/** Haritanın sol üstündeki kayıt düğmesi. */
@Composable
private fun RecordButton(state: UiState, modifier: Modifier, onToggle: () -> Unit) {
    val gpsOk = state.gpsAccuracyM?.let { it <= 25f } == true
    val (text, color) = when {
        !state.recording -> "Kayıt başlat" to K.muted
        !gpsOk -> "GPS bekleniyor" to K.orange
        else -> "Kayıt · ${state.coverage.size}" to K.red
    }
    Row(
        modifier
            .background(K.card.copy(alpha = .92f), RoundedCornerShape(50))
            .border(1.dp, if (state.recording) color.copy(alpha = .6f) else K.border, RoundedCornerShape(50))
            .clickable(onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(10.dp).background(if (state.recording) K.red else K.muted, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(text.uppercase(java.util.Locale.forLanguageTag("tr")), color = if (state.recording) K.text else K.muted,
            fontSize = 11.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp)
    }
}

@Composable
private fun Notices(state: UiState, onKey: () -> Unit) {
    if (!state.hasPermission) {
        Notice("Konum ve telefon durumu izni gerekli. Hücre bilgisi için izin ver.", K.red)
    }
    if (!state.hasApiKey) {
        Notice("Kuleyi haritada görmek için OpenCelliD anahtarı ekle (dokun).", K.orange, onKey)
    }
}

@Composable
private fun CellList(state: UiState, modifier: Modifier) {
    val cells = state.cells
    val mainDbm = cells.firstOrNull { it.isServing && it.dbm != 0 }?.dbm
    Column(modifier.fillMaxWidth()) {
        KLabel("Hücreler (${cells.size})", modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(state.otherSims) { sim -> SimRow(sim, mainDbm) }
            // Bağlı hücre her zaman en üstte
            items(cells.sortedByDescending { it.isServing }) { cell ->
                CellRow(cell, if (cell.isServing) antennaNote(cell, state) else null)
            }
        }
    }
}

/** Bağlı hücre için kule (eNB), anten numarası ve ölçümlerden bulunan anten yönü. */
private fun antennaNote(cell: CellRecord, state: UiState): String? {
    if (cell.tech != "LTE" || cell.cid == null) return null
    val enb = cell.cid / 256
    val ant = cell.cid % 256
    val dir = state.antennaAzimuth?.let { "anten yönü ≈ ${it.roundToInt()}° ${compassName(it)}" }
        ?: if (state.servingTower == null) "anten yönü için kule yeri gerekli" else "anten yönü: ölçüm ${state.antennaSamples}/6"
    return "Kule eNB $enb · anten $ant\n$dir"
}

@Composable
private fun Header(
    state: UiState, serving: CellRecord?, compact: Boolean, onSettings: () -> Unit,
    onIndoor: () -> Unit, onLog: () -> Unit, events: Int,
) {
    val (status, color) = when {
        !state.hasPermission -> "İzin gerekli" to K.red
        serving == null -> "Hücre aranıyor" to K.orange
        else -> "${serving.tech} bağlı" + (state.netNote?.let { " · $it" } ?: "") to K.green
    }
    Row(
        Modifier.fillMaxWidth().padding(bottom = if (compact) 6.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "SİNYAL",
            color = K.text,
            fontSize = if (compact) 24.sp else 30.sp,
            fontWeight = FontWeight.Black,
            fontStyle = FontStyle.Italic,
            letterSpacing = (-1).sp,
        )
        Spacer(Modifier.width(12.dp))
        if (compact) Status(status, color)
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onIndoor) {
            Icon(Icons.Filled.Home, contentDescription = "Ev içi modu", tint = K.muted)
        }
        IconButton(onClick = onLog) {
            Icon(Icons.Filled.History, contentDescription = "Bağlantı günlüğü", tint = if (events > 0) K.blue else K.muted)
        }
        IconButton(onClick = onSettings) {
            Icon(Icons.Filled.Settings, contentDescription = "Ayarlar", tint = K.muted)
        }
    }
    if (!compact) Row(Modifier.padding(start = 2.dp, bottom = 12.dp)) { Status(status, color) }
}

@Composable
private fun Status(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(text, color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Notice(text: String, color: Color, onClick: (() -> Unit)? = null) {
    KCard(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        tint = color,
    ) {
        Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SignalCard(state: UiState, serving: CellRecord?) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        KCard(Modifier.size(142.dp), padding = 8.dp) {
            Compass(state.headingDeg, state.bearingDeg, state.gradient?.bearingDeg, Modifier.fillMaxSize(),
                bestSpot = state.bestBearing?.takeIf { (state.bestDistance ?: 0f) > 15f })
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val bars = serving?.bars() ?: 0
            KCard(Modifier.fillMaxWidth().height(66.dp), padding = 10.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        KLabel(serving?.let { s -> s.qualityLabel() + (s.band?.let { " · ${it.name}" } ?: "") } ?: "Sinyal",
                            color = if (serving != null) barsColor(bars) else K.muted)
                        Spacer(Modifier.height(2.dp))
                        KValue(serving?.let { "${it.dbm} dBm" } ?: "—", if (serving != null) barsColor(bars) else K.muted)
                    }
                    SignalBars(bars, big = true)
                }
            }
            val dist = state.distanceMeters
            val ta = serving?.taMeters
            val distTitle = when {
                dist == null && ta != null -> "TA"
                dist != null && state.servingEstimated -> "Tahmini"
                dist != null && state.servingFromSibling -> "Kuleye ≈"
                else -> "Kuleye"
            }
            val est = state.estimate
            val distText = when {
                dist != null -> formatDistance(dist)
                ta != null -> "≈" + formatDistance(ta.toFloat())
                est != null && est.ambiguous -> "2 olası yer, başka yöne yürü"
                est != null -> "±${est.radiusM.toInt()} m, dolaş"
                state.recording -> "Ölçüm ${state.siteSamples}/8"
                state.lookupError != null -> "Kayıtsız, kaydı aç"
                !state.hasApiKey -> "Kaydı aç"
                serving?.isLocatable == false -> "Kimlik eksik"
                else -> "Aranıyor…"
            }
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val measured = dist != null || ta != null
                KBox(distTitle, distText, if (measured) K.orange else K.muted,
                    Modifier.weight(1f).fillMaxHeight().heightIn(min = 66.dp), size = if (measured) 18.sp else 11.sp, mono = measured)
                val g = state.gradient
                when {
                    state.bearingDeg != null -> KBox("Yön", "${state.bearingDeg.roundToInt()}° ${compassName(state.bearingDeg)}", K.blue,
                        Modifier.weight(1f).fillMaxHeight().heightIn(min = 66.dp))
                    g != null -> KBox("İyi sinyal", "${compassName(g.bearingDeg)} +${g.dbPer100m.roundToInt()}", K.blue,
                        Modifier.weight(1f).fillMaxHeight().heightIn(min = 66.dp))
                    else -> KBox("Yön", "Yürü, yönü bulayım", K.muted,
                        Modifier.weight(1f).fillMaxHeight().heightIn(min = 66.dp), size = 11.sp, mono = false)
                }
            }
        }
    }
}

/**
 * Pusula: halka kuzeyi gösterecek şekilde döner, turuncu ok bağlı kuleyi gösterir.
 * Kule konumu yoksa sadece halka çizilir.
 */
@Composable
private fun Compass(heading: Float, bearing: Float?, better: Float?, modifier: Modifier, bestSpot: Float? = null) {
    Canvas(modifier) {
        val c = center
        val r = size.minDimension / 2 - 10.dp.toPx()
        rotate(-heading, c) {
            drawCircle(K.blue.copy(alpha = .3f), r, c, style = Stroke(1.dp.toPx()))
            drawCircle(K.blue.copy(alpha = .15f), r * .6f, c, style = Stroke(1.dp.toPx()))
            for (i in 0 until 36) {
                val a = Math.toRadians(i * 10.0)
                val long = i % 9 == 0
                val inner = r - (if (long) 8.dp else 4.dp).toPx()
                drawLine(
                    if (i == 0) K.orange else K.blue.copy(alpha = if (long) .7f else .3f),
                    Offset(c.x + sin(a).toFloat() * inner, c.y - cos(a).toFloat() * inner),
                    Offset(c.x + sin(a).toFloat() * r, c.y - cos(a).toFloat() * r),
                    strokeWidth = (if (long) 2.dp else 1.dp).toPx()
                )
            }
            // Kuzey işareti
            val n = Path().apply {
                moveTo(c.x, c.y - r - 8.dp.toPx())
                lineTo(c.x - 5.dp.toPx(), c.y - r + 1.dp.toPx())
                lineTo(c.x + 5.dp.toPx(), c.y - r + 1.dp.toPx())
                close()
            }
            drawPath(n, K.orange)
        }
        // Yeşil üçgen (halkanın dışında): kayıtlarda sinyalin en iyi olduğu yer
        if (bestSpot != null) {
            rotate(bestSpot - heading, c) {
                val tri = Path().apply {
                    moveTo(c.x, c.y - r + 12.dp.toPx())
                    lineTo(c.x - 6.dp.toPx(), c.y - r + 1.dp.toPx())
                    lineTo(c.x + 6.dp.toPx(), c.y - r + 1.dp.toPx())
                    close()
                }
                drawPath(tri, K.green)
            }
        }
        // Mavi ince ok: son yürüyüşe göre sinyalin güçlendiği yön
        if (better != null) {
            rotate(better - heading, c) {
                val tip = r * .92f
                drawLine(K.blue, Offset(c.x, c.y), Offset(c.x, c.y - tip + 6.dp.toPx()), 3.dp.toPx())
                val head = Path().apply {
                    moveTo(c.x, c.y - tip)
                    lineTo(c.x - 6.dp.toPx(), c.y - tip + 10.dp.toPx())
                    lineTo(c.x + 6.dp.toPx(), c.y - tip + 10.dp.toPx())
                    close()
                }
                drawPath(head, K.blue)
            }
        }
        if (bearing != null) {
            rotate(bearing - heading, c) {
                val tip = r * .78f
                val arrow = Path().apply {
                    moveTo(c.x, c.y - tip)
                    lineTo(c.x - 11.dp.toPx(), c.y + tip * .35f)
                    lineTo(c.x, c.y + tip * .15f)
                    lineTo(c.x + 11.dp.toPx(), c.y + tip * .35f)
                    close()
                }
                drawPath(arrow, K.orange)
            }
        } else if (better == null) {
            drawCircle(K.muted, 4.dp.toPx(), c)
        }
    }
}

@Composable
private fun CellRow(cell: CellRecord, note: String? = null) {
    val bars = cell.bars()
    KCard(Modifier.fillMaxWidth(), tint = if (cell.isServing) K.green else null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(cell.tech, color = K.text, fontSize = 15.sp, fontWeight = FontWeight.Black)
                    if (cell.isServing) {
                        Spacer(Modifier.width(8.dp))
                        KLabel("Bağlı", color = K.green)
                    }
                    cell.band?.let {
                        Spacer(Modifier.width(8.dp))
                        KLabel(it.label, color = K.blue)
                    }
                }
                Text(
                    buildString {
                        cell.mcc?.let { append("MCC $it  ") }
                        cell.mnc?.let { append("MNC $it  ") }
                        cell.lacTac?.let { append("TAC $it  ") }
                        cell.cid?.let { append("CI $it  ") }
                        cell.pci?.let { append("PCI $it  ") }
                        cell.arfcn?.let { append("ARFCN $it") }
                        if (cell.rsrq != null || cell.sinr != null) {
                            append("\n")
                            cell.rsrq?.let { append("RSRQ $it dB  ") }
                            cell.sinr?.let { append("SINR $it dB") }
                        }
                        when {
                            cell.taMeters != null ->
                                append("\nTA ≈ ${formatDistance(cell.taMeters.toFloat())} (±${cell.taStepMeters} m)")
                            cell.isServing && cell.tech != "WCDMA" -> append("\nTA: telefon şu an vermiyor")
                        }
                        note?.let { append("\n$it") }
                    }.ifBlank { "Kimlik bilgisi yok" },
                    color = K.muted,
                    fontSize = 11.sp,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                KValue("${cell.dbm}", barsColor(bars), 18.sp)
                Spacer(Modifier.height(4.dp))
                SignalBars(bars)
            }
        }
    }
}

@Composable
private fun SignalBars(bars: Int, big: Boolean = false) {
    val on = barsColor(bars)
    val w = if (big) 6.dp else 4.dp
    val step = if (big) 6 else 4
    Row(verticalAlignment = Alignment.Bottom) {
        for (i in 1..4) {
            Box(
                Modifier
                    .padding(start = 2.dp)
                    .size(width = w, height = (4 + i * step).dp)
                    .background(if (i <= bars) on else K.stat, RoundedCornerShape(1.dp))
            )
        }
    }
}

@Composable
private fun SettingsDialog(
    state: UiState,
    onDismiss: () -> Unit,
    onSaveKey: (String) -> Unit,
    onExport: (gpx: Boolean) -> java.io.File?,
    onClear: () -> Unit,
    onUpload: () -> Unit,
    onClearTowers: () -> Unit,
    alerts: AlertSettings,
    onAlerts: (AlertSettings) -> Unit,
) {
    val context = LocalContext.current
    var alert by remember { mutableStateOf(alerts) }
    fun setAlert(a: AlertSettings) { alert = a; onAlerts(a) }
    var key by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmUpload by remember { mutableStateOf(false) }
    var confirmTowers by remember { mutableStateOf(false) }
    val pending = state.coverage.count { it.timeMs > state.uploadedUntil && OpenCelliDUpload.uploadable(it) }
    val count = state.coverage.size

    fun share(gpx: Boolean) {
        val file = onExport(gpx) ?: return
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType(if (gpx) "application/gpx+xml" else "text/csv")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Kapsama kaydını paylaş"))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = K.card,
        title = { Text("Ayarlar", fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic, color = K.text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                KLabel("OpenCelliD anahtarı", color = K.blue)
                Text(
                    if (state.hasApiKey) "Anahtar kayıtlı. Değiştirmek için yenisini yapıştır."
                    else "my.opencellid.org'dan ücretsiz alınır. Kayıtlı kuleleri haritada gösterir.",
                    color = K.muted, fontSize = 12.sp
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text(if (state.hasApiKey) "Yeni anahtar" else "API anahtarı") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = K.orange,
                        unfocusedBorderColor = K.border,
                        focusedLabelColor = K.orange,
                        cursorColor = K.orange,
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(4.dp))
                KLabel("Uyarılar (titreşim + bildirim)", color = K.blue)
                ToggleRow("Sinyal düşünce", alert.onDrop) { setAlert(alert.copy(onDrop = it)) }
                if (alert.onDrop) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(-100, -105, -110, -115).forEach { t ->
                            DialogButton("$t", if (alert.thresholdDbm == t) K.orange else K.muted, Modifier.weight(1f)) {
                                setAlert(alert.copy(thresholdDbm = t))
                            }
                        }
                    }
                }
                ToggleRow("Kule değişince", alert.onHandover) { setAlert(alert.copy(onHandover = it)) }

                Spacer(Modifier.height(4.dp))
                KLabel("Kapsama kaydı", color = K.blue)
                Text(
                    if (count == 0) "Henüz ölçüm yok. Haritadaki KAYIT düğmesiyle başlat ve dolaş."
                    else "$count ölçüm noktası kayıtlı.",
                    color = K.muted, fontSize = 12.sp
                )
                if (count > 0) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DialogButton("CSV paylaş", K.blue, Modifier.weight(1f)) { share(gpx = false) }
                        DialogButton("GPX paylaş", K.blue, Modifier.weight(1f)) { share(gpx = true) }
                    }
                    if (state.hasApiKey) {
                        DialogButton(
                            when {
                                state.uploadBusy -> "Gönderiliyor…"
                                confirmUpload -> "Onayla: $pending ölçümü gönder"
                                else -> "OpenCelliD'ye gönder ($pending)"
                            },
                            if (pending > 0) K.green else K.muted, Modifier.fillMaxWidth()
                        ) {
                            if (state.uploadBusy || pending == 0) return@DialogButton
                            if (confirmUpload) { onUpload(); confirmUpload = false } else confirmUpload = true
                        }
                        if (confirmUpload) Text(
                            "Konumun, zamanı ve bağlı hücrenin sinyali OpenCelliD'ye gider ve orada herkese açık yayınlanır (CC BY-SA).",
                            color = K.orange, fontSize = 11.sp
                        )
                        state.uploadMessage?.let { Text(it, color = K.muted, fontSize = 12.sp) }
                    }
                    DialogButton(if (confirmClear) "Emin misin? Tekrar dokun" else "Kaydı sil", K.red, Modifier.fillMaxWidth()) {
                        if (confirmClear) { onClear(); confirmClear = false } else confirmClear = true
                    }
                }

                Spacer(Modifier.height(4.dp))
                KLabel("Bulunan kuleler", color = K.blue)
                Text(
                    if (state.savedTowers == 0) "Henüz yok. Bir kulenin çevresinde kayıtla dolaşınca yeri bulunur ve burada saklanır."
                    else "${state.savedTowers} kulenin yeri ölçümlerinden bulundu. Haritada turuncu halkayla görünür.",
                    color = K.muted, fontSize = 12.sp
                )
                if (state.savedTowers > 0) {
                    DialogButton(if (confirmTowers) "Emin misin? Tekrar dokun" else "Bulunan kuleleri sil", K.red, Modifier.fillMaxWidth()) {
                        if (confirmTowers) { onClearTowers(); confirmTowers = false } else confirmTowers = true
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (key.isNotBlank()) onSaveKey(key)
                onDismiss()
            }) {
                Text(if (key.isNotBlank()) "KAYDET" else "KAPAT", color = K.orange, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
            }
        },
    )
}

@Composable
private fun ToggleRow(text: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, color = K.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = on,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = K.orange, checkedThumbColor = Color.White,
                uncheckedTrackColor = K.stat, uncheckedBorderColor = K.border, uncheckedThumbColor = K.muted)
        )
    }
}

@Composable
private fun DialogButton(text: String, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .background(color.copy(alpha = .1f), RoundedCornerShape(12.dp))
            .border(1.dp, color.copy(alpha = .3f), RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text.uppercase(java.util.Locale.forLanguageTag("tr")), color = color, fontSize = 10.sp,
            fontWeight = FontWeight.Black, letterSpacing = 1.5.sp)
    }
}

private fun compassName(deg: Float): String =
    listOf("K", "KD", "D", "GD", "G", "GB", "B", "KB")[((deg / 45f).roundToInt()) % 8]

private fun formatDistance(m: Float): String =
    if (m < 1000) "${m.roundToInt()} m" else "${(m / 100).roundToInt() / 10.0} km"
