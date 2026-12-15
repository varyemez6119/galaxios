package com.kiriko.aidetect

import android.graphics.RectF
import kotlin.math.max

/** Bir izin bir cizgiyi gecisi. line = cizgi sirasi, down = yukaridan asagi, t = kare zamani (ms). */
data class Crossing(val trackId: Int, val cls: Int, val line: Int, val down: Boolean, val t: Long)

/**
 * Basit IoU takipcisi: kareler arasi ayni nesneye ayni #ID'yi verir ve verilen
 * yatay cizgilerin gecislerini bulur (her iz her cizgiyi bir kez sayar).
 */
class Tracker {
    private class Track(var box: RectF, val cls: Int, val id: Int, var missed: Int = 0, var crossedMask: Int = 0)

    private val tracks = ArrayList<Track>()
    private var nextId = 1
    private var lastLines: FloatArray? = null

    /** lines: goruntu koordinatinda cizgi Y'leri (null = cizgi yok). */
    fun update(
        dets: List<Detection>,
        lines: FloatArray? = null,
        crossings: MutableList<Crossing>? = null,
        now: Long = 0L,
    ): List<Detection> {
        // cizgi seti degisirse (mod degisti) eski "gecti" isaretlerini sifirla
        if (!(lines contentEquals lastLines)) {
            if (lines?.size != lastLines?.size) tracks.forEach { it.crossedMask = 0 }
            lastLines = lines?.copyOf()
        }
        val used = HashSet<Track>()
        for (d in dets.sortedByDescending { it.score }) {
            var best: Track? = null
            var bestIou = 0.2f
            for (t in tracks) {
                if (t in used || t.cls != d.cls) continue
                val v = iou(t.box, d.box)
                if (v > bestIou) { bestIou = v; best = t }
            }
            if (best == null) {
                // Hizli hareket / kisa kayip: merkez mesafesine gore en yakin izi al
                val reach = max(d.box.width(), d.box.height()) * 0.6f
                var bestDist = reach
                for (t in tracks) {
                    if (t in used || t.cls != d.cls) continue
                    val dist = kotlin.math.hypot(t.box.centerX() - d.box.centerX(), t.box.centerY() - d.box.centerY())
                    if (dist < bestDist) { bestDist = dist; best = t }
                }
            }
            if (best == null) {
                best = Track(RectF(d.box), d.cls, nextId++)
                tracks += best
            } else {
                if (lines != null && crossings != null) {
                    for ((li, y) in lines.withIndex()) {
                        if (best.crossedMask and (1 shl li) != 0) continue
                        val before = best.box.centerY() - y
                        val after = d.box.centerY() - y
                        if (before != 0f && after != 0f && (before < 0) != (after < 0)) {
                            crossings += Crossing(best.id, d.cls, li, before < 0, now)
                            best.crossedMask = best.crossedMask or (1 shl li)
                        }
                    }
                }
                best.box = RectF(d.box)
                best.missed = 0
            }
            used += best
            d.id = best.id
        }
        tracks.forEach { if (it !in used) it.missed++ }
        tracks.removeAll { it.missed > 20 }
        return dets
    }

    fun reset() {
        tracks.clear(); nextId = 1
    }
}
