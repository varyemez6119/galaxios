package com.kiriko.obd

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Teşhis raporu: satırlar saf fonksiyonla üretilir (test edilebilir), PDF'e Android'in PdfDocument'ı ile yazılır. */
object Report {
    enum class Style { TITLE, HEAD, TEXT, MUTED, BAD, GOOD }
    data class Line(val style: Style, val text: String)

    private val TR = Locale.forLanguageTag("tr")
    private fun f(v: Double?, d: Int = 0) = v?.let { String.format(TR, "%.${d}f", it) } ?: "—"

    fun lines(s: ObdState, now: Long = System.currentTimeMillis()): List<Line> {
        val out = mutableListOf<Line>()
        fun head(t: String) { out += Line(Style.HEAD, t) }
        fun text(t: String) { out += Line(Style.TEXT, t) }
        fun kv(k: String, v: String?) { if (!v.isNullOrBlank()) out += Line(Style.TEXT, "$k: $v") }
        out += Line(Style.TITLE, "Kiriko OBD — Teşhis raporu")
        out += Line(Style.MUTED, SimpleDateFormat("d MMMM yyyy HH:mm", TR).format(Date(now)) + " · " + s.adapter + (if (s.elm.isNotEmpty()) " (${s.elm})" else ""))

        head("Araç")
        kv("Araç tipi", s.profile.title)
        kv("Protokol", s.protocol)
        kv("Şasi no (VIN)", s.vin ?: "araç vermiyor")
        if (!s.heavy) kv("Motor", if (s.diesel) "Dizel" else "Benzinli")
        kv("Motor beyni", s.info.ecuName)
        if (s.info.calIds.isNotEmpty()) kv("Yazılım (CAL ID)", s.info.calIds.joinToString(", "))
        if (s.info.cvns.isNotEmpty()) kv("Doğrulama (CVN)", s.info.cvns.joinToString(", "))
        kv("Motor bileşeni", s.info.component)
        kv("Yazılım", s.info.software)
        if (s.heavy) {
            kv("Motor saati", s.jValues[J1939.HOURS]?.let { f(it, 1) + " sa" })
            kv("Toplam mesafe", s.jValues["distance"]?.let { f(it) + " km" })
        } else s.values[0x31]?.let { kv("Kodlar silindikten sonra yol", f(it) + " km") }
        kv("Akü", s.voltage?.let { f(it, 1) + " V" })

        if (s.heavy) {
            head("Uyarı lambaları")
            val l = s.jLamps
            text(if (l == null) "Okunamadı" else listOfNotNull("MIL".takeIf { l.mil }, "Kırmızı STOP".takeIf { l.red }, "Sarı uyarı".takeIf { l.amber }, "Koruma".takeIf { l.protect })
                .joinToString(", ").ifEmpty { "Hepsi sönük" })
            head("Etkin arızalar (DM1)")
            jlist(out, s.jActive)
            head("Geçmiş arızalar (DM2)")
            jlist(out, s.jPrevious)
        } else {
            head("Motor arıza lambası (MIL)")
            out += if (s.mil == true) Line(Style.BAD, "YANIYOR — ${s.dtcCount ?: 0} kayıtlı kod") else Line(Style.GOOD, "Sönük")
            codes(out, "Kayıtlı arızalar", s.stored)
            codes(out, "Bekleyen arızalar", s.pending)
            codes(out, "Kalıcı arızalar", s.permanent)
        }

        s.freeze?.let { ff ->
            head("Dondurulmuş kare" + (ff.dtc?.let { " ($it)" } ?: ""))
            if (ff.dtc == null) text("Kayıtlı kare yok.")
            ff.values.toSortedMap().forEach { (pid, v) -> Pids.BY_ID[pid]?.let { p -> text("${p.name}: ${Pids.format(p, v)} ${p.unit}") } }
        }

        if (!s.heavy && s.monitors.isNotEmpty()) {
            head("Hazırlık testleri (readiness)")
            s.monitors.forEach { m -> out += Line(if (m.complete) Style.TEXT else Style.BAD, "${m.name}: ${if (m.complete) "tamam" else "TAMAMLANMADI"}") }
        }

        s.tests06?.takeIf { it.isNotEmpty() }?.let { list ->
            head("Test sonuçları (Mod 06)")
            list.forEach { t -> out += Line(if (t.pass) Style.TEXT else Style.BAD,
                "${t.name} · ${Mode06.tidName(t.mid, t.tid)}: ${t.scaled} (sınır ${t.scaledMin}–${t.scaledMax}) ${if (t.pass) "geçti" else "KALDI"}") }
        }

        if (s.modules.isNotEmpty()) {
            head("Kontrol modülleri (${s.modules.size})")
            s.modules.forEach { m ->
                val part = m.ident["Parça no"] ?: m.ident.entries.firstOrNull { it.key.contains("Parça") }?.value
                out += Line(Style.TEXT, "${m.name} [${m.txText()}]" + (part?.let { " · $it" } ?: ""))
                when {
                    m.dtcs == null -> out += Line(Style.MUTED, "   arıza kodları okunamadı")
                    m.dtcs.isEmpty() -> out += Line(Style.MUTED, "   arıza kodu yok")
                    else -> m.dtcs.forEach { d -> out += Line(Style.BAD, "   ${d.code} — ${Dtc.describe(d.code.take(5))} (${d.state})") }
                }
            }
        }

        val b = Battery.evaluate(s.battery, s.heavy)
        if (b.isNotEmpty()) {
            head("Akü ve şarj testi")
            b.forEach { v -> out += Line(when (v.level) { 0 -> Style.GOOD; 1 -> Style.TEXT; else -> Style.BAD }, "${v.title}: ${v.text}") }
        }

        if (s.values.isNotEmpty()) {
            head("Rapor anındaki değerler")
            listOf(Pids.RPM, Pids.COOLANT, Pids.SPEED, Pids.LOAD, Pids.INTAKE, Pids.OIL, Pids.FUEL_LEVEL, 0x06, 0x07).forEach { pid ->
                val v = s.values[pid] ?: return@forEach
                val p = Pids.BY_ID[pid] ?: return@forEach
                text("${p.name}: ${Pids.format(p, v)} ${p.unit}")
            }
        }
        out += Line(Style.MUTED, "")
        out += Line(Style.MUTED, "Bu rapor araçtan okunan verilerden otomatik üretildi; ekspertiz ve mekanik kontrolün yerini tutmaz. " +
            "Kodların silinmesinden kısa süre sonra alınan raporda arızalar görünmeyebilir: hazırlık testlerine ve \"kodlar silindikten sonra yol\" değerine bak.")
        return out
    }

