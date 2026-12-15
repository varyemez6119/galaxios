package com.kiriko.obd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kiriko.obd.AlertConfig
import com.kiriko.obd.Battery
import com.kiriko.obd.ElmBridge
import com.kiriko.obd.FoundItem
import com.kiriko.obd.FoundKind
import com.kiriko.obd.MainActivity
import com.kiriko.obd.MonitorService
import com.kiriko.obd.ObdEngine
import com.kiriko.obd.ObdState
import com.kiriko.obd.PerfState
import com.kiriko.obd.Recipe
import com.kiriko.obd.ServiceFn
import com.kiriko.obd.Services
import com.kiriko.obd.Templates
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale

private val TRS = Locale.forLanguageTag("tr")
private fun n(v: Double?, d: Int = 1) = v?.let { String.format(TRS, "%.${d}f", it) } ?: "—"

@Composable
fun ServiceScreen(s: ObdState, act: MainActivity) {
    var open by remember { mutableStateOf<ServiceFn?>(null) }
    var recipes by remember { mutableStateOf(Services.decode(act.prefs.getString("recipes", null))) }
    var importing by remember { mutableStateOf(false) }
    fun store(list: List<Recipe>) { recipes = list; act.prefs.edit().putString("recipes", Services.encode(list)).apply() }
    val vehicle = Services.vehicleKey(s)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        KCard {
            KLabel("Servis işlevleri")
            Text("Standart olanlar doğrudan çalışır. Üreticiye özel olanlarda uygulama ilgili modülde aday komutları bulur, sen dener ve işe yarayanı bu araç için tarif olarak kaydedersin; bir dahaki sefere tek dokunuş.",
                color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp, bottom = 6.dp))
            Services.forProfile(s.profile).forEach { fn ->
                val saved = recipes.count { it.fn == fn.id && it.vehicle == vehicle }
                Row(Modifier.fillMaxWidth().clickable { open = fn }.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (fn.standard != null) "●" else "◆", color = if (fn.standard != null) K.green else K.orange, modifier = Modifier.width(22.dp))
                    Column(Modifier.weight(1f)) {
                        Text(fn.title, color = K.text, fontSize = 14.sp)
                        Text(fn.what, color = K.muted, fontSize = 11.sp, maxLines = 1)
                    }
                    if (saved > 0) KPill("Tarif", K.green)
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("Tarifleri paylaş (${recipes.size})", K.blue, recipes.isNotEmpty()) { act.shareText(Services.encode(recipes), "Kiriko OBD servis tarifleri") }
                SmallButton("İçe aktar", K.muted) { importing = true }
            }
        }
        BatteryCard(s)
        PerfCard(s, act)
        AlertCard(s, act)
        BridgeCard(act)
    }

    open?.let { fn -> ServiceDialog(fn, s, recipes.filter { it.fn == fn.id && it.vehicle == vehicle }, onSave = { r -> store(Services.merge(recipes, listOf(r))) }, onDelete = { r -> store(recipes - r) }) { open = null } }
    if (importing) ImportDialog(onDismiss = { importing = false }) { list -> store(Services.merge(recipes, list)); importing = false }
}

// ---------------------------------------------------------------- Servis işlevi penceresi

private val SERVICE_RANGES = listOf("Hızlı" to 0x0000..0x03FF, "Orta" to 0x0000..0x0FFF, "Geniş" to 0x0000..0x3FFF)

