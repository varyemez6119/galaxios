package com.kiriko.obd

import java.util.Locale

/** Başlıklı (ATH1, ATS1) bir CAN çerçevesi. */
data class CanFrame(val id: Long, val data: List<Int>)

/** ISO-TP ile birleştirilmiş tek bir yanıt. */
data class UdsMessage(val from: Long, val bytes: List<Int>) {
    val negative get() = bytes.size >= 3 && bytes[0] == 0x7F
    val nrc get() = if (negative) bytes[2] else null
    fun hex() = bytes.joinToString(" ") { String.format(Locale.ROOT, "%02X", it) }
}

/** Tanı hattı: 11 bit CAN, 29 bit CAN ya da K-line (ISO 14230 KWP2000). */
enum class Bus { CAN11, CAN29, KLINE }

/** Bulunan bir kontrol modülü. K-line'da tx = modül adresi, rx = yanıt veren adres. */
data class Module(
    val tx: Long,
    val rx: Long,
    val ext: Boolean,
    val name: String,
    val ident: Map<String, String> = emptyMap(),
    val dtcs: List<ModuleDtc>? = null,
    val note: String? = null,
    /** Test keşfiyle bulunan aktüatör / rutin / veri kimlikleri (null: henüz taranmadı). */
    val found: List<FoundItem>? = null,
    val foundNote: String? = null,
    val kline: Boolean = false,
    /** Keşifte açılabilen tanı oturumu (UDS 03, KWP 86/87/89); testler önce bunu açar. */
    val session: Int? = null,
) {
    val key get() = "${if (kline) "K" else if (ext) "X" else "S"}$tx"
    private fun id(v: Long) = when { kline -> String.format(Locale.ROOT, "%02X", v); ext -> String.format(Locale.ROOT, "%08X", v); else -> String.format(Locale.ROOT, "%03X", v) }
    fun txText() = id(tx)
    fun rxText() = id(rx)
}

enum class FoundKind(val title: String, val code: String, private val kwpCode: String) {
    IO("Aktüatörler / çıkış kontrolü", "2F", "30"),
    ROUTINE("Rutinler / servis işlemleri", "31", "31"),
    DATA("Okunabilen veriler", "22", "21");
    fun code(kwp: Boolean) = if (kwp) kwpCode else code
}

/** Keşifte modülün "var" dediği bir kimlik. nrc null: olumlu yanıt verdi. */
data class FoundItem(val kind: FoundKind, val id: Int, val reply: List<Int>, val nrc: Int? = null, val kwp: Boolean = false) {
    /** UDS: 2 baytlık DID/RID; KWP2000: 1 baytlık yerel kimlik (LID). */
    val idText get() = String.format(Locale.ROOT, if (kwp) "%02X" else "%04X", id)
    /** Denemeden önce gereken şey; null: doğrudan denenebilir. */
    val needs: String? get() = when (nrc) {
        null, 0x24, 0x13, 0x12 -> null
        0x33 -> "Güvenlik erişimi (27) gerekli"
        0x22 -> "Koşul gerekli (motor çalışıyor / araç sabit vb.)"
        0x7E, 0x7F -> "Başka oturum gerekli"
        else -> Uds.NRC[nrc] ?: String.format(Locale.ROOT, "NRC %02X", nrc)
    }
    /** 22 için okunan değer (metin ya da hex). */
    val value: String? get() {
        val skip = if (kwp) 2 else 3
        if (kind != FoundKind.DATA || nrc != null || reply.size <= skip) return null
        val d = reply.drop(skip)
        return Uds.ascii(d).ifEmpty { Uds.hex(d.take(16)) + if (d.size > 16) " …" else "" }
    }
    /** Programlama rutini: uygulama çalıştırmaya izin vermez. */
    val blocked get() = !kwp && kind == FoundKind.ROUTINE && (id in Uds.FLASH_RIDS || id in 0xE200..0xE2FF)
    val label: String get() = when (kind) {
        FoundKind.IO -> "Çıkış $idText"
        FoundKind.ROUTINE -> (if (kwp) null else Uds.FLASH_RIDS[id] ?: if (id in 0xE200..0xE2FF) "Hava yastığı ateşleme rutini (engelli)" else null) ?: "Rutin $idText"
        FoundKind.DATA -> (if (kwp) null else Uds.STD_DIDS[id]) ?: "Veri $idText"
    }
}

data class ModuleDtc(val code: String, val status: Int, val kwp: Boolean = false) {
    /** UDS durum baytı (ISO 14229 bit anlamları). */
    val state: String get() = when {
        kwp -> "Kayıtlı"
        status and 0x01 != 0 -> "Aktif"
        status and 0x08 != 0 -> "Kayıtlı"
        status and 0x04 != 0 -> "Bekleyen"
        else -> "Geçmiş"
    }
    val warningLamp get() = !kwp && status and 0x80 != 0
}

