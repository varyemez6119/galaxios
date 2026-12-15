package com.kiriko.obd

/** Sık görülen genel (SAE) arıza kodlarının Türkçe açıklamaları. Üretici kodları için grup açıklaması döner. */
object Dtc {
    private val KNOWN = mapOf(
        "P0010" to "A eksantrik zamanlama aktüatörü devresi (B1)",
        "P0011" to "A eksantrik zamanlaması fazla avanslı (B1)",
        "P0016" to "Krank–eksantrik konum korelasyonu (B1, sensör A)",
        "P0030" to "O₂ sensörü ısıtıcı devresi (B1S1)",
        "P0036" to "O₂ sensörü ısıtıcı devresi (B1S2)",
        "P0068" to "MAP/MAF – gaz kelebeği konumu uyumsuz",
        "P0087" to "Yakıt rayı basıncı çok düşük",
        "P0088" to "Yakıt rayı basıncı çok yüksek",
        "P0100" to "Hava akış (MAF) sensörü devresi",
        "P0101" to "MAF sensörü aralık/performans",
        "P0102" to "MAF sensörü düşük giriş",
        "P0103" to "MAF sensörü yüksek giriş",
        "P0105" to "Manifold basınç (MAP) sensörü devresi",
        "P0106" to "MAP sensörü aralık/performans",
        "P0107" to "MAP sensörü düşük giriş",
        "P0108" to "MAP sensörü yüksek giriş",
        "P0110" to "Emme havası sıcaklık sensörü devresi",
        "P0112" to "Emme havası sıcaklık sensörü düşük",
        "P0113" to "Emme havası sıcaklık sensörü yüksek",
        "P0115" to "Soğutma suyu sıcaklık sensörü devresi",
        "P0116" to "Soğutma suyu sıcaklık sensörü aralık/performans",
        "P0117" to "Soğutma suyu sıcaklık sensörü düşük",
        "P0118" to "Soğutma suyu sıcaklık sensörü yüksek",
        "P0120" to "Gaz kelebeği konum sensörü devresi",
        "P0121" to "Gaz kelebeği konum sensörü aralık/performans",
        "P0122" to "Gaz kelebeği konum sensörü düşük",
        "P0123" to "Gaz kelebeği konum sensörü yüksek",
        "P0125" to "Kapalı devre yakıt kontrolü için soğutma suyu yetersiz sıcak",
        "P0128" to "Termostat arızası (motor ısınmıyor)",
        "P0130" to "O₂ sensörü devresi (B1S1)",
        "P0131" to "O₂ sensörü düşük voltaj (B1S1)",
        "P0132" to "O₂ sensörü yüksek voltaj (B1S1)",
        "P0133" to "O₂ sensörü yavaş tepki (B1S1)",
        "P0134" to "O₂ sensörü hareketsiz (B1S1)",
        "P0135" to "O₂ sensörü ısıtıcı devresi (B1S1)",
        "P0136" to "O₂ sensörü devresi (B1S2)",
        "P0137" to "O₂ sensörü düşük voltaj (B1S2)",
        "P0138" to "O₂ sensörü yüksek voltaj (B1S2)",
        "P0140" to "O₂ sensörü hareketsiz (B1S2)",
        "P0141" to "O₂ sensörü ısıtıcı devresi (B1S2)",
        "P0171" to "Karışım çok fakir (B1)",
        "P0172" to "Karışım çok zengin (B1)",
        "P0174" to "Karışım çok fakir (B2)",
        "P0175" to "Karışım çok zengin (B2)",
        "P0190" to "Yakıt rayı basınç sensörü devresi",
        "P0201" to "Enjektör devresi – silindir 1",
        "P0202" to "Enjektör devresi – silindir 2",
        "P0203" to "Enjektör devresi – silindir 3",
        "P0204" to "Enjektör devresi – silindir 4",
        "P0217" to "Motor aşırı ısındı",
        "P0219" to "Motor aşırı devir",
        "P0234" to "Turbo aşırı basınç",
        "P0299" to "Turbo basıncı düşük",
        "P0300" to "Rastgele/çoklu silindir ateşleme hatası",
        "P0301" to "Silindir 1 ateşleme hatası",
        "P0302" to "Silindir 2 ateşleme hatası",
        "P0303" to "Silindir 3 ateşleme hatası",
        "P0304" to "Silindir 4 ateşleme hatası",
        "P0305" to "Silindir 5 ateşleme hatası",
        "P0306" to "Silindir 6 ateşleme hatası",
        "P0325" to "Vuruntu sensörü devresi (B1)",
        "P0327" to "Vuruntu sensörü düşük giriş (B1)",
        "P0335" to "Krank mili konum sensörü devresi",
        "P0336" to "Krank mili konum sensörü aralık/performans",
        "P0340" to "Eksantrik mili konum sensörü devresi",
        "P0341" to "Eksantrik mili konum sensörü aralık/performans",
        "P0351" to "Ateşleme bobini A devresi",
        "P0352" to "Ateşleme bobini B devresi",
        "P0353" to "Ateşleme bobini C devresi",
        "P0354" to "Ateşleme bobini D devresi",
        "P0380" to "Kızdırma bujisi devresi",
        "P0400" to "EGR akışı arızası",
        "P0401" to "EGR akışı yetersiz",
        "P0402" to "EGR akışı fazla",
        "P0403" to "EGR devresi",
        "P0410" to "İkincil hava enjeksiyon sistemi",
        "P0420" to "Katalizör verimi eşik altında (B1)",
        "P0430" to "Katalizör verimi eşik altında (B2)",
        "P0440" to "Buharlaşma (EVAP) sistemi arızası",
        "P0441" to "EVAP tahliye akışı hatalı",
        "P0442" to "EVAP sisteminde küçük kaçak",
        "P0443" to "EVAP tahliye valfi devresi",
        "P0446" to "EVAP havalandırma kontrol devresi",
        "P0455" to "EVAP sisteminde büyük kaçak (depo kapağı?)",
        "P0456" to "EVAP sisteminde çok küçük kaçak",
        "P0461" to "Yakıt seviye sensörü aralık/performans",
        "P0480" to "Soğutma fanı 1 kontrol devresi",
        "P0500" to "Araç hız sensörü",
        "P0505" to "Rölanti kontrol sistemi",
        "P0506" to "Rölanti devri beklenenden düşük",
        "P0507" to "Rölanti devri beklenenden yüksek",
        "P0560" to "Sistem voltajı",
        "P0562" to "Sistem voltajı düşük",
        "P0563" to "Sistem voltajı yüksek",
        "P0571" to "Fren lambası anahtarı devresi",
        "P0600" to "Seri iletişim hattı",
        "P0601" to "Motor kontrol modülü hafıza hatası",
        "P0606" to "Motor kontrol modülü işlemci hatası",
        "P0700" to "Şanzıman kontrol sistemi (şanzıman beyninde kod var)",
        "P0705" to "Vites konum sensörü devresi",
        "P0715" to "Şanzıman giriş devri sensörü",
        "P0720" to "Şanzıman çıkış devri sensörü",
        "P0730" to "Yanlış dişli oranı",
        "P0740" to "Tork konvertörü kilit devresi",
        "P2002" to "Partikül filtresi (DPF) verimi eşik altında",
        "P2135" to "Gaz kelebeği/pedal konum sensörleri uyumsuz",
        "P2138" to "Gaz pedalı konum sensörleri uyumsuz",
        "P2187" to "Rölantide karışım çok fakir (B1)",
        "P2188" to "Rölantide karışım çok zengin (B1)",
        "P242F" to "Partikül filtresi (DPF) kül dolu",
        "P2463" to "Partikül filtresi (DPF) is birikimi",
        "C0035" to "Sol ön tekerlek hız sensörü",
        "C0040" to "Sağ ön tekerlek hız sensörü",
        "C0045" to "Sol arka tekerlek hız sensörü",
        "C0050" to "Sağ arka tekerlek hız sensörü",
        "C0060" to "Sol ön ABS valfi",
        "C0065" to "Sağ ön ABS valfi",
        "C0070" to "Sol arka ABS valfi",
        "C0075" to "Sağ arka ABS valfi",
        "C0110" to "ABS pompa motoru devresi",
        "C0121" to "ABS valf rölesi devresi",
        "C0131" to "Fren basınç sensörü",
        "C0161" to "Fren pedal (stop) anahtarı",
        "C0196" to "Yaw (dönüş) sensörü",
        "C0455" to "Direksiyon açı sensörü",
        "C0710" to "Direksiyon açı sensörü kalibre değil",
        "B0001" to "Sürücü ön hava yastığı ateşleyici devresi",
        "B0002" to "Sürücü ön hava yastığı ateşleyici devresi 2",
        "B0010" to "Yolcu ön hava yastığı ateşleyici devresi",
        "B0020" to "Sol yan hava yastığı ateşleyici devresi",
        "B0028" to "Sağ yan hava yastığı ateşleyici devresi",
        "B0050" to "Sürücü emniyet kemeri tokası sensörü",
        "B0081" to "Yolcu algılama sistemi",
        "B1000" to "Kontrol modülü iç arızası",
        "U0001" to "Yüksek hızlı CAN hattı",
        "U0100" to "Motor kontrol modülü ile iletişim yok",
        "U0101" to "Şanzıman kontrol modülü ile iletişim yok",
        "U0121" to "ABS modülü ile iletişim yok",
        "U0140" to "Gövde kontrol modülü ile iletişim yok",
        "U0155" to "Gösterge paneli ile iletişim yok",
    )

