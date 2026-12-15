package com.kiriko.obd.ui

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiriko.obd.Dtc
import com.kiriko.obd.J1939
import com.kiriko.obd.MainActivity
import com.kiriko.obd.ObdEngine
import com.kiriko.obd.ObdState
import com.kiriko.obd.Pids
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

private val TR = Locale.forLanguageTag("tr")
private fun f(v: Double?, d: Int = 0, dash: String = "—") = v?.let { String.format(TR, "%.${d}f", it) } ?: dash

// ---------------------------------------------------------------- Gösterge

@Composable
private fun Gauge(title: String, value: Double?, max: Double, unit: String, redFrom: Double?, modifier: Modifier, display: String = f(value)) {
    KCard(modifier, padding = 8.dp) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.15f), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().padding(6.dp)) {
                val stroke = size.minDimension * .075f
                val d = size.minDimension - stroke
                val topLeft = Offset((size.width - d) / 2, (size.height - d) / 2 + d * .06f)
                val arc = Size(d, d)
                drawArc(K.stat, 135f, 270f, false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Round))
                redFrom?.let { r ->
                    val a = (r / max * 270).toFloat()
                    drawArc(K.red.copy(alpha = .35f), 135f + a, 270f - a, false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Butt))
                }
                val v = ((value ?: 0.0) / max).coerceIn(0.0, 1.0)
                val color = if (redFrom != null && (value ?: 0.0) >= redFrom) K.red else K.orange
                if (v > 0) drawArc(color, 135f, (v * 270).toFloat(), false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Round))
                // ince çentikler
                val c = Offset(topLeft.x + d / 2, topLeft.y + d / 2)
                for (i in 0..10) {
                    val ang = Math.toRadians(135.0 + i * 27.0)
                    val r1 = d / 2 - stroke * 1.2f; val r2 = r1 - stroke * (if (i % 5 == 0) .9f else .5f)
                    drawLine(K.muted.copy(alpha = .6f), Offset(c.x + r1 * cos(ang).toFloat(), c.y + r1 * sin(ang).toFloat()),
                        Offset(c.x + r2 * cos(ang).toFloat(), c.y + r2 * sin(ang).toFloat()), strokeWidth = 2f)
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(display, color = K.text, fontSize = 26.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace)
                Text(unit, color = K.muted, fontSize = 11.sp)
            }
            KLabel(title, modifier = Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun Tile(title: String, value: String, unit: String, color: Color = K.text, modifier: Modifier) =
    KCard(modifier, padding = 10.dp) {
        KLabel(title)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, color = color, fontSize = 22.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace, maxLines = 1)
            Spacer(Modifier.width(4.dp))
            Text(unit, color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(bottom = 3.dp))
        }
    }

private fun coolantColor(c: Double?) = when {
    c == null -> K.text; c >= 105 -> K.red; c < 60 -> K.blue; else -> K.green
}

/** 12 V ve 24 V (kamyon, iş makinesi) sistemler için akü rengi. */
private fun voltColor(v: Double?): Color {
    if (v == null) return K.text
    val x = if (v > 18) v / 2 else v
    return when { x < 11.8 || x > 15.0 -> K.red; x < 12.4 -> K.yellow; else -> K.green }
}

