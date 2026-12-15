package com.kiriko.obd

import java.util.Locale

/** J1939 parametresi: hangi PGN'den, nasıl çözülür. */
data class J1939Param(
    val key: String,
    val name: String,
    val unit: String,
    val pgn: Int,
    val decimals: Int = 0,
    /** Veri baytlarından değer; "yok" (FF/FFFF) ise null. */
    val calc: (List<Int>) -> Double?,
)

data class J1939Dtc(val spn: Int, val fmi: Int, val count: Int, val source: Int) {
    val code get() = "SPN $spn FMI $fmi"
}

data class J1939Lamps(val mil: Boolean, val red: Boolean, val amber: Boolean, val protect: Boolean)

object J1939 {
    private fun u8(b: List<Int>, i: Int): Int? = b.getOrNull(i)?.takeIf { it < 0xFB }
    private fun u16(b: List<Int>, i: Int): Int? {
        val lo = b.getOrNull(i) ?: return null; val hi = b.getOrNull(i + 1) ?: return null
        return if (hi >= 0xFB) null else lo or (hi shl 8)
    }
    private fun u32(b: List<Int>, i: Int): Long? {
        if (b.size < i + 4) return null
        if (b[i + 3] >= 0xFB) return null
        return (b[i].toLong()) or (b[i + 1].toLong() shl 8) or (b[i + 2].toLong() shl 16) or (b[i + 3].toLong() shl 24)
    }

    const val RPM = "rpm"; const val SPEED = "speed"; const val COOLANT = "coolant"; const val FUEL_RATE = "fuelRate"
    const val OIL_P = "oilP"; const val VOLT = "volt"; const val HOURS = "hours"; const val FUEL_LEVEL = "fuelLevel"
    const val LOAD = "load"; const val PEDAL = "pedal"; const val BOOST = "boost"; const val OIL_T = "oilT"

    val PARAMS = listOf(
        J1939Param(RPM, "Motor devri", "rpm", 0xF004) { b -> u16(b, 3)?.let { it * 0.125 } },
        J1939Param("torque", "Gerçek motor torku", "%", 0xF004) { b -> u8(b, 2)?.let { it - 125.0 } },
        J1939Param(PEDAL, "Gaz pedalı", "%", 0xF003) { b -> u8(b, 1)?.let { it * 0.4 } },
        J1939Param(LOAD, "Motor yükü", "%", 0xF003) { b -> u8(b, 2)?.toDouble() },
        J1939Param(SPEED, "Araç hızı", "km/sa", 0xFEF1) { b -> u16(b, 1)?.let { it / 256.0 } },
        J1939Param(COOLANT, "Soğutma suyu", "°C", 0xFEEE) { b -> u8(b, 0)?.let { it - 40.0 } },
        J1939Param("fuelT", "Yakıt sıcaklığı", "°C", 0xFEEE) { b -> u8(b, 1)?.let { it - 40.0 } },
        J1939Param(OIL_T, "Motor yağı sıcaklığı", "°C", 0xFEEE, 1) { b -> u16(b, 2)?.let { it * 0.03125 - 273 } },
        J1939Param(OIL_P, "Yağ basıncı", "kPa", 0xFEEF) { b -> u8(b, 3)?.let { it * 4.0 } },
        J1939Param("oilLevel", "Yağ seviyesi", "%", 0xFEEF) { b -> u8(b, 2)?.let { it * 0.4 } },
        J1939Param("coolLevel", "Soğutma suyu seviyesi", "%", 0xFEEF) { b -> u8(b, 7)?.let { it * 0.4 } },
        J1939Param("fuelP", "Yakıt besleme basıncı", "kPa", 0xFEEF) { b -> u8(b, 0)?.let { it * 4.0 } },
        J1939Param(FUEL_RATE, "Yakıt tüketimi", "L/sa", 0xFEF2, 1) { b -> u16(b, 0)?.let { it * 0.05 } },
        J1939Param("economy", "Anlık yakıt ekonomisi", "km/L", 0xFEF2, 2) { b -> u16(b, 2)?.let { it / 512.0 } },
        J1939Param(BOOST, "Turbo basıncı", "kPa", 0xFEF6) { b -> u8(b, 1)?.let { it * 2.0 } },
        J1939Param("intakeT", "Emme manifoldu sıcaklığı", "°C", 0xFEF6) { b -> u8(b, 2)?.let { it - 40.0 } },
        J1939Param(VOLT, "Akü voltajı", "V", 0xFEF7, 1) { b -> u16(b, 4)?.let { it * 0.05 } },
        J1939Param(FUEL_LEVEL, "Yakıt seviyesi", "%", 0xFEFC) { b -> u8(b, 1)?.let { it * 0.4 } },
        J1939Param("def", "AdBlue seviyesi", "%", 0xFE56) { b -> u8(b, 0)?.let { it * 0.4 } },
        J1939Param(HOURS, "Motor çalışma saati", "sa", 0xFEE5, 1) { b -> u32(b, 0)?.let { it * 0.05 } },
        J1939Param("totalFuel", "Toplam yakıt", "L", 0xFEE9) { b -> u32(b, 4)?.let { it * 0.5 } },
        J1939Param("distance", "Toplam mesafe", "km", 0xFEC1) { b -> u32(b, 0)?.let { it * 5.0 / 1000 } },
        J1939Param("ambient", "Dış hava sıcaklığı", "°C", 0xFEF5, 1) { b -> u16(b, 3)?.let { it * 0.03125 - 273 } },
    )

