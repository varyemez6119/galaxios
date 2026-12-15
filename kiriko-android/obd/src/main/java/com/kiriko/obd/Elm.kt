package com.kiriko.obd

import java.util.Locale

/** ELM327 yanıtlarını çözen saf fonksiyonlar (birim testli). */
object Elm {
    private val NOISE = Regex("SEARCHING\\.\\.\\.|BUSINIT:?\\.*(OK)?|\\s")

    /** Yanıt satırlarını boşluksuz, büyük harfli hale getirir. */
    fun lines(reply: String?): List<String> =
        reply.orEmpty().uppercase(Locale.ROOT).split(Regex("[\\r\\n]+"))
            .map { it.replace(NOISE, "") }.filter { it.isNotEmpty() }

    /** Adaptör hata/boş yanıtı mı ("NO DATA", "UNABLE TO CONNECT", "?" …). */
    fun isError(reply: String?): Boolean {
        val t = reply.orEmpty().uppercase(Locale.ROOT).replace(Regex("\\s"), "")
        if (t.isEmpty()) return true
        return listOf("NODATA", "UNABLETOCONNECT", "CANERROR", "BUSERROR", "STOPPED", "ERROR", "?",
            "BUFFERFULL", "BUSBUSY", "FBERROR", "DATAERROR").any { t.contains(it) }
    }

    /**
     * Mod 01 yanıtı (başlıklar kapalı). "41 0C 1A F8" -> [0x1A, 0xF8].
     * Birden çok ECU yanıt verirse ilki alınır.
     */
    fun mode01(reply: String?, pid: Int, width: Int): IntArray? {
        val head = String.format(Locale.ROOT, "41%02X", pid)
        for (raw in lines(reply)) {
            // CAN çok çerçeveli yanıtlarda "0:" ön eki olabilir
            val line = if (raw.length > 2 && raw[1] == ':') raw.substring(2) else raw
            val at = line.indexOf(head)
            if (at != 0) continue
            if (line.length < 4 + width * 2) continue
            return try {
                IntArray(width) { line.substring(4 + 2 * it, 6 + 2 * it).toInt(16) }
            } catch (_: NumberFormatException) { null }
        }
        return null
    }

    /** Destek maskesinde (PID 00/20/40/60) bir PID'in biti açık mı. offset 1..32 */
    fun supports(mask: IntArray?, offset: Int): Boolean {
        if (mask == null || mask.size != 4 || offset !in 1..32) return false
        val bit = offset - 1
        return mask[bit / 8] and (128 ushr (bit % 8)) != 0
    }

    /** ATDPN yanıtı ("A6", "6"). 6-9 ISO 15765-4 CAN'dır. */
    fun protocolNumber(reply: String?): Int? {
        var v = reply.orEmpty().uppercase(Locale.ROOT).replace(Regex("[^0-9A-C]"), "")
        if (v.length > 1 && v.startsWith("A")) v = v.substring(1)
        return v.lastOrNull()?.digitToIntOrNull(16)
    }

    fun isCan(protocol: Int?) = protocol != null && protocol in 6..9

    val PROTOCOLS = mapOf(
        1 to "SAE J1850 PWM", 2 to "SAE J1850 VPW", 3 to "ISO 9141-2", 4 to "ISO 14230-4 KWP (5 baud)",
        5 to "ISO 14230-4 KWP (hızlı)", 6 to "ISO 15765-4 CAN (11 bit, 500k)", 7 to "ISO 15765-4 CAN (29 bit, 500k)",
        8 to "ISO 15765-4 CAN (11 bit, 250k)", 9 to "ISO 15765-4 CAN (29 bit, 250k)", 10 to "SAE J1939 CAN",
    )

    /** CAN çok çerçeveli yanıtları ("014", "0: ..", "1: ..") tek bir hex dizisinde birleştirir. */
    fun joined(reply: String?): List<String> {
        val rows = mutableListOf<String>()
        val frames = StringBuilder()
        for (line in lines(reply)) {
            when {
                line.matches(Regex("[0-9A-F]:[0-9A-F]*")) -> frames.append(line.substring(2))
                line.matches(Regex("[0-9A-F]{3}")) -> Unit // toplam bayt sayısı
                else -> rows.add(line)
            }
        }
        if (frames.isNotEmpty()) rows.add(0, frames.toString())
        return rows
    }

    /**
     * Mod 03 (kayıtlı), 07 (bekleyen), 0A (kalıcı) arıza kodları.
     * "NO DATA" için boş liste, anlaşılamayan yanıt için null.
     */
    fun troubleCodes(reply: String?, can: Boolean, mode: Int): List<String>? {
        val head = String.format(Locale.ROOT, "%02X", 0x40 + mode)
        val codes = mutableListOf<String>()
        var understood = false
        if (reply.orEmpty().uppercase(Locale.ROOT).replace(Regex("\\s"), "").contains("NODATA")) understood = true
        for (line in joined(reply)) {
            if (!line.startsWith(head) || !line.matches(Regex("[0-9A-F]+"))) continue
            understood = true
            var start = 2
            var end = line.length
            if (can) {
                if (line.length < 4) continue
                val count = line.substring(2, 4).toInt(16)
                start = 4
                end = minOf(end, start + count * 4)
            }
            var i = start
            while (i + 4 <= end) {
                decode(line.substring(i, i + 2).toInt(16), line.substring(i + 2, i + 4).toInt(16))
                    ?.let { if (it !in codes) codes.add(it) }
                i += 4
            }
        }
        return if (understood) codes else null
    }

