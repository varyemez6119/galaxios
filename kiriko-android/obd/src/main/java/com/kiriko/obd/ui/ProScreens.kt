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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiriko.obd.Dtc
import com.kiriko.obd.FoundItem
import com.kiriko.obd.FoundKind
import com.kiriko.obd.J1939
import com.kiriko.obd.J1939Dtc
import com.kiriko.obd.MainActivity
import com.kiriko.obd.Module
import com.kiriko.obd.ObdEngine
import com.kiriko.obd.ObdState
import com.kiriko.obd.Templates
import com.kiriko.obd.TestTemplate
import com.kiriko.obd.Uds
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val TRL = Locale.forLanguageTag("tr")
private fun fmt(v: Double?, d: Int) = v?.let { String.format(TRL, "%.${d}f", it) } ?: "—"

// =====================================================================  Modüller (UDS)

@Composable
fun ModulesScreen(s: ObdState, act: MainActivity) {
    var confirmClear by remember { mutableStateOf<Module?>(null) }
    var runTemplate by remember { mutableStateOf<TestTemplate?>(null) }
    var newTemplate by remember { mutableStateOf(false) }
    var addModule by remember { mutableStateOf(false) }
    var saveAs by remember { mutableStateOf<TestTemplate?>(null) }
    var userTemplates by remember { mutableStateOf(Templates.load(act.prefs.getString("templates", null))) }
    val busy = s.proBusy != null
    val sel = s.selectedModule

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        KCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    KLabel("Kontrol modülleri")
                    Text(if (s.can || s.kline) "${s.modules.size} modül" else "Bu hatta modül taraması yok", color = K.text, fontSize = 18.sp, fontWeight = FontWeight.Black)
                }
                if (s.moduleScan != null) SmallButton("Durdur", K.red) { ObdEngine.cancelModuleScan() }
                else SmallButton("Tümünü tara", K.orange, (s.can || s.kline) && !busy) { ObdEngine.scanModules() }
            }
            s.moduleScan?.let {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth(), color = K.orange, trackColor = K.stat)
            }
            s.proBusy?.let { Text(it, color = K.blue, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    s.kline -> "K-line (KWP2000): yaygın beyin adreslerine tek tek bağlanılıp zararsız bir \"orada mısın\" (TesterPresent) isteği gönderilir; her adres 1–3 sn sürer. Bu sekme açıkken canlı veri durur."
                    s.heavy -> "Kamyon / iş makinesi: adaptör geçici olarak J1939'dan 29 bit UDS'e geçer, beyinlere zararsız \"orada mısın\" (TesterPresent) isteği gönderilir (servis adresi F1, sonra F9). Bu sekme kapanınca J1939 okumasına döner."
                    s.can -> "Tarama, her tanı adresine zararsız bir \"orada mısın\" (TesterPresent) isteği gönderir; aracı değiştirmez. Bu sekme açıkken canlı veri durur."
                    else -> "Bu hat (ISO 9141 / J1850) modül taraması desteklemiyor. Yalnızca OBD verisi ve aşağıdaki ham konsol kullanılabilir."
                },
                color = K.muted, fontSize = 11.sp,
            )
            if (s.proWarnings.isNotEmpty()) Text("Adaptör şu komutları tanımadı: ${s.proWarnings.joinToString(" ")} — klon adaptörlerde bazı modüller okunamayabilir.",
                color = K.yellow, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            if (s.profile == com.kiriko.obd.Profile.MOTO) Text(
                "Motosiklet: CAN'lı motorlar (BMW, KTM, Ducati, Triumph, yeni Harley vb.) ve KWP2000 K-line kullananlar (Kawasaki, Suzuki, birçok Avrupa motoru) taranabilir. " +
                    "Honda ve eski Yamaha'nın kendine özel K-line protokolü ELM327 ile konuşulamaz.",
                color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            Text("+ Adresi elle ekle", color = K.blue, fontSize = 12.sp, modifier = Modifier.clickable { addModule = true }.padding(top = 6.dp))
        }

        s.modules.forEach { m -> ModuleRow(m, m.key == s.selected) { ObdEngine.select(if (m.key == s.selected) null else m) } }

        if (sel != null) {
            ModuleDetail(sel, busy, onClear = { confirmClear = sel })
            SecurityCard(sel, s, busy)
            DiscoverCard(sel, s, busy, onRun = { runTemplate = it }, onSave = { saveAs = it })
            KCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        KLabel("Testler ve komutlar")
                        Text(sel.name, color = K.text, fontSize = 14.sp)
                    }
                    SmallButton("+ Şablon", K.blue) { newTemplate = true }
                }
                Spacer(Modifier.height(6.dp))
                Text((if (sel.kline) "K-line KWP2000 komutları. " else "") + "Aktüatör ve rutin kodları üreticiye özeldir; yukarıdaki test keşfiyle bulabilir ya da servis kılavuzundan bulup şablon olarak kaydedebilirsin.",
                    color = K.muted, fontSize = 11.sp)
                Spacer(Modifier.height(6.dp))
                (userTemplates + if (sel.kline) Templates.BUILTIN_KWP else Templates.BUILTIN).forEach { t ->
                    Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { runTemplate = t }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (t.danger) "⚠" else "▶", color = if (t.danger) K.yellow else K.orange, modifier = Modifier.width(24.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t.name, color = K.text, fontSize = 14.sp)
                            Text(t.steps.joinToString("  →  "), color = K.muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
                        }
                        if (t in userTemplates) Text("sil", color = K.red, fontSize = 11.sp, modifier = Modifier.clickable {
                            userTemplates = userTemplates - t
                            act.prefs.edit().putString("templates", Templates.save(userTemplates)).apply()
                        }.padding(6.dp))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Text("Oturumu açık tut (2 sn'de bir TesterPresent)", color = K.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    var ka by remember { mutableStateOf(ObdEngine.keepAlive) }
                    Switch(ka, { ka = it; ObdEngine.keepAlive = it }, colors = SwitchDefaults.colors(checkedTrackColor = K.orange))
                }
            }
        }

        Console(s, busy)
    }

    confirmClear?.let { m ->
        AlertDialog(
            onDismissRequest = { confirmClear = null }, containerColor = K.card,
            title = { Text("${m.name} arızaları silinsin mi?", color = K.text) },
            text = { Text("Bu modüldeki tüm kayıtlı arıza kodları silinir. Arıza sürüyorsa kod yeniden oluşur. Motor kapalı, kontak açık olmalı.", color = K.muted) },
            confirmButton = { TextButton({ confirmClear = null; ObdEngine.clearModule(m) }) { Text("Sil", color = K.red) } },
            dismissButton = { TextButton({ confirmClear = null }) { Text("Vazgeç", color = K.text) } },
        )
    }
    runTemplate?.let { t -> RunDialog(t, sel, onDismiss = { runTemplate = null }) }
    if (newTemplate) NewTemplateDialog(onDismiss = { newTemplate = false }) { t ->
        userTemplates = listOf(t) + userTemplates
        act.prefs.edit().putString("templates", Templates.save(userTemplates)).apply()
        newTemplate = false
    }
    if (addModule) AddModuleDialog(s.ext, s.kline) { addModule = false }
    saveAs?.let { t ->
        SaveDialog(t, onDismiss = { saveAs = null }) { named ->
            userTemplates = listOf(named) + userTemplates
            act.prefs.edit().putString("templates", Templates.save(userTemplates)).apply()
            saveAs = null
        }
    }
}

