package com.kiriko.hudpro.hud

import android.content.Context
import android.location.Location
import android.net.Uri
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Calendar
import java.util.TimeZone

/**
 * GoPro videolarının içine gömülü GPS (GPMF "gpmd" izi) okuyucu. HERO5–HERO13: GPS5, HERO11+: GPS9.
 * Noktaların zamanı uydu saatidir (UTC); video zamanıyla birebir eşleştiği için ayrıca hizalama gerekmez.
 */
object GoProGps {

    /** points: UTC zamanlı noktalar. videoStartUtcMs: bu dosyanın 0. anının UTC karşılığı. */
    class Result(val points: List<TrackPoint>, val videoStartUtcMs: Long)

    fun read(ctx: Context, uri: Uri): Result? = try {
        ctx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).channel.use { ch -> parse(ch) }
        }
    } catch (_: Exception) { null }

    // ---------------- MP4 ----------------

    private class Box(val type: String, val start: Long, val dataStart: Long, val end: Long)

    private fun boxes(ch: FileChannel, from: Long, to: Long): List<Box> {
        val out = ArrayList<Box>()
        var pos = from
        val hdr = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
        while (pos + 8 <= to) {
            hdr.clear(); hdr.limit(8)
            if (ch.read(hdr, pos) < 8) break
            hdr.flip()
            var size = hdr.int.toLong() and 0xFFFFFFFFL
            val type = String(ByteArray(4).also { hdr.get(it) }, Charsets.ISO_8859_1)
            var data = pos + 8
            if (size == 1L) {
                hdr.clear(); hdr.limit(8); ch.read(hdr, pos + 8); hdr.flip()
                size = hdr.long; data = pos + 16
            } else if (size == 0L) size = to - pos
            if (size < 8) break
            out += Box(type, pos, data, pos + size)
            pos += size
        }
        return out
    }

    private fun read(ch: FileChannel, pos: Long, len: Int): ByteBuffer {
        val b = ByteBuffer.allocate(len).order(ByteOrder.BIG_ENDIAN)
        var p = pos
        while (b.hasRemaining()) { val n = ch.read(b, p); if (n <= 0) break; p += n }
        b.flip(); return b
    }

    private fun child(ch: FileChannel, b: Box, type: String) = boxes(ch, b.dataStart, b.end).firstOrNull { it.type == type }

    private fun parse(ch: FileChannel): Result? {
        val moov = boxes(ch, 0, ch.size()).firstOrNull { it.type == "moov" } ?: return null
        for (trak in boxes(ch, moov.dataStart, moov.end).filter { it.type == "trak" }) {
            val mdia = child(ch, trak, "mdia") ?: continue
            val stbl = child(ch, mdia, "minf")?.let { child(ch, it, "stbl") } ?: continue
            val stsd = child(ch, stbl, "stsd") ?: continue
            // stsd: version/flags(4) + count(4) + ilk girdi: size(4) + format(4)
            val fmt = read(ch, stsd.dataStart + 12, 4).let { String(ByteArray(4).also { a -> it.get(a) }, Charsets.ISO_8859_1) }
            if (fmt != "gpmd") continue

            val mdhd = child(ch, mdia, "mdhd") ?: continue
            val mh = read(ch, mdhd.dataStart, 32)
            val ver = mh.get(0).toInt()
            val timescale = if (ver == 1) mh.getInt(20) else mh.getInt(12)
            if (timescale <= 0) continue

            val sizes = stsz(ch, child(ch, stbl, "stsz") ?: continue)
            val offsets = sampleOffsets(ch, stbl, sizes.size) ?: continue
            val times = stts(ch, child(ch, stbl, "stts") ?: continue, sizes.size)
            return gpmf(ch, sizes, offsets, times, timescale)
        }
        return null
    }

    private fun stsz(ch: FileChannel, b: Box): IntArray {
        val h = read(ch, b.dataStart, 12)
        val fixed = h.getInt(4); val count = h.getInt(8)
        if (fixed != 0) return IntArray(count) { fixed }
        val d = read(ch, b.dataStart + 12, count * 4)
        return IntArray(count) { d.int }
    }

    /** Her örneğin dosyadaki konumu (stsc ile parçalara dağıtılmış). */
    private fun sampleOffsets(ch: FileChannel, stbl: Box, count: Int): LongArray? {
        val co = child(ch, stbl, "stco") ?: child(ch, stbl, "co64") ?: return null
        val n = read(ch, co.dataStart + 4, 4).int
        val chunks = if (co.type == "stco") read(ch, co.dataStart + 8, n * 4).let { d -> LongArray(n) { d.int.toLong() and 0xFFFFFFFFL } }
        else read(ch, co.dataStart + 8, n * 8).let { d -> LongArray(n) { d.long } }
        val sc = child(ch, stbl, "stsc") ?: return null
        val en = read(ch, sc.dataStart + 4, 4).int
        val e = read(ch, sc.dataStart + 8, en * 12)
        val firstChunk = IntArray(en); val perChunk = IntArray(en)
        for (i in 0 until en) { firstChunk[i] = e.int; perChunk[i] = e.int; e.int }
        val sizes = stsz(ch, child(ch, stbl, "stsz")!!)
        val out = LongArray(count)
        var s = 0
        for (c in 0 until n) {
            var k = en - 1
            while (k > 0 && firstChunk[k] > c + 1) k--
            var pos = chunks[c]
            for (j in 0 until perChunk[k]) {
                if (s >= count) return out
                out[s] = pos; pos += sizes[s]; s++
            }
        }
        return out
    }

    /** Örneklerin başlangıç zamanları ve süreleri (zaman ölçeği biriminde). */
    private fun stts(ch: FileChannel, b: Box, count: Int): Array<LongArray> {
        val n = read(ch, b.dataStart + 4, 4).int
        val d = read(ch, b.dataStart + 8, n * 8)
        val start = LongArray(count); val dur = LongArray(count)
        var s = 0; var t = 0L
        for (i in 0 until n) {
            val c = d.int; val delta = d.int.toLong() and 0xFFFFFFFFL
            for (j in 0 until c) { if (s < count) { start[s] = t; dur[s] = delta; s++ }; t += delta }
        }
        return arrayOf(start, dur)
    }

    // ---------------- GPMF ----------------

    private fun gpmf(ch: FileChannel, sizes: IntArray, offsets: LongArray, times: Array<LongArray>, timescale: Int): Result? {
        val pts = ArrayList<TrackPoint>()
        val startEstimates = ArrayList<Long>()
        val res = FloatArray(2)
        for (i in sizes.indices) {
            if (sizes[i] <= 0) continue
            val buf = read(ch, offsets[i], sizes[i])
            val sampleMs = times[0][i] * 1000 / timescale
            val durMs = (times[1][i] * 1000 / timescale).coerceAtLeast(1)
            val found = ArrayList<DoubleArray>() // lat, lon, alt, speed m/s, utc ms
            var utc: Long? = null
            walk(buf, 0, buf.limit(), Strm()) { s -> // her GPS akışı
                if (s.gps5 != null || s.gps9 != null) {
                    utc = utc ?: s.gpsu
                    if ((s.fix ?: 3) >= 2 && (s.dop ?: 0) < 1000) found += s.points()
                }
            }
            if (found.isEmpty()) continue
            val gps9 = found[0][4] > 0
            val baseUtc = if (gps9) found[0][4].toLong() else utc ?: continue
            startEstimates += baseUtc - sampleMs
            val n = found.size
            for ((k, p) in found.withIndex()) {
                val tUtc = if (gps9) p[4].toLong() else baseUtc + k * durMs / n
                pts += TrackPoint(tUtc, p[0], p[1], (p[3] * 3.6).toFloat(), p[2].toFloat(), null, null, null, null, null)
            }
        }
        if (pts.size < 2 || startEstimates.isEmpty()) return null
        pts.sortBy { it.timeMs }
        // ~5 Hz'e seyrelt ve yönü hesapla
        val thin = ArrayList<TrackPoint>()
        for (p in pts) if (thin.isEmpty() || p.timeMs - thin.last().timeMs >= 200) thin += p
        var lastHeading: Float? = null
        val withHeading = thin.mapIndexed { i, p ->
            val prev = thin.getOrNull(i - 1)
            if (prev != null) {
                Location.distanceBetween(prev.latitude!!, prev.longitude!!, p.latitude!!, p.longitude!!, res)
                if (res[0] > 1f) lastHeading = (res[1] + 360f) % 360f
            }
            p.copy(heading = lastHeading)
        }
        startEstimates.sort()
        return Result(withHeading, startEstimates[startEstimates.size / 2])
    }

    /** Bir STRM içindeki GPS alanları. */
    private class Strm {
        var scal: DoubleArray? = null
        var gpsu: Long? = null
        var fix: Int? = null
        var dop: Int? = null
        var gps5: List<IntArray>? = null
        var gps9: List<IntArray>? = null

        fun points(): List<DoubleArray> {
            val sc = scal ?: return emptyList()
            fun s(i: Int) = sc.getOrElse(i) { sc.last() }.takeIf { it != 0.0 } ?: 1.0
            gps9?.let { list ->
                // lat, lon, alt, 2D hız, 3D hız, 2000'den beri gün, saniye, DOP, fix
                return list.mapNotNull { v ->
                    if (v.size >= 9 && v[8] < 2) return@mapNotNull null
                    val days = v[5] / s(5); val secs = v[6] / s(6)
                    val utc = (946_684_800.0 + days * 86400.0 + secs) * 1000.0
                    doubleArrayOf(v[0] / s(0), v[1] / s(1), v[2] / s(2), v[3] / s(3), utc)
                }
            }
            return gps5!!.map { v -> doubleArrayOf(v[0] / s(0), v[1] / s(1), v[2] / s(2), v[3] / s(3), 0.0) }
        }
    }

    /** KLV yürüyüşü: anahtar(4) tür(1) boyut(1) tekrar(2), veri 4 bayta hizalı. */
    private fun walk(b: ByteBuffer, from: Int, to: Int, strm: Strm, onStrm: (Strm) -> Unit) {
        var p = from
        var cur = strm
        while (p + 8 <= to) {
            val key = String(ByteArray(4) { b.get(p + it) }, Charsets.ISO_8859_1)
            val type = b.get(p + 4).toInt().toChar()
            val size = b.get(p + 5).toInt() and 0xFF
            val rep = b.getShort(p + 6).toInt() and 0xFFFF
            val len = size * rep
            val data = p + 8
            if (data + len > to) break
            when {
                type == '\u0000' -> {
                    if (key == "STRM") {
                        val s = Strm()
                        walk(b, data, data + len, s, onStrm)
                        onStrm(s)
                    } else walk(b, data, data + len, cur, onStrm)
                }
                key == "SCAL" -> cur.scal = numbers(b, data, type, size, rep)
                key == "GPSU" -> cur.gpsu = parseGpsu(String(ByteArray(min(len, 16)) { b.get(data + it) }, Charsets.ISO_8859_1))
                key == "GPSF" -> cur.fix = numbers(b, data, type, size, rep).firstOrNull()?.toInt()
                key == "GPSP" -> cur.dop = numbers(b, data, type, size, rep).firstOrNull()?.toInt()
                key == "GPS5" && type == 'l' && size == 20 -> cur.gps5 = (0 until rep).map { r -> IntArray(5) { b.getInt(data + r * 20 + it * 4) } }
                key == "GPS9" && size == 32 -> cur.gps9 = (0 until rep).map { r ->
                    val o = data + r * 32
                    IntArray(9) { i -> if (i < 7) b.getInt(o + i * 4) else b.getShort(o + 28 + (i - 7) * 2).toInt() and 0xFFFF }
                }
            }
            p = data + ((len + 3) and 3.inv())
        }
    }

    private fun min(a: Int, b: Int) = if (a < b) a else b

    private fun numbers(b: ByteBuffer, at: Int, type: Char, size: Int, rep: Int): DoubleArray {
        val w = when (type) { 'b', 'B' -> 1; 's', 'S' -> 2; 'l', 'L', 'f' -> 4; 'd', 'j', 'J' -> 8; else -> return DoubleArray(0) }
        val n = size / w * rep
        return DoubleArray(n) { i ->
            val o = at + i * w
            when (type) {
                'b' -> b.get(o).toDouble(); 'B' -> (b.get(o).toInt() and 0xFF).toDouble()
                's' -> b.getShort(o).toDouble(); 'S' -> (b.getShort(o).toInt() and 0xFFFF).toDouble()
                'l' -> b.getInt(o).toDouble(); 'L' -> (b.getInt(o).toLong() and 0xFFFFFFFFL).toDouble()
                'f' -> b.getFloat(o).toDouble(); 'd' -> b.getDouble(o)
                else -> b.getLong(o).toDouble()
            }
        }
    }

    /** "yymmddhhmmss.sss" (UTC) -> epoch ms */
    private fun parseGpsu(s: String): Long? = runCatching {
        val c = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        c.clear()
        c.set(2000 + s.substring(0, 2).toInt(), s.substring(2, 4).toInt() - 1, s.substring(4, 6).toInt(),
            s.substring(6, 8).toInt(), s.substring(8, 10).toInt(), s.substring(10, 12).toInt())
        c.timeInMillis + (s.substring(12).toDoubleOrNull()?.times(1000)?.toLong() ?: 0L)
    }.getOrNull()
}
