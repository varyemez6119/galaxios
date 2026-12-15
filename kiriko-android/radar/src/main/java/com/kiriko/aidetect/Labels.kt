package com.kiriko.aidetect

import android.content.Context
import java.util.Locale

/** Modelin sinif listesi (assets/kiriko_classes.txt: "ingilizce|turkce"). */
object Classes {
    var en: Array<String> = emptyArray(); private set
    var tr: Array<String> = emptyArray(); private set

    /** Model cikis kanali -> sinif indeksi (">hedef|istem" satirlari hedef sinifa birlesir). */
    var channel: IntArray = IntArray(0); private set

    fun load(ctx: Context) {
        if (en.isNotEmpty()) return
        val all = ctx.assets.open("kiriko_classes.txt").bufferedReader(Charsets.UTF_8).readLines()
            .filter { it.contains('|') }.map { it.split('|').map(String::trim) }
        val rows = all.filter { !it[0].startsWith(">") }
        en = rows.map { it[0] }.toTypedArray()
        tr = rows.map { it[1] }.toTypedArray()
        val names = en.toList()
        channel = all.map { r ->
            if (r[0].startsWith(">")) names.indexOf(r[0].substring(1)) else names.indexOf(r[0])
        }.toIntArray()
    }

    val size get() = en.size
    fun indexOf(name: String) = en.indexOf(name)
}

/** Arayuz dili ve nesne isimleri. */
object L {
    @Volatile var tr = true
    private val TR = Locale.forLanguageTag("tr")

    fun t(tr: String, en: String) = if (this.tr) tr else en

    private val EN_DISPLAY = mapOf("atv quad bike" to "ATV", "crane truck" to "crane", "license plate" to "plate")

    /** Ekranda gosterilecek nesne adi (kutu etiketi). */
    fun name(cls: Int): String {
        val en = Classes.en[cls]
        return if (tr) Classes.tr[cls] else EN_DISPLAY[en] ?: en
    }

    /** Bas harfi buyuk (Turkce'de i -> İ). */
    fun cap(s: String) = s.replaceFirstChar { it.titlecase(if (tr) TR else Locale.US) }

    /** Istatistik satiri: TR'de sayidan sonra cogul eki yok, EN'de cogul. */
    fun rowName(cls: Int): String = if (tr) cap(Classes.tr[cls]) else Style.plural(name(cls))

    fun vehiclesPeople(): Set<Int> =
        (PlateReader.VEHICLES + setOf("person", "bicycle", PlateReader.PLATE)).map { Classes.indexOf(it) }.filter { it >= 0 }.toSet()
}
