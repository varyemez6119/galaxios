package com.kiriko.obd

import java.text.SimpleDateFormat
import java.util.Locale

/** Sürüş kaydı (CSV) okuma: Gösterge sekmesindeki kaydın sütun düzeniyle. */
object Recording {
    /** Grafikte çizilebilen sinyal: anahtar (PID ya da ObdEngine.KEY_…), ad, birim. */
    data class Signal(val key: Int, val name: String, val unit: String, val decimals: Int = 0)

    fun signal(key: Int): Signal = when (key) {
        ObdEngine.KEY_VOLT -> Signal(key, "Akü", "V", 1)
        ObdEngine.KEY_FUEL -> Signal(key, "Tüketim", "L/sa", 1)
        else -> Pids.BY_ID[key]?.let { Signal(key, it.name, it.unit, it.decimals) } ?: Signal(key, String.format(Locale.ROOT, "PID %02X", key), "")
    }

    val COLUMNS: List<Int> get() = ObdEngine.LOG_PIDS + listOf(ObdEngine.KEY_VOLT, ObdEngine.KEY_FUEL)

    fun parse(text: String): List<ObdEngine.Sample> {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
        val cols = COLUMNS
        return text.lineSequence().drop(1).mapNotNull { line ->
            val f = line.split(',')
            if (f.size < 2) return@mapNotNull null
            val t = try { fmt.parse(f[0])?.time } catch (_: Exception) { null } ?: return@mapNotNull null
            val v = HashMap<Int, Double>()
            for (i in cols.indices) f.getOrNull(i + 1)?.toDoubleOrNull()?.let { v[cols[i]] = it }
            ObdEngine.Sample(t, v)
        }.toList()
    }
}