@Composable
private fun ServiceDialog(fn: ServiceFn, s: ObdState, saved: List<Recipe>, onSave: (Recipe) -> Unit, onDelete: (Recipe) -> Unit, onDismiss: () -> Unit) {
    val checks = remember(fn) { mutableStateListOf(*Array(fn.conditions.size) { false }) }
    val ready = checks.all { it }
    var modKey by remember(fn) { mutableStateOf<String?>(null) }
    var range by remember { mutableIntStateOf(0) }
    var tried by remember { mutableStateOf<Pair<FoundItem, List<String>>?>(null) }
    val busy = s.proBusy != null || s.jobBusy != null
    val guided = fn.standard == null
    if (guided) DisposableEffect(fn) {
        val ka = ObdEngine.keepAlive
        ObdEngine.proActive = true
        onDispose { ObdEngine.proActive = false; ObdEngine.keepAlive = ka }
    }
    val cands = Services.candidates(fn, s.modules)
    val m = s.modules.firstOrNull { it.key == modKey } ?: cands.firstOrNull()
    LaunchedEffect(m?.key) { if (guided && m != null) { ObdEngine.select(m); ObdEngine.keepAlive = true } }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(K.bg).verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(fn.title, color = K.text, fontSize = 18.sp, fontWeight = FontWeight.Black, modifier = Modifier.weight(1f))
                SmallButton("Kapat", K.muted) { onDismiss() }
            }
            Text(fn.what, color = K.muted, fontSize = 13.sp)
            KCard(tint = if (ready) K.green else K.yellow) {
                KLabel("Önce koşulları sağla")
                fn.conditions.forEachIndexed { i, c ->
                    Row(Modifier.fillMaxWidth().clickable { checks[i] = !checks[i] }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checks[i], { checks[i] = it }, colors = CheckboxDefaults.colors(checkedColor = K.orange))
                        Text(c, color = K.text, fontSize = 13.sp)
                    }
                }
            }

            if (!guided) {
                KCard {
                    SmallButton("Testi başlat", K.orange, ready && !busy) { ObdEngine.runStandard(fn) }
                    s.jobBusy?.let { Text(it, color = K.blue, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
                    s.serviceResult?.let { Text(it, color = K.text, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
                }
                return@Column
            }

            if (saved.isNotEmpty()) KCard(tint = K.green) {
                KLabel("Bu araç için kayıtlı tarif")
                saved.forEach { r ->
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text("${r.moduleName} (${r.module().txText()})", color = K.text, fontSize = 13.sp)
                        Text(r.steps.joinToString("  →  "), color = K.blue, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmallButton("Çalıştır", K.orange, ready && !busy) { ObdEngine.runSteps(r.module(), fn.title, r.steps) }
                            SmallButton("Sil", K.red) { onDelete(r) }
                        }
                    }
                }
            }

            KCard {
                KLabel("1 · Modül")
                when {
                    !s.can && !s.kline -> Text("Bu araç hattında (ISO 9141 / J1850) modül erişimi yok; üreticiye özel servis işlevleri yapılamaz.", color = K.muted, fontSize = 12.sp)
                    s.modules.isEmpty() -> {
                        Text("Önce araçtaki modüller taranmalı.", color = K.muted, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                        SmallButton("Modülleri tara", K.orange, !busy) { ObdEngine.scanModules() }
                        s.moduleScan?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp), color = K.orange, trackColor = K.stat) }
                    }
                    else -> cands.forEach { c ->
                        Row(Modifier.fillMaxWidth().clickable { modKey = c.key }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(14.dp).height(14.dp).background(if (c.key == m?.key) K.orange else K.stat, RoundedCornerShape(50)))
                            Spacer(Modifier.width(8.dp))
                            Text(c.name, color = K.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Text(c.txText(), color = K.muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
                if (s.modules.isNotEmpty() && cands.size == s.modules.size && fn.hints.isNotEmpty())
                    Text("Adına göre uygun modül bulunamadı; hepsi listelendi.", color = K.yellow, fontSize = 11.sp)
            }

            if (m != null && (s.can || s.kline)) KCard(tint = K.blue) {
                val list = m.found?.filter { it.kind in fn.kinds && !it.blocked && !isAirbag(m) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        KLabel("2 · Aday komutlar")
                        Text(list?.let { "${it.size} aday" } ?: "${m.name} henüz taranmadı", color = K.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                    if (s.discover != null) SmallButton("Durdur", K.red) { ObdEngine.cancelDiscover() }
                    else SmallButton(if (list == null) "Bul" else "Yeniden bul", K.orange, !busy) {
                        ObdEngine.discover(m, fn.kinds, if (m.kline) 0x00..0xFF else SERVICE_RANGES[range].second)
                    }
                }
                if (!m.kline && s.discover == null) Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SERVICE_RANGES.forEachIndexed { i, (name, r) -> Chip("$name ${String.format(Locale.ROOT, "%04X", r.last)}", i == range) { range = i } }
                }
                s.discover?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), color = K.orange, trackColor = K.stat) }
                Text("Bulma işlemi hiçbir şeyi çalıştırmaz. Sonra adayları tek tek \"Dene\" ile çalıştır; servis işlevi gerçekleşince (ör. gösterge sıfırlandı, el freni açıldı) \"İşe yaradı\"ya bas.",
                    color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                list?.forEach { f ->
                    val steps = sessionStep(m) + if (f.kind == FoundKind.IO) Templates.fill(Cmd.run(m, f), mapOf("DEĞER" to "01")) else Cmd.start(f)
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(f.label, color = K.text, fontSize = 13.sp)
                                Text(f.needs ?: steps.joinToString(" → "), color = if (f.needs != null) K.yellow else K.muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                            }
                            SmallButton("Dene", K.orange, ready && !busy) { tried = f to steps; ObdEngine.runSteps(m, "${fn.title} · ${f.label}", steps) }
                        }
                        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (f.kind == FoundKind.ROUTINE) SmallButton("Sonuç", K.blue, !busy) { ObdEngine.runSteps(m, "${f.label} — sonuç", listOf(Cmd.result(f))) }
                            else SmallButton("Bırak", K.muted, !busy) { ObdEngine.runSteps(m, "${f.label} — bırak", sessionStep(m) + Cmd.release(f)) }
                            if (tried?.first == f) SmallButton("✓ İşe yaradı", K.green) {
                                onSave(Recipe(fn.id, Services.vehicleKey(s), m.name, m.tx, m.rx, m.ext, m.kline, steps))
                                tried = null
                            }
                        }
                    }
                }
                if (isAirbag(m)) Text("Hava yastığı modülünde çalıştırma kapalı.", color = K.red, fontSize = 12.sp)
            }

            if (s.proLog.isNotEmpty()) KCard {
                KLabel("Son yanıtlar")
                s.proBusy?.let { Text(it, color = K.blue, fontSize = 12.sp) }
                s.proLog.takeLast(8).forEach { Text(it, color = if (it.startsWith("<")) K.text else K.muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
            }
        }
    }
}

