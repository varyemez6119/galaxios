package com.kiriko.obd

import java.util.Locale

/** Test keşfinin sonucu. session: açılabilen tanı oturumu baytı (testler önce bunu açar). */
data class DiscoverResult(val items: List<FoundItem>, val note: String, val session: Int?)

/**
 * UDS / KWP2000 tanı oturumu: modül tarama, kimlik, arıza kodları, test keşfi, ham komut.
 * Yalnızca ObdEngine'in döngü iş parçacığında, onun verdiği cmd ile çalışır.
 *  - CAN11: otomobil, CAN'lı motosiklet (7E0/7E8 …)
 *  - CAN29: 29 bit adresli araçlar; heavy > 0 ise kamyon/iş makinesi (J1939 hattında geçici olarak UDS'e geçer)
 *  - KLINE: ISO 14230 KWP2000 (eski otomobiller, Kawasaki/Suzuki gibi K-line motosikletler)
 */
class ProSession(val bus: Bus, private val heavy: Int = 0, private val cmd: (String, Int) -> String) {
    constructor(ext: Boolean, cmd: (String, Int) -> String) : this(if (ext) Bus.CAN29 else Bus.CAN11, 0, cmd)

    private val ext get() = bus == Bus.CAN29
    private val kline get() = bus == Bus.KLINE
    private var unsupported = mutableSetOf<String>()
    private var kTarget: Long? = null

    private fun at(c: String): Boolean {
        val r = cmd(c, 2000)
        val ok = !r.contains("?")
        if (!ok) unsupported += c.substringBefore(' ').take(6)
        return ok
    }

    /** Başlıkları açar; yanıtlar gönderen adresiyle gelsin. */
    fun enter() {
        if (heavy > 0) at(if (heavy == 500) "ATSP7" else "ATSP9") // J1939 → ISO 15765 29 bit
        at("ATH1"); at("ATS1"); at("ATAT1")
        if (!kline) at("ATCAF1")
        if (ext) at("ATCP18")
        kTarget = null
    }

    /** Canlı okumaya dönmek için ayarları geri alır. */
    fun exit() {
        when {
            kline -> {
                for (c in listOf("ATH0", "ATS0", "ATSHC133F1", "ATWMC133F13E", "ATIIA33", "ATST32", "ATAT2", "ATPC")) cmd(c, 2000)
            }
            heavy > 0 -> {
                for (c in listOf("ATCRA", "ATFCSM0", "ATST32", "ATAT2")) cmd(c, 2000)
                cmd(if (heavy == 500) "ATSPB" else "ATSPA", 2000)
                for (c in listOf("ATH1", "ATS1", "ATCAF1")) cmd(c, 2000)
            }
            else -> {
                for (c in listOf("ATH0", "ATS0", "ATCAF1", "ATCRA", "ATFCSM0", "ATST32", "ATAT2")) cmd(c, 2000)
                if (ext) { cmd("ATCP18", 2000); cmd("ATSHDB33F1", 2000) } else cmd("ATSH7DF", 2000)
            }
        }
        kTarget = null
    }

    val warnings: Set<String> get() = unsupported

    fun select(m: Module) = if (m.kline) selectK(m.tx) else select(m.tx, m.rx)

    fun select(tx: Long, rx: Long) {
        if (ext) {
            at(String.format(Locale.ROOT, "ATSH%06X", tx and 0xFFFFFF))
            at(String.format(Locale.ROOT, "ATCRA%08X", rx))
            at(String.format(Locale.ROOT, "ATFCSH%08X", tx))
        } else {
            at(String.format(Locale.ROOT, "ATSH%03X", tx))
            at(String.format(Locale.ROOT, "ATCRA%03X", rx))
            at(String.format(Locale.ROOT, "ATFCSH%03X", tx))
        }
        // Çok çerçeveli yanıtlar için akış kontrolünü doğru adrese gönder
        at("ATFCSD300000"); at("ATFCSM1")
        at("ATST7D") // ~500 ms
    }

    /**
     * K-line: başlığı ve uyandırma mesajını hedef modüle ayarlar, hattı kapatır; bir sonraki
     * istekte ELM o modüle yeniden "init" yapar (hızlı init ya da 5 baud).
     */
    fun selectK(target: Long, force: Boolean = false) {
        if (!force && kTarget == target) return
        val t = String.format(Locale.ROOT, "%02X", target)
        at("ATSH81${t}F1"); at("ATWM81${t}F13E"); at("ATIIA$t")
        cmd("ATPC", 2000)
        at("ATST7D")
        kTarget = target
    }

