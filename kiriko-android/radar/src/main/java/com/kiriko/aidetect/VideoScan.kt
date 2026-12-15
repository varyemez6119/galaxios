package com.kiriko.aidetect

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** Video analizinde bulunan plaka. */
data class ScanPlate(
    val text: String,
    val turkish: Boolean,
    val vehicle: String,
    val firstMs: Long,
    val lastMs: Long,
    val reads: Int,
    val watched: Boolean,
    val thumb: String?,     // tarama klasorundeki jpg adi
) {
    fun json() = JSONObject().put("text", text).put("tr", turkish).put("veh", vehicle).put("first", firstMs)
        .put("last", lastMs).put("reads", reads).put("watched", watched).put("thumb", thumb ?: "")

    companion object {
        fun of(o: JSONObject) = ScanPlate(
            o.getString("text"), o.optBoolean("tr"), o.optString("veh", "car"), o.optLong("first"), o.optLong("last"),
            o.optInt("reads", 1), o.optBoolean("watched"), o.optString("thumb").ifEmpty { null }
        )
    }
}

/** Analiz kalitesi: model giris boyutu + saniyedeki kare. */
enum class ScanQuality(val size: Int, val fps: Int, val tr: String, val en: String) {
    FAST(416, 3, "Hızlı", "Fast"),
    NORMAL(416, 6, "Dengeli", "Balanced"),
    DETAILED(640, 6, "Detaylı", "Detailed");
}

/** Bir video analizinin kaydi: filesDir/scans/<id>/result.json (+ plaka kesitleri). */
class ScanResult(
    val id: String,
    val name: String,
    val uri: String,
    val created: Long,
    var durationMs: Long = 0,
    var width: Int = 0,
    var height: Int = 0,
    var quality: ScanQuality = ScanQuality.NORMAL,
    var status: String = STATUS_RUNNING,
    var doneMs: Long = 0,           // videonun islenen kismi
    var frames: Int = 0,
    var workMs: Long = 0,           // harcanan sure
    var error: String? = null,
    var counts: Map<String, Int> = emptyMap(),
    var plates: List<ScanPlate> = emptyList(),
) {
    fun dir(ctx: Context) = File(ScanStore.root(ctx), id)

    fun json(): JSONObject {
        val c = JSONObject(); counts.forEach { (k, v) -> c.put(k, v) }
        val p = JSONArray(); plates.forEach { p.put(it.json()) }
        return JSONObject().put("id", id).put("name", name).put("uri", uri).put("created", created)
            .put("duration", durationMs).put("w", width).put("h", height).put("quality", quality.name)
            .put("status", status).put("done", doneMs).put("frames", frames).put("work", workMs)
            .put("error", error ?: "").put("counts", c).put("plates", p)
    }

    companion object {
        const val STATUS_RUNNING = "running"
        const val STATUS_DONE = "done"
        const val STATUS_CANCELLED = "cancelled"
        const val STATUS_ERROR = "error"

        fun of(o: JSONObject): ScanResult {
            val counts = HashMap<String, Int>()
            o.optJSONObject("counts")?.let { c -> c.keys().forEach { counts[it] = c.getInt(it) } }
            val pa = o.optJSONArray("plates")
            val plates = if (pa == null) emptyList() else (0 until pa.length()).map { ScanPlate.of(pa.getJSONObject(it)) }
            return ScanResult(
                o.getString("id"), o.optString("name"), o.optString("uri"), o.optLong("created"),
                o.optLong("duration"), o.optInt("w"), o.optInt("h"),
                runCatching { ScanQuality.valueOf(o.optString("quality")) }.getOrDefault(ScanQuality.NORMAL),
                o.optString("status", STATUS_DONE), o.optLong("done"), o.optInt("frames"), o.optLong("work"),
                o.optString("error").ifEmpty { null }, counts, plates,
            )
        }
    }
}

object ScanStore {
    fun root(ctx: Context) = File(ctx.filesDir, "scans").apply { mkdirs() }

    fun list(ctx: Context): List<ScanResult> =
        root(ctx).listFiles()?.mapNotNull { d ->
            runCatching { ScanResult.of(JSONObject(File(d, "result.json").readText())) }.getOrNull()
        }?.sortedByDescending { it.created } ?: emptyList()

    fun load(ctx: Context, id: String): ScanResult? =
        runCatching { ScanResult.of(JSONObject(File(File(root(ctx), id), "result.json").readText())) }.getOrNull()

    fun save(ctx: Context, r: ScanResult) {
        val d = r.dir(ctx).apply { mkdirs() }
        val tmp = File(d, "result.json.tmp")
        tmp.writeText(r.json().toString())
        tmp.renameTo(File(d, "result.json"))
    }