object Uds {
    /** Başlıklı ELM çıktısını çerçevelere ayırır. ext: 29 bit başlık. */
    fun frames(reply: String?, ext: Boolean): List<CanFrame> {
        val out = mutableListOf<CanFrame>()
        for (raw in reply.orEmpty().uppercase(Locale.ROOT).split(Regex("[\\r\\n]+"))) {
            val line = raw.replace("SEARCHING...", "").trim()
            if (line.isEmpty()) continue
            val tokens = line.split(Regex("\\s+"))
            try {
                if (!ext) {
                    val t0 = tokens[0]
                    // ATS1: "7E8 06 41 ..."; ATS0: "7E8064100.."
                    if (tokens.size > 1 && t0.length == 3) {
                        out += CanFrame(t0.toLong(16), tokens.drop(1).map { it.toInt(16) })
                    } else if (tokens.size == 1 && t0.length > 3 && t0.matches(Regex("[0-9A-F]+"))) {
                        out += CanFrame(t0.substring(0, 3).toLong(16), t0.substring(3).chunked(2).filter { it.length == 2 }.map { it.toInt(16) })
                    }
                } else {
                    if (tokens.size > 4 && tokens.take(4).all { it.length == 2 }) {
                        out += CanFrame(tokens.take(4).joinToString("").toLong(16), tokens.drop(4).map { it.toInt(16) })
                    } else if (tokens.size == 1 && tokens[0].length > 8 && tokens[0].matches(Regex("[0-9A-F]+"))) {
                        val t = tokens[0]
                        out += CanFrame(t.substring(0, 8).toLong(16), t.substring(8).chunked(2).filter { it.length == 2 }.map { it.toInt(16) })
                    } else if (tokens.size > 1 && tokens[0].length == 8) {
                        out += CanFrame(tokens[0].toLong(16), tokens.drop(1).map { it.toInt(16) })
                    }
                }
            } catch (_: NumberFormatException) { /* "NO DATA", "?" vb. */ }
        }
        return out
    }

    /**
     * K-line (ISO 14230) başlıklı ELM çıktısı: "83 F1 11 C1 EF 8F C4" = biçim(80|uzunluk), hedef, kaynak, veri, sağlama.
     * Her satır ayrı bir mesajdır.
     */
    fun klineMessages(reply: String?): List<UdsMessage> {
        val out = mutableListOf<UdsMessage>()
        for (raw in reply.orEmpty().uppercase(Locale.ROOT).split(Regex("[\r\n]+"))) {
            val line = raw.trim()
            if (!line.matches(Regex("([0-9A-F]{2} ?)+"))) continue
            val b = line.replace(" ", "").chunked(2).map { it.toInt(16) }
            if (b.size < 4 || b[0] and 0x80 == 0) continue
            var len = b[0] and 0x3F
            var start = 3
            if (len == 0) { len = b[3]; start = 4 }
            if (b.size < start + len) continue
            out += UdsMessage(b[2].toLong(), b.subList(start, start + len))
        }
        return out
    }

    /** Yaygın K-line (KWP2000) modül adresleri. */
    val KNOWN_KWP = linkedMapOf(
        0x10 to "Motor (ECM)", 0x11 to "Motor (ECM)", 0x12 to "Motor (ECM)", 0x13 to "Motor 2", 0x15 to "Motor / enjeksiyon",
        0x17 to "Gösterge", 0x18 to "Şanzıman", 0x19 to "Şanzıman", 0x1A to "Motor (dizel)", 0x1F to "Gaz kelebeği",
        0x20 to "Ateşleme", 0x28 to "ABS", 0x29 to "ABS", 0x2A to "ABS / fren", 0x40 to "Gövde", 0x48 to "Konfor",
        0x58 to "Hava yastığı", 0x59 to "Hava yastığı", 0x60 to "Gösterge paneli", 0x61 to "Gösterge", 0x68 to "Immobilizer",
        0x70 to "Klima", 0x72 to "Gösterge / immobilizer", 0x80 to "Sürüş modu", 0xC0 to "Direksiyon", 0xE0 to "Elektrik",
    )

