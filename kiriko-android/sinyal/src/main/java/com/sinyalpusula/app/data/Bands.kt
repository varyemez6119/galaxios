package com.sinyalpusula.app.data

/**
 * Kanal numarasından (EARFCN / NR-ARFCN / UARFCN / ARFCN) frekans bandını bulur.
 * 3GPP TS 36.101 / 38.101 / 25.101 / 45.005 tablolarının Türkiye ve Avrupa'da kullanılan bantları.
 * Alçak bantlar (800/900 MHz) binaların içine ve uzağa daha iyi ulaşır; yüksek bantlar daha hızlıdır.
 */
object Bands {

    data class Band(val name: String, val mhz: Int) {
        val label: String get() = "$name · $mhz MHz"
    }

    private data class Range(val first: Int, val last: Int, val band: Band)

    private val LTE = listOf(
        Range(0, 599, Band("B1", 2100)),
        Range(1200, 1949, Band("B3", 1800)),
        Range(2750, 3449, Band("B7", 2600)),
        Range(3450, 3799, Band("B8", 900)),
        Range(6150, 6449, Band("B20", 800)),
        Range(9210, 9659, Band("B28", 700)),
        Range(37750, 38249, Band("B38", 2600)),
        Range(38650, 39649, Band("B40", 2300)),
        Range(41590, 43589, Band("B42", 3500)),
    )

    // NR kanal numarası frekansa çevrilir (0–3 GHz: 5 kHz, 3–24 GHz: 15 kHz adım)
    private val NR = listOf(
        Triple(1920.0, 2170.0, Band("n1", 2100)),
        Triple(1710.0, 1880.0, Band("n3", 1800)),
        Triple(2500.0, 2690.0, Band("n7", 2600)),
        Triple(880.0, 960.0, Band("n8", 900)),
        Triple(791.0, 862.0, Band("n20", 800)),
        Triple(703.0, 803.0, Band("n28", 700)),
        Triple(3300.0, 3800.0, Band("n78", 3500)),
    )

    fun lte(earfcn: Int?): Band? = earfcn?.let { e -> LTE.firstOrNull { e in it.first..it.last }?.band }

    fun nr(nrarfcn: Int?): Band? {
        val n = nrarfcn ?: return null
        val mhz = if (n < 600_000) n * 0.005 else 3000.0 + (n - 600_000) * 0.015
        return NR.firstOrNull { mhz in it.first..it.second }?.third
    }

    fun wcdma(uarfcn: Int?): Band? = when (uarfcn) {
        null -> null
        in 10562..10838 -> Band("B1", 2100)
        in 2937..3088 -> Band("B8", 900)
        else -> null
    }

    fun gsm(arfcn: Int?): Band? = when (arfcn) {
        null -> null
        in 0..124, in 975..1023 -> Band("GSM", 900)
        in 512..885 -> Band("DCS", 1800)
        else -> null
    }
}
