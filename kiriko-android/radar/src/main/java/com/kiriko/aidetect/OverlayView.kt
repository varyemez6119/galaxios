package com.kiriko.aidetect

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Ekrandaki surulebilir yatay cizgi (oran olarak). */
data class GuideLine(var frac: Float, val color: Int, val label: String?)

/** Kamera onizlemesinin ustune kutulari, plakalari, cizgileri, alani ve rozetleri cizer. */
class OverlayView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val dp = resources.displayMetrics.density

    private var dets: List<Detection> = emptyList()
    private var plates: Map<Int, String> = emptyMap()
    private var speeds: Map<Int, Float> = emptyMap()
    private var imgW = 1
    private var imgH = 1
    private var mirror = false
    var fps = 0f
    var paused = false
    var recording = false
    var zoom = 1f

    // Cizgiler (sayac: 1 cizgi, hiz: 2 cizgi)
    var lines: List<GuideLine> = emptyList()
        set(v) { field = v; invalidate() }
    var onLineMoved: ((index: Int, frac: Float) -> Unit)? = null
    private var dragLine = -1
    private var flashUntil = 0L

    // Guvenlik alani (goruntu oranlari 0..1)
    var zone: RectF? = null
        set(v) { field = v; invalidate() }
    var zoneArmed = false
    var zoneBreach = false
    var zoneEdit = false
        set(v) { field = v; editStart = null; editRect = null; invalidate() }
    var onZoneDrawn: ((RectF) -> Unit)? = null
    private var editStart: Pair<Float, Float>? = null
    private var editRect: RectF? = null

    // Alarm bandi
    private var alarmText: String? = null
    private var alarmUntil = 0L

    // Yakinlastirma
    var onZoom: ((Float) -> Unit)? = null
    var onZoomReset: (() -> Unit)? = null
    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { onZoom?.invoke(d.scaleFactor); return true }
    })
    private val tapDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean { onZoomReset?.invoke(); return true }
    })

    private val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * dp }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 7f * dp }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 11.5f * dp; typeface = Typeface.DEFAULT_BOLD
    }
    private val plateText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; textSize = 14f * dp; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val plateTr = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 7.5f * dp; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }
    private val pillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 10, 14, 24) }
    private val pillText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Style.TEXT; textSize = 14f * dp; typeface = Typeface.DEFAULT_BOLD
    }
    private val bigText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 16f * dp; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f * dp
        pathEffect = DashPathEffect(floatArrayOf(14 * dp, 8 * dp), 0f)
    }
    private val zoneStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * dp
        pathEffect = DashPathEffect(floatArrayOf(10 * dp, 6 * dp), 0f)
    }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setResults(d: List<Detection>, p: Map<Int, String>, sp: Map<Int, Float>, w: Int, h: Int, mirrored: Boolean) {
        dets = d; plates = p; speeds = sp; imgW = w; imgH = h; mirror = mirrored
        invalidate()
    }

    fun flash() { flashUntil = SystemClock.uptimeMillis() + 350 }

    fun alarm(text: String) {
        alarmText = text; alarmUntil = SystemClock.uptimeMillis() + 4000; invalidate()
    }

    // PreviewView FIT_CENTER ile ayni hesap
    private fun scale() = min(width.toFloat() / imgW, height.toFloat() / imgH)
    private fun ox() = (width - imgW * scale()) / 2f
    private fun oy() = (height - imgH * scale()) / 2f
    private fun fx(x: Float) = ((x - ox()) / (imgW * scale())).coerceIn(0f, 1f)
    private fun fy(y: Float) = ((y - oy()) / (imgH * scale())).coerceIn(0f, 1f)

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (zoneEdit) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> editStart = fx(e.x) to fy(e.y)
                MotionEvent.ACTION_MOVE -> editStart?.let { (sx, sy) ->
                    editRect = RectF(min(sx, fx(e.x)), min(sy, fy(e.y)), max(sx, fx(e.x)), max(sy, fy(e.y))); invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    val r = editRect
                    if (r != null && r.width() > 0.05f && r.height() > 0.05f) {
                        zone = r; zoneEdit = false; onZoneDrawn?.invoke(r)
                    } else { editStart = null; editRect = null; invalidate() }
                }
            }
            return true
        }
        scaleDetector.onTouchEvent(e)
        tapDetector.onTouchEvent(e)
        if (e.pointerCount > 1 || scaleDetector.isInProgress) { dragLine = -1; return true }
        if (lines.isNotEmpty()) {
            val top = oy(); val h = imgH * scale()
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragLine = lines.indices.minByOrNull { abs(e.y - (top + lines[it].frac * h)) } ?: -1
                    if (dragLine >= 0 && abs(e.y - (top + lines[dragLine].frac * h)) > 40 * dp) dragLine = -1
                }
                MotionEvent.ACTION_MOVE -> if (dragLine >= 0) {
                    lines[dragLine].frac = ((e.y - top) / h).coerceIn(0.05f, 0.95f); invalidate()
                }
                MotionEvent.ACTION_UP -> if (dragLine >= 0) { onLineMoved?.invoke(dragLine, lines[dragLine].frac); dragLine = -1 }
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val s = scale(); val ox = ox(); val oy = oy()
        val iw = imgW * s; val ih = imgH * s
        val now = SystemClock.uptimeMillis()

        // Guvenlik alani
        val z = if (zoneEdit) editRect else zone
        if (z != null) {
            val zr = RectF(ox + z.left * iw, oy + z.top * ih, ox + z.right * iw, oy + z.bottom * ih)
            val hot = zoneBreach && (now / 250) % 2 == 0L
            fill.color = if (zoneEdit) Style.ACCENT else Style.RED
            fill.alpha = when { zoneEdit -> 50; hot -> 110; zoneArmed -> 45; else -> 20 }
            canvas.drawRect(zr, fill)
            zoneStroke.color = if (zoneEdit) Style.ACCENT else if (zoneArmed) Style.RED else Style.MUTED
            canvas.drawRect(zr, zoneStroke)
            label.color = Color.WHITE
            canvas.drawText(
                if (zoneEdit) L.t("ALAN ÇİZİLİYOR", "DRAWING ZONE") else if (zoneArmed) L.t("🔒 GÜVENLİK ALANI", "🔒 SECURE ZONE") else L.t("Alan (kapalı)", "Zone (off)"),
                zr.left + 6 * dp, zr.top + 15 * dp, label
            )
            if (zoneBreach) postInvalidateDelayed(250)
        }
        if (zoneEdit && editRect == null) {
            fill.color = Color.BLACK; fill.alpha = 120
            canvas.drawRect(ox, oy + ih / 2 - 26 * dp, ox + iw, oy + ih / 2 + 26 * dp, fill)
            canvas.drawText(L.t("Parmağınla güvenlik alanını çiz", "Drag to draw the secure zone"), width / 2f, oy + ih / 2 + 6 * dp, bigText)
        }

        for (d in dets) {
            val c = Style.colorFor(d.name)
            var l = d.box.left; var r = d.box.right
            if (mirror) { val t = imgW - r; r = imgW - l; l = t }
            val rect = RectF(ox + l * s, oy + d.box.top * s, ox + r * s, oy + d.box.bottom * s)
            glow.color = c; glow.alpha = 70
            canvas.drawRoundRect(rect, 4 * dp, 4 * dp, glow)
            box.color = c
            canvas.drawRoundRect(rect, 4 * dp, 4 * dp, box)

            val sp = speeds[d.id]
            val txt = "${L.name(d.cls)} ${"%.2f".format(Locale.US, d.score)} #${d.id}" + (sp?.let { " · %.0f km/h".format(Locale.US, it) } ?: "")
            val tw = label.measureText(txt) + 10 * dp
            val th = 18 * dp
            val lx = rect.left.coerceIn(0f, (width - tw).coerceAtLeast(0f))
            val ly = if (rect.top - th < oy) rect.top else rect.top - th
            fill.color = c
            fill.alpha = 220
            canvas.drawRoundRect(RectF(lx, ly, lx + tw, ly + th), 3 * dp, 3 * dp, fill)
            label.color = if (Style.darkText(d.name)) Color.BLACK else Color.WHITE
            canvas.drawText(txt, lx + 5 * dp, ly + th - 5 * dp, label)

            plates[d.id]?.let { drawPlate(canvas, it, rect) }
        }

        // Cizgiler
        val flashing = now < flashUntil
        for (g in lines) {
            val y = oy + g.frac * ih
            line.color = if (flashing) Style.GREEN else g.color
            line.strokeWidth = (if (flashing) 5f else 3f) * dp
            canvas.drawLine(ox, y, ox + iw, y, line)
            handle.color = line.color
            canvas.drawCircle(ox + iw - 16 * dp, y, 9 * dp, handle)
            canvas.drawCircle(ox + 16 * dp, y, 9 * dp, handle)
            g.label?.let {
                label.color = Color.BLACK
                canvas.drawText(it, ox + 12 * dp, y + 4 * dp, label)
                canvas.drawText(it, ox + iw - 20 * dp, y + 4 * dp, label)
            }
        }
        if (flashing) postInvalidateDelayed(120)

        // Rozetler
        val top = oy + 10 * dp
        val badge = when {
            recording -> L.t("KAYIT", "REC")
            paused -> L.t("Durdu", "Paused")
            else -> L.t("Canlı", "Live")
        }
        val dotC = when { recording -> Style.RED; paused -> Style.AMBER; else -> Style.GREEN }
        drawPill(canvas, badge, ox + 10 * dp, top, dotC, false)
        val fpsTxt = "FPS: %.1f".format(Locale.US, fps)
        val w = pillText.measureText(fpsTxt) + 24 * dp
        drawPill(canvas, fpsTxt, width - ox - 10 * dp - w, top, null, true)
        if (zoom > 1.01f) {
            val zt = "%.1fx".format(Locale.US, zoom)
            val zw = pillText.measureText(zt) + 24 * dp
            drawPill(canvas, zt, width - ox - 10 * dp - zw, oy + ih - 40 * dp, null, false)
        }

        // Alarm bandi
        val at = alarmText
        if (at != null && now < alarmUntil) {
            val on = (now / 300) % 2 == 0L
            fill.color = Style.RED; fill.alpha = if (on) 235 else 170
            val by = oy + 50 * dp
            canvas.drawRoundRect(RectF(ox + 10 * dp, by, ox + iw - 10 * dp, by + 40 * dp), 10 * dp, 10 * dp, fill)
            // yaziyi kutuya sigdir
            bigText.textSize = 16f * dp
            val maxW = iw - 32 * dp
            val tw = bigText.measureText(at)
            if (tw > maxW) bigText.textSize = 16f * dp * maxW / tw
            canvas.drawText(at, ox + iw / 2, by + 20 * dp + bigText.textSize / 3, bigText)
            bigText.textSize = 16f * dp
            box.color = Style.RED; box.strokeWidth = 6 * dp; box.alpha = if (on) 255 else 120
            canvas.drawRect(ox + 3 * dp, oy + 3 * dp, ox + iw - 3 * dp, oy + ih - 3 * dp, box)
            box.strokeWidth = 2.5f * dp; box.alpha = 255
            postInvalidateDelayed(150)
        }
    }

    /** Beyaz Turk plakasi gorunumunde rozet (mavi TR seridi). */
    private fun drawPlate(c: Canvas, text: String, vehicle: RectF) {
        val tw = plateText.measureText(text)
        val strip = 12 * dp
        val w = tw + strip + 12 * dp
        val h = 22 * dp
        var x = vehicle.centerX() - w / 2
        x = x.coerceIn(0f, (width - w).coerceAtLeast(0f))
        var y = vehicle.bottom + 4 * dp
        if (y + h > height) y = vehicle.bottom - h - 4 * dp
        val r = RectF(x, y, x + w, y + h)
        fill.color = Color.WHITE; fill.alpha = 245
        c.drawRoundRect(r, 4 * dp, 4 * dp, fill)
        fill.color = Color.parseColor("#1446A0"); fill.alpha = 255
        c.drawRoundRect(RectF(x, y, x + strip, y + h), 4 * dp, 4 * dp, fill)
        c.drawRect(RectF(x + strip - 4 * dp, y, x + strip, y + h), fill)
        c.drawText("TR", x + strip / 2, y + h - 5 * dp, plateTr)
        box.color = Color.BLACK; box.strokeWidth = 1.2f * dp
        c.drawRoundRect(r, 4 * dp, 4 * dp, box)
        box.strokeWidth = 2.5f * dp
        c.drawText(text, x + strip + 6 * dp, y + h - 6 * dp, plateText)
    }

    private fun drawPill(c: Canvas, text: String, x: Float, y: Float, dotColor: Int?, yellow: Boolean) {
        val extra = if (dotColor != null) 18 * dp else 0f
        val w = pillText.measureText(text) + 24 * dp + extra
        val h = 30 * dp
        c.drawRoundRect(RectF(x, y, x + w, y + h), 10 * dp, 10 * dp, pillBg)
        if (dotColor != null) {
            dot.color = dotColor
            c.drawCircle(x + 17 * dp, y + h / 2, 5 * dp, dot)
        }
        pillText.color = if (yellow) Style.AMBER else Style.TEXT
        c.drawText(text, x + 12 * dp + extra, y + h / 2 + 5 * dp, pillText)
    }
}
