package com.kiriko.obd

import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

// =====================================================================  Dondurulmuş kare (Mod 02)

/** Arıza kaydedildiği andaki değerler. dtc null ve values boş: araçta kayıtlı kare yok. */
data class FreezeFrame(val dtc: String?, val values: Map<Int, Double>, val at: Long)

// =====================================================================  Mod 06 (emisyon test sonuçları)

data class MonitorTest(val mid: Int, val tid: Int, val unit: Int, val value: Int, val min: Int, val max: Int) {
    val pass get() = value in min..max
    val name get() = Mode06.midName(mid)
    val scaled get() = Mode06.scale(unit, value)
    val scaledMin get() = Mode06.scale(unit, min)
    val scaledMax get() = Mode06.scale(unit, max)
}

object Mode06 {
    /** CAN biçimi: 46 [MID TID UASID değer(2) min(2) maks(2)]… — 9 baytlık kayıtlar. */
    fun parse(reply: String?): List<MonitorTest> {
        val out = mutableListOf<MonitorTest>()
        for (raw in Elm.joined(reply)) {
            val line = if (raw.length > 2 && raw[1] == ':') raw.substring(2) else raw
            if (!line.startsWith("46") || !line.matches(Regex("[0-9A-F]+"))) continue
            val b = line.substring(2).chunked(2).filter { it.length == 2 }.map { it.toInt(16) }
            var i = 0
            while (i + 9 <= b.size) {
                out += MonitorTest(b[i], b[i + 1], b[i + 2], b[i + 3] shl 8 or b[i + 4], b[i + 5] shl 8 or b[i + 6], b[i + 7] shl 8 or b[i + 8])
                i += 9
            }
            if (out.isNotEmpty()) break
        }
        return out
    }

    /** "46 00 C0 00 00 01" gibi destek maskesinden MID listesi (00, 20, … sayfası). */
    fun supported(reply: String?, page: Int): List<Int> {
        val head = String.format(Locale.ROOT, "46%02X", page)
        for (line in Elm.lines(reply)) {
            val l = if (line.length > 2 && line[1] == ':') line.substring(2) else line
            if (!l.startsWith(head) || l.length < 12) continue
            val mask = IntArray(4) { l.substring(4 + it * 2, 6 + it * 2).toInt(16) }
            return (1..32).filter { Elm.supports(mask, it) }.map { page + it }
        }
        return emptyList()
    }

    /** SAE J1979 birim/ölçek kodları (UASID) — yaygın olanlar. */
    private val UNITS: Map<Int, Pair<Double, String>> = mapOf(
        0x01 to (1.0 to ""), 0x02 to (0.1 to ""), 0x03 to (0.01 to ""), 0x04 to (0.001 to ""),
        0x05 to (0.0000305 to ""), 0x06 to (0.000305 to ""), 0x07 to (0.25 to "rpm"), 0x08 to (0.01 to "km/sa"),
        0x09 to (1.0 to "km/sa"), 0x0A to (0.000122 to "V"), 0x0B to (0.001 to "V"), 0x0C to (0.01 to "V"),
        0x0D to (0.00390625 to "mA"), 0x0E to (0.001 to "A"), 0x0F to (0.01 to "A"), 0x10 to (1.0 to "ms"),
        0x11 to (100.0 to "ms"), 0x12 to (1.0 to "sn"), 0x13 to (1.0 to "mΩ"), 0x14 to (1.0 to "Ω"), 0x15 to (1.0 to "kΩ"),
        0x17 to (0.01 to "kPa"), 0x18 to (0.0117 to "kPa"), 0x19 to (0.079 to "kPa"), 0x1A to (1.0 to "kPa"),
        0x1B to (10.0 to "kPa"), 0x1C to (0.01 to "°"), 0x1D to (0.5 to "°"), 0x1E to (0.0000305 to "λ"),
        0x1F to (0.05 to "hava/yakıt"), 0x20 to (0.0039062 to "oran"), 0x21 to (0.001 to "Hz"), 0x22 to (1.0 to "Hz"),
        0x23 to (1.0 to "kHz"), 0x24 to (1.0 to "adet"), 0x25 to (1.0 to "km"),
    )