    private fun codes(out: MutableList<Line>, title: String, list: List<String>?) {
        out += Line(Style.HEAD, "$title (${list?.size ?: "?"})")
        when {
            list == null -> out += Line(Style.MUTED, "Okunamadı")
            list.isEmpty() -> out += Line(Style.GOOD, "Yok")
            else -> list.forEach { out += Line(Style.BAD, "$it — ${Dtc.describe(it)}") }
        }
    }

    private fun jlist(out: MutableList<Line>, list: List<J1939Dtc>?) {
        when {
            list == null -> out += Line(Style.MUTED, "Okunamadı")
            list.isEmpty() -> out += Line(Style.GOOD, "Yok")
            else -> list.forEach { out += Line(Style.BAD, "${it.code} (${J1939.sourceName(it.source)}, ${it.count} kez) — ${J1939.describe(it)}") }
        }
    }

    /** A4 PDF olarak yazar. */
    fun writePdf(lines: List<Line>, file: File) {
        val doc = PdfDocument()
        val w = 595; val h = 842; val margin = 40f
        fun paint(style: Style) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = when (style) { Style.TITLE -> 18f; Style.HEAD -> 12.5f; else -> 10f }
            typeface = if (style == Style.TITLE || style == Style.HEAD) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            color = when (style) { Style.MUTED -> Color.GRAY; Style.BAD -> Color.rgb(200, 30, 30); Style.GOOD -> Color.rgb(20, 140, 60); Style.HEAD -> Color.rgb(230, 80, 20); else -> Color.BLACK }
        }
        var pageNo = 1
        var page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, pageNo).create())
        var y = margin
        for (line in lines) {
            val p = paint(line.style)
            if (line.style == Style.HEAD) y += 8f
            var rest = line.text
            do {
                val n = if (rest.isEmpty()) 0 else p.breakText(rest, true, w - 2 * margin, null).coerceAtLeast(1)
                var cut = n
                if (n < rest.length) rest.lastIndexOf(' ', n).let { if (it > n / 2) cut = it + 1 }
                val part = rest.take(cut)
                rest = rest.drop(cut)
                if (y + p.textSize > h - margin) {
                    doc.finishPage(page); pageNo++
                    page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, pageNo).create()); y = margin
                }
                y += p.textSize + 3f
                page.canvas.drawText(part.trimEnd(), margin, y, p)
            } while (rest.isNotEmpty())
            if (line.style == Style.TITLE) y += 4f
        }
        doc.finishPage(page)
        FileOutputStream(file).use { doc.writeTo(it) }
        doc.close()
    }
}