@Composable
fun DashScreen(s: ObdState, act: MainActivity) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val base: List<@Composable (Modifier) -> Unit> = listOf(
        { m -> Tile("Soğutma suyu", f(s.v(Pids.COOLANT)), "°C", coolantColor(s.v(Pids.COOLANT)), m) },
        { m -> Tile("Akü", f(s.voltage ?: s.v(Pids.MODULE_V), 1), "V", voltColor(s.voltage ?: s.v(Pids.MODULE_V)), m) },
        { m -> Tile("Gaz", f(s.v(Pids.THROTTLE)), "%", K.text, m) },
        { m -> Tile("Motor yükü", f(s.v(Pids.LOAD)), "%", K.text, m) },
        { m -> s.per100?.let { Tile("Anlık tüketim", f(it, 1), "L/100", K.blue, m) } ?: Tile("Anlık tüketim", f(s.fuelRate, 1), "L/sa", K.blue, m) },
        { m -> Tile("Emme havası", f(s.v(Pids.INTAKE)), "°C", K.text, m) },
        { m -> Tile("Yakıt seviyesi", f(s.v(Pids.FUEL_LEVEL)), "%", K.text, m) },
        { m -> if (s.v(Pids.OIL) != null) Tile("Yağ sıcaklığı", f(s.v(Pids.OIL)), "°C", coolantColor(s.v(Pids.OIL)), m) else Tile("Manifold", f(s.v(Pids.MAP)), "kPa", K.text, m) },
    )
    val tiles: List<@Composable (Modifier) -> Unit> = if (!s.heavy) base else listOf(
            base[0], base[1], base[2], base[3],
            { m -> Tile("Yakıt tüketimi", f(s.fuelRate, 1), "L/sa", K.blue, m) },
            { m -> Tile("Yağ basıncı", f(s.jValues[J1939.OIL_P]), "kPa", s.jValues[J1939.OIL_P]?.let { if (it < 100) K.red else K.green } ?: K.text, m) },
            { m -> Tile("Turbo basıncı", f(s.jValues[J1939.BOOST]), "kPa", K.text, m) },
            { m -> Tile("Motor saati", f(s.jValues[J1939.HOURS], 0), "sa", K.text, m) },
            base[6],
            { m -> Tile("AdBlue", f(s.jValues["def"]), "%", K.text, m) },
        )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (s.mil == true) KCard(tint = K.red) {
            Text("⚠ Motor arıza lambası (MIL) yanıyor — ${s.dtcCount ?: 0} kayıtlı kod. Arızalar sekmesine bak.", color = K.text, fontSize = 13.sp)
        }
        s.note?.let { KCard(tint = K.blue) { Text(it, color = K.text, fontSize = 13.sp) } }
        val gauges: @Composable (Modifier, Modifier) -> Unit = { a, b ->
            if (s.heavy) Gauge("Devir", s.v(Pids.RPM), 3000.0, "rpm", 2300.0, a)
            else Gauge("Devir", s.v(Pids.RPM), if (s.profile == com.kiriko.obd.Profile.MOTO) 14000.0 else 8000.0, "rpm",
                if (s.profile == com.kiriko.obd.Profile.MOTO) 11500.0 else 6500.0, a)
            Gauge("Hız", s.v(Pids.SPEED), if (s.heavy) 140.0 else 220.0, "km/sa", null, b)
        }
        val cols = if (landscape) 4 else 2
        if (landscape) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                gauges(Modifier.weight(1f), Modifier.weight(1f))
                Column(Modifier.weight(2f), verticalArrangement = Arrangement.spacedBy(10.dp)) { TileGrid(tiles, cols / 2 + 1) }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { gauges(Modifier.weight(1f), Modifier.weight(1f)) }
            TileGrid(tiles, cols)
        }
        TripCard(s)
        LogCard(s, act)
    }
}