    fun scale(unit: Int, raw: Int): String {
        if (unit == 0x16) return String.format(Locale.ROOT, "%.1f °C", raw * 0.1 - 40)
        val (k, u) = UNITS[unit] ?: return "$raw"
        val v = raw * k
        val text = if (k >= 1) v.roundToInt().toString() else String.format(Locale.ROOT, if (k >= 0.01) "%.2f" else "%.4f", v)
        return if (u.isEmpty()) text else "$text $u"
    }

    fun midName(mid: Int): String = when (mid) {
        in 0x01..0x08 -> "O₂ sensörü B${(mid - 1) / 4 + 1}S${(mid - 1) % 4 + 1}"
        0x21 -> "Katalizör B1"; 0x22 -> "Katalizör B2"; 0x31 -> "EGR / VVT B1"; 0x32 -> "EGR / VVT B2"
        0x35 -> "VVT B1"; 0x36 -> "VVT B2"; 0x39 -> "EVAP kaçak (0,150\")"; 0x3A -> "EVAP kaçak (0,090\")"
        0x3B -> "EVAP kaçak (0,040\")"; 0x3C -> "EVAP kaçak (0,020\")"; 0x3D -> "Buharlaşma tahliye akışı"
        in 0x41..0x48 -> "O₂ ısıtıcısı B${(mid - 0x41) / 4 + 1}S${(mid - 0x41) % 4 + 1}"
        0x61 -> "Isıtmalı katalizör B1"; 0x62 -> "Isıtmalı katalizör B2"; 0x71 -> "İkincil hava 1"; 0x72 -> "İkincil hava 2"
        0x81 -> "Yakıt sistemi B1"; 0x82 -> "Yakıt sistemi B2"; 0x85 -> "Turbo basıncı B1"; 0x86 -> "Turbo basıncı B2"
        0x90 -> "NOx emici B1"; 0x98 -> "NOx katalizör B1"; 0x99 -> "NOx katalizör B2"
        0xA1 -> "Tekleme (genel)"; in 0xA2..0xAD -> "Tekleme silindir ${mid - 0xA1}"
        0xB0 -> "Partikül filtresi B1"; 0xB1 -> "Partikül filtresi B2"
        else -> String.format(Locale.ROOT, "Test grubu %02X", mid)
    }

    fun tidName(mid: Int, tid: Int): String = when {
        mid in 0xA1..0xAD && tid == 0x0B -> "Son 10 sürüşte tekleme (ortalama)"
        mid in 0xA1..0xAD && tid == 0x0C -> "Son sürüşte tekleme sayısı"
        else -> String.format(Locale.ROOT, "Test %02X", tid)
    }
}

/** Mod 09 bilgileri: kalibrasyon kimlikleri, doğrulama numaraları, beyin adı. */
data class VehicleInfo(val calIds: List<String> = emptyList(), val cvns: List<String> = emptyList(), val ecuName: String? = null,
    /** Kamyon: J1939 bileşen ve yazılım kimliği. */
    val component: String? = null, val software: String? = null)

object Mode09 {
    fun ascii(bytes: List<Int>) = bytes.filter { it in 0x20..0x7E }.map { it.toChar() }.joinToString("").trim()

    /** "49 00 54 40 00 00" → desteklenen PID'ler. */
    fun supported(reply: String?): Set<Int> {
        for (line in Elm.lines(reply)) {
            val l = if (line.length > 2 && line[1] == ':') line.substring(2) else line
            if (!l.startsWith("4900") || l.length < 12) continue
            val mask = IntArray(4) { l.substring(4 + it * 2, 6 + it * 2).toInt(16) }
            return (1..32).filter { Elm.supports(mask, it) }.toSet()
        }
        return emptySet()
    }

    fun calIds(bytes: List<Int>?) = bytes.orEmpty().chunked(16).map { ascii(it) }.filter { it.isNotEmpty() }
    fun cvns(bytes: List<Int>?) = bytes.orEmpty().chunked(4).filter { it.size == 4 }.map { c -> c.joinToString("") { String.format(Locale.ROOT, "%02X", it) } }
}

// =====================================================================  Akü ve şarj testi

data class BatteryTest(
    val phase: Int? = null,
    val rest: Double? = null,
    val crankMin: Double? = null,
    val crank: List<Pair<Long, Double>> = emptyList(),
    val charge: Double? = null,
    val loaded: Double? = null,
    val note: String? = null,
)

/** Sonuç satırı: başlık, açıklama, düzey (0 iyi, 1 dikkat, 2 kötü). */
data class Verdict(val title: String, val text: String, val level: Int)