    /** ISO-TP (ISO 15765-2) tek/çok çerçeveli yanıtları gönderene göre birleştirir. */
    fun messages(frames: List<CanFrame>): List<UdsMessage> {
        val out = mutableListOf<UdsMessage>()
        val pending = HashMap<Long, Pair<Int, MutableList<Int>>>()
        for (f in frames) {
            if (f.data.isEmpty()) continue
            val pci = f.data[0]
            when (pci shr 4) {
                0 -> { val n = pci and 0x0F; if (n > 0) out += UdsMessage(f.id, f.data.drop(1).take(n)) }
                1 -> {
                    if (f.data.size < 2) continue
                    val len = ((pci and 0x0F) shl 8) or f.data[1]
                    pending[f.id] = len to f.data.drop(2).toMutableList()
                }
                2 -> {
                    val p = pending[f.id] ?: continue
                    p.second.addAll(f.data.drop(1))
                    if (p.second.size >= p.first) { out += UdsMessage(f.id, p.second.take(p.first)); pending.remove(f.id) }
                }
            }
        }
        // Eksik kalan çok çerçeveli yanıtları da (kısmen) göster
        pending.forEach { (id, p) -> out += UdsMessage(id, p.second) }
        return out
    }

    fun hex(bytes: List<Int>) = bytes.joinToString(" ") { String.format(Locale.ROOT, "%02X", it) }

    /** "22 F1 90", "22F190" → bayt listesi; geçersizse null. */
    fun parseHex(text: String): List<Int>? {
        val t = text.replace(Regex("[\\s,]"), "").uppercase(Locale.ROOT)
        if (t.isEmpty() || t.length % 2 != 0 || !t.matches(Regex("[0-9A-F]+"))) return null
        return t.chunked(2).map { it.toInt(16) }
    }

    /** Olumsuz yanıt kodları (ISO 14229-1). */
    val NRC = mapOf(
        0x10 to "Genel ret", 0x11 to "Servis desteklenmiyor", 0x12 to "Alt fonksiyon desteklenmiyor",
        0x13 to "Mesaj uzunluğu/biçimi hatalı", 0x14 to "Yanıt çok uzun", 0x21 to "Meşgul, tekrar dene",
        0x22 to "Koşullar uygun değil (motor/hız/vites durumu?)", 0x24 to "İstek sırası hatalı",
        0x25 to "Alt ağdan yanıt yok", 0x26 to "Arıza nedeniyle işlem yapılamıyor",
        0x31 to "İstek aralık dışında (bu DID/rutin yok)", 0x33 to "Güvenlik erişimi gerekli (27 servisi)",
        0x35 to "Güvenlik anahtarı yanlış", 0x36 to "Deneme sınırı aşıldı", 0x37 to "Bekleme süresi dolmadı",
        0x70 to "Yükleme kabul edilmedi", 0x72 to "Programlama hatası", 0x78 to "İşleniyor, yanıt bekleniyor",
        0x7E to "Bu oturumda alt fonksiyon yok", 0x7F to "Bu oturumda servis yok (10 03 genişletilmiş oturum dene)",
        0x81 to "Devir çok yüksek", 0x82 to "Devir çok düşük", 0x83 to "Motor çalışıyor", 0x84 to "Motor çalışmıyor",
        0x88 to "Hız çok yüksek", 0x8F to "Fren pedalına basılı değil", 0x90 to "Vites P/N'de değil",
        0x92 to "Voltaj çok yüksek", 0x93 to "Voltaj çok düşük",
    )

    fun explain(m: UdsMessage): String {
        if (m.negative) {
            val c = m.nrc ?: 0
            return String.format(Locale.ROOT, "RET (servis %02X): %s [%02X]", m.bytes[1], NRC[c] ?: "Bilinmeyen kod", c)
        }
        val sid = m.bytes.firstOrNull() ?: return "Boş yanıt"
        return when (sid) {
            0x50 -> "Oturum değişti"
            0x51 -> "Modül yeniden başlatıldı"
            0x54 -> "Arıza kodları silindi"
            0x59 -> "Arıza kodu listesi"
            0x62 -> "Veri okundu: " + ascii(m.bytes.drop(3)).ifEmpty { hex(m.bytes.drop(3)) }
            0x67 -> if (m.bytes.size > 2 && m.bytes[1] % 2 == 1) "Güvenlik tohumu (seed): " + hex(m.bytes.drop(2)) else "Güvenlik erişimi açıldı"
            0x6E -> "Veri yazıldı"
            0x6F -> "Aktüatör komutu kabul edildi: " + hex(m.bytes.drop(1))
            0x71 -> "Rutin yanıtı: " + hex(m.bytes.drop(1))
            0x7E -> "Modül hazır (TesterPresent)"
            0x41, 0x42, 0x43, 0x47, 0x49, 0x4A -> "OBD yanıtı"
            0x58 -> "Arıza kodu listesi (KWP)"
            else -> "Olumlu yanıt"
        }
    }