    fun describe(code: String): String = KNOWN[code] ?: group(code)

    private fun group(code: String): String {
        if (code.length < 5) return "Bilinmeyen kod"
        val generic = code[1] == '0' || code[1] == '2'
        val maker = if (generic) "" else " (üreticiye özel)"
        val area = when (code[0]) {
            'P' -> when (code[2]) {
                '0', '1', '2' -> "Yakıt / hava ölçümü"
                '3' -> "Ateşleme sistemi / tekleme"
                '4' -> "Emisyon kontrol"
                '5' -> "Hız / rölanti kontrolü"
                '6' -> "Bilgisayar / çıkış devreleri"
                '7', '8', '9' -> "Şanzıman"
                'A', 'B', 'C' -> "Hibrit sistem"
                else -> "Motor / şanzıman"
            }
            'C' -> "Şasi (ABS, direksiyon, süspansiyon)"
            'B' -> "Gövde (hava yastığı, klima, kapılar)"
            'U' -> "Ağ / modül iletişimi"
            else -> "Bilinmeyen"
        }
        return "$area$maker"
    }

    fun system(code: String) = when (code.firstOrNull()) {
        'P' -> "Motor/Şanzıman"; 'C' -> "Şasi"; 'B' -> "Gövde"; 'U' -> "İletişim"; else -> "?"
    }
}