// ---------------------------------------------------------------- Test keşfi

private val RANGES = listOf("Hızlı" to 0x0000..0x03FF, "Orta" to 0x0000..0x0FFF, "Geniş" to 0x0000..0x3FFF, "Tümü" to 0x0000..0xFFFF)

/** Modülün tanı oturumunu açan adım (keşifte bulunan). */
internal fun sessionStep(m: Module): List<String> =
    if (m.kline) listOfNotNull(m.session?.let { String.format(Locale.ROOT, "10%02X", it) }) else listOf("1003")

/** Bulunan kimlik için gönderilecek komutlar: UDS ya da KWP2000. */
internal object Cmd {
    fun run(m: Module, f: FoundItem) = if (f.kwp) "30${f.idText}07{DEĞER}" else "2F${f.idText}03{DEĞER}"
    fun release(f: FoundItem) = if (f.kwp) "30${f.idText}00" else "2F${f.idText}00"
    fun start(f: FoundItem) = if (f.kwp) "31${f.idText}" else "3101${f.idText}"
    fun stop(f: FoundItem) = if (f.kwp) "32${f.idText}" else "3102${f.idText}"
    fun result(f: FoundItem) = if (f.kwp) "33${f.idText}" else "3103${f.idText}"
    fun read(f: FoundItem) = if (f.kwp) "21${f.idText}" else "22${f.idText}"
}