    fun ascii(b: List<Int>): String {
        val s = b.filter { it in 0x20..0x7E }.map { it.toChar() }.joinToString("").trim()
        return if (s.length >= maxOf(2, b.size / 2)) s else ""
    }

    /** UDS 59 02: [mask] + (3 bayt DTC + durum)*. */
    fun dtcsUds(m: UdsMessage): List<ModuleDtc> {
        val out = mutableListOf<ModuleDtc>()
        var i = 3
        while (i + 3 < m.bytes.size) {
            val a = m.bytes[i]; val b = m.bytes[i + 1]; val c = m.bytes[i + 2]; val st = m.bytes[i + 3]
            Elm.decode(a, b)?.let { out += ModuleDtc(it + String.format(Locale.ROOT, "-%02X", c), st) }
            i += 4
        }
        return out
    }

    /** KWP2000 58 n (2 bayt DTC + durum)*. */
    fun dtcsKwp(m: UdsMessage): List<ModuleDtc> {
        val out = mutableListOf<ModuleDtc>()
        var i = 2
        while (i + 2 < m.bytes.size) {
            Elm.decode(m.bytes[i], m.bytes[i + 1])?.let { out += ModuleDtc(it, m.bytes[i + 2], kwp = true) }
            i += 3
        }
        return out
    }

    /** Standart kimlik DID'leri (ISO 14229-1 ek C). */
    val IDENT_DIDS = listOf(
        0xF197 to "Sistem adı", 0xF190 to "Şasi no (VIN)", 0xF187 to "Parça numarası", 0xF18A to "Üretici",
        0xF191 to "Donanım no", 0xF195 to "Yazılım sürümü", 0xF189 to "Yazılım no", 0xF18C to "Seri no",
        0xF186 to "Etkin oturum",
    )

    /**
     * Yaygın 11 bit tanı adresleri. Üreticiye göre değişir; ad bir tahmindir ("?" ile gösterilir).
     * Değer: istek ID → olası modül.
     */
    val KNOWN_11 = mapOf(
        0x7E0L to "Motor (ECM)", 0x7E1L to "Şanzıman (TCM)", 0x7E2L to "Hibrit / 2. motor beyni", 0x7E3L to "Yakıt / DPF beyni",
        0x7E4L to "Batarya yönetimi", 0x7E5L to "Motor beyni 2",
        0x713L to "ABS / ESP", 0x714L to "Gösterge paneli", 0x715L to "Hava yastığı", 0x712L to "Direksiyon (EPS)",
        0x70EL to "Gövde / konfor", 0x710L to "Ağ geçidi", 0x746L to "Klima", 0x74FL to "Kapı modülü",
        0x760L to "ABS", 0x737L to "Hava yastığı (RCM)", 0x720L to "Gösterge (IPC)", 0x726L to "Gövde (BCM)", 0x730L to "Direksiyon (PSCM)",
        0x7B0L to "ABS / VSC", 0x780L to "Hava yastığı", 0x7C0L to "Gösterge", 0x750L to "Ağ geçidi / gövde", 0x7A1L to "Direksiyon",
        0x740L to "Gövde (BCM)", 0x743L to "Gösterge", 0x752L to "Hava yastığı", 0x770L to "Gövde",
        0x7D0L to "Hibrit / gövde", 0x7D2L to "Hava yastığı", 0x7A0L to "ABS", 0x7C6L to "Gösterge",
    )

    /** 29 bit (18DAxxF1) hedef adresleri — SAE J2178/J1939 kaynak adres geleneği. */
    val KNOWN_29 = mapOf(
        0x10L to "Motor (ECM)", 0x11L to "Motor 2", 0x18L to "Şanzıman (TCM)", 0x28L to "ABS / fren", 0x29L to "ABS 2",
        0x40L to "Gövde (BCM)", 0x58L to "Hava yastığı", 0x60L to "Gösterge", 0x00L to "Motor (J1939 SA 0)", 0x03L to "Şanzıman",
        0x0BL to "Fren sistemi", 0x17L to "Gösterge paneli", 0x21L to "Gövde",
    )