object Battery {
    /** 24 V sistemlerde değer yarıya indirilip 12 V eşikleriyle karşılaştırılır. */
    private fun v12(v: Double, heavy: Boolean) = if (heavy || v > 18) v / 2 else v

    fun soc(v12: Double): Int = when {
        v12 >= 12.65 -> 100; v12 <= 11.9 -> 0
        else -> ((v12 - 11.9) / (12.65 - 11.9) * 100).roundToInt()
    }

    fun evaluate(b: BatteryTest, heavy: Boolean): List<Verdict> {
        val out = mutableListOf<Verdict>()
        b.rest?.let { raw ->
            val v = v12(raw, heavy)
            out += when {
                v > 13.0 -> Verdict("Dinlenme voltajı", f(raw) + " V — motor çalışıyor ya da yüzey şarjı var; motoru kapatıp 10 dk bekleyip tekrar ölç.", 1)
                v >= 12.5 -> Verdict("Dinlenme voltajı", f(raw) + " V — akü dolu (yaklaşık %${soc(v)}).", 0)
                v >= 12.2 -> Verdict("Dinlenme voltajı", f(raw) + " V — akü yarı dolu (yaklaşık %${soc(v)}). Uzun yol ya da şarj cihazı iyi gelir.", 1)
                else -> Verdict("Dinlenme voltajı", f(raw) + " V — akü boş (yaklaşık %${soc(v)}). Şarj edip yeniden test et; tutmuyorsa akü bitmiştir.", 2)
            }
        }
        b.crankMin?.let { raw ->
            val v = v12(raw, heavy)
            out += when {
                v >= 10.0 -> Verdict("Marş anı", f(raw) + " V'a düştü — akü marşı rahat çeviriyor.", 0)
                v >= 9.6 -> Verdict("Marş anı", f(raw) + " V'a düştü — kabul edilebilir; soğukta zorlanabilir.", 1)
                else -> Verdict("Marş anı", f(raw) + " V'a düştü — akü zayıf ya da marş motoru/kablo bağlantısı çok akım çekiyor.", 2)
            }
        }
        b.charge?.let { raw ->
            val v = v12(raw, heavy)
            out += when {
                v < 13.2 -> Verdict("Şarj (rölanti)", f(raw) + " V — şarj yok ya da çok düşük. Alternatör, kayış ve kabloları kontrol ettir.", 2)
                v > 14.9 -> Verdict("Şarj (rölanti)", f(raw) + " V — aşırı şarj. Konjektör (voltaj regülatörü) arızalı olabilir; akü kaynatır.", 2)
                else -> Verdict("Şarj (rölanti)", f(raw) + " V — şarj normal.", 0)
            }
        }
        b.loaded?.let { raw ->
            val v = v12(raw, heavy)
            out += when {
                v < 13.0 -> Verdict("Yük altında şarj", f(raw) + " V — alternatör yükü taşıyamıyor (farlar/klima açıkken düşüyor).", 2)
                v < 13.4 -> Verdict("Yük altında şarj", f(raw) + " V — sınırda; alternatör yorgun olabilir.", 1)
                else -> Verdict("Yük altında şarj", f(raw) + " V — alternatör yükü karşılıyor.", 0)
            }
        }
        return out
    }

    private fun f(v: Double) = String.format(Locale.forLanguageTag("tr"), "%.2f", v)
}

// =====================================================================  Performans ölçümü

data class PerfState(
    val phase: Phase = Phase.WAIT_STOP,
    val elapsed: Double = 0.0,
    val distance: Double = 0.0,
    val speed: Double = 0.0,
    val t60: Double? = null,
    val t100: Double? = null,
    val t200m: Double? = null,
    val t400m: Double? = null,
    val v400m: Double? = null,
    val t80120: Double? = null,
    val peakKw: Double? = null,
    val maxSpeed: Double = 0.0,
) {
    enum class Phase { WAIT_STOP, READY, RUNNING, DONE }
}

/**
 * Hız örneklerinden 0–60, 0–100, 200 m / 400 m ve 80–120 süresini ölçer (doğrusal ara değerleme).
 * mass (kg) verilirse tepe gücü kabaca m·a·v ile tahmin eder (rüzgar ve sürtünme hariç).
 */
