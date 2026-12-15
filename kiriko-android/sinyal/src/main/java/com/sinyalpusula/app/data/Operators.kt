package com.sinyalpusula.app.data

/** Türkiye'deki operatörlerin adı ve haritadaki rengi (MCC 286). */
object Operators {

    fun name(mcc: Int?, mnc: Int?): String? = if (mcc != 286) null else when (mnc) {
        1 -> "Turkcell"
        2 -> "Vodafone"
        3 -> "Türk Telekom"
        else -> null
    }

    /** Diğer operatörlerin kuleleri için renk (ARGB). Kendi operatörün her zaman mavi çizilir. */
    fun color(mnc: Int?): Long = when (mnc) {
        1 -> 0xFFFFC400   // sarı
        2 -> 0xFFE60000   // kırmızı
        3 -> 0xFF7C5CFF   // mor
        else -> 0xFF8A8A8E
    }
}