    /** Seçili modüle bir istek gönderir, birleştirilmiş yanıtları döndürür. */
    fun request(hex: String, timeoutMs: Int = 6000): List<UdsMessage> {
        val raw = cmd(hex.replace(" ", ""), timeoutMs)
        // 7F xx 78 ("bekle") ardından gelen asıl yanıt da aynı çıktıda olur; ikisi de döner.
        return if (kline) Uds.klineMessages(raw) else Uds.messages(Uds.frames(raw, ext))
    }

    /** Oturumu açık tutar (UDS 3E 00, KWP 3E 01). */
    fun testerPresent() = request(if (kline) "3E01" else "3E00", 2000)

    fun raw(line: String, timeoutMs: Int = 8000): String = cmd(line.trim(), timeoutMs)

    /**
     * Tüm tanı adreslerini TesterPresent ile yoklar. Bu, hiçbir şeyi değiştirmeyen zararsız bir
     * istektir. İlerleme 0..1, iptal için cancelled() true döner.
     */
    fun scan(progress: (Float, List<Module>) -> Unit, cancelled: () -> Boolean): List<Module> =
        if (kline) scanK(progress, cancelled) else scanCan(progress, cancelled)

    private fun scanCan(progress: (Float, List<Module>) -> Unit, cancelled: () -> Boolean): List<Module> {
        val found = LinkedHashMap<Long, Module>()
        // Kamyon/iş makinesinde servis cihazı adresi çoğu zaman F9; önce F1 sonra F9 denenir.
        val testers = if (heavy > 0) listOf(0xF1L, 0xF9L) else listOf(0xF1L)
        at("ATCRA")
        for ((pass, tester) in testers.withIndex()) {
            if (pass > 0 && found.isNotEmpty()) break
            if (ext) {
                at(String.format(Locale.ROOT, "ATCF18DA%02X00", tester)); at("ATCM1FFFFF00")
            } else {
                at("ATCF700"); at("ATCM700")
            }
            at("ATST19") // ~100 ms: yanıt vermeyen adreste uzun beklemesin
            val targets: List<Long> = if (ext) (0x00L..0xFFL).filter { it != tester }.map { 0x18DA0000L or (it shl 8) or tester }
                else (0x700L..0x7F7L).filter { it != 0x7DFL }
            for ((i, tx) in targets.withIndex()) {
                if (cancelled()) break
                if (ext) at(String.format(Locale.ROOT, "ATSH%06X", tx and 0xFFFFFF)) else at(String.format(Locale.ROOT, "ATSH%03X", tx))
                val raw = cmd("3E00", 3000)
                for (m in Uds.messages(Uds.frames(raw, ext))) {
                    if (m.from == tx) continue
                    // Yanıt TesterPresent'e ait mi (olumlu 7E ya da 3E için ret)?
                    val ours = m.bytes.firstOrNull() == 0x7E || (m.negative && m.bytes.getOrNull(1) == 0x3E)
                    if (!ours || found.values.any { it.rx == m.from }) continue
                    found[tx] = Module(tx, m.from, ext, Uds.guessName(tx, ext, heavy = heavy > 0))
                }
                val f = (pass + (i + 1f) / targets.size) / testers.size
                if (i % 4 == 0 || found.isNotEmpty()) progress(f, found.values.toList())
            }
        }
        at("ATCRA")
        progress(1f, found.values.toList())
        return found.values.toList()
    }

    /** K-line: yaygın adreslere tek tek "init" + TesterPresent. Her deneme ~1–3 sn sürer. */
    private fun scanK(progress: (Float, List<Module>) -> Unit, cancelled: () -> Boolean): List<Module> {
        val found = LinkedHashMap<Long, Module>()
        val targets = Uds.KNOWN_KWP.keys.toList()
        for ((i, a) in targets.withIndex()) {
            if (cancelled()) break
            val target = a.toLong()
            selectK(target, force = true)
            val replies = request("3E01", 6000).filter { it.from != 0xF1L }
            val r = replies.firstOrNull { it.from == target } ?: replies.firstOrNull()
            if (r != null && found.values.none { it.rx == r.from })
                found[target] = Module(target, r.from, false, Uds.guessName(target, false, kline = true), kline = true)
            progress((i + 1f) / targets.size, found.values.toList())
        }
        kTarget = null
        return found.values.toList()
    }