class PerfRun(private val mass: Double?) {
    var state = PerfState(); private set
    private var t0 = 0L
    private var lastT = 0L
    private var lastV = 0.0
    private var t80: Double? = null
    private var accelRef: Pair<Long, Double>? = null

    fun feed(t: Long, kmh: Double) {
        val s = state
        when (s.phase) {
            PerfState.Phase.WAIT_STOP, PerfState.Phase.DONE -> {
                if (s.phase == PerfState.Phase.WAIT_STOP && kmh <= 1.0) state = s.copy(phase = PerfState.Phase.READY, speed = kmh)
                else state = s.copy(speed = kmh)
            }
            PerfState.Phase.READY -> {
                if (kmh > 1.0) {
                    // Kalkış anı: son durma örneğiyle bu örnek arasında
                    t0 = if (lastT > 0) lastT else t
                    state = PerfState(phase = PerfState.Phase.RUNNING, speed = kmh)
                    accelRef = t0 to 0.0
                    step(t, kmh)
                } else state = s.copy(speed = kmh)
            }
            PerfState.Phase.RUNNING -> step(t, kmh)
        }
        lastT = t; lastV = kmh
    }

    private fun sec(t: Long) = (t - t0) / 1000.0

    private fun step(t: Long, v: Double) {
        var s = state
        val pt = sec(lastT).coerceAtLeast(0.0); val ct = sec(t)
        val pv = if (s.elapsed == 0.0 && s.distance == 0.0) 0.0 else lastV
        val prevDist = s.distance
        val dist = prevDist + (pv + v) / 2 / 3.6 * (ct - pt)
        fun cross(target: Double): Double? = if (pv < target && v >= target) pt + (target - pv) / (v - pv) * (ct - pt) else null
        fun crossD(target: Double): Pair<Double, Double>? = if (prevDist < target && dist >= target) {
            val k = (target - prevDist) / (dist - prevDist)
            (pt + k * (ct - pt)) to (pv + k * (v - pv))
        } else null
        s = s.copy(elapsed = ct, distance = dist, speed = v, maxSpeed = max(s.maxSpeed, v))
        if (s.t60 == null) cross(60.0)?.let { s = s.copy(t60 = it) }
        if (s.t100 == null) cross(100.0)?.let { s = s.copy(t100 = it) }
        if (t80 == null) cross(80.0)?.let { t80 = it }
        if (s.t80120 == null && t80 != null) cross(120.0)?.let { s = s.copy(t80120 = it - t80!!) }
        if (s.t200m == null) crossD(200.0)?.let { s = s.copy(t200m = it.first) }
        if (s.t400m == null) crossD(400.0)?.let { s = s.copy(t400m = it.first, v400m = it.second) }
        // Güç: en az 0,4 sn aralıklı iki örnekten ivme
        if (mass != null) {
            val ref = accelRef
            if (ref != null && t - ref.first >= 400) {
                val a = (v - ref.second) / 3.6 / ((t - ref.first) / 1000.0)
                val kw = mass * a * ((v + ref.second) / 2 / 3.6) / 1000
                if (kw > (s.peakKw ?: 0.0)) s = s.copy(peakKw = kw)
                accelRef = t to v
            }
        }
        // Bitti: 400 m ve 100 km/sa geçildi ya da araç belirgin yavaşladı
        val done = (s.t400m != null && s.t100 != null) || (s.maxSpeed - v > 10) || ct > 60
        state = if (done) s.copy(phase = PerfState.Phase.DONE) else s
    }
}

// =====================================================================  Uyarılar

data class AlertConfig(
    val enabled: Boolean = true,
    val coolantMax: Double = 108.0,
    val voltMin: Double = 11.8,
    val rpmMax: Double = 0.0,
    val newDtc: Boolean = true,
    val sound: Boolean = true,
)