@Composable
private fun TileGrid(tiles: List<@Composable (Modifier) -> Unit>, cols: Int) {
    tiles.chunked(cols).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            row.forEach { it(Modifier.weight(1f)) }
            repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun TripCard(s: ObdState) {
    KCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            KLabel("Yolculuk", modifier = Modifier.weight(1f))
            SmallButton("Sıfırla", K.muted) { ObdEngine.resetTrip() }
        }
        Spacer(Modifier.height(8.dp))
        val avg = if (s.tripKm > 0.5) s.tripLiters / s.tripKm * 100 else null
        val mins = (s.tripSeconds / 60).toInt()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Mini("Mesafe", f(s.tripKm, 1) + " km", Modifier.weight(1f))
            Mini("Yakıt", f(s.tripLiters, 2) + " L", Modifier.weight(1f))
            Mini("Ortalama", f(avg, 1) + " L/100", Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Mini("Motor süresi", if (mins < 60) "$mins dk" else "${mins / 60} sa ${mins % 60} dk", Modifier.weight(1f))
            Mini("Maks. hız", f(s.maxSpeed) + " km/sa", Modifier.weight(1f))
            Mini("Maks. devir", f(s.maxRpm), Modifier.weight(1f))
        }
        if (s.fuelRate == null) Text("Tüketim için araç MAF (10) ya da yakıt debisi (5E) vermiyor.", color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        else if (s.v(Pids.FUEL_RATE) == null) Text("Tüketim MAF'tan hesaplanıyor; yaklaşık değerdir.", color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun Mini(title: String, value: String, modifier: Modifier) = Column(modifier) {
    KLabel(title)
    Text(value, color = K.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
}

@Composable
private fun LogCard(s: ObdState, act: MainActivity) {
    KCard(tint = if (s.logging) K.red else null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                KLabel("Kayıt (CSV)")
                Text(
                    if (s.logging) "Kaydediliyor · ${s.logRows} satır" else s.logFile?.let { "Son kayıt: ${it.name}" } ?: "Saniyede bir satır kaydeder",
                    color = if (s.logging) K.red else K.muted, fontSize = 12.sp,
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
            if (!s.logging && s.logFile != null) { SmallButton("Paylaş", K.blue) { act.share(s.logFile) }; Spacer(Modifier.width(8.dp)) }
            if (s.logging) SmallButton("Durdur", K.red) { ObdEngine.stopLog() } else SmallButton("Başlat", K.orange) { ObdEngine.startLog() }
        }
    }
}

// ---------------------------------------------------------------- Canlı veri

@Composable
fun LiveScreen(s: ObdState) {
    val known = s.supported.mapNotNull { Pids.BY_ID[it] }
    val unknown = s.supported.filter { !Pids.BY_ID.containsKey(it) && it != 0x01 && it != 0x03 && it != 0x13 && it != 0x1C && it != 0x1D && it != 0x1E && it != 0x41 && it != 0x51 }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                KLabel("${known.size} sensör", modifier = Modifier.weight(1f))
                KLabel("${f(s.hz, 1)} sorgu turu/sn", color = K.blue)
            }
        }
        items(known, key = { it.id }) { p ->
            val v = s.values[p.id]
            val silent = p.id in s.silent
            KCard(padding = 10.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, color = if (silent) K.muted else K.text, fontSize = 14.sp)
                        Text(String.format(Locale.ROOT, "PID %02X", p.id), color = K.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }
                    Text(
                        when { silent -> "yanıt yok"; v == null -> "…"; else -> Pids.format(p, v) },
                        color = if (silent) K.muted else K.orange, fontSize = if (silent) 12.sp else 20.sp,
                        fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace,
                    )
                    if (!silent && v != null) Text(" " + p.unit, color = K.muted, fontSize = 12.sp)
                }
                if (v != null && !silent) {
                    val frac = ((v - p.min) / (p.max - p.min)).coerceIn(0.0, 1.0).toFloat()
                    Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(3.dp).background(K.stat, RoundedCornerShape(2.dp))) {
                        Box(Modifier.fillMaxWidth(frac).height(3.dp).background(K.orange, RoundedCornerShape(2.dp)))
                    }
                }
            }
        }
        if (unknown.isNotEmpty()) item {
            Text("Desteklenen ama bu uygulamanın çözmediği PID'ler: " + unknown.joinToString(" ") { String.format(Locale.ROOT, "%02X", it) },
                color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(vertical = 10.dp))
        }
    }
}

// ---------------------------------------------------------------- Arızalar

@Composable
fun DtcScreen(s: ObdState) {
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        KCard(tint = if (s.mil == true) K.red else K.green) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    KLabel("Arıza lambası (MIL)")
                    Text(when (s.mil) { true -> "YANIYOR"; false -> "Sönük"; null -> "—" },
                        color = if (s.mil == true) K.red else K.green, fontSize = 22.sp, fontWeight = FontWeight.Black)
                    s.scanAt?.let { Text("Son tarama " + SimpleDateFormat("HH:mm:ss", TR).format(Date(it)), color = K.muted, fontSize = 11.sp) }
                }
                if (s.scanning) CircularProgressIndicator(color = K.orange, strokeWidth = 2.dp)
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("Tekrar tara", K.orange, !s.scanning) { ObdEngine.requestScan() }
                SmallButton("Kodları sil", K.red, !s.scanning) { confirm = true }
            }
            s.clearResult?.let { Text(it, color = K.text, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp)) }
        }
        CodeList("Kayıtlı arızalar", s.stored, K.red, "Motor beyninde kayıtlı kod yok.")
        CodeList("Bekleyen arızalar", s.pending, K.yellow, "Bekleyen (onaylanmamış) kod yok.")
        CodeList("Kalıcı arızalar", s.permanent, K.orange, "Kalıcı kod yok.",
            "Kalıcı kodlar silinemez; arıza giderilip sistem kendini test edince kaybolur.")
        FreezeCard(s)
        Mode06Card(s)
        Text("Not: Burada motor/emisyon (OBD-II) kodları okunur. ABS, hava yastığı, şanzıman gibi diğer beyinlerin kodları Modüller sekmesindedir.",
            color = K.muted, fontSize = 11.sp)
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false }, containerColor = K.card,
        title = { Text("Arıza kodları silinsin mi?", color = K.text) },
        text = {
            Text("Kayıtlı ve bekleyen kodlar, donmuş kare verisi ve hazırlık testleri (readiness) sıfırlanır. " +
                "Muayeneden hemen önce silmek testlerin \"tamamlanmadı\" görünmesine yol açar. Motor kapalı, kontak açık olmalı.", color = K.muted)
        },
        confirmButton = { TextButton({ confirm = false; ObdEngine.requestClear() }) { Text("Sil", color = K.red) } },
        dismissButton = { TextButton({ confirm = false }) { Text("Vazgeç", color = K.text) } },
    )
}