@Composable
private fun ImportDialog(onDismiss: () -> Unit, onImport: (List<Recipe>) -> Unit) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = K.card,
        title = { Text("Tarif içe aktar", color = K.text) },
        text = {
            Column {
                Text("Paylaşılan tarif metnini (JSON) yapıştır.", color = K.muted, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Field(text, { text = it; error = false }, "Tarifler", Modifier.fillMaxWidth().height(160.dp), single = false)
                if (error) Text("Geçerli tarif bulunamadı.", color = K.red, fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton({ val l = Services.decode(text); if (l.isEmpty()) error = true else onImport(l) }) { Text("İçe aktar", color = K.orange) } },
        dismissButton = { TextButton(onDismiss) { Text("Vazgeç", color = K.text) } },
    )
}

// ---------------------------------------------------------------- Akü testi

@Composable
private fun BatteryCard(s: ObdState) {
    val b = s.battery
    val busy = s.jobBusy != null
    KCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            KLabel("Akü ve şarj testi", modifier = Modifier.weight(1f))
            SmallButton("Sıfırla", K.muted, !busy) { ObdEngine.resetBattery() }
        }
        val steps = listOf(
            Triple("1 · Dinlenme", "Motor kapalı, kontak açık (araç en az 10 dk durmuş olsun)", b.rest),
            Triple("2 · Marş anı", "Ölç'e bas, 12 saniye içinde marşa bas", b.crankMin),
            Triple("3 · Rölanti şarjı", "Motor çalışıyor, tüketiciler kapalı", b.charge),
            Triple("4 · Yük altında", "Farlar, klima, arka cam ısıtıcı açık, ~1500 devir", b.loaded),
        )
        steps.forEachIndexed { i, (title, how, v) ->
            Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, color = K.text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Text(how, color = K.muted, fontSize = 11.sp)
                }
                Text(n(v, 2) + " V", color = if (v == null) K.muted else K.orange, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, fontSize = 15.sp)
                Spacer(Modifier.width(8.dp))
                SmallButton("Ölç", K.orange, !busy) { ObdEngine.batteryStep(i) }
            }
        }
        if (b.phase != null) s.jobBusy?.let { Text(it, color = K.blue, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
        if (b.crank.size > 1) {
            Spacer(Modifier.height(6.dp))
            LineGraph(b.crank.map { ObdEngine.Sample(it.first, mapOf(ObdEngine.KEY_VOLT to it.second)) }, listOf(ObdEngine.KEY_VOLT), Modifier.fillMaxWidth().height(110.dp))
            Text("Marş anındaki voltaj eğrisi (${b.crank.size} ölçüm)", color = K.muted, fontSize = 11.sp)
        }
        b.note?.let { Text(it, color = K.yellow, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)) }
        Battery.evaluate(b, s.heavy).forEach { v ->
            Text("${v.title}: ${v.text}", color = when (v.level) { 0 -> K.green; 1 -> K.yellow; else -> K.red }, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }
        Text("Voltaj adaptörün OBD soketinden ölçülür; akü kutup başından 0,1–0,3 V düşük çıkabilir. Bazı adaptörler marşta kendini kapatır: bağlantı koparsa bu da akünün zayıf olduğunu gösterir.",
            color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

// ---------------------------------------------------------------- Performans

@Composable
private fun PerfCard(s: ObdState, act: MainActivity) {
    var mass by remember { mutableStateOf(act.prefs.getString("mass", "")!!) }
    val p = s.perf
    fun start() { act.prefs.edit().putString("mass", mass).apply(); ObdEngine.perfStart(mass.replace(',', '.').toDoubleOrNull()) }
    KCard(tint = if (p?.phase == PerfState.Phase.READY) K.green else null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            KLabel("Performans ölçümü", modifier = Modifier.weight(1f))
            if (p == null) SmallButton("Başlat", K.orange) { start() }
            else { SmallButton("Yeni", K.orange) { start() }; Spacer(Modifier.width(6.dp)); SmallButton("Kapat", K.muted) { ObdEngine.perfStop() } }
        }
        if (p == null) {
            Spacer(Modifier.height(6.dp))
            Field(mass, { mass = it.filter { c -> c.isDigit() } .take(5) }, "Ağırlık kg (araç + sürücü, güç tahmini için)", Modifier.fillMaxWidth(), KeyboardType.Number)
            Text("0–60, 0–100, 80–120 km/sa, 200 m ve 400 m sürelerini ölçer. Başlatınca aracı durdur, \"Hazır\" yazınca kalkış yap.",
                color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        } else {
            Text(when (p.phase) {
                PerfState.Phase.WAIT_STOP -> "Aracı tamamen durdur"
                PerfState.Phase.READY -> "HAZIR — kalkış yap!"
                PerfState.Phase.RUNNING -> "Ölçülüyor…"
                PerfState.Phase.DONE -> "Bitti"
            }, color = if (p.phase == PerfState.Phase.READY) K.green else K.text, fontSize = 20.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(vertical = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KBox("Hız km/sa", n(p.speed, 0), K.orange, Modifier.weight(1f))
                KBox("Süre sn", n(p.elapsed, 1), K.text, Modifier.weight(1f))
                KBox("Yol m", n(p.distance, 0), K.text, Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            listOf("0–60 km/sa" to p.t60?.let { n(it, 2) + " sn" }, "0–100 km/sa" to p.t100?.let { n(it, 2) + " sn" },
                "80–120 km/sa" to p.t80120?.let { n(it, 2) + " sn" }, "200 m" to p.t200m?.let { n(it, 2) + " sn" },
                "400 m" to p.t400m?.let { n(it, 2) + " sn @ " + n(p.v400m, 0) + " km/sa" },
                "Tepe güç (tahmini)" to p.peakKw?.let { n(it, 0) + " kW · " + n(it * 1.36, 0) + " hp" },
            ).forEach { (k, v) ->
                Row(Modifier.padding(vertical = 3.dp)) {
                    Text(k, color = K.muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text(v ?: "—", color = if (v == null) K.muted else K.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
            }
            Text("Hız OBD'den saniyede 5–20 kez gelir; süreler ±0,2 sn hassasiyettedir. Güç tahmini rüzgar ve sürtünmeyi saymaz, kaba bir değerdir. Yalnızca kapalı alanda ölç.",
                color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

// ---------------------------------------------------------------- Uyarılar ve arka plan

@Composable
private fun SwitchRow(text: String, value: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = K.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(value, onChange, colors = SwitchDefaults.colors(checkedTrackColor = K.orange))
    }

@Composable
private fun NumberRow(text: String, value: Double, onChange: (Double) -> Unit) {
    var t by remember { mutableStateOf(String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')) }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = K.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Field(t, { v -> t = v.filter { it.isDigit() || it == '.' || it == ',' }.take(6); t.replace(',', '.').toDoubleOrNull()?.let(onChange) },
            "", Modifier.width(96.dp), KeyboardType.Decimal)
    }
}

@Composable
private fun AlertCard(s: ObdState, act: MainActivity) {
    var c by remember { mutableStateOf(ObdEngine.alertConfig) }
    fun upd(x: AlertConfig) { c = x; ObdEngine.saveAlerts(x) }
    val bg by MonitorService.running.collectAsState()
    KCard(tint = if (s.alerts.isNotEmpty()) K.red else null) {
        KLabel("Uyarılar")
        s.alerts.forEach { Text("⚠ $it", color = K.red, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
        SwitchRow("Uyarılar açık", c.enabled) { upd(c.copy(enabled = it)) }
        NumberRow("Hararet sınırı (°C)", c.coolantMax) { upd(c.copy(coolantMax = it)) }
        NumberRow("Düşük akü (V, 12 V'a göre)", c.voltMin) { upd(c.copy(voltMin = it)) }
        NumberRow("Devir sınırı (0 = kapalı)", c.rpmMax) { upd(c.copy(rpmMax = it)) }
        SwitchRow("Yeni arıza kodu kaydedilince", c.newDtc) { upd(c.copy(newDtc = it)) }
        SwitchRow("Ses ve titreşim", c.sound) { upd(c.copy(sound = it)) }
        SwitchRow("Arka planda izle (ekran kapalıyken)", bg) { if (it) act.startMonitor() else act.stopMonitor() }
        Text("Ayrıca şarj yokken (motor çalışırken 12,8 V altı), aşırı şarjda (15,2 V üstü)" + (if (s.heavy) ", düşük yağ basıncında ve kırmızı STOP lambasında" else "") +
            " uyarır. Arka planda izleme bildirim çubuğunda canlı değer gösterir ve uyarıları bildirim olarak verir; bağlantı kesilince kendiliğinden kapanır.",
            color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

// ---------------------------------------------------------------- ELM köprüsü

private fun lanIp(): String? = try {
    NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
} catch (_: Exception) { null }

@Composable
private fun BridgeCard(act: MainActivity) {
    val st by ElmBridge.status.collectAsState()
    var lan by remember { mutableStateOf(act.prefs.getBoolean("bridge_lan", false)) }
    KCard(tint = if (st.running) K.blue else null) {
        KLabel("Diğer uygulamalara aktar (ELM327 köprüsü)")
        SwitchRow("Köprü açık", st.running) {
            act.prefs.edit().putBoolean("bridge_on", it).apply()
            if (it) ElmBridge.start(lan) else ElmBridge.stop()
        }
        SwitchRow("Aynı ağdaki diğer cihazlar da bağlansın", lan) {
            lan = it; act.prefs.edit().putBoolean("bridge_lan", it).apply()
            if (st.running) ElmBridge.start(it)
        }
        if (st.running) {
            Text("Adres: 127.0.0.1 : ${ElmBridge.PORT}" + (if (st.lan) lanIp()?.let { "   ya da   $it : ${ElmBridge.PORT}" } ?: "" else ""),
                color = K.blue, fontSize = 14.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
            Text("Bağlı uygulama: ${st.clients}", color = if (st.clients > 0) K.green else K.muted, fontSize = 12.sp)
        }
        st.error?.let { Text(it, color = K.red, fontSize = 12.sp) }
        Text("Kiriko HUD Pro: Ayarlar → OBD adresi wifi://127.0.0.1:${ElmBridge.PORT}. Kiriko Dash, Torque vb.: Wi-Fi adaptör, IP 127.0.0.1, port ${ElmBridge.PORT}. " +
            "Asıl adaptör Kiriko OBD'de kalır; köprü son okunan değerleri verir ve salt okunurdur (kod silme, modül komutu geçmez). Kiriko OBD arka planda kalsın diye \"Arka planda izle\"yi aç.",
            color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