object Alerts {
    /** Etkin uyarılar (her biri kısa bir cümle). prevDtc: bağlantıdaki ilk kod sayısı. */
    fun evaluate(s: ObdState, c: AlertConfig, prevDtc: Int?): List<String> {
        if (!c.enabled || !s.connected) return emptyList()
        val out = mutableListOf<String>()
        val rpm = s.values[Pids.RPM] ?: 0.0
        val coolant = s.values[Pids.COOLANT]
        if (coolant != null && coolant >= c.coolantMax) out += "Hararet: soğutma suyu ${coolant.roundToInt()} °C"
        s.voltage?.let { raw ->
            val v = if (s.heavy || raw > 18) raw / 2 else raw
            val shown = String.format(Locale.forLanguageTag("tr"), "%.1f V", raw)
            if (rpm > 500 && v < 12.8) out += "Şarj yok: motor çalışırken akü $shown"
            else if (v < c.voltMin) out += "Akü düşük: $shown"
            else if (v > 15.2) out += "Aşırı şarj: $shown"
        }
        if (c.rpmMax > 0 && rpm >= c.rpmMax) out += "Devir sınırı aşıldı: ${rpm.roundToInt()} rpm"
        if (s.heavy) {
            val oil = s.jValues[J1939.OIL_P]
            if (oil != null && rpm > 500 && oil < 70) out += "Yağ basıncı düşük: ${oil.roundToInt()} kPa"
            if (s.jLamps?.red == true) out += "Kırmızı STOP lambası yandı"
        }
        if (c.newDtc && prevDtc != null) {
            val now = if (s.heavy) s.jActive?.size else (s.stored.orEmpty() + s.pending.orEmpty()).distinct().size
            if (now != null && now > prevDtc) out += "Yeni arıza kodu kaydedildi"
        }
        return out
    }
}

// =====================================================================  Güvenlik erişimi (27)

enum class KeyAlgo(val title: String, val needsParam: Boolean, val help: String) {
    MANUAL("Elle anahtar", false, "Tohumu (seed) gösterir; anahtarı servis yazılımından ya da kılavuzdan bulup sen girersin."),
    XOR("Tohum XOR maske", true, "Her bayt maskeyle XOR'lanır (maske kısaysa tekrarlanır). Ör. maske 5A."),
    ADD("Tohum + sabit", true, "Tohum tek sayı gibi alınır, sabit eklenir (taşma atılır). Ör. sabit 01 00."),
    NOT("Tohumun tersi (NOT)", false, "Her bit ters çevrilir (FF − bayt)."),
    SAME("Tohumun aynısı", false, "Bazı modüller anahtar olarak tohumun kendisini kabul eder."),
}

object SeedKey {
    fun key(seed: List<Int>, algo: KeyAlgo, param: List<Int>): List<Int>? = when (algo) {
        KeyAlgo.MANUAL -> null
        KeyAlgo.SAME -> seed
        KeyAlgo.NOT -> seed.map { it xor 0xFF }
        KeyAlgo.XOR -> if (param.isEmpty()) null else seed.mapIndexed { i, b -> b xor param[i % param.size] }
        KeyAlgo.ADD -> if (param.isEmpty()) null else {
            val out = seed.toMutableList()
            var carry = 0
            for (i in out.indices.reversed()) {
                val p = param.getOrElse(param.size - (out.size - i)) { 0 }
                val v = out[i] + p + carry
                out[i] = v and 0xFF; carry = v shr 8
            }
            out
        }
    }

    fun nrcText(nrc: Int) = when (nrc) {
        0x35 -> "Anahtar yanlış. Çok sayıda hatalı denemede modül 10 dakikaya kadar kilitlenir."
        0x36 -> "Deneme hakkı bitti — modül kilitlendi. Kontağı kapatıp 10 dakika bekle."
        0x37 -> "Bekleme süresi dolmadı (önceki hatalı deneme). 10 dakika bekleyip tekrar dene."
        0x12 -> "Bu güvenlik seviyesi desteklenmiyor; başka seviye dene (01, 03, 05, 11…)."
        0x22, 0x24 -> "Koşullar uygun değil ya da sıra hatalı: önce tanı oturumunu aç, sonra tohum iste."
        0x7F, 0x7E -> "Bu oturumda güvenlik erişimi yok; önce genişletilmiş oturumu (10 03) aç."
        else -> Uds.NRC[nrc] ?: String.format(Locale.ROOT, "Modül reddetti (NRC %02X).", nrc)
    }
}

// =====================================================================  J1939 DM7 / DM30 (test sonuçları)

data class ScaledTest(val tid: Int, val spn: Int, val fmi: Int, val slot: Int, val value: Int, val max: Int, val min: Int) {
    val pass get() = value == 0xFFFF || (value in min..max)
}