/** Hava yastığı modülü: aktüatör ve rutin çalıştırma kapalı (patlatma riski). */
internal fun isAirbag(m: Module): Boolean {
    val n = m.name.uppercase(Locale.ROOT)
    return listOf("AIRBAG", "HAVA YASTI", "SRS", "RESTRAINT", "ACSM", "OCCUPANT").any { n.contains(it) }
}

/** Bulunan bir kimlik için hazır test şablonu. */
private fun templateFor(m: Module, f: FoundItem): TestTemplate? = if (isAirbag(m) && f.kind != FoundKind.DATA) null else when (f.kind) {
    FoundKind.IO -> TestTemplate("${f.label} — çalıştır", sessionStep(m) + Cmd.run(m, f), true,
        "Modül bu çıkışı kontrol ettiğini bildirdi. DEĞER genelde 01 = aç, 00 = kapat; kademeli parçalarda 00–FF (ör. 80 = %50). " +
            "Bazı modüller birden çok bayt ister (ör. 01 00). Test bitince \"Bırak\" ile denetimi modüle geri ver.")
    FoundKind.ROUTINE -> if (f.blocked) null else TestTemplate("${f.label} — başlat", sessionStep(m) + Cmd.start(f), true,
        "Modül bu rutini tanıdı. Rutinler hava alma, öğrenme, kalibrasyon, rejenerasyon gibi işlemlerdir; ne yaptığı üreticiye özeldir. " +
            "Başlattıktan sonra \"Sonuç\" ile durumunu okuyabilir, \"Durdur\" ile kesebilirsin.")
    FoundKind.DATA -> TestTemplate("${f.label} — oku", listOf(Cmd.read(f)), false)
}