    /** ISO 14229 / ISO 27145 standart DID ve RID adları. */
    val STD_DIDS = mapOf(
        0xF180 to "Önyükleyici sürümü", 0xF181 to "Uygulama yazılımı", 0xF182 to "Uygulama verisi",
        0xF183 to "Önyükleyici parmak izi", 0xF184 to "Yazılım parmak izi", 0xF186 to "Aktif oturum",
        0xF187 to "Parça numarası", 0xF188 to "ECU yazılım numarası", 0xF189 to "Yazılım sürümü",
        0xF18A to "Tedarikçi", 0xF18B to "Üretim tarihi", 0xF18C to "Seri numarası", 0xF190 to "Şasi no (VIN)",
        0xF191 to "Donanım numarası", 0xF192 to "Tedarikçi donanım no", 0xF193 to "Tedarikçi donanım sürümü",
        0xF194 to "Tedarikçi yazılım no", 0xF195 to "Tedarikçi yazılım sürümü", 0xF197 to "Sistem adı",
        0xF198 to "Atölye kodu", 0xF199 to "Programlama tarihi", 0xF19D to "Montaj tarihi", 0xF19E to "ODX dosyası",
    )

    /** Yazılım yükleme (flash) rutinleri: yanlışlıkla çalıştırılırsa modül kullanılamaz hale gelebilir. */
    val FLASH_RIDS = mapOf(
        0xFF00 to "Bellek silme (programlama)", 0xFF01 to "Bağımlılık kontrolü (programlama)",
    )

    /** Modül adına göre genelde orada bulunan testler (kullanıcıya yol göstermek için, kod değil). */
    fun typicalTests(name: String): String? {
        val n = name.uppercase(Locale.forLanguageTag("tr"))
        fun has(vararg k: String) = k.any { n.contains(it) }
        return when {
            has("ABS", "ESP", "FREN") -> "ABS pompa motoru, her tekerin giriş/çıkış valfleri, hava alma rutini, direksiyon açı sensörü sıfırlama, el freni servis modu."
            has("MOTOR", "ECM", "ENGINE", "DME", "EDC") -> "Radyatör fanı, yakıt pompası, enjektör kesme, EGR valfi, turbo aktüatörü, gaz kelebeği öğrenme, DPF rejenerasyonu, kızdırma bujileri."
            has("ŞANZIMAN", "SANZIMAN", "TCM", "DSG", "GEAR") -> "Vites selenoidleri, debriyaj adaptasyonu, temel ayar / öğrenme rutinleri."
            has("GÖSTERGE", "GOSTERGE", "KOMBI", "CLUSTER", "IPC") -> "İbre testi, ikaz lambaları, ekran testi, buzzer, servis aralığı sıfırlama."
            has("GÖVDE", "GOVDE", "BCM", "BODY", "KONFOR") -> "Farlar, sinyaller, fren lambası, silecek, korna, merkezi kilit, camlar, iç aydınlatma."
            has("KLİMA", "KLIMA", "HVAC", "AC") -> "Kompresör, fan kademeleri, hava klapeleri, klape kalibrasyonu."
            has("HAVA YASTI", "AIRBAG", "SRS") -> "Hava yastığı modülleri güvenlik nedeniyle neredeyse hiç aktüatör testi açmaz; yalnızca arıza okuma/silme."
            has("DİREKSİYON", "DIREKSIYON", "EPS", "STEER") -> "Direksiyon açı sensörü kalibrasyonu, uç nokta öğrenme."
            has("PARK", "PDC") -> "Park sensörü ve ikaz sesi testi."
            has("HİDROLİK", "HIDROLIK", "EKİPMAN", "EKIPMAN", "IMPLEMENT") -> "Hidrolik pompa ve valf selenoidleri, kova/bom kilitleri, pilot basınç, iş lambaları, kalibrasyon rutinleri."
            has("SON İŞLEM", "SCR", "DPF", "EGZOZ") -> "AdBlue dozaj pompası ve enjektörü, DPF rejenerasyonu, NOx sensörü testi, ısıtıcılar."
            has("RETARDER") -> "Retarder kademeleri ve valf testi."
            has("KABİN", "KABIN", "CAB") -> "Farlar, sinyaller, silecek, korna, cam ve kapı kilitleri, iç aydınlatma."
            has("KAPI", "DOOR") -> "Cam motoru, kilit, ayna ayarı ve katlama, kapı aydınlatması."
            else -> null
        }
    }

    fun guessName(tx: Long, ext: Boolean, kline: Boolean = false, heavy: Boolean = false): String {
        if (kline) return KNOWN_KWP[tx.toInt()]?.let { "$it?" } ?: String.format(Locale.ROOT, "Modül %02X", tx)
        if (ext) {
            val target = (tx shr 8) and 0xFF
            if (heavy) return J1939.sourceName(target.toInt()) + "?"
            return KNOWN_29[target]?.let { "$it?" } ?: String.format(Locale.ROOT, "Modül %02X", target)
        }
        return KNOWN_11[tx]?.let { "$it?" } ?: String.format(Locale.ROOT, "Modül %03X", tx)
    }
}
