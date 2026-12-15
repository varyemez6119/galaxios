package com.kiriko.obd

/** Standart mod 01 PID'i: ad, birim, bayt sayısı, çözüm formülü. */
data class Pid(
    val id: Int,
    val name: String,
    val unit: String,
    val width: Int,
    val min: Double = 0.0,
    val max: Double = 100.0,
    val decimals: Int = 0,
    val calc: (IntArray) -> Double,
)

private fun ab(v: IntArray) = v[0] * 256.0 + v[1]
private fun pct(v: IntArray) = v[0] * 100.0 / 255
private fun trim(v: IntArray) = (v[0] - 128) * 100.0 / 128
private fun temp(v: IntArray) = v[0] - 40.0

object Pids {
    const val RPM = 0x0C
    const val SPEED = 0x0D
    const val COOLANT = 0x05
    const val LOAD = 0x04
    const val THROTTLE = 0x11
    const val INTAKE = 0x0F
    const val MAP = 0x0B
    const val MAF = 0x10
    const val FUEL_LEVEL = 0x2F
    const val FUEL_RATE = 0x5E
    const val MODULE_V = 0x42
    const val OIL = 0x5C
    const val TIMING = 0x0E
    const val BARO = 0x33
    const val AMBIENT = 0x46

    val ALL: List<Pid> = listOf(
        Pid(0x04, "Motor yükü", "%", 1) { pct(it) },
        Pid(0x05, "Soğutma suyu sıcaklığı", "°C", 1, -40.0, 130.0) { temp(it) },
        Pid(0x06, "Kısa yakıt trimi (B1)", "%", 1, -25.0, 25.0, 1) { trim(it) },
        Pid(0x07, "Uzun yakıt trimi (B1)", "%", 1, -25.0, 25.0, 1) { trim(it) },
        Pid(0x08, "Kısa yakıt trimi (B2)", "%", 1, -25.0, 25.0, 1) { trim(it) },
        Pid(0x09, "Uzun yakıt trimi (B2)", "%", 1, -25.0, 25.0, 1) { trim(it) },
        Pid(0x0A, "Yakıt basıncı", "kPa", 1, 0.0, 765.0) { it[0] * 3.0 },
        Pid(0x0B, "Emme manifoldu basıncı", "kPa", 1, 0.0, 255.0) { it[0].toDouble() },
        Pid(0x0C, "Motor devri", "rpm", 2, 0.0, 8000.0) { ab(it) / 4 },
        Pid(0x0D, "Araç hızı", "km/sa", 1, 0.0, 240.0) { it[0].toDouble() },
        Pid(0x0E, "Ateşleme avansı", "°", 1, -64.0, 64.0, 1) { it[0] / 2.0 - 64 },
        Pid(0x0F, "Emme havası sıcaklığı", "°C", 1, -40.0, 100.0) { temp(it) },
        Pid(0x10, "Hava akışı (MAF)", "g/s", 2, 0.0, 300.0, 2) { ab(it) / 100 },
        Pid(0x11, "Gaz kelebeği", "%", 1) { pct(it) },
        Pid(0x14, "O₂ sensörü B1S1", "V", 2, 0.0, 1.275, 3) { it[0] / 200.0 },
        Pid(0x15, "O₂ sensörü B1S2", "V", 2, 0.0, 1.275, 3) { it[0] / 200.0 },
        Pid(0x1F, "Motor çalışma süresi", "sn", 2, 0.0, 65535.0) { ab(it) },
        Pid(0x21, "MIL yanarken gidilen yol", "km", 2, 0.0, 65535.0) { ab(it) },
        Pid(0x22, "Yakıt rayı basıncı (bağıl)", "kPa", 2, 0.0, 5177.0, 1) { ab(it) * 0.079 },
        Pid(0x23, "Yakıt rayı basıncı", "kPa", 2, 0.0, 655350.0) { ab(it) * 10 },
        Pid(0x2C, "EGR komutu", "%", 1) { pct(it) },
        Pid(0x2D, "EGR hatası", "%", 1, -100.0, 100.0, 1) { trim(it) },
        Pid(0x2E, "Buharlaşma tahliyesi", "%", 1) { pct(it) },
        Pid(0x2F, "Yakıt seviyesi", "%", 1) { pct(it) },
        Pid(0x30, "Kod silindikten sonra ısınma", "adet", 1, 0.0, 255.0) { it[0].toDouble() },
        Pid(0x31, "Kod silindikten sonra yol", "km", 2, 0.0, 65535.0) { ab(it) },
        Pid(0x33, "Barometrik basınç", "kPa", 1, 0.0, 255.0) { it[0].toDouble() },
        Pid(0x3C, "Katalizör sıcaklığı B1S1", "°C", 2, -40.0, 1000.0) { ab(it) / 10 - 40 },
        Pid(0x3D, "Katalizör sıcaklığı B2S1", "°C", 2, -40.0, 1000.0) { ab(it) / 10 - 40 },
        Pid(0x42, "Modül voltajı", "V", 2, 0.0, 16.0, 2) { ab(it) / 1000 },
        Pid(0x43, "Mutlak yük", "%", 2, 0.0, 400.0) { ab(it) * 100 / 255 },
        Pid(0x44, "Hedef lambda", "λ", 2, 0.0, 2.0, 3) { ab(it) * 2 / 65536 },
        Pid(0x45, "Bağıl gaz kelebeği", "%", 1) { pct(it) },
        Pid(0x46, "Ortam sıcaklığı", "°C", 1, -40.0, 60.0) { temp(it) },
        Pid(0x47, "Gaz kelebeği B", "%", 1) { pct(it) },
        Pid(0x49, "Gaz pedalı D", "%", 1) { pct(it) },
        Pid(0x4A, "Gaz pedalı E", "%", 1) { pct(it) },
        Pid(0x4C, "Gaz kelebeği komutu", "%", 1) { pct(it) },
        Pid(0x4D, "MIL yanarken süre", "dk", 2, 0.0, 65535.0) { ab(it) },
        Pid(0x4E, "Kod silindikten sonra süre", "dk", 2, 0.0, 65535.0) { ab(it) },
        Pid(0x52, "Etanol oranı", "%", 1) { pct(it) },
        Pid(0x59, "Yakıt rayı basıncı (mutlak)", "kPa", 2, 0.0, 655350.0) { ab(it) * 10 },
        Pid(0x5A, "Bağıl gaz pedalı", "%", 1) { pct(it) },
        Pid(0x5B, "Hibrit batarya ömrü", "%", 1) { pct(it) },
        Pid(0x5C, "Motor yağı sıcaklığı", "°C", 1, -40.0, 160.0) { temp(it) },
        Pid(0x5D, "Enjeksiyon zamanlaması", "°", 2, -210.0, 302.0, 1) { ab(it) / 128 - 210 },
        Pid(0x5E, "Yakıt tüketimi", "L/sa", 2, 0.0, 30.0, 2) { ab(it) / 20 },
        Pid(0x61, "Sürücü tork talebi", "%", 1, -125.0, 130.0) { it[0] - 125.0 },
        Pid(0x62, "Gerçek motor torku", "%", 1, -125.0, 130.0) { it[0] - 125.0 },
        Pid(0x63, "Referans motor torku", "Nm", 2, 0.0, 65535.0) { ab(it) },
    )

    val BY_ID: Map<Int, Pid> = ALL.associateBy { it.id }

    /** Gösterge ekranının her turda okuduğu hızlı değerler. */
    val FAST = listOf(RPM, SPEED, THROTTLE, LOAD)

    fun format(pid: Pid, value: Double): String =
        if (pid.decimals == 0) Math.round(value).toString()
        else String.format(java.util.Locale.forLanguageTag("tr"), "%.${pid.decimals}f", value)
}
