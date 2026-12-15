package com.kiriko.hudpro.hud

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Video ↔ sürüş verisi otomatik zaman hizalama.
 *
 * Videodaki görüntü değişimi (kamera hızlandıkça sahne daha çok değişir) ile GPS hız eğrisi karşılaştırılır;
 * en iyi örtüşen zaman kayması bulunur. Durma/kalkışlar iki tarafta da belirgin olduğu için saat
 * dilimi veya yanlış kurulmuş kamera saati gibi saatlerce kaymalar da bulunur.
 */
object VideoSync {

    /** Videonun parçası (GoPro bölümleri gibi ardışık dosyalar): videonun genel zamanındaki başlangıcı. */
    data class Part(val uri: Uri, val offsetMs: Long, val durationMs: Long)

    /** Görüntü değişimi örnekleri: videonun genel zamanı (ms) -> değişim miktarı. */
    class Motion(val timesMs: LongArray, val values: FloatArray)

    enum class Confidence { HIGH, MEDIUM, LOW }

    /** startMs: videonun 0. anına denk gelen veri zamanı (epoch ms). */
    data class Result(val startMs: Long, val score: Float, val margin: Float, val confidence: Confidence)

    /**
     * Yalnız anahtar kareler (I-frame) çözülür: hızlıdır (dakikalık 4K video birkaç saniye).
     * Her karenin küçük bir parlaklık ızgarası alınıp bir öncekiyle farkı ölçülür.
     */
    fun motion(ctx: Context, parts: List<Part>, progress: (Float) -> Unit, cancelled: () -> Boolean): Motion {
        val times = ArrayList<Long>()
        val values = ArrayList<Float>()
        val total = parts.sumOf { it.durationMs }.coerceAtLeast(1)
        for (part in parts) {
            var prev: FloatArray? = null
            var prevT = 0L
            decodeKeyframes(ctx, part.uri, cancelled) { ptsUs, grid ->
                val t = part.offsetMs + ptsUs / 1000
                val p = prev
                if (p != null && t > prevT) {
                    var sum = 0f
                    for (i in grid.indices) sum += abs(grid[i] - p[i])
                    times += (t + prevT) / 2
                    values += sum / grid.size
                }
                prev = grid; prevT = t
                progress((t.toFloat() / total).coerceIn(0f, 1f))
            }
            if (cancelled()) break
        }
        return Motion(times.toLongArray(), values.toFloatArray())
    }

    private const val GW = 48
    private const val GH = 27

    private fun decodeKeyframes(ctx: Context, uri: Uri, cancelled: () -> Boolean, onFrame: (Long, FloatArray) -> Unit) {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, uri, null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: return
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var lastQueued = -1L
            var idle = 0
            while (!cancelled()) {
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        // bir sonraki anahtar kareye atla (en az 0,4 sn arayla)
                        if (lastQueued >= 0) ex.seekTo(lastQueued + 400_000, MediaExtractor.SEEK_TO_NEXT_SYNC)
                        val t = ex.sampleTime
                        val n = if (t >= 0 && t > lastQueued) ex.readSampleData(codec.getInputBuffer(ii)!!, 0) else -1
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, n, t, 0)
                            lastQueued = t
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                if (oi >= 0) {
                    idle = 0
                    if (info.size > 0) {
                        val img = codec.getOutputImage(oi)
                        if (img != null) {
                            val y = img.planes[0]
                            val buf = y.buffer
                            val rs = y.rowStride; val ps = y.pixelStride
                            val w = img.width; val h = img.height
                            val grid = FloatArray(GW * GH)
                            for (gy in 0 until GH) for (gx in 0 until GW) {
                                // her hücreden 3x3 nokta: basit bulanıklaştırma (gürültüye karşı)
                                var s = 0
                                for (sy in 0 until 3) for (sx in 0 until 3) {
                                    val px = ((gx + (sx + 0.5f) / 3f) * w / GW).toInt().coerceIn(0, w - 1)
                                    val py = ((gy + (sy + 0.5f) / 3f) * h / GH).toInt().coerceIn(0, h - 1)
                                    s += buf.get(py * rs + px * ps).toInt() and 0xFF
                                }
                                grid[gy * GW + gx] = s / 9f
                            }
                            img.close()
                            onFrame(info.presentationTimeUs, grid)
                        }
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (inputDone && ++idle > 200) break
            }
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            codec?.release()
            ex.release()
        }
    }