    val PGNS: List<Int> = PARAMS.map { it.pgn }.distinct()
    /** Her turda okunan hızlı PGN'ler; diğerleri sırayla. */
    val FAST = listOf(0xF004, 0xFEF1)

    /** ELM'nin J1939 istek biçimi (ATJE): PGN 3 bayt, ör. "00FEEE". */
    fun requestCmd(pgn: Int) = String.format(Locale.ROOT, "%06X", pgn)

    /** 29 bit kimlikten PGN (PDU1 ise hedef baytı atılır). */
    fun pgnOf(id: Long): Int {
        val pf = ((id shr 16) and 0xFF).toInt()
        val dp = ((id shr 24) and 0x03).toInt()
        val ps = ((id shr 8) and 0xFF).toInt()
        return (dp shl 16) or (pf shl 8) or (if (pf >= 0xF0) ps else 0)
    }
    fun sourceOf(id: Long) = (id and 0xFF).toInt()

    /**
     * Başlıklı yanıtı (ATH1) PGN başına veri baytlarına çevirir; çok paketli
     * (TP.CM/TP.DT, PGN EC00/EB00) iletileri birleştirir. Anahtar: PGN → (kaynak, veri) listesi.
     */
    fun decode(reply: String?): Map<Int, List<Pair<Int, List<Int>>>> {
        val frames = frames(reply)
        val out = HashMap<Int, MutableList<Pair<Int, List<Int>>>>()
        val tpSize = HashMap<Int, Pair<Int, Int>>()          // kaynak → (boyut, PGN)
        val tpData = HashMap<Int, MutableList<Int>>()
        for (f in frames) {
            val pgn = pgnOf(f.id); val sa = sourceOf(f.id)
            when (pgn and 0x3FF00) {
                0x0EC00 -> if (f.data.size >= 8 && (f.data[0] == 0x20 || f.data[0] == 0x10)) {
                    tpSize[sa] = (f.data[1] or (f.data[2] shl 8)) to (f.data[5] or (f.data[6] shl 8) or (f.data[7] shl 16))
                    tpData[sa] = mutableListOf()
                }
                0x0EB00 -> {
                    val buf = tpData[sa] ?: continue
                    buf.addAll(f.data.drop(1))
                    val (size, p) = tpSize[sa] ?: continue
                    if (buf.size >= size) {
                        out.getOrPut(p) { mutableListOf() }.add(sa to buf.take(size))
                        tpData.remove(sa); tpSize.remove(sa)
                    }
                }
                else -> out.getOrPut(pgn) { mutableListOf() }.add(sa to f.data)
            }
        }
        return out
    }

    /**
     * ELM J1939 çıktısı iki biçimde gelebilir: "18 FE EE 00 8B …" (29 bit kimlik) ya da
     * "6 0FEEE 00 8B …" (öncelik, PGN, kaynak). İkisini de çerçeveye çevirir.
     */
    fun frames(reply: String?): List<CanFrame> {
        val out = mutableListOf<CanFrame>()
        for (raw in reply.orEmpty().uppercase(Locale.ROOT).split(Regex("[\r\n]+"))) {
            val tk = raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (tk.size >= 4 && tk[0].length == 1 && tk[1].length in 4..5 && tk[2].length == 2) {
                try {
                    val prio = tk[0].toLong(16); val pgn = tk[1].toLong(16); val sa = tk[2].toLong(16)
                    out += CanFrame((prio shl 26) or (pgn shl 8) or sa, tk.drop(3).map { it.toInt(16) })
                } catch (_: NumberFormatException) {}
            } else out += Uds.frames(raw, ext = true)
        }
        return out
    }