object Dm30 {
    /** DM7 komutu: TID 247 = SPN için tüm sonuçlar (DM30), FMI 31. */
    fun dm7(spn: Int, tid: Int = 247, fmi: Int = 31): String =
        listOf(tid, spn and 0xFF, spn shr 8 and 0xFF, (spn shr 16 and 0x07) shl 5 or (fmi and 0x1F), 0xFF, 0xFF, 0xFF, 0xFF)
            .joinToString("") { String.format(Locale.ROOT, "%02X", it) }

    fun parse(data: List<Int>): List<ScaledTest> = data.chunked(12).filter { it.size == 12 }.map { b ->
        ScaledTest(b[0], b[1] or (b[2] shl 8) or ((b[3] and 0xE0) shl 11), b[3] and 0x1F, b[4] or (b[5] shl 8),
            b[6] or (b[7] shl 8), b[8] or (b[9] shl 8), b[10] or (b[11] shl 8))
    }
}

// =====================================================================  Çoklu PID grupları

object PidGroups {
    /** CAN'da tek istekte (tek çerçeve: 41 + [PID değer]… ≤ 7 bayt, ≤ 6 PID) okunabilecek gruplar. */
    fun of(pids: List<Int>): List<List<Int>> {
        val out = mutableListOf<List<Int>>()
        var cur = mutableListOf<Int>(); var size = 1
        for (p in pids) {
            val w = 1 + (Pids.BY_ID[p]?.width ?: 1)
            if (cur.isNotEmpty() && (size + w > 7 || cur.size >= 6)) { out += cur; cur = mutableListOf(); size = 1 }
            cur += p; size += w
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }
}

// =====================================================================  ELM327 köprüsü (diğer uygulamalar için)

/**
 * Diğer uygulamaların (Kiriko HUD Pro, Kiriko Dash, Torque…) bağlanabileceği sahte ELM327.
 * Asıl adaptör Kiriko OBD'de kalır; buradan yalnızca son okunan değerler döner (salt okunur:
 * kod silme ve modül komutları geçirilmez).
 */
class ElmEmulator(private val source: () -> ObdState) {
    private var echo = true
    private var headers = false
    private var spaces = true
    private var linefeed = false

    private fun h(v: Int) = String.format(Locale.ROOT, "%02X", v and 0xFF)
    private fun join(b: List<Int>) = b.joinToString(if (spaces) " " else "") { h(it) }
    private val end get() = if (linefeed) "\r\n" else "\r"

    /** Değeri tekrar OBD baytlarına çevirir. */
    private fun encode(pid: Int, s: ObdState): List<Int>? {
        fun two(x: Double) = x.roundToInt().coerceIn(0, 0xFFFF).let { listOf(it shr 8, it and 0xFF) }
        fun one(x: Double) = listOf(x.roundToInt().coerceIn(0, 255))
        val v = s.values[pid]
        return when (pid) {
            0x42 -> (v ?: s.voltage)?.let { two(it * 1000) }
            0x5E -> (v ?: s.fuelRate)?.let { two(it * 20) }
            else -> v?.let {
                when (pid) {
                    0x04, 0x11, 0x2F, 0x2C, 0x2E, 0x45, 0x47, 0x49, 0x4A, 0x4C, 0x5A -> one(it * 2.55)
                    0x05, 0x0F, 0x46, 0x5C -> one(it + 40)
                    0x0B, 0x0D, 0x33 -> one(it)
                    0x0C -> two(it * 4)
                    0x0E -> one((it + 64) * 2)
                    0x10 -> two(it * 100)
                    0x1F, 0x21, 0x31, 0x4D, 0x4E -> two(it)
                    0x06, 0x07, 0x08, 0x09 -> one(it * 1.28 + 128)
                    0x61, 0x62 -> one(it + 125)
                    else -> null
                }
            }
        }
    }

    private fun supported(s: ObdState) = (1..0x7F).filter { it % 0x20 != 0 && (it == 0x01 || encode(it, s) != null) }.toSet()

    private fun mask(page: Int, sup: Set<Int>): List<Int> {
        val bytes = IntArray(4)
        for (off in 1..32) {
            val pid = page + off
            val on = if (off == 32) sup.any { it > pid } else pid in sup
            if (on) bytes[(off - 1) / 8] = bytes[(off - 1) / 8] or (0x80 ushr ((off - 1) % 8))
        }
        return bytes.toList()
    }

