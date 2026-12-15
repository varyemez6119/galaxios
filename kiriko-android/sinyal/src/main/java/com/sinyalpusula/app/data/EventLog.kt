package com.sinyalpusula.app.data

import android.content.Context
import android.location.Location
import com.sinyalpusula.app.model.CellRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** Bağlantı günlüğünün bir satırı. */
data class ConnEvent(
    val timeMs: Long,
    val kind: Kind,
    val text: String,
    val dbm: Int?,
    val lat: Double?,
    val lon: Double?,
) {
    enum class Kind { LOST, BACK, TECH, HANDOVER, WEAK }
}

/**
 * Sinyal kopması, geri gelmesi, teknoloji düşüşü (4G → 3G), kule değişimi ve çok zayıf sinyali
 * saat ve yerle birlikte kaydeder (files/events.csv, en fazla 1000 satır).
 * Arka plan servisi çalışıyorsa o, değilse ekran besler; ikisi aynı anda beslemez.
 */
object EventLog {

    private const val MAX = 1000
    private const val WEAK_DBM = -110

    private var file: File? = null
    private val _events = MutableStateFlow<List<ConnEvent>>(emptyList())
    val events: StateFlow<List<ConnEvent>> = _events.asStateFlow()

    private var lastTech: String? = null
    private var lastSite: String? = null
    private var missing = 0
    private var lost = false
    private var weak = false

    @Synchronized
    fun init(context: Context) {
        if (file != null) return
        val f = File(context.applicationContext.filesDir, "events.csv")
        file = f
        if (f.exists()) _events.value = f.readLines().mapNotNull(::parse).takeLast(MAX)
    }

    @Synchronized
    fun observe(context: Context, cells: List<CellRecord>, fix: Location?) {
        init(context)
        val serving = cells.firstOrNull { it.isServing && it.dbm != 0 }
        val loc = fix?.takeIf { System.currentTimeMillis() - it.time < 30_000 }
        fun add(kind: ConnEvent.Kind, text: String) =
            append(ConnEvent(System.currentTimeMillis(), kind, text, serving?.dbm, loc?.latitude, loc?.longitude))

        if (serving == null) {
            // Okuma bir kez boş gelebilir; 3 kez üst üste (~6 sn) yoksa kopmuş say
            if (++missing == 3 && !lost) {
                lost = true
                add(ConnEvent.Kind.LOST, "Sinyal kayboldu" + (lastTech?.let { " ($it)" } ?: ""))
            }
            return
        }
        missing = 0
        if (lost) {
            lost = false
            add(ConnEvent.Kind.BACK, "Sinyal geri geldi · ${serving.tech} ${serving.dbm} dBm")
        }
        val tech = serving.tech
        val prevTech = lastTech
        if (prevTech != null && prevTech != tech) {
            add(ConnEvent.Kind.TECH, "${label(prevTech)} → ${label(tech)}" + if (rank(tech) < rank(prevTech)) " (düştü)" else " (yükseldi)")
        }
        lastTech = tech
        val site = serving.siteKey()
        if (site != null) {
            val prev = lastSite
            if (prev != null && prev != site && prevTech == tech) add(ConnEvent.Kind.HANDOVER, "Kule değişti · ${short(prev)} → ${short(site)}")
            lastSite = site
        }
        if (!weak && serving.dbm < WEAK_DBM) {
            weak = true
            add(ConnEvent.Kind.WEAK, "Sinyal çok zayıf · ${serving.dbm} dBm")
        } else if (weak && serving.dbm >= WEAK_DBM + 4) weak = false
    }

    @Synchronized
    fun clear() {
        _events.value = emptyList()
        file?.delete()
    }

    private fun append(e: ConnEvent) {
        val list = (_events.value + e).takeLast(MAX)
        _events.value = list
        val f = file ?: return
        if (list.size == MAX) f.writeText(list.joinToString("") { format(it) + "\n" }) else f.appendText(format(e) + "\n")
    }

    private fun label(tech: String) = when (tech) {
        "5G NR" -> "5G"
        "LTE" -> "4G"
        "WCDMA" -> "3G"
        "GSM" -> "2G"
        else -> tech
    }

    private fun rank(tech: String) = when (tech) {
        "5G NR" -> 4
        "LTE" -> 3
        "WCDMA" -> 2
        "GSM" -> 1
        else -> 0
    }

    /** "286-03-enb540221" → "eNB 540221". */
    private fun short(site: String) = site.substringAfterLast('-').let { if (it.startsWith("enb")) "eNB " + it.drop(3) else it }

    private fun format(e: ConnEvent) =
        listOf(e.timeMs, e.kind.name, e.text.replace(';', ','), e.dbm ?: "", e.lat ?: "", e.lon ?: "").joinToString(";")

    private fun parse(line: String): ConnEvent? {
        val p = line.split(';')
        if (p.size < 6) return null
        return runCatching {
            ConnEvent(p[0].toLong(), ConnEvent.Kind.valueOf(p[1]), p[2], p[3].toIntOrNull(), p[4].toDoubleOrNull(), p[5].toDoubleOrNull())
        }.getOrNull()
    }
}
