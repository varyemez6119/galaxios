package com.kiriko.aidetect

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/** Okunan plaka kaydi. */
data class PlateEntry(
    val text: String,
    val vehicle: String,   // ingilizce sinif adi (ikon/renk icin)
    val firstSeen: Long,
    var lastSeen: Long,
    var reads: Int,
    val turkish: Boolean,
    var watched: Boolean = false,   // aranan listede
    var lat: Double? = null,
    var lon: Double? = null,
    var kmh: Float? = null,         // olculen hiz (varsa)
)

/**
 * Plaka okuyucu: arac (veya "license plate") kutularini kirpar, ML Kit ile yaziyi okur,
 * Turk plaka kuralina gore duzeltir ve her takip ID'si icin oylama yapar.
 */
class PlateReader {
    private val ocr = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val exec = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)

    // takip ID -> (plaka -> oy)
    private val votes = java.util.concurrent.ConcurrentHashMap<Int, java.util.concurrent.ConcurrentHashMap<String, Int>>()
    private val lastTry = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    /** UI'nin okudugu: takip ID -> en iyi plaka. */
    @Volatile var plateById: Map<Int, String> = emptyMap(); private set

    /** Yeni/guncellenen kayitlar icin geri cagri (OCR thread'inden). */
    var onPlate: ((trackId: Int, text: String, vehicle: String, turkish: Boolean) -> Unit)? = null

    /** Analiz thread'inden her karede cagrilir. Mesgulse hicbir sey yapmaz. */
    fun submit(frame: Bitmap, dets: List<Detection>) {
        if (busy.get()) return
        val now = SystemClock.elapsedRealtime()
        val vehicles = dets.filter { it.name in VEHICLES }
        val plates = dets.filter { it.name == PLATE }
        if (vehicles.isEmpty() && plates.isEmpty()) return

        data class Job(val crop: Bitmap, val trackId: Int, val vehicle: String)
        val jobs = ArrayList<Job>()

        // 1) Modelin buldugu plaka kutulari (en net sonuc)
        for (p in plates.sortedByDescending { it.box.width() }.take(2)) {
            val owner = vehicles.filter { it.box.contains(p.box.centerX(), p.box.centerY()) }
                .minByOrNull { it.box.width() * it.box.height() }
            val id = owner?.id ?: -p.id
            if (now - (lastTry[id] ?: 0) < 250) continue
            crop(frame, p.box, 0.18f, 0.35f, minH = 110)?.let { jobs += Job(it, id, owner?.name ?: "car") }
            lastTry[id] = now
        }
        // 2) Plaka kutusu yoksa aracin alt kismini tara (buyukten kucuge, en fazla 2)
        if (jobs.isEmpty()) {
            for (v in vehicles.sortedByDescending { it.box.width() * it.box.height() }) {
                if (jobs.size >= 2) break
                val confirmed = (votes[v.id]?.values?.maxOrNull() ?: 0) >= 3
                val wait = if (confirmed) 2500 else 350
                if (now - (lastTry[v.id] ?: 0) < wait) continue
                if (v.box.width() < 60) continue // cok uzak
                val b = v.box
                val region = RectF(b.left, b.top + b.height() * 0.35f, b.right, b.bottom)
                crop(frame, region, 0.02f, 0.02f, minH = 0)?.let { jobs += Job(it, v.id, v.name) }
                lastTry[v.id] = now
            }
        }
        if (jobs.isEmpty()) return

        busy.set(true)
        exec.execute {
            try {
                for (j in jobs) {
                    val text = try {
                        Tasks.await(ocr.process(InputImage.fromBitmap(j.crop, 0)))
                    } catch (_: Exception) { null } finally { j.crop.recycle() }
                    text ?: continue
                    val best = bestOf(text) ?: continue
                    vote(j.trackId, best.first, j.vehicle, best.second)
                }
            } finally {
                busy.set(false)
            }
        }
    }

    /** OCR sonucundan en iyi plaka adayi. */
    private fun bestOf(text: com.google.mlkit.vision.text.Text): Pair<String, Boolean>? {
        val lines = text.textBlocks.flatMap { it.lines }
        val cands = candidates(lines.map { l -> l.text to l.boundingBox })
        for (line in lines) {
            // satir parcalarini birlestir (orn. "34" "ABC" "123" ayri okunursa)
            val els = line.elements.map { it.text }
            for (i in els.indices) for (k in i + 1..min(els.size, i + 4)) cands += els.subList(i, k).joinToString("")
        }
        return cands.mapNotNull { parse(it) }.maxByOrNull { (if (it.second) 100 else 0) + it.first.length }
    }

    /** Video analizi icin: kirpilmis goruntuyu cagiran thread'de okur (bloklar). */
    fun readBlocking(crop: Bitmap): Pair<String, Boolean>? {
        val text = try { Tasks.await(ocr.process(InputImage.fromBitmap(crop, 0))) } catch (_: Exception) { null } ?: return null
        return bestOf(text)
    }

    /** Video analizi icin kirpma (canli moddakiyle ayni kurallar). */
    fun cropFor(src: Bitmap, r: RectF, plateBox: Boolean): Bitmap? =
        if (plateBox) crop(src, r, 0.18f, 0.35f, minH = 110) else crop(src, r, 0.02f, 0.02f, minH = 0)

    private fun vote(id: Int, plate: String, vehicle: String, turkish: Boolean) {
        val m = votes.getOrPut(id) { java.util.concurrent.ConcurrentHashMap() }
        m[plate] = (m[plate] ?: 0) + 1
        // ayni plakanin bosluk farkli yazimlarini birlestir
        val top = m.maxByOrNull { it.value }!!
        val needed = if (turkish) 1 else 2
        if (top.value >= needed) {
            plateById = HashMap(plateById).apply { put(id, top.key) }
            onPlate?.invoke(id, top.key, vehicle, PLATE_TR.matches(top.key.replace(" ", "")))
        }
        if (votes.size > 300) votes.keys.take(100).toList().forEach { votes.remove(it); lastTry.remove(it) }
    }

    fun reset() {
        exec.execute { votes.clear(); lastTry.clear(); plateById = emptyMap() }
    }

    fun close() {
        exec.shutdown(); ocr.close()
    }

    private fun crop(src: Bitmap, r: RectF, padX: Float, padY: Float, minH: Int): Bitmap? {
        val px = r.width() * padX; val py = r.height() * padY
        val rect = Rect(
            max(0, (r.left - px).toInt()), max(0, (r.top - py).toInt()),
            min(src.width, (r.right + px).toInt()), min(src.height, (r.bottom + py).toInt())
        )
        if (rect.width() < 16 || rect.height() < 8) return null
        val c = Bitmap.createBitmap(src, rect.left, rect.top, rect.width(), rect.height())
        if (minH > 0 && c.height < minH) {
            val s = minH.toFloat() / c.height
            return Bitmap.createScaledBitmap(c, (c.width * s).toInt(), minH, true).also { c.recycle() }
        }
        return c
    }

    companion object {
        const val PLATE = "license plate"

        val VEHICLES = setOf(
            "car", "motorcycle", "bus", "truck", "van", "pickup truck", "minibus", "taxi", "ambulance",
            "police car", "fire truck", "tractor", "excavator", "bulldozer", "wheel loader", "crane truck",
            "forklift", "dump truck", "concrete mixer truck", "road roller", "atv quad bike", "scooter",
            "tow truck", "tanker truck", "trailer", "camper van",
        )

        // Turk plakasi: il kodu (01-81) + 1-3 harf + 2-4 rakam
        private val PLATE_TR = Regex("^(0[1-9]|[1-7][0-9]|8[01])([A-Z]{1,3})(\\d{2,4})$")
        private val TO_DIGIT = mapOf('O' to '0', 'Q' to '0', 'D' to '0', 'I' to '1', 'L' to '1', 'Z' to '2', 'S' to '5', 'B' to '8', 'G' to '6', 'T' to '7')
        private val TO_LETTER = mapOf('0' to 'O', '1' to 'I', '2' to 'Z', '5' to 'S', '8' to 'B', '6' to 'G', '4' to 'A', '7' to 'T')

        /**
         * OCR satirlarindan aday metinler. Iki satirli plakalar (motosiklet "54 AIL" / "801",
         * kare plaka "34" / "AB 123") icin ust ust duran satirlari da birlestirir.
         */
        fun candidates(lines: List<Pair<String, Rect?>>): ArrayList<String> {
            val out = ArrayList<String>()
            lines.forEach { out += it.first }
            for (a in lines) for (b in lines) {
                if (a === b) continue
                val ra = a.second ?: continue
                val rb = b.second ?: continue
                if (rb.centerY() <= ra.centerY()) continue                 // b, a'nin altinda olmali
                val h = max(ra.height(), rb.height())
                if (rb.top - ra.bottom > h * 1.2f) continue                 // cok uzak
                val overlap = min(ra.right, rb.right) - max(ra.left, rb.left)
                if (overlap < min(ra.width(), rb.width()) * 0.4f) continue  // yatayda ayni hizada degil
                out += a.first + b.first
            }
            return out
        }

        // Il kodu + yalniz harfler: iki satirli plakanin ust yarisi ("54 AIL"), tam plaka degil
        private val HALF_TR = Regex("^(0[1-9]|[1-7][0-9]|8[01])[A-Z]{1,3}[0-9]?$")

        /** @return (bicimli plaka, Turk plakasi mi) veya null */
        fun parse(raw: String): Pair<String, Boolean>? {
            var s = raw.uppercase()
                .replace('İ', 'I').replace('Ş', 'S').replace('Ğ', 'G').replace('Ü', 'U').replace('Ö', 'O').replace('Ç', 'C')
                .filter { it.isLetterOrDigit() }
            // "TR" seridi okunduysa at
            if (s.startsWith("TR") && s.length >= 7) s = s.substring(2)
            if (s.length < 5 || s.length > 9) return null

            // Turk bicimini harf/rakam karisikligi duzelterek dene: 2 rakam + 1-3 harf + 2-4 rakam.
            // En az duzeltme gerektiren yorum kazanir.
            var best: Pair<String, Int>? = null
            for (letters in 1..3) {
                val digitsTail = s.length - 2 - letters
                if (digitsTail !in 2..4) continue
                val fixed = StringBuilder()
                var ok = true
                var subs = 0
                for ((i, ch) in s.withIndex()) {
                    val wantDigit = i < 2 || i >= 2 + letters
                    val c = if (wantDigit) (if (ch.isDigit()) ch else TO_DIGIT[ch]) else (if (ch.isLetter()) ch else TO_LETTER[ch])
                    if (c == null) { ok = false; break }
                    if (c != ch) subs++
                    fixed.append(c)
                }
                if (!ok) continue
                val f = fixed.toString()
                val m = PLATE_TR.matchEntire(f) ?: continue
                val (il, harf, no) = m.destructured
                // Gecerli kombinasyonlar: 1 harf->4 rakam, 2 harf->3-4 rakam, 3 harf->2-3 rakam
                val valid = when (harf.length) { 1 -> no.length == 4; 2 -> no.length in 3..4; else -> no.length in 2..3 }
                if (!valid) continue
                // Turk plakalarinda Q, W, X harfleri kullanilmaz
                if (harf.any { it in "QWX" }) continue
                if (best == null || subs < best.second) best = "$il $harf $no" to subs
            }
            if (best != null) return best.first to true
            if (HALF_TR.matches(s)) return null
            // Yabanci / ozel plaka: en az 2 harf ve 2 rakam, 5-8 karakter
            if (s.length in 6..8 &&s.count { it.isDigit() } >= 2 && s.count { it.isLetter() } >= 2 && s.any { it.isDigit() } && s.first().isLetterOrDigit()) {
                return s to false
            }
            return null
        }
    }
}