    /** Başlıksız / başlıklı tek ya da çok çerçeveli CAN yanıtı. */
    private fun frame(payload: List<Int>): String {
        val id = "7E8"
        val sp = if (spaces) " " else ""
        if (payload.size <= 7) return (if (headers) "$id$sp${h(payload.size)}$sp" else "") + join(payload) + end
        val out = StringBuilder()
        if (headers) {
            out.append("$id$sp${h(0x10 or (payload.size shr 8))}$sp${h(payload.size)}$sp").append(join(payload.take(6))).append(end)
            var seq = 1; var i = 6
            while (i < payload.size) { out.append("$id$sp${h(0x20 or (seq and 0xF))}$sp").append(join(payload.drop(i).take(7))).append(end); seq++; i += 7 }
        } else {
            out.append(String.format(Locale.ROOT, "%03X", payload.size)).append(end)
            out.append("0:$sp").append(join(payload.take(6))).append(end)
            var seq = 1; var i = 6
            while (i < payload.size) { out.append("${Integer.toHexString(seq and 0xF).uppercase(Locale.ROOT)}:$sp").append(join(payload.drop(i).take(7))).append(end); seq++; i += 7 }
        }
        return out.toString()
    }

    private fun dtcBytes(code: String): List<Int> {
        val sys = "PCBU".indexOf(code[0]).coerceAtLeast(0)
        val n = code.substring(1).toInt(16)
        return listOf(sys shl 6 or (n shr 8), n and 0xFF)
    }

    /** Tek komut satırı → yanıt (istem ">" eklenmez). */
    fun handle(line: String): String {
        val c = line.uppercase(Locale.ROOT).replace(" ", "").trim()
        val echoed = if (echo && c.isNotEmpty()) line.trim() + end else ""
        return echoed + answer(c) + end
    }

    private fun answer(c: String): String {
        val s = source()
        if (c.isEmpty()) return ""
        if (c.startsWith("AT")) {
            val a = c.substring(2)
            return when {
                a == "Z" || a == "WS" -> { echo = true; headers = false; spaces = true; linefeed = false; end + "ELM327 v1.5" }
                a == "D" -> { headers = false; spaces = true; "OK" }
                a == "I" -> "ELM327 v1.5"
                a == "@1" -> "KIRIKO OBD BRIDGE"
                a == "RV" -> s.voltage?.let { String.format(Locale.ROOT, "%.1fV", it) } ?: "0.0V"
                a == "DP" -> "AUTO, ISO 15765-4 (CAN 11/500)"
                a == "DPN" -> "A6"
                a == "E0" -> { echo = false; "OK" }
                a == "E1" -> { echo = true; "OK" }
                a == "H0" -> { headers = false; "OK" }
                a == "H1" -> { headers = true; "OK" }
                a == "S0" -> { spaces = false; "OK" }
                a == "S1" -> { spaces = true; "OK" }
                a == "L0" -> { linefeed = false; "OK" }
                a == "L1" -> { linefeed = true; "OK" }
                else -> "OK"
            }
        }
        if (!s.connected) return "NO DATA"
        if (!c.matches(Regex("[0-9A-F]+"))) return "?"
        val req = if (c.length % 2 == 1) c.dropLast(1) else c   // "010C1": yanıt sayısı eki
        val mode = req.take(2)
        return when (mode) {
            "01" -> {
                val pids = req.drop(2).chunked(2).map { it.toInt(16) }
                if (pids.isEmpty()) return "?"
                val sup = supported(s)
                val out = mutableListOf(0x41)
                for (p in pids) {
                    val data = if (p % 0x20 == 0) mask(p, sup) else if (p == 0x01) listOf(
                        (if (s.mil == true) 0x80 else 0) or (s.dtcCount ?: 0).coerceAtMost(0x7F), 0x07, 0x65, 0x00) else encode(p, s)
                    if (data != null) { out += p; out += data }
                }
                if (out.size == 1) "NO DATA" else frame(out).trimEnd()
            }
            "03" -> {
                val codes = (if (s.heavy) emptyList() else s.stored.orEmpty())
                frame(listOf(0x43, codes.size) + codes.flatMap { dtcBytes(it) }).trimEnd()
            }
            "07" -> frame(listOf(0x47, s.pending.orEmpty().size) + s.pending.orEmpty().flatMap { dtcBytes(it) }).trimEnd()
            "09" -> if (req == "0902" && s.vin != null) frame(listOf(0x49, 0x02, 0x01) + s.vin.map { it.code }).trimEnd() else "NO DATA"
            else -> "NO DATA"
        }
    }
}
