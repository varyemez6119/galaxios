package com.sinyalpusula.app.model

import com.sinyalpusula.app.data.Bands

/**
 * Teknolojiden bağımsız tek bir hücre kaydı.
 * Serving (bağlı olunan) ve komşu hücreler aynı tipte tutulur.
 */
data class CellRecord(
    val tech: String,          // "LTE", "5G NR", "WCDMA", "GSM"
    val isServing: Boolean,    // bağlı olunan hücre mi
    val mcc: String?,          // ülke kodu
    val mnc: String?,          // operatör kodu
    val lacTac: Int?,          // LTE/NR: TAC, GSM/WCDMA: LAC
    val cid: Long?,            // CI / NCI / CID
    val pci: Int?,             // PCI (LTE/NR) / PSC (WCDMA)
    val arfcn: Int?,           // EARFCN / NRARFCN / UARFCN / ARFCN
    val dbm: Int,              // sinyal gücü (dBm)
    val rsrp: Int? = null,     // LTE/NR referans sinyal gücü
    val rsrq: Int? = null,     // LTE/NR referans sinyal kalitesi
    val taMeters: Int? = null, // timing advance'tan kuleye uzaklık (yalnızca bağlı hücrede gelir)
    val taStepMeters: Int? = null, // TA ölçüm adımı: LTE ~78 m, GSM ~550 m
    val sinr: Int? = null,     // LTE RSSNR / NR SS-SINR (dB): sinyalin gürültüden ne kadar temiz olduğu
) {
    /** Frekans bandı (ör. "B3 · 1800 MHz"), kanal numarasından. */
    val band: Bands.Band?
        get() = when (tech) {
            "LTE" -> Bands.lte(arfcn)
            "5G NR" -> Bands.nr(arfcn)
            "WCDMA" -> Bands.wcdma(arfcn)
            "GSM" -> Bands.gsm(arfcn)
            else -> null
        }

    /** OpenCelliD sorgusu + cache için benzersiz anahtar. Tam kimlik yoksa null. */
    fun lookupKey(): String? {
        val mc = mcc ?: return null
        val mn = mnc ?: return null
        val lt = lacTac ?: return null
        val ci = cid ?: return null
        return "$mc-$mn-$lt-$ci"
    }

    /**
     * Kule (site) kimliği: LTE'de hücre kimliği = eNB × 256 + anten, yani aynı eNB aynı kule.
     * Diğer teknolojilerde hücrenin kendisi kullanılır. Kimlik yoksa null.
     */
    fun siteKey(): String? {
        val key = lookupKey() ?: return null
        return if (tech == "LTE" && cid != null) "$mcc-$mnc-enb${cid / 256}" else key
    }

    /** Haritada konumlanabilir mi (tam kimlik var mı). */
    val isLocatable: Boolean get() = lookupKey() != null

    /** 0 (yok) – 4 (mükemmel) arası sinyal çubuğu. */
    fun bars(): Int = when {
        dbm == 0 -> 0
        dbm >= -85 -> 4
        dbm >= -95 -> 3
        dbm >= -105 -> 2
        dbm >= -115 -> 1
        else -> 0
    }

    fun qualityLabel(): String = when (bars()) {
        4 -> "Mükemmel"
        3 -> "İyi"
        2 -> "Orta"
        1 -> "Zayıf"
        else -> "Çok zayıf"
    }
}

/** Bir kulenin coğrafi konumu (OpenCelliD'den). */
data class TowerLocation(
    val lat: Double,
    val lon: Double,
    val rangeMeters: Int,
)
