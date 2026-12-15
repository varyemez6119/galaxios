package com.kiriko.obd

import org.json.JSONArray
import org.json.JSONObject

/**
 * Servis işlevi. Standart olanlar (OBD Mod 08 gibi) doğrudan çalışır. Üreticiye özel olanlarda
 * (yağ bakımı, DPF, el freni…) komut kodları markaya göre değiştiği için uygulama ilgili modülde
 * test keşfiyle aday rutinleri bulur, kullanıcı dener; işe yarayanı o araç için "tarif" olarak saklar.
 */
data class ServiceFn(
    val id: String,
    val title: String,
    val what: String,
    val profiles: Set<Profile>,
    /** Modül adında aranacak sözcükler (büyük harf, Türkçe karakterli ve karaktersiz). */
    val hints: List<String>,
    val kinds: Set<FoundKind> = setOf(FoundKind.ROUTINE),
    val conditions: List<String>,
    /** Standart işlev: doğrudan gönderilecek OBD isteği (Mod 08 vb.). */
    val standard: String? = null,
)

/** Bir araçta işe yaradığı doğrulanmış servis komut dizisi. */
data class Recipe(
    val fn: String,
    val vehicle: String,
    val moduleName: String,
    val tx: Long,
    val rx: Long,
    val ext: Boolean,
    val kline: Boolean,
    val steps: List<String>,
    val note: String = "",
) {
    fun module() = Module(tx, rx, ext, moduleName, kline = kline)
}

object Services {
    private val ALL_P = Profile.entries.toSet()
    private val STILL = "Araç düz zeminde, el freni çekili, vites P'de / boşta"
    private val IGN = "Kontak açık, motor kapalı"
    private val BATT = "Akü dolu ya da şarj cihazı bağlı (işlem sırasında voltaj düşmemeli)"

    val ALL = listOf(
        ServiceFn("oil", "Yağ bakımı sıfırlama",
            "Bakım aralığı göstergesini (servis uyarısını) sıfırlar. Komut gösterge panelinde ya da motor beyninde bir rutindir.",
            ALL_P, listOf("GOSTERGE", "GÖSTERGE", "KOMBI", "CLUSTER", "INSTRUMENT", "PANEL", "IPC"),
            conditions = listOf(IGN, "Yağ ve filtre değişimi gerçekten yapıldı")),
        ServiceFn("dpf", "DPF rejenerasyonu (zorlamalı)",
            "Partikül filtresindeki isi yakmak için motoru rejenerasyona sokar. 20–40 dakika sürer, egzoz çok ısınır.",
            setOf(Profile.CAR, Profile.HEAVY), listOf("MOTOR", "ENGINE", "ECM", "ECU", "DPF", "SCR", "EGZOZ", "AFTERTREATMENT", "ACM"),
            conditions = listOf("Motor çalışıyor ve sıcak (soğutma suyu 70 °C üstü)", "Açık havada, egzoz yanıcı maddelerden (çim, kâğıt, yakıt) uzakta",
                "Yakıt deposu en az ¼ dolu", STILL, "İşlem bitene kadar motor kapatılmayacak")),
        ServiceFn("epb", "El freni servis modu (balata değişimi)",
            "Elektrikli el freni pistonlarını geri çeker (balata değişimi), işlem sonunda tekrar kapatıp kalibre eder.",
            setOf(Profile.CAR), listOf("EPB", "EL FREN", "PARK", "ABS", "ESP", "FREN", "BRAKE"),
            kinds = setOf(FoundKind.ROUTINE, FoundKind.IO),
            conditions = listOf(IGN, "Araç takozlandı (el freni bırakılacak)", "Tekerlekler yerde ya da araç güvenli şekilde kaldırıldı")),
        ServiceFn("throttle", "Gaz kelebeği adaptasyonu",
            "Kelebek temizliği ya da değişiminden sonra beyne kapalı/açık konumları yeniden öğretir.",
            setOf(Profile.CAR, Profile.MOTO), listOf("MOTOR", "ENGINE", "ECM", "ECU", "DME", "PCM"),
            conditions = listOf(IGN, "Gaz pedalına basılmayacak", "Soğutma suyu 60 °C üstü (çoğu araç ister)")),
        ServiceFn("gearbox", "Şanzıman adaptasyonu sıfırlama",
            "Otomatik / çift kavramalı şanzımanın öğrenilmiş değerlerini sıfırlar ya da yeniden öğrenmeyi başlatır.",
            setOf(Profile.CAR, Profile.HEAVY), listOf("SANZIMAN", "ŞANZIMAN", "TCM", "DSG", "GEARBOX", "TRANS", "GETRIEBE"),
            conditions = listOf("Şanzıman yağı çalışma sıcaklığında (çoğu araç 30–100 °C ister)", STILL, "Ayak frende")),
        ServiceFn("battery", "Akü değişimini tanıtma",
            "Yeni aküyü enerji yönetimine tanıtır; şarj stratejisi sıfırlanır. Akü takviyeli (start-stop) araçlarda gereklidir.",
            setOf(Profile.CAR), listOf("GATEWAY", "AKU", "AKÜ", "BATTERY", "BMS", "ENERJI", "ENERJİ", "POWER", "GOVDE", "GÖVDE", "BCM"),
            conditions = listOf(IGN, "Yeni akü takıldı, kutup başları sıkı")),
        ServiceFn("bleed", "ABS hava alma",
            "ABS ünitesinin pompa ve valflerini sırayla çalıştırarak devredeki havayı tahliye eder.",
            setOf(Profile.CAR, Profile.MOTO, Profile.HEAVY), listOf("ABS", "ESP", "EBS", "FREN", "BRAKE"),
            kinds = setOf(FoundKind.ROUTINE, FoundKind.IO),
            conditions = listOf(IGN, "Fren hidroliği deposu dolu, ikinci kişi tahliye vidalarında", BATT)),
        ServiceFn("sas", "Direksiyon açı sensörü sıfırlama",
            "Rot ayarı ya da direksiyon işinden sonra sensörün sıfır (düz) konumunu öğretir.",
            setOf(Profile.CAR, Profile.HEAVY), listOf("ABS", "ESP", "DIREKSIYON", "DİREKSİYON", "STEERING", "SAS", "EPS"),
            conditions = listOf(IGN, "Tekerlekler tam düz, direksiyon ortada")),
        ServiceFn("hydraulic", "Hidrolik / iş ekipmanı kalibrasyonu",
            "Kepçe, bom, kova gibi iş ekipmanı joystick ve valflerinin uç noktalarını yeniden öğretir.",
            setOf(Profile.HEAVY), listOf("HIDROLIK", "HİDROLİK", "IMPLEMENT", "EKIPMAN", "EKİPMAN", "KEPCE", "KEPÇE", "BOOM"),
            kinds = setOf(FoundKind.ROUTINE, FoundKind.IO),
            conditions = listOf("Makine düz zeminde, ekipman yere indirilmiş", "Hidrolik yağı çalışma sıcaklığında", "Çevrede kimse yok")),
        ServiceFn("evap", "EVAP sızdırmazlık testi (Mod 08)",
            "Standart OBD testi: yakıt buharı sisteminin kaçak testini başlatır (SAE J1979 Mod 08 TID 01). Birçok araç desteklemez; destekleyen araçta servis yöntemidir.",
            setOf(Profile.CAR), emptyList(),
            conditions = listOf(IGN, "Yakıt deposu %15–85 arası dolu", "Depo kapağı sıkı kapalı"),
            standard = "08010000000000"),
    )

