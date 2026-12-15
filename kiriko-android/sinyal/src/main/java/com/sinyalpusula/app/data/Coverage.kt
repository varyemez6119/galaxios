package com.sinyalpusula.app.data

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Kapsama kaydının tek noktası: o an bulunulan yer ve bağlı hücrenin sinyali. */
data class CoverageSample(
    val timeMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float,
    val dbm: Int,
    val tech: String,
    /** Hücrenin tam kimliği (MCC-MNC-TAC-CI) ya da yoksa null. */
    val cellKey: String?,
    /** Kule kimliği: LTE'de eNB, diğerlerinde hücre kimliği. Aynı kuleye ait ölçümler bununla toplanır. */
    val siteKey: String?,
    val pci: Int?,
    val rsrq: Int?,
)

/**
 * Kapsama ölçümlerini uygulamanın kendi klasöründe (files/coverage.csv) tutar.
 * Her ölçüm bir satır olarak sona eklenir; uygulama kapanıp açılınca geri yüklenir.
 */
class CoverageStore(context: Context) {

    private val file = File(context.filesDir, "coverage.csv")
    private val samples = ArrayList<CoverageSample>()

    init {
        if (file.exists()) {
            file.forEachLine { line -> parse(line)?.let(samples::add) }
            // Çok büyürse en eski ölçümleri bırak
            if (samples.size > MAX) {
                val keep = samples.takeLast(MAX)
                samples.clear(); samples.addAll(keep)
                rewrite()
            }
        }
    }

    val all: List<CoverageSample> get() = samples.toList()
    val size: Int get() = samples.size
    val last: CoverageSample? get() = samples.lastOrNull()

    fun add(s: CoverageSample) {
        samples.add(s)
        file.appendText(format(s) + "\n")
    }

    fun clear() {
        samples.clear()
        file.delete()
    }

    private fun rewrite() {
        file.writeText(samples.joinToString("") { format(it) + "\n" })
    }

    private fun format(s: CoverageSample) = listOf(
        s.timeMs, s.lat, s.lon, s.accuracyM, s.dbm, s.tech,
        s.cellKey.orEmpty(), s.siteKey.orEmpty(), s.pci?.toString().orEmpty(), s.rsrq?.toString().orEmpty(),
    ).joinToString(";")

    private fun parse(line: String): CoverageSample? {
        val p = line.split(';')
        if (p.size < 10) return null
        return runCatching {
            CoverageSample(
                timeMs = p[0].toLong(), lat = p[1].toDouble(), lon = p[2].toDouble(),
                accuracyM = p[3].toFloat(), dbm = p[4].toInt(), tech = p[5],
                cellKey = p[6].ifEmpty { null }, siteKey = p[7].ifEmpty { null },
                pci = p[8].toIntOrNull(), rsrq = p[9].toIntOrNull(),
            )
        }.getOrNull()
    }

    /** Excel / Google Sheets için virgüllü CSV. */
    fun exportCsv(dir: File): File {
        val out = File(dir, "kapsama-${stamp()}.csv")
        out.bufferedWriter().use { w ->
            w.write("zaman,enlem,boylam,dogruluk_m,dbm,teknoloji,hucre,kule,pci,rsrq\n")
            samples.forEach { s ->
                w.write(listOf(iso(s.timeMs), s.lat, s.lon, s.accuracyM, s.dbm, s.tech,
                    s.cellKey.orEmpty(), s.siteKey.orEmpty(), s.pci ?: "", s.rsrq ?: "").joinToString(","))
                w.write("\n")
            }
        }
        return out
    }

    /** Google Earth, OsmAnd vb. için GPX; her nokta sinyal gücünü adında taşır. */
    fun exportGpx(dir: File): File {
        val out = File(dir, "kapsama-${stamp()}.gpx")
        out.bufferedWriter().use { w ->
            w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            w.write("<gpx version=\"1.1\" creator=\"Sinyal Pusulasi\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
            samples.forEach { s ->
                w.write("  <wpt lat=\"${s.lat}\" lon=\"${s.lon}\"><time>${iso(s.timeMs)}</time>")
                w.write("<name>${s.dbm} dBm</name><desc>${s.tech} ${s.siteKey.orEmpty()}</desc></wpt>\n")
            }
            w.write("  <trk><name>Kapsama kaydi</name><trkseg>\n")
            samples.forEach { s ->
                w.write("    <trkpt lat=\"${s.lat}\" lon=\"${s.lon}\"><time>${iso(s.timeMs)}</time></trkpt>\n")
            }
            w.write("  </trkseg></trk>\n</gpx>\n")
        }
        return out
    }

    private fun stamp() = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())

    private fun iso(ms: Long) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

    private companion object {
        const val MAX = 50_000
    }
}