    /**
     * En iyi kaymayı bulur. guessStartMs: videonun meta verisindeki başlangıç (saat dilimi hatalı olabilir).
     * Önce 0,5 sn adımla tüm olası kaymalar, sonra en iyinin çevresinde 0,1 sn adımla taranır.
     */
    fun align(motion: Motion, track: TelemetryTrack, durationMs: Long, guessStartMs: Long?): Result? {
        if (motion.values.size < 8 || track.points.size < 8) return null
        val speed = SpeedSeries(track)

        // video serisi (0,5 sn)
        val step = 500L
        val n = (durationMs / step).toInt().coerceAtLeast(1)
        val m = FloatArray(n) { Float.NaN }
        for (i in 0 until n) m[i] = interp(motion.timesMs, motion.values, i * step) ?: Float.NaN
        transform(m)

        // aday başlangıçlar: video en az %40 örtüşmeli
        val minOverlap = (min(durationMs, track.endMs - track.startMs) * 0.4).toLong()
        val from = track.startMs - durationMs + minOverlap
        val to = track.endMs - minOverlap
        if (to <= from) return null
        val count = ((to - from) / step).toInt() + 1
        if (count > 400_000) return null // çok uzun kayıt; elle hizala

        // veri serisi aynı ızgarada (her adayın serisi bu dizinin bir dilimi)
        val sLen = count + n
        val s = FloatArray(sLen) { i -> speed.at(from + i * step) ?: Float.NaN }
        transform(s)

        val scores = FloatArray(count)
        for (c in 0 until count) {
            scores[c] = pearson(m, s, c, n) + prior(from + c * step, guessStartMs)
        }
        var best = 0
        for (c in 1 until count) if (scores[c] > scores[best]) best = c
        if (scores[best].isNaN() || scores[best] <= -1f) return null
        // ikinci en iyi tepe (en iyinin ±15 sn dışında)
        var second = -1f
        for (c in 0 until count) if (abs(c - best) * step > 15_000 && scores[c] > second) second = scores[c]

        // ince ayar: ±1 sn, 0,1 sn adım
        val coarse = from + best * step
        var bestFine = coarse
        var bestFineScore = -2f
        val fine = 100L
        val nf = (durationMs / fine).toInt().coerceAtLeast(1)
        val mf = FloatArray(nf) { i -> interp(motion.timesMs, motion.values, i * fine) ?: Float.NaN }
        transform(mf)
        for (k in -10..10) {
            val st = coarse + k * fine
            val sf = FloatArray(nf) { i -> speed.at(st + i * fine) ?: Float.NaN }
            transform(sf)
            val r = pearson(mf, sf, 0, nf)
            if (r > bestFineScore) { bestFineScore = r; bestFine = st }
        }
        val raw = scores[best] - prior(coarse, guessStartMs)
        val margin = scores[best] - second
        val conf = when {
            (raw > 0.55f && margin > 0.12f) || (raw > 0.8f && margin > 0.03f) -> Confidence.HIGH
            raw > 0.35f && margin > 0.03f -> Confidence.MEDIUM
            else -> Confidence.LOW
        }
        return Result(bestFine, raw, margin, conf)
    }

    /** Meta veri zamanına (veya ondan tam saat kaymış hâline) yakın adaylara küçük bir öncelik. */
    private fun prior(start: Long, guess: Long?): Float {
        guess ?: return 0f
        val d = start - guess
        val hours = Math.round(d / 3_600_000.0)
        if (abs(hours) > 14) return 0f
        val rest = abs(d - hours * 3_600_000L)
        return if (rest < 120_000) (if (hours == 0L) 0.04f else 0.025f) else 0f
    }

    /** Ölçek farkını yumuşat ve standartlaştır (ortalama 0, sapma 1). NaN'ler korunur. */
    private fun transform(a: FloatArray) {
        var sum = 0.0; var cnt = 0
        for (i in a.indices) if (!a[i].isNaN()) { a[i] = sqrt(max(0f, a[i])); sum += a[i]; cnt++ }
        if (cnt == 0) return
        val mean = sum / cnt
        var v = 0.0
        for (x in a) if (!x.isNaN()) v += (x - mean) * (x - mean)
        val sd = sqrt(v / cnt).coerceAtLeast(1e-6)
        for (i in a.indices) if (!a[i].isNaN()) a[i] = ((a[i] - mean) / sd).toFloat()
    }

    /** a[0..n) ile b[off..off+n) arasında Pearson korelasyonu (iki tarafta da tanımlı noktalar). */
    private fun pearson(a: FloatArray, b: FloatArray, off: Int, n: Int): Float {
        var sa = 0.0; var sb = 0.0; var saa = 0.0; var sbb = 0.0; var sab = 0.0; var k = 0
        for (i in 0 until n) {
            val x = a[i]; val y = b[off + i]
            if (x.isNaN() || y.isNaN()) continue
            sa += x; sb += y; saa += x * x; sbb += y * y; sab += x * y; k++
        }
        if (k < max(20, n / 4)) return -2f
        val cov = sab - sa * sb / k
        val va = saa - sa * sa / k
        val vb = sbb - sb * sb / k
        if (va <= 1e-9 || vb <= 1e-9) return -2f
        return (cov / sqrt(va * vb)).toFloat()
    }

    private fun interp(t: LongArray, v: FloatArray, at: Long): Float? {
        if (t.isEmpty() || at < t[0] - 1500 || at > t[t.size - 1] + 1500) return null
        var i = t.binarySearch(at)
        if (i >= 0) return v[i]
        i = -i - 1
        if (i <= 0) return v[0]
        if (i >= t.size) return v[t.size - 1]
        val f = (at - t[i - 1]).toFloat() / (t[i] - t[i - 1])
        return v[i - 1] + (v[i] - v[i - 1]) * f
    }

    /** Hızlı hız ara değeri (TelemetryTrack.at her çağrıda tüm listeyi tarar). */
    private class SpeedSeries(track: TelemetryTrack) {
        private val t = track.points.map { it.timeMs }.toLongArray()
        private val v = track.points.map { it.speedKmh ?: Float.NaN }.toFloatArray()
        fun at(ms: Long): Float? {
            if (ms < t[0] || ms > t[t.size - 1]) return null
            var i = t.binarySearch(ms)
            if (i >= 0) return v[i].takeIf { !it.isNaN() }
            i = -i - 1
            val a = v[i - 1]; val b = v[i]
            // 10 sn'den uzun veri boşluğunda tahmin yapma
            if (t[i] - t[i - 1] > 10_000 || a.isNaN() || b.isNaN()) return null
            return a + (b - a) * (ms - t[i - 1]).toFloat() / (t[i] - t[i - 1])
        }
    }
}