    fun delete(ctx: Context, id: String) { File(root(ctx), id).deleteRecursively() }

    fun csv(r: ScanResult, tr: Boolean): String {
        val sb = StringBuilder(if (tr) "Video;Zaman;Plaka;Araç;Tür;Okuma;Aranan\n" else "Video;Time;Plate;Vehicle;Type;Reads;Watched\n")
        for (p in r.plates) {
            sb.append(r.name).append(';').append(fmtTime(p.firstMs)).append(';').append(p.text).append(';')
                .append(p.vehicle).append(';').append(if (p.turkish) "TR" else "?").append(';').append(p.reads)
                .append(';').append(if (p.watched) "!" else "").append('\n')
        }
        return sb.toString()
    }

    fun fmtTime(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}

/**
 * Video analizi: kareleri ornekler, nesneleri bulur/izler, araclarin plakalarini okur.
 * Tek thread'de calisir (servisin is parcacigi).
 */
class VideoScanner(
    private val ctx: Context,
    private val result: ScanResult,
    private val enabled: Set<Int>,
    private val conf: Float,
    private val watchlist: Set<String>,
    private val readPlates: Boolean,
) {
    @Volatile var cancelled = false
    var onProgress: ((ScanResult) -> Unit)? = null

    private class TrackInfo(val cls: Int, val firstMs: Long) {
        var lastMs = firstMs
        var hits = 0
        val votes = HashMap<String, Int>()
        var turkish = HashMap<String, Boolean>()
        var lastTryMs = -1_000_000L
        var thumb: String? = null
        var thumbVotes = 0
    }

    private val tracks = HashMap<Int, TrackInfo>()

    fun run() {
        val q = result.quality
        val frames = VideoFrames(ctx, Uri.parse(result.uri))
        result.durationMs = frames.durationUs / 1000
        result.width = frames.width; result.height = frames.height
        val detector = Detector(ctx, "kiriko_vision.onnx", inputSize = q.size)
        val tracker = Tracker()
        val reader = if (readPlates) PlateReader() else null
        val started = SystemClock.elapsedRealtime()
        var lastReport = 0L
        try {
            frames.run(1_000_000L / q.fps) { pts, bmp ->
                val tMs = pts / 1000
                val dets = tracker.update(detector.detect(bmp, conf).filter { it.cls in enabled }, now = tMs)
                for (d in dets) {
                    val t = tracks.getOrPut(d.id) { TrackInfo(d.cls, tMs) }
                    t.lastMs = tMs; t.hits++
                }
                if (reader != null) plates(reader, bmp, dets, tMs)
                result.doneMs = tMs
                result.frames++
                val now = SystemClock.elapsedRealtime()
                result.workMs = now - started
                if (now - lastReport > 700) {
                    lastReport = now
                    summarize(final = false)
                    onProgress?.invoke(result)
                }
                !cancelled
            }
            result.status = if (cancelled) ScanResult.STATUS_CANCELLED else ScanResult.STATUS_DONE
            if (!cancelled) result.doneMs = result.durationMs
        } finally {
            result.workMs = SystemClock.elapsedRealtime() - started
            detector.close()
            reader?.close()
        }
        summarize(final = true)
    }

    // ---- plakalar ----

    private fun plates(reader: PlateReader, frame: Bitmap, dets: List<Detection>, tMs: Long) {
        val vehicles = dets.filter { it.name in PlateReader.VEHICLES }
        val plateBoxes = dets.filter { it.name == PlateReader.PLATE }
        if (vehicles.isEmpty()) return
        // kucuk nesne esigi videonun cozunurlugune gore (1080 genislikte 60 px)
        val minW = 60f * max(1f, min(frame.width, frame.height) / 1080f)
        var jobs = 0
        // 1) plaka kutusu olan araclar
        for (p in plateBoxes.sortedByDescending { it.box.width() }) {
            if (jobs >= 3) break
            val owner = vehicles.filter { it.box.contains(p.box.centerX(), p.box.centerY()) }
                .minByOrNull { it.box.width() * it.box.height() } ?: continue
            val t = tracks[owner.id] ?: continue
            if (!due(t, tMs)) continue
            t.lastTryMs = tMs
            val crop = reader.cropFor(frame, p.box, plateBox = true) ?: continue
            jobs++
            read(reader, crop, owner, t, frame)
        }
        // 2) diger araclarin alt kismi
        for (v in vehicles.sortedByDescending { it.box.width() * it.box.height() }) {
            if (jobs >= 3) break
            if (v.box.width() < minW) continue
            val t = tracks[v.id] ?: continue
            if (!due(t, tMs)) continue
            t.lastTryMs = tMs
            val b = v.box
            val crop = reader.cropFor(frame, RectF(b.left, b.top + b.height() * 0.35f, b.right, b.bottom), plateBox = false) ?: continue
            jobs++
            read(reader, crop, v, t, frame)
        }
    }

    /** Ayni araci kac ms'de bir okumaya calisalim: onaylandiysa seyrek. */
    private fun due(t: TrackInfo, tMs: Long): Boolean {
        val confirmed = (t.votes.values.maxOrNull() ?: 0) >= 3
        return tMs - t.lastTryMs >= if (confirmed) 3000 else 300
    }

    private fun read(reader: PlateReader, crop: Bitmap, v: Detection, t: TrackInfo, frame: Bitmap) {
        val res = try { reader.readBlocking(crop) } finally { crop.recycle() } ?: return
        val n = (t.votes[res.first] ?: 0) + 1
        t.votes[res.first] = n
        t.turkish[res.first] = res.second
        // kesit: en cok oy alan okumanin araci (her yeni ustunlukte guncelle)
        if (n > t.thumbVotes && (t.votes.maxByOrNull { it.value }?.key == res.first)) {
            t.thumbVotes = n
            t.thumb = saveThumb(frame, v.box, v.id)
        }
    }

    private fun saveThumb(frame: Bitmap, box: RectF, id: Int): String? = try {
        val pad = box.width() * 0.08f
        val l = max(0f, box.left - pad).toInt(); val tp = max(0f, box.top - pad).toInt()
        val r = min(frame.width.toFloat(), box.right + pad).toInt(); val bt = min(frame.height.toFloat(), box.bottom + pad).toInt()
        if (r - l < 8 || bt - tp < 8) null else {
            val c = Bitmap.createBitmap(frame, l, tp, r - l, bt - tp)
            val s = min(1f, 480f / max(c.width, c.height))
            val out = if (s < 1f) Bitmap.createScaledBitmap(c, (c.width * s).toInt(), (c.height * s).toInt(), true).also { c.recycle() } else c
            val name = "t$id.jpg"
            File(result.dir(ctx).apply { mkdirs() }, name).outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            out.recycle()
            name
        }
    } catch (e: Exception) { Log.w("KirikoScan", "thumb", e); null }

    // ---- ozet ----

    private fun summarize(final: Boolean) {
        // sayim: en az 2 ornekte gorulen izler (tek karelik yanlis tespitleri ele)
        val counts = HashMap<String, Int>()
        for (t in tracks.values) if (t.hits >= 2 || (result.frames < 4)) {
            val name = Classes.en[t.cls]
            if (name == PlateReader.PLATE) continue
            counts[name] = (counts[name] ?: 0) + 1
        }
        result.counts = counts

        // her izin en iyi plakasi
        data class Cand(val text: String, val tr: Boolean, val veh: String, val first: Long, val last: Long, val votes: Int, val thumb: String?)
        val cands = ArrayList<Cand>()
        for ((_, t) in tracks) {
            val top = t.votes.maxByOrNull { it.value } ?: continue
            val tr = t.turkish[top.key] == true
            if (top.value < (if (tr) 1 else 2)) continue
            cands += Cand(top.key, tr, Classes.en[t.cls], t.firstMs, t.lastMs, top.value, t.thumb)
        }
        // ayni plaka birden fazla izde (araci kaybedip yeniden bulma): birlestir;
        // tek karakter farkli okumalar 20 sn icindeyse daha cok okunana katilir
        val merged = ArrayList<Cand>()
        for (c in cands.sortedByDescending { it.votes }) {
            val key = Watchlist.normalize(c.text)
            val i = merged.indexOfFirst { m ->
                val mk = Watchlist.normalize(m.text)
                val near = c.first <= m.last + 20_000 && m.first <= c.last + 20_000
                mk == key || (near && mk.length == key.length && mk.indices.count { mk[it] != key[it] } == 1)
            }
            if (i < 0) merged += c else {
                val m = merged[i]
                merged[i] = m.copy(first = min(m.first, c.first), last = max(m.last, c.last), votes = m.votes + c.votes, thumb = m.thumb ?: c.thumb)
            }
        }
        result.plates = merged.sortedBy { it.first }.map {
            ScanPlate(it.text, it.tr, it.veh, it.first, it.last, it.votes, Watchlist.match(it.text, watchlist) != null, it.thumb)
        }
        if (final) {
            // rapora girmeyen kesitleri sil
            val keep = result.plates.mapNotNull { it.thumb }.toSet()
            result.dir(ctx).listFiles()?.forEach { if (it.name.endsWith(".jpg") && it.name !in keep) it.delete() }
        }
    }
}