    /** Standart kimlik bilgilerini okur (desteklenmeyenler atlanır). */
    fun identify(m: Module): Map<String, String> {
        select(m)
        val out = LinkedHashMap<String, String>()
        if (m.kline) {
            // KWP2000 ReadEcuIdentification (1A)
            for ((opt, label) in listOf(0x97 to "Sistem adı", 0x90 to "Şasi no (VIN)", 0x91 to "Donanım numarası",
                0x94 to "Yazılım numarası", 0x9B to "Kalibrasyon", 0x80 to "Kimlik")) {
                val r = request(String.format(Locale.ROOT, "1A%02X", opt)).firstOrNull { it.from == m.rx } ?: continue
                if (r.negative || r.bytes.size < 3 || r.bytes[0] != 0x5A) continue
                val data = r.bytes.drop(2)
                val text = Uds.ascii(data).ifEmpty { Uds.hex(data.take(16)) }
                if (text.isNotBlank()) out[label] = text
            }
            return out
        }
        for ((did, label) in Uds.IDENT_DIDS) {
            val r = request(String.format(Locale.ROOT, "22%04X", did)).firstOrNull { it.from == m.rx } ?: continue
            if (r.negative || r.bytes.size < 4 || r.bytes[0] != 0x62) continue
            val data = r.bytes.drop(3)
            val text = when (did) {
                0xF186 -> when (data.firstOrNull()) { 1 -> "Varsayılan"; 2 -> "Programlama"; 3 -> "Genişletilmiş"; else -> Uds.hex(data) }
                else -> Uds.ascii(data).ifEmpty { Uds.hex(data) }
            }
            if (text.isNotBlank()) out[label] = text
        }
        return out
    }

    /** Arıza kodları: önce UDS 19 02, desteklenmezse KWP2000 18. */
    fun readDtcs(m: Module): Pair<List<ModuleDtc>?, String> {
        select(m)
        if (!m.kline) {
            val uds = request("1902FF").firstOrNull { it.from == m.rx }
            if (uds != null && !uds.negative && uds.bytes.firstOrNull() == 0x59) return Uds.dtcsUds(uds) to "UDS"
        }
        val kwp = request("1802FF00").firstOrNull { it.from == m.rx }
        if (kwp != null && !kwp.negative && kwp.bytes.firstOrNull() == 0x58) return Uds.dtcsKwp(kwp) to "KWP2000"
        val why = kwp?.let { Uds.explain(it) } ?: "Yanıt yok"
        return null to why
    }