@Composable
private fun FreezeCard(s: ObdState) {
    val ff = s.freeze
    KCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                KLabel("Dondurulmuş kare (freeze frame)")
                Text(when { ff == null -> "Arıza anındaki motor değerleri"; ff.dtc == null -> "Kayıtlı kare yok"; else -> "${ff.dtc} oluştuğu an" },
                    color = K.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            SmallButton(if (ff == null) "Oku" else "Yenile", K.blue, s.jobBusy == null) { ObdEngine.readFreeze() }
        }
        if (s.jobBusy?.startsWith("Dondurulmuş") == true) Text(s.jobBusy, color = K.blue, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        ff?.dtc?.let { Text(Dtc.describe(it), color = K.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)) }
        ff?.values?.toSortedMap()?.forEach { (pid, v) ->
            val p = Pids.BY_ID[pid] ?: return@forEach
            Row(Modifier.padding(vertical = 3.dp)) {
                Text(p.name, color = K.muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text(Pids.format(p, v) + " " + p.unit, color = K.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
            }
        }
        Text("Motor beyni bir arıza kaydettiğinde o anki devir, hız, sıcaklık, yük gibi değerleri saklar; arızanın hangi koşulda çıktığını gösterir.",
            color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun Mode06Card(s: ObdState) {
    val tests = s.tests06
    KCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                KLabel("Test sonuçları (Mod 06)")
                Text(tests?.let { "${it.count { t -> t.pass }} geçti · ${it.count { t -> !t.pass }} kaldı" } ?: "Katalizör, O₂ sensörü, tekleme, EVAP testleri",
                    color = if (tests?.any { !it.pass } == true) K.yellow else K.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            SmallButton(if (tests == null) "Oku" else "Yenile", K.blue, s.jobBusy == null) { ObdEngine.readMode06() }
        }
        if (s.jobBusy?.contains("Mod 06") == true) Text(s.jobBusy, color = K.blue, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        s.tests06Note?.let { Text(it, color = K.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
        tests.orEmpty().groupBy { it.mid }.forEach { (_, list) ->
            Text(list.first().name, color = K.orange, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
            list.forEach { t ->
                Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(com.kiriko.obd.Mode06.tidName(t.mid, t.tid), color = K.text, fontSize = 12.sp)
                        Text("${t.scaled}  (sınır ${t.scaledMin} – ${t.scaledMax})", color = K.muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                    Text(if (t.pass) "GEÇTİ" else "KALDI", color = if (t.pass) K.green else K.red, fontWeight = FontWeight.Black, fontSize = 12.sp)
                }
            }
        }
        Text("Kod oluşmadan önce bozulmaya başlayan parçayı gösterir: sınıra yakın değerler yakında arıza çıkabileceğini işaret eder.",
            color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun CodeList(title: String, codes: List<String>?, color: Color, empty: String, note: String? = null) {
    KCard {
        Row { KLabel(title, modifier = Modifier.weight(1f)); KLabel(codes?.size?.toString() ?: "?", color = color) }
        Spacer(Modifier.height(6.dp))
        when {
            codes == null -> Text("Okunamadı.", color = K.muted, fontSize = 13.sp)
            codes.isEmpty() -> Text(empty, color = K.green, fontSize = 13.sp)
            else -> codes.forEach { c ->
                Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(c, color = color, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace, fontSize = 18.sp,
                        modifier = Modifier.width(80.dp))
                    Column {
                        Text(Dtc.describe(c), color = K.text, fontSize = 13.sp)
                        Text(Dtc.system(c), color = K.muted, fontSize = 10.sp)
                    }
                }
            }
        }
        note?.let { Text(it, color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp)) }
    }
}

// ---------------------------------------------------------------- Araç

@Composable
fun VehicleScreen(s: ObdState, act: MainActivity) {
    var logs by remember { mutableStateOf(ObdEngine.logDir().listFiles()?.sortedByDescending { it.name } ?: emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    var play by remember { mutableStateOf<File?>(null) }
    play?.let { PlaybackDialog(it) { play = null } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        KCard {
            KLabel("Araç")
            Spacer(Modifier.height(6.dp))
            Info("Araç tipi", s.profile.title)
            Info("Protokol", s.protocol)
            if (s.heavy) {
                Info("Motor saati", s.jValues[J1939.HOURS]?.let { f(it, 1) + " sa" } ?: "—")
                Info("Toplam mesafe", s.jValues["distance"]?.let { f(it, 0) + " km" } ?: "—")
                Info("Toplam yakıt", s.jValues["totalFuel"]?.let { f(it, 0) + " L" } ?: "—")
                Info("Yanıt veren beyinler", s.jSources.sorted().joinToString(", ") { J1939.sourceName(it) }.ifEmpty { "—" })
            } else {
                Info("Şasi no (VIN)", s.vin ?: "araç vermiyor")
                Info("Motor tipi", if (s.diesel) "Dizel (sıkıştırma ateşlemeli)" else "Benzinli (buji ateşlemeli)")
                Info("Desteklenen PID", "${s.supported.size}")
                Info("Kontrol modülü", if (s.modules.isEmpty()) "Modüller sekmesinden tara" else "${s.modules.size} modül")
                s.info.ecuName?.let { Info("Motor beyni", it) }
                if (s.info.calIds.isNotEmpty()) Info("Yazılım (CAL ID)", s.info.calIds.joinToString("\n"))
                if (s.info.cvns.isNotEmpty()) Info("Doğrulama (CVN)", s.info.cvns.joinToString(" "))
            }
            if (s.heavy) {
                s.vin?.let { Info("Şasi no (VIN)", it) }
                s.info.component?.let { Info("Motor bileşeni", it) }
                s.info.software?.let { Info("Yazılım", it) }
            }
        }
        KCard(tint = K.blue) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    KLabel("Teşhis raporu")
                    Text("VIN, arızalar, modüller, testler — PDF", color = K.text, fontSize = 14.sp)
                }
                SmallButton("PDF oluştur", K.blue) { act.shareReport(s) }
            }
            Text("Araç alım-satımında ya da servise giderken paylaşmak için. Modül ve test bilgileri raporda görünsün istiyorsan önce Modüller'de tara, Arızalar'da dondurulmuş kare ve Mod 06'yı oku.",
                color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        }
        KCard {
            KLabel("Adaptör")
            Spacer(Modifier.height(6.dp))
            Info("Bağlantı", s.adapter)
            Info("Sürüm", s.elm)
            Info("Akü (ATRV)", s.voltage?.let { f(it, 1) + " V" } ?: "—")
            Info("Hız", f(s.hz, 1) + " tur/sn")
        }
        if (!s.heavy) KCard {
            KLabel("Hazırlık testleri (readiness)")
            Spacer(Modifier.height(6.dp))
            if (s.monitors.isEmpty()) Text("Araç bildirmiyor.", color = K.muted, fontSize = 13.sp)
            s.monitors.forEach { m ->
                Row(Modifier.padding(vertical = 3.dp)) {
                    Text(m.name, color = K.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text(if (m.complete) "TAMAM" else "TAMAMLANMADI", color = if (m.complete) K.green else K.yellow, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        KCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                KLabel("Kayıtlar", modifier = Modifier.weight(1f))
                SmallButton("Yenile", K.muted) { logs = ObdEngine.logDir().listFiles()?.sortedByDescending { it.name } ?: emptyList(); refresh++ }
            }
            if (logs.isEmpty()) Text("Henüz kayıt yok. Gösterge sekmesinden başlat.", color = K.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            logs.take(20).forEach { file -> LogRow(file, act, onPlay = { play = file }) { logs = logs - file } }
        }
    }
}

@Composable
private fun LogRow(file: File, act: MainActivity, onPlay: () -> Unit, onDelete: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable { onPlay() }) {
            Text(file.name, color = K.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
            Text("${file.length() / 1024} KB", color = K.muted, fontSize = 11.sp)
        }
        SmallButton("Oynat", K.orange) { onPlay() }
        Spacer(Modifier.width(6.dp))
        SmallButton("Paylaş", K.blue) { act.share(file) }
        Spacer(Modifier.width(6.dp))
        SmallButton("Sil", K.red) { if (file.delete()) onDelete() }
    }
}

@Composable
private fun Info(label: String, value: String) = Row(Modifier.padding(vertical = 3.dp)) {
    Text(label, color = K.muted, fontSize = 13.sp, modifier = Modifier.width(130.dp))
    Text(value, color = K.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
}

// ---------------------------------------------------------------- Canlı veri: liste / grafik

@Composable
fun LiveTab(s: ObdState) {
    var graph by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("Liste", !graph, Modifier.weight(1f)) { graph = false }
            Chip("Grafik", graph, Modifier.weight(1f)) { graph = true }
        }
        Box(Modifier.weight(1f)) {
            when {
                graph -> LiveGraph(s)
                s.heavy -> J1939LiveScreen(s)
                else -> LiveScreen(s)
            }
        }
    }
}