    fun decode(a: Int, b: Int): String? {
        if (a == 0 && b == 0) return null
        val sys = "PCBU"[(a shr 6) and 3]
        return String.format(Locale.ROOT, "%c%d%X%02X", sys, (a shr 4) and 3, a and 0xF, b)
    }

    /** Mod 09 PID 02: şasi numarası (VIN, 17 karakter). */
    fun vin(reply: String?): String? {
        val bytes = StringBuilder()
        val rows = joined(reply)
        for (line in rows) {
            val at = line.indexOf("4902")
            if (at < 0 || !line.matches(Regex("[0-9A-F]+"))) continue
            // CAN: 49 02 01 <17 bayt>. Eski protokoller: her satır 49 02 <sıra> <4 bayt>.
            bytes.append(line.substring(minOf(line.length, at + 6)))
        }
        val text = StringBuilder()
        var i = 0
        while (i + 2 <= bytes.length) {
            val c = bytes.substring(i, i + 2).toInt(16)
            if (c in 0x30..0x5A) text.append(c.toChar())
            i += 2
        }
        val s = text.toString()
        return if (s.length >= 17) s.takeLast(17) else null
    }

    /** ATRV: "12.6V" -> 12.6 */
    fun voltage(reply: String?): Double? =
        Regex("(\\d{1,2}[.,]\\d)\\s*V", RegexOption.IGNORE_CASE).find(reply.orEmpty())
            ?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()

    /** Mod 04 başarılı mı ("44"). */
    fun cleared(reply: String?) = reply.orEmpty().replace(Regex("\\s"), "").uppercase(Locale.ROOT).contains("44")

    /** Mod 02 (dondurulmuş kare): "42 0C 00 1A F8" -> [0x1A, 0xF8]. */
    fun mode02(reply: String?, pid: Int, width: Int): IntArray? {
        val head = String.format(Locale.ROOT, "42%02X", pid)
        for (raw in lines(reply)) {
            val line = if (raw.length > 2 && raw[1] == ':') raw.substring(2) else raw
            if (!line.startsWith(head) || line.length < 6 + width * 2) continue
            return try { IntArray(width) { line.substring(6 + 2 * it, 8 + 2 * it).toInt(16) } } catch (_: NumberFormatException) { null }
        }
        return null
    }

    /** Mod 02 PID 02: dondurulmuş kareyi oluşturan arıza kodu. */
    fun freezeDtc(reply: String?): String? {
        for (line in lines(reply)) {
            if (!line.startsWith("4202") || line.length < 10) continue
            return try { decode(line.substring(6, 8).toInt(16), line.substring(8, 10).toInt(16)) } catch (_: NumberFormatException) { null }
        }
        return null
    }

    /**
     * Mod 01 çoklu PID yanıtı (CAN, en çok 6 PID): "41 0C 1A F8 0D 32" -> {0C: [1A F8], 0D: [32]}.
     * widths: PID -> bayt sayısı. Yanıtta istenen PID'lerin hepsi yoksa eksik olanlar atlanır.
     */
    fun multi01(reply: String?, widths: Map<Int, Int>): Map<Int, IntArray> {
        val out = HashMap<Int, IntArray>()
        for (raw in joined(reply)) {
            val line = if (raw.length > 2 && raw[1] == ':') raw.substring(2) else raw
            if (!line.startsWith("41") || !line.matches(Regex("[0-9A-F]+"))) continue
            var i = 2
            while (i + 2 <= line.length) {
                val pid = line.substring(i, i + 2).toInt(16)
                val w = widths[pid] ?: break
                if (i + 2 + w * 2 > line.length) break
                if (pid !in out) out[pid] = IntArray(w) { line.substring(i + 2 + 2 * it, i + 4 + 2 * it).toInt(16) }
                i += 2 + w * 2
            }
            if (out.size == widths.size) break
        }
        return out
    }

    /**
     * Mod 09 veri baytları (CAN: 49 pid adet <veri>, eski hatlar: her satır 49 pid sıra <4 bayt>).
     * Birden çok beyin yanıt verirse ilki alınır.
     */
    fun mode09(reply: String?, pid: Int, can: Boolean): List<Int>? {
        val head = String.format(Locale.ROOT, "49%02X", pid)
        val out = mutableListOf<Int>()
        for (line in joined(reply)) {
            val at = line.indexOf(head)
            if (at < 0 || !line.matches(Regex("[0-9A-F]+"))) continue
            val body = line.substring(minOf(line.length, at + 6))
            body.chunked(2).filter { it.length == 2 }.forEach { out += it.toInt(16) }
            if (can) break
        }
        return out.ifEmpty { null }
    }

    /** Yanıt "bilmiyorum" (?) mu: klon adaptörler desteklemediği komuta böyle der. */
    fun unknown(reply: String?) = reply.orEmpty().trim().trimEnd('>').trim() == "?"
}