    /**
     * Test keşfi: modülün desteklediği aktüatör, rutin ve veri kimliklerini bulur. Hiçbir şeyi çalıştırmaz.
     *  UDS:  2F DID 00 (denetimi modüle bırak) · 31 03 RID (rutin sonucu) · 22 DID (oku)
     *  KWP:  30 LID 01 (o anki durumu bildir) · 33 LID (rutin sonucu) · 21 LID (oku)
     * Desteklenmeyen kimliğe modül "aralık dışı" (31; KWP'de 12 de) döner; başka her yanıt "var" demektir.
     */
    fun discover(
        m: Module, kinds: Set<FoundKind>, range: IntRange,
        progress: (Float, List<FoundItem>) -> Unit, cancelled: () -> Boolean,
    ): DiscoverResult {
        val kwp = m.kline
        val ids = if (kwp) 0x00..0xFF else range
        select(m)
        at("ATST19") // ~100 ms; modüller desteklenmeyen kimliğe de hemen yanıt verir
        val notes = mutableListOf<String>()
        // Tanı oturumu: UDS genişletilmiş (03); KWP'de üreticiye göre 86 / 87 / 89
        var session: Int? = null
        var last: UdsMessage? = null
        for (s in if (kwp) listOf(0x86, 0x87, 0x89) else listOf(0x03)) {
            last = request(String.format(Locale.ROOT, "10%02X", s)).lastOrNull { it.from == m.rx && !(it.negative && it.nrc == 0x78) }
            if (last != null && !last.negative) { session = s; break }
        }
        if (session == null) notes += "Tanı oturumu açılmadı (${last?.let { Uds.explain(it) } ?: "yanıt yok"}); varsayılan oturumda tarandı."
        val notFound = if (kwp) setOf(0x31, 0x12) else setOf(0x31)
        val found = mutableListOf<FoundItem>()
        val order = FoundKind.values().filter { it in kinds }
        val total = order.size * (ids.last - ids.first + 1)
        var done = 0
        var lastTp = System.currentTimeMillis()
        for ((ki, kind) in order.withIndex()) {
            var sameNrc: Int? = null
            var sameCount = 0
            var silent = 0
            var stop: String? = null
            for (id in ids) {
                if (cancelled()) { stop = "İptal edildi."; break }
                if (System.currentTimeMillis() - lastTp > 1500) { testerPresent(); lastTp = System.currentTimeMillis() }
                val req = when (kind) {
                    FoundKind.IO -> if (kwp) String.format(Locale.ROOT, "30%02X01", id) else String.format(Locale.ROOT, "2F%04X00", id)
                    FoundKind.ROUTINE -> if (kwp) String.format(Locale.ROOT, "33%02X", id) else String.format(Locale.ROOT, "3103%04X", id)
                    FoundKind.DATA -> if (kwp) String.format(Locale.ROOT, "21%02X", id) else String.format(Locale.ROOT, "22%04X", id)
                }
                val r = request(req, 2000).lastOrNull { it.from == m.rx && !(it.negative && it.nrc == 0x78) }
                done++
                if (r == null) {
                    if (++silent >= 40 && found.none { it.kind == kind }) { stop = "Modül yanıt vermiyor."; break }
                } else {
                    silent = 0
                    val nrc = if (r.negative) r.nrc else null
                    if (nrc == 0x11) { stop = "Modül bu servisi desteklemiyor."; break }
                    if ((nrc == 0x7F || nrc == 0x80) && id == ids.first) { stop = "Bu servis için başka oturum gerekiyor."; break }
                    if (nrc !in notFound) {
                        found += FoundItem(kind, id, r.bytes, nrc, kwp)
                        // Her kimliğe aynı reddi veriyorsa (ör. güvenlik kilidi önce kontrol ediliyorsa) liste anlamsızdır
                        if (nrc != null && nrc == sameNrc) sameCount++ else { sameNrc = nrc; sameCount = 1 }
                        if (nrc != null && sameCount >= 24) {
                            found.removeAll { it.kind == kind && it.nrc == nrc }
                            stop = "Modül her kimliğe aynı reddi veriyor: ${Uds.NRC[nrc] ?: "NRC"}. Önce bu engel aşılmalı (ör. güvenlik erişimi)."
                            break
                        }
                    } else { sameNrc = null; sameCount = 0 }
                }
                if (done % 16 == 0) progress(done.toFloat() / total, found.toList())
            }
            if (stop != null) notes += "${kind.code(kwp)}: $stop"
            if (cancelled()) break
            done = (ki + 1) * (ids.last - ids.first + 1)
        }
        request(if (kwp) "1081" else "1001")
        at("ATST7D")
        progress(1f, found.toList())
        return DiscoverResult(found, notes.joinToString("\n"), session)
    }

    fun clearDtcs(m: Module): String {
        select(m)
        if (!m.kline) {
            val r = request("14FFFFFF", 10000).firstOrNull { it.from == m.rx }
            if (r != null && !r.negative) return "Silindi."
        }
        val k = request("14FF00", 10000).firstOrNull { it.from == m.rx }
        if (k != null && !k.negative) return "Silindi (KWP)."
        return k?.let { Uds.explain(it) } ?: "Yanıt yok."
    }
}

/** Kullanıcının kaydettiği test / komut dizisi (ör. "ABS pompası testi"). */
data class TestTemplate(val name: String, val steps: List<String>, val danger: Boolean, val note: String = "")