@Composable
private fun DiscoverCard(m: Module, s: ObdState, busy: Boolean, onRun: (TestTemplate) -> Unit, onSave: (TestTemplate) -> Unit) {
    var kinds by remember { mutableStateOf(setOf(FoundKind.IO, FoundKind.ROUTINE)) }
    var range by remember { mutableStateOf(0) }
    val r = if (m.kline) 0x00..0xFF else RANGES[range].second
    val count = (r.last - r.first + 1) * kinds.size
    val running = s.discover != null
    KCard(tint = K.blue) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                KLabel("Test keşfi")
                Text(m.found?.let { "${it.count { f -> f.kind == FoundKind.IO }} aktüatör · ${it.count { f -> f.kind == FoundKind.ROUTINE }} rutin · ${it.count { f -> f.kind == FoundKind.DATA }} veri" }
                    ?: "Bu modülde test edilebilen her şeyi bul", color = K.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            if (running) SmallButton("Durdur", K.red) { ObdEngine.cancelDiscover() }
            else SmallButton("Keşfet", K.orange, !busy && kinds.isNotEmpty()) { ObdEngine.discover(m, kinds, r) }
        }
        s.discover?.let {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth(), color = K.orange, trackColor = K.stat)
        }
        Spacer(Modifier.height(6.dp))
        Text((if (m.kline) "Modüle hiçbir şeyi çalıştırmayan KWP2000 sorguları gönderilir (30 … 01 \"durumu bildir\", 33 \"rutin sonucu\", 21 \"oku\"). "
            else "Modüle hiçbir şeyi çalıştırmayan sorgular gönderilir (2F … 00 \"denetimi bırak\", 31 03 \"rutin sonucu\", 22 \"oku\"). ") +
            "Modülün tanıdığı her kimlik listelenir; istediğini sen çalıştırırsın.", color = K.muted, fontSize = 11.sp)
        Uds.typicalTests(m.name)?.let { Text("Bu tür modülde genelde: $it", color = K.blue, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp)) }
        if (!running) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FoundKind.values().forEach { k ->
                    Chip(when (k) { FoundKind.IO -> "Aktüatör"; FoundKind.ROUTINE -> "Rutin"; FoundKind.DATA -> "Veri" }, k in kinds) {
                        kinds = if (k in kinds) kinds - k else kinds + k
                    }
                }
            }
            if (!m.kline) {
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RANGES.forEachIndexed { i, (name, _) -> Chip(name, i == range) { range = i } }
                }
            }
            Text(String.format(Locale.ROOT, if (m.kline) "Yerel kimlik %02X–%02X · %d sorgu · yaklaşık %s" else "Aralık %04X–%04X · %d sorgu · yaklaşık %s", r.first, r.last, count,
                (count * 0.08).let { if (it < 90) "${it.toInt()} sn" else "${(it / 60).toInt()} dk" }),
                color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
        }
        m.foundNote?.let { Text(it, color = K.yellow, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp)) }
        val found = m.found.orEmpty()
        FoundKind.values().forEach { k ->
            val list = found.filter { it.kind == k }
            if (list.isEmpty()) return@forEach
            Spacer(Modifier.height(10.dp))
            Text("${k.title} (${list.size})", color = K.orange, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            list.take(150).forEach { f -> FoundRow(m, f, busy, onRun, onSave) }
            if (list.size > 150) Text("… ve ${list.size - 150} tane daha", color = K.muted, fontSize = 11.sp)
        }
        if (m.found != null && found.isEmpty() && !running)
            Text("Bu aralıkta modülün tanıdığı kimlik bulunamadı. Daha geniş aralık dene.", color = K.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun FoundRow(m: Module, f: FoundItem, busy: Boolean, onRun: (TestTemplate) -> Unit, onSave: (TestTemplate) -> Unit) {
    val t = templateFor(m, f)
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(f.idText, color = K.text, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, fontSize = 14.sp, modifier = Modifier.width(52.dp))
            Column(Modifier.weight(1f)) {
                Text(f.label, color = K.text, fontSize = 13.sp)
                val sub = when {
                    isAirbag(m) && f.kind != FoundKind.DATA -> "Hava yastığı modülü — patlatma riski nedeniyle çalıştırma kapalı"
                    f.blocked -> "Güvenlik için çalıştırma kapalı (yazılım yükleme / hava yastığı ateşleme)"
                    f.value != null -> f.value!!
                    f.needs != null -> f.needs!!
                    else -> "Hazır"
                }
                Text(sub, color = when { f.blocked || (isAirbag(m) && f.kind != FoundKind.DATA) -> K.red; f.needs != null -> K.yellow; f.value != null -> K.blue; else -> K.green },
                    fontSize = 11.sp, fontFamily = if (f.value != null) FontFamily.Monospace else FontFamily.Default, maxLines = 2)
            }
            if (t != null) {
                if (f.kind != FoundKind.DATA) Text("★", color = K.muted, fontSize = 16.sp, modifier = Modifier.clickable { onSave(t) }.padding(6.dp))
                SmallButton(if (f.kind == FoundKind.DATA) "Oku" else "Test et", if (f.kind == FoundKind.DATA) K.blue else K.orange, !busy) {
                    if (f.kind == FoundKind.DATA) ObdEngine.runSteps(m, t.name, t.steps) else onRun(t)
                }
            }
        }
        if (f.kind == FoundKind.IO && t != null) Row(Modifier.padding(start = 52.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SmallButton("Bırak", K.muted, !busy) { ObdEngine.runSteps(m, "${f.label} — bırak", sessionStep(m) + Cmd.release(f)) }
        }
        if (f.kind == FoundKind.ROUTINE && t != null) Row(Modifier.padding(start = 52.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SmallButton("Sonuç", K.blue, !busy) { ObdEngine.runSteps(m, "${f.label} — sonuç", listOf(Cmd.result(f))) }
            SmallButton("Durdur", K.red, !busy) { ObdEngine.runSteps(m, "${f.label} — durdur", listOf(Cmd.stop(f))) }
        }
    }
}

@Composable
private fun SaveDialog(t: TestTemplate, onDismiss: () -> Unit, onSave: (TestTemplate) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = K.card,
        title = { Text("Şablon olarak kaydet", color = K.text) },
        text = {
            Column {
                Text("Denediğin parçaya bir ad ver (ör. \"Sol ön giriş valfi\", \"Radyatör fanı\"). Şablon Testler listesinde görünür.",
                    color = K.muted, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                Field(name, { name = it }, "Ad", Modifier.fillMaxWidth())
                Text(t.steps.joinToString("  →  "), color = K.blue, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }
        },
        confirmButton = { TextButton({ onSave(t.copy(name = name.trim())) }, enabled = name.isNotBlank()) { Text("Kaydet", color = K.orange) } },
        dismissButton = { TextButton(onDismiss) { Text("Vazgeç", color = K.text) } },
    )
}

@Composable
private fun ModuleRow(m: Module, selected: Boolean, onClick: () -> Unit) {
    val n = m.dtcs?.size
    KCard(tint = if (selected) K.orange else null, padding = 10.dp) {
        Row(Modifier.clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(m.name, color = K.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text("${m.txText()} → ${m.rxText()}" + (m.ident["Parça numarası"]?.let { "  ·  $it" } ?: ""),
                    color = K.muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
            when {
                n == null && m.note == null -> CircularProgressIndicator(Modifier.size(16.dp), color = K.muted, strokeWidth = 2.dp)
                n == null -> Text("?", color = K.muted, fontWeight = FontWeight.Black)
                n == 0 -> Text("TEMİZ", color = K.green, fontSize = 12.sp, fontWeight = FontWeight.Black)
                else -> Text("$n ARIZA", color = K.red, fontSize = 12.sp, fontWeight = FontWeight.Black)
            }
        }
    }
}

@Composable
private fun ModuleDetail(m: Module, busy: Boolean, onClear: () -> Unit) {
    KCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            KLabel("Modül bilgisi", modifier = Modifier.weight(1f))
            SmallButton("Yenile", K.blue, !busy) { ObdEngine.refreshModule(m) }
        }
        Spacer(Modifier.height(6.dp))
        if (m.ident.isEmpty()) Text("Kimlik bilgisi okunmadı (modül standart DID'leri desteklemiyor olabilir).", color = K.muted, fontSize = 12.sp)
        m.ident.forEach { (k, v) ->
            Row(Modifier.padding(vertical = 2.dp)) {
                Text(k, color = K.muted, fontSize = 12.sp, modifier = Modifier.width(120.dp))
                Text(v, color = K.text, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
    KCard(tint = if ((m.dtcs?.size ?: 0) > 0) K.red else null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            KLabel("Arıza kodları", modifier = Modifier.weight(1f))
            SmallButton("Sil", K.red, !busy && m.dtcs != null) { onClear() }
        }
        Spacer(Modifier.height(6.dp))
        when {
            m.dtcs == null -> Text(m.note ?: "Okunuyor…", color = K.muted, fontSize = 12.sp)
            m.dtcs.isEmpty() -> Text("Bu modülde arıza kodu yok.", color = K.green, fontSize = 13.sp)
            else -> m.dtcs.forEach { d ->
                Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(d.code, color = K.red, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace, fontSize = 15.sp, modifier = Modifier.width(104.dp))
                    Column(Modifier.weight(1f)) {
                        Text(Dtc.describe(d.code.take(5)), color = K.text, fontSize = 13.sp)
                        Text(d.state + (if (d.warningLamp) " · uyarı lambası" else "") + String.format(Locale.ROOT, " · durum %02X", d.status),
                            color = if (d.state == "Aktif") K.yellow else K.muted, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun RunDialog(t: TestTemplate, m: Module?, onDismiss: () -> Unit) {
    val fields = remember(t) { Templates.fieldsOf(t) }
    val values = remember(t) { mutableStateMapOf<String, String>() }
    var accepted by remember { mutableStateOf(!t.danger) }
    val filled = t.steps.map { Templates.fill(it, values) }
    val valid = m != null && fields.all { Uds.parseHex(values[it].orEmpty()) != null } && filled.all { Uds.parseHex(it) != null }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = K.card,
        title = { Text(t.name, color = K.text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (m == null) Text("Önce bir modül seç.", color = K.red)
                else Text("Hedef: ${m.name} (${m.txText()})", color = K.muted, fontSize = 12.sp)
                if (t.note.isNotEmpty()) Text(t.note, color = K.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                fields.forEach { f ->
                    Spacer(Modifier.height(8.dp))
                    Field(values[f].orEmpty(), { values[f] = it.uppercase(Locale.ROOT).filter { c -> c.isLetterOrDigit() || c == ' ' } }, "$f (hex)", Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(8.dp))
                Text("Gönderilecek:", color = K.muted, fontSize = 11.sp)
                filled.forEach { Text(it, color = K.blue, fontFamily = FontFamily.Monospace, fontSize = 12.sp) }
                if (t.danger) {
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.background(K.red.copy(alpha = .1f), RoundedCornerShape(10.dp)).padding(10.dp)) {
                        Text("Bu komut aracın bir parçasını (ör. ABS pompası, valfler, fan, enjektör) doğrudan çalıştırabilir. " +
                            "Araç sabit, el freni çekili, vites boşta/P'de, motor kapalı olmalı; yanlış kod beklenmedik davranışa yol açabilir. " +
                            "Fren sistemi testinden sonra fren pedalını kontrol etmeden aracı sürme.", color = K.text, fontSize = 12.sp)
                    }
                    Row(Modifier.clickable { accepted = !accepted }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(accepted, { accepted = it }, colors = CheckboxDefaults.colors(checkedColor = K.orange))
                        Text("Koşullar sağlandı, ne yaptığımı biliyorum.", color = K.text, fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton({ onDismiss(); ObdEngine.runSteps(m!!, t.name, filled) }, enabled = valid && accepted) {
                Text("Çalıştır", color = if (valid && accepted) K.orange else K.muted)
            }
        },
        dismissButton = { TextButton(onDismiss) { Text("Vazgeç", color = K.text) } },
    )
}

@Composable
private fun NewTemplateDialog(onDismiss: () -> Unit, onSave: (TestTemplate) -> Unit) {
    var name by remember { mutableStateOf("") }
    var steps by remember { mutableStateOf("10 03\n") }
    var danger by remember { mutableStateOf(true) }
    val lines = steps.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val ok = name.isNotBlank() && lines.isNotEmpty() && lines.all { Uds.parseHex(it.replace(Regex("\\{[^}]+\\}"), "00")) != null }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = K.card,
        title = { Text("Yeni test şablonu", color = K.text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Field(name, { name = it }, "Ad (ör. ABS pompa testi)", Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Field(steps, { steps = it.uppercase(Locale.ROOT) }, "Adımlar (her satır bir UDS isteği)", Modifier.fillMaxWidth().heightIn(min = 120.dp), single = false)
                Text("Örnek: 10 03 → 2F 2C 10 03 01. Değişken alan için {DID} gibi süslü parantez kullan.", color = K.muted, fontSize = 11.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(danger, { danger = it }, colors = CheckboxDefaults.colors(checkedColor = K.orange))
                    Text("Bir parçayı çalıştırır (çalıştırmadan önce uyarı göster)", color = K.text, fontSize = 12.sp)
                }
            }
        },
        confirmButton = { TextButton({ onSave(TestTemplate(name.trim(), lines, danger)) }, enabled = ok) { Text("Kaydet", color = if (ok) K.orange else K.muted) } },
        dismissButton = { TextButton(onDismiss) { Text("Vazgeç", color = K.text) } },
    )
}

@Composable
private fun AddModuleDialog(ext: Boolean, kline: Boolean, onDismiss: () -> Unit) {
    var tx by remember { mutableStateOf(if (kline) "11" else if (ext) "18DA28F1" else "7B0") }
    var rx by remember { mutableStateOf(if (kline) "11" else if (ext) "18DAF128" else "7B8") }
    val t = tx.toLongOrNull(16); val r = if (kline) t else rx.toLongOrNull(16)
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = K.card,
        title = { Text("Modül adresi ekle", color = K.text) },
        text = {
            Column {
                Text(if (kline) "K-line beyin adresini gir (ör. Kawasaki 11, Suzuki 12)." else "Tarama bulamadıysa istek (tx) ve yanıt (rx) CAN kimliklerini elle gir.", color = K.muted, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                Field(tx, { tx = it.uppercase(Locale.ROOT) }, if (kline) "Adres (hex)" else "İstek ID (hex)", Modifier.fillMaxWidth())
                if (!kline) {
                    Spacer(Modifier.height(8.dp))
                    Field(rx, { rx = it.uppercase(Locale.ROOT) }, "Yanıt ID (hex)", Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = { TextButton({ ObdEngine.addModule(t!!, r!!); onDismiss() }, enabled = t != null && r != null) { Text("Ekle", color = K.orange) } },
        dismissButton = { TextButton(onDismiss) { Text("Vazgeç", color = K.text) } },
    )
}

@Composable
private fun Console(s: ObdState, busy: Boolean) {
    var line by remember { mutableStateOf("") }
    KCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                KLabel("Konsol")
                Text(s.selectedModule?.let { "Hedef: ${it.name} (${it.txText()})" } ?: "Hedef yok: komutlar adaptöre ham gider",
                    color = K.muted, fontSize = 11.sp)
            }
            SmallButton("Temizle", K.muted) { ObdEngine.clearLog() }
        }
        Spacer(Modifier.height(8.dp))
        Column(
            Modifier.fillMaxWidth().heightIn(min = 80.dp, max = 320.dp).background(Color.Black, RoundedCornerShape(8.dp))
                .verticalScroll(rememberScrollState(Int.MAX_VALUE)).padding(8.dp),
        ) {
            if (s.proLog.isEmpty()) Text("AT komutu (ATRV, ATDP…) ya da hex UDS isteği (22 F1 90, 19 02 FF…) yaz.", color = K.muted, fontSize = 11.sp)
            s.proLog.forEach {
                val c = when { it.startsWith(">") || it.startsWith("==") -> K.orange; it.startsWith("!") -> K.red; it.contains("RET") -> K.yellow; else -> K.green }
                Text(it, color = c, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Field(line, { line = it.uppercase(Locale.ROOT) }, "Komut", Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            SmallButton("Gönder", K.orange, !busy && line.isNotBlank()) { ObdEngine.console(line.trim()); line = "" }
        }
    }
}

// =====================================================================  J1939 ekranları

@Composable
fun J1939LiveScreen(s: ObdState) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.padding(vertical = 6.dp)) {
            KLabel("J1939 · ${s.jValues.size} parametre", modifier = Modifier.weight(1f))
            KLabel("${fmt(s.hz, 1)} tur/sn", color = K.blue)
        }
        J1939.PARAMS.forEach { p ->
            val v = s.jValues[p.key]
            KCard(padding = 10.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, color = if (v == null) K.muted else K.text, fontSize = 14.sp)
                        Text(String.format(Locale.ROOT, "PGN %05X", p.pgn), color = K.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }
                    Text(v?.let { fmt(it, p.decimals) } ?: "—", color = if (v == null) K.muted else K.orange,
                        fontSize = 20.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace)
                    if (v != null) Text(" " + p.unit, color = K.muted, fontSize = 12.sp)
                }
            }
        }
        Text("Araç bir parametreyi yayınlamıyorsa \"—\" kalır.", color = K.muted, fontSize = 11.sp)
    }
}

@Composable
fun J1939DtcScreen(s: ObdState) {
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val l = s.jLamps
        KCard(tint = if (l?.red == true) K.red else if (l?.amber == true || l?.mil == true) K.yellow else K.green) {
            KLabel("Uyarı lambaları")
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Lamp("Motor (MIL)", l?.mil == true, K.yellow, Modifier.weight(1f))
                Lamp("Kırmızı STOP", l?.red == true, K.red, Modifier.weight(1f))
                Lamp("Sarı uyarı", l?.amber == true, K.yellow, Modifier.weight(1f))
                Lamp("Koruma", l?.protect == true, K.orange, Modifier.weight(1f))
            }
            s.scanAt?.let { Text("Son okuma " + SimpleDateFormat("HH:mm:ss", TRL).format(Date(it)), color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp)) }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                SmallButton("Tekrar oku", K.orange, !s.scanning) { ObdEngine.j1939Scan() }
                SmallButton("Kodları sil", K.red, !s.scanning) { confirm = true }
                if (s.scanning) CircularProgressIndicator(Modifier.size(18.dp), color = K.orange, strokeWidth = 2.dp)
            }
            s.clearResult?.let { Text(it, color = K.text, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
        }
        JList("Etkin arızalar (DM1)", s.jActive, K.red, s.jobBusy == null)
        JList("Geçmiş arızalar (DM2)", s.jPrevious, K.yellow, s.jobBusy == null)
        if (s.dm30 != null || s.dm30Note != null || s.jobBusy != null) KCard(tint = K.blue) {
            KLabel("Test sonuçları (DM7 → DM30)")
            Spacer(Modifier.height(6.dp))
            s.jobBusy?.let { Text(it, color = K.blue, fontSize = 12.sp) }
            s.dm30Note?.let { Text(it, color = K.yellow, fontSize = 12.sp) }
            s.dm30.orEmpty().forEach { r ->
                Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("SPN ${r.spn} FMI ${r.fmi} · ölçek ${r.slot}", color = K.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                        Text("değer ${r.value}  (sınır ${r.min}–${r.max}, ham)", color = K.muted, fontSize = 11.sp)
                    }
                    Text(if (r.pass) "GEÇTİ" else "KALDI", color = if (r.pass) K.green else K.red, fontWeight = FontWeight.Black, fontSize = 13.sp)
                }
            }
            Text("Deneysel: DM7 isteği çok paketli yanıt ister; düz ELM327'de sonuç gelmeyebilir. Değerler ham birimdir (ölçek kimliği SAE J1939-71 tablosundadır).",
                color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        }
        Text("SPN: arızalı parametre, FMI: arıza türü, OC: kaç kez oluştuğu. Üreticiye özel SPN'lerin açıklaması servis kılavuzundadır.",
            color = K.muted, fontSize = 11.sp)
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false }, containerColor = K.card,
        title = { Text("J1939 arıza kodları silinsin mi?", color = K.text) },
        text = { Text("Etkin (DM11) ve geçmiş (DM3) kodlar için silme isteği tüm beyinlere gönderilir. Motor durmuş, kontak açık olmalı. Bazı beyinler silmeyi yalnızca servis cihazıyla kabul eder.", color = K.muted) },
        confirmButton = { TextButton({ confirm = false; ObdEngine.j1939Clear() }) { Text("Sil", color = K.red) } },
        dismissButton = { TextButton({ confirm = false }) { Text("Vazgeç", color = K.text) } },
    )
}

@Composable
private fun Lamp(name: String, on: Boolean, color: Color, modifier: Modifier) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    Box(Modifier.size(18.dp).background(if (on) color else K.stat, RoundedCornerShape(50)))
    Text(name, color = if (on) color else K.muted, fontSize = 10.sp, maxLines = 1)
}

@Composable
private fun JList(title: String, list: List<J1939Dtc>?, color: Color, canTest: Boolean) = KCard {
    Row { KLabel(title, modifier = Modifier.weight(1f)); KLabel(list?.size?.toString() ?: "?", color = color) }
    Spacer(Modifier.height(6.dp))
    when {
        list == null -> Text("Okunamadı.", color = K.muted, fontSize = 13.sp)
        list.isEmpty() -> Text("Kod yok.", color = K.green, fontSize = 13.sp)
        else -> list.forEach { d ->
            Column(Modifier.padding(vertical = 5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(d.code, color = color, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Text("OC ${d.count}", color = K.muted, fontSize = 11.sp)
                    Spacer(Modifier.width(8.dp))
                    SmallButton("Test", K.blue, canTest) { ObdEngine.j1939Test(d.spn, d.source) }
                }
                Text(J1939.describe(d), color = K.text, fontSize = 13.sp)
                Text(J1939.sourceName(d.source), color = K.muted, fontSize = 11.sp)
            }
        }
    }
}

// ---------------------------------------------------------------- Güvenlik erişimi (27)

@Composable
private fun SecurityCard(m: Module, s: ObdState, busy: Boolean) {
    var level by remember(m.key) { mutableStateOf(1) }
    var algo by remember { mutableStateOf(com.kiriko.obd.KeyAlgo.MANUAL) }
    var param by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    val unlocked = m.key in s.unlocked
    val levels = if (m.kline) listOf(1, 3) else listOf(1, 3, 5, 0x11, 0x61)
    KCard(tint = if (unlocked) K.green else null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                KLabel("Güvenlik erişimi (27)")
                Text(if (unlocked) "Kilit açık" else "Kilitli testleri açmak için", color = if (unlocked) K.green else K.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            val p = Uds.parseHex(param)
            SmallButton("Kilidi aç", K.orange, !busy && (!algo.needsParam || p != null)) {
                ObdEngine.unlock(m, level, algo, p.orEmpty())
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("Seviye", color = K.muted, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
            levels.forEach { l -> Chip(String.format(Locale.ROOT, "%02X", l), l == level) { level = l } }
        }
        Spacer(Modifier.height(8.dp))
        Text("Anahtar hesabı", color = K.muted, fontSize = 11.sp)
        com.kiriko.obd.KeyAlgo.values().forEach { a ->
            Row(Modifier.fillMaxWidth().clickable { algo = a }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(14.dp).background(if (a == algo) K.orange else K.stat, RoundedCornerShape(50)))
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(a.title, color = K.text, fontSize = 13.sp)
                    if (a == algo) Text(a.help, color = K.muted, fontSize = 11.sp)
                }
            }
        }
        if (algo.needsParam) Field(param, { param = it.uppercase(Locale.ROOT).filter { c -> c.isLetterOrDigit() || c == ' ' } },
            if (algo == com.kiriko.obd.KeyAlgo.XOR) "Maske (hex)" else "Sabit (hex)", Modifier.fillMaxWidth())
        val seed = s.seed?.takeIf { it.first == m.key }?.second
        if (seed != null) {
            Spacer(Modifier.height(8.dp))
            Text("Tohum (seed): " + Uds.hex(seed), color = K.blue, fontFamily = FontFamily.Monospace, fontSize = 14.sp)
            Field(key, { key = it.uppercase(Locale.ROOT).filter { c -> c.isLetterOrDigit() || c == ' ' } }, "Anahtar (hex, ${seed.size} bayt)", Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            SmallButton("Anahtarı gönder", K.orange, !busy && Uds.parseHex(key) != null) { ObdEngine.sendKey(m, level, Uds.parseHex(key)!!) }
        }
        s.secResult?.let { Text(it, color = if (unlocked) K.green else K.yellow, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
        Text("Anahtar algoritması her üreticide farklıdır ve gizlidir; uygulama bunları bilmez. Bildiğin bir kuralı (XOR, ekleme…) seçebilir ya da " +
            "anahtarı başka kaynaktan bulup elle girebilirsin. Üst üste 2–3 yanlış anahtar modülü 10 dakika kilitler. Demo araçta: XOR, maske 5A.",
            color = K.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    }
}