    fun forProfile(p: Profile) = ALL.filter { p in it.profiles }

    fun candidates(fn: ServiceFn, modules: List<Module>): List<Module> {
        val hit = modules.filter { m -> fn.hints.any { m.name.uppercase(java.util.Locale.forLanguageTag("tr")).contains(it) || m.name.uppercase(java.util.Locale.ROOT).contains(it) } }
        return hit.ifEmpty { modules }
    }

    /** Tarifin hangi araca ait olduğu: VIN'in üretici kodu (ilk 3), yoksa araç tipi. */
    fun vehicleKey(s: ObdState) = s.vin?.take(3)?.let { "WMI:$it" } ?: "TIP:${s.profile.name}"

    fun encode(list: List<Recipe>): String = JSONArray().apply {
        list.forEach { r ->
            put(JSONObject().put("fn", r.fn).put("vehicle", r.vehicle).put("module", r.moduleName).put("tx", r.tx).put("rx", r.rx)
                .put("ext", r.ext).put("kline", r.kline).put("steps", JSONArray(r.steps)).put("note", r.note))
        }
    }.toString(2)

    fun decode(json: String?): List<Recipe> = try {
        val a = JSONArray(json ?: "[]")
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i); val st = o.getJSONArray("steps")
            Recipe(o.getString("fn"), o.getString("vehicle"), o.optString("module", "Modül"), o.getLong("tx"), o.getLong("rx"),
                o.optBoolean("ext"), o.optBoolean("kline"), (0 until st.length()).map { st.getString(it) }, o.optString("note"))
        }.filter { r -> r.steps.isNotEmpty() && r.steps.all { Uds.parseHex(it) != null } }
    } catch (_: Exception) { emptyList() }

    /** İçe aktarılan tarifleri ekler; aynı işlev + araç + modül varsa yenisi geçerli. */
    fun merge(old: List<Recipe>, new: List<Recipe>) =
        new + old.filter { o -> new.none { it.fn == o.fn && it.vehicle == o.vehicle && it.tx == o.tx } }
}