    /** DM1/DM2 verisi: lamba baytları + 4 baytlık SPN/FMI kayıtları. */
    fun dtcs(data: List<Int>, source: Int): Pair<J1939Lamps, List<J1939Dtc>> {
        val l = data.getOrElse(0) { 0 }
        val lamps = J1939Lamps(l shr 6 and 3 == 1, l shr 4 and 3 == 1, l shr 2 and 3 == 1, l and 3 == 1)
        val list = mutableListOf<J1939Dtc>()
        var i = 2
        while (i + 3 < data.size) {
            val b0 = data[i]; val b1 = data[i + 1]; val b2 = data[i + 2]; val b3 = data[i + 3]
            val spn = b0 or (b1 shl 8) or ((b2 and 0xE0) shl 11)
            val fmi = b2 and 0x1F
            if (spn != 0 && !(b0 == 0xFF && b1 == 0xFF)) list += J1939Dtc(spn, fmi, b3 and 0x7F, source)
            i += 4
        }
        return lamps to list
    }

    /** Arıza türü (FMI) — SAE J1939-73. */
    val FMI = mapOf(
        0 to "Değer çok yüksek (ciddi)", 1 to "Değer çok düşük (ciddi)", 2 to "Veri tutarsız / hatalı",
        3 to "Voltaj yüksek veya kısa devre (+)", 4 to "Voltaj düşük veya kısa devre (şase)", 5 to "Akım düşük veya devre açık",
        6 to "Akım yüksek veya kısa devre", 7 to "Mekanik sistem yanıt vermiyor", 8 to "Frekans/sinyal hatalı",
        9 to "Güncelleme hızı hatalı", 10 to "Değişim hızı hatalı", 11 to "Tanımlanamayan arıza", 12 to "Cihaz/bileşen arızalı",
        13 to "Kalibrasyon dışı", 14 to "Özel talimat", 15 to "Değer yüksek (hafif)", 16 to "Değer yüksek (orta)",
        17 to "Değer düşük (hafif)", 18 to "Değer düşük (orta)", 19 to "Ağ verisi hatalı", 31 to "Durum mevcut",
    )

    /** Sık görülen SPN'ler. */
    val SPN = mapOf(
        27 to "EGR valf konumu", 51 to "Gaz kelebeği konumu", 84 to "Araç hızı", 91 to "Gaz pedalı konumu",
        94 to "Yakıt besleme basıncı", 97 to "Yakıtta su", 98 to "Yağ seviyesi", 100 to "Motor yağ basıncı",
        102 to "Turbo / manifold basıncı", 105 to "Emme manifoldu sıcaklığı", 108 to "Barometrik basınç",
        110 to "Soğutma suyu sıcaklığı", 111 to "Soğutma suyu seviyesi", 157 to "Yakıt rayı basıncı",
        158 to "Kontak voltajı", 168 to "Akü voltajı", 171 to "Dış hava sıcaklığı", 172 to "Hava giriş sıcaklığı",
        174 to "Yakıt sıcaklığı", 175 to "Yağ sıcaklığı", 190 to "Motor devri", 412 to "EGR sıcaklığı",
        520 to "Retarder torku", 597 to "Fren anahtarı", 598 to "Debriyaj anahtarı", 629 to "Kontrol ünitesi",
        636 to "Eksantrik sensörü", 637 to "Krank sensörü", 639 to "J1939 ağı", 641 to "Turbo (VGT) aktüatörü",
        651 to "Enjektör silindir 1", 652 to "Enjektör silindir 2", 653 to "Enjektör silindir 3",
        654 to "Enjektör silindir 4", 655 to "Enjektör silindir 5", 656 to "Enjektör silindir 6",
        677 to "Marş motoru rölesi", 1209 to "Egzoz basıncı", 1761 to "AdBlue seviyesi", 3031 to "AdBlue sıcaklığı",
        3216 to "NOx sensörü (giriş)", 3226 to "NOx sensörü (çıkış)", 3251 to "DPF fark basıncı", 3242 to "DPF giriş sıcaklığı",
        3719 to "DPF is yükü", 4364 to "SCR verimi", 5246 to "SCR uyarı (güç kısıtlaması)", 3361 to "AdBlue dozaj ünitesi",
    )

    fun describe(d: J1939Dtc) = (SPN[d.spn] ?: "SPN ${d.spn}") + " — " + (FMI[d.fmi] ?: "FMI ${d.fmi}")

    /** Kaynak adres adları (J1939-81). */
    fun sourceName(sa: Int) = when (sa) {
        0x00 -> "Motor #1"; 0x01 -> "Motor #2"; 0x03 -> "Şanzıman"; 0x0B -> "Fren (EBS/ABS)"; 0x0F -> "Retarder"
        0x10 -> "Debriyaj/şanzıman"; 0x17 -> "Gösterge paneli"; 0x21 -> "Gövde kontrol"; 0x27 -> "Yönetim bilgisayarı"
        0x31 -> "Kabin kontrol"; 0x3D -> "Egzoz son işlem (SCR/DPF)"; 0x47 -> "Klima"; 0x80, 0x81 -> "Hidrolik / iş ekipmanı"
        else -> String.format(Locale.ROOT, "Kaynak %02X", sa)
    }
}
