package com.kiriko.aidetect.car

import android.graphics.Bitmap
import android.graphics.RectF
import android.os.SystemClock
import com.kiriko.aidetect.Detection
import com.kiriko.aidetect.PlateEntry
import kotlin.math.max
import kotlin.math.min

/**
 * Hands the phone's live detection to the Android Auto screen. The camera keeps running
 * in MainActivity (CameraX is bound to it); while the car screen is open each analysed
 * frame is copied here at ≤ 640 px together with its boxes and plates.
 */
object RadarBus {
    class Frame(val bitmap: Bitmap, val scale: Float, val dets: List<Detection>, val plates: Map<Int, String>,
                val counts: Map<Int, Int>, val fps: Float, val at: Long)

    @Volatile var carActive = false
    /** The Galaxy Watch app is open: keep counts (no picture). */
    @Volatile var watchActive = false

    class Stats(val vehicles: Int, val people: Int, val objects: Int, val fps: Float, val at: Long)
    @Volatile var stats: Stats? = null
        private set
    @Volatile var frame: Frame? = null
        private set
    @Volatile var recent: List<PlateEntry> = emptyList()
    @Volatile var alarm: String? = null
        private set
    @Volatile var alarmAt = 0L
        private set

    /** Called on the analyser thread; [bitmap] is reused by the caller, so it is copied. */
    fun publish(bitmap: Bitmap, dets: List<Detection>, plates: Map<Int, String>, counts: Map<Int, Int>, fps: Float) {
        if (!carActive && !watchActive) return
        stats = Stats(dets.count { it.name in com.kiriko.aidetect.PlateReader.VEHICLES }, dets.count { it.name == "person" },
            dets.size, fps, SystemClock.elapsedRealtime())
        if (!carActive) return
        val scale = min(1f, 640f / max(bitmap.width, bitmap.height))
        val copy = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1), true)
        val boxes = dets.map { it.copy(box = RectF(it.box)) }
        frame = Frame(copy, scale, boxes, plates, counts, fps, SystemClock.elapsedRealtime())
    }

    fun plates(log: List<PlateEntry>) { if (carActive || watchActive) recent = log.take(8).map { it.copy() } }

    fun alarm(text: String) { alarm = text; alarmAt = SystemClock.elapsedRealtime() }

    fun clear() { frame = null }
}