object Templates {
    /** Standart (üreticiden bağımsız) UDS işlemleri. Değerler kullanıcı tarafından doldurulur. */
    val BUILTIN = listOf(
        TestTemplate("Genişletilmiş oturum (10 03)", listOf("1003"), false,
            "Çoğu test ve aktüatör komutu bu oturumu ister."),
        TestTemplate("Varsayılan oturuma dön (10 01)", listOf("1001"), false),
        TestTemplate("Güvenlik tohumu iste (27 01)", listOf("1003", "2701"), false,
            "Modülün verdiği seed gösterilir. Anahtarı (key) hesaplama algoritması üreticiye özeldir."),
        TestTemplate("Aktüatör çalıştır (2F DID 03 değer)", listOf("1003", "2F{DID}03{DEĞER}"), true,
            "DID ve değer üreticiye özeldir (servis kılavuzu). Komut kısa süreli denetimi devralır."),
        TestTemplate("Aktüatörü bırak (2F DID 00)", listOf("2F{DID}00"), false, "Denetimi modüle geri verir."),
        TestTemplate("Rutin başlat (31 01 RID)", listOf("1003", "3101{RID}"), true,
            "ABS hava alma, DPF rejenerasyonu, gaz kelebeği öğrenme gibi işlemler rutinlerdir. RID üreticiye özeldir."),
        TestTemplate("Rutin sonucu (31 03 RID)", listOf("3103{RID}"), false),
        TestTemplate("Rutini durdur (31 02 RID)", listOf("3102{RID}"), false),
        TestTemplate("Veri oku (22 DID)", listOf("22{DID}"), false),
        TestTemplate("Modülü yeniden başlat (11 01)", listOf("1101"), true,
            "Yalnızca motor kapalı ve araç dururken. Bazı modüller bu sırada uyarı lambaları yakar."),
    )

    /** K-line KWP2000 (ISO 14230-3) karşılıkları: kimlikler 1 baytlık yerel kimliktir (LID). */
    val BUILTIN_KWP = listOf(
        TestTemplate("Tanı oturumu (10 86)", listOf("1086"), false, "Oturum baytı üreticiye göre 86, 87 ya da 89 olabilir; test keşfi doğrusunu bulur."),
        TestTemplate("Varsayılan oturuma dön (10 81)", listOf("1081"), false),
        TestTemplate("Güvenlik tohumu iste (27 01)", listOf("2701"), false,
            "Modülün verdiği seed gösterilir. Anahtarı (key) hesaplama algoritması üreticiye özeldir."),
        TestTemplate("Çıkış kontrolü (30 LID 07 değer)", listOf("30{LID}07{DEĞER}"), true,
            "LID ve değer üreticiye özeldir. 07 = kısa süreli ayar; bitince 30 LID 00 ile bırak."),
        TestTemplate("Çıkışı bırak (30 LID 00)", listOf("30{LID}00"), false, "Denetimi modüle geri verir."),
        TestTemplate("Rutin başlat (31 LID)", listOf("31{LID}"), true),
        TestTemplate("Rutin sonucu (33 LID)", listOf("33{LID}"), false),
        TestTemplate("Rutini durdur (32 LID)", listOf("32{LID}"), false),
        TestTemplate("Veri oku (21 LID)", listOf("21{LID}"), false),
        TestTemplate("Modülü yeniden başlat (11 01)", listOf("1101"), true,
            "Yalnızca motor kapalı ve araç dururken."),
    )

    fun fill(step: String, fields: Map<String, String>): String {
        var s = step
        fields.forEach { (k, v) -> s = s.replace("{$k}", v.replace(" ", "").uppercase(Locale.ROOT)) }
        return s
    }

    fun fieldsOf(t: TestTemplate) = t.steps.flatMap { Regex("\\{([^}]+)\\}").findAll(it).map { m -> m.groupValues[1] } }.distinct()

    private fun encode(list: List<TestTemplate>): String {
        val arr = org.json.JSONArray()
        list.forEach { t ->
            arr.put(org.json.JSONObject().put("name", t.name).put("danger", t.danger).put("note", t.note)
                .put("steps", org.json.JSONArray(t.steps)))
        }
        return arr.toString()
    }

    fun load(json: String?): List<TestTemplate> = try {
        val arr = org.json.JSONArray(json ?: "[]")
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val st = o.getJSONArray("steps")
            TestTemplate(o.getString("name"), (0 until st.length()).map { st.getString(it) }, o.optBoolean("danger"), o.optString("note"))
        }
    } catch (_: Exception) { emptyList() }

    fun save(list: List<TestTemplate>) = encode(list)
}
