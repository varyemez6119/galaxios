package com.kiriko.sensorpro.car

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Drawing helpers shared by the car dashboards: Kiriko colours, big glove-friendly
 * numbers, tiles, bars and a lean dial. Sizes use an 800 x 360 design grid scaled to
 * the visible area (the car keeps its own bar at the bottom and our buttons on top).
 */
class DashPaint {
    companion object {
        const val BACKGROUND = 0xFF0B0B0D.toInt()
        const val PANEL = 0xFF17171B.toInt()
        const val TRACK = 0xFF2A2A30.toInt()
        const val MUTED = 0xFF8A8A8E.toInt()
        const val TEXT = 0xFFF2F3F5.toInt()
        const val CYAN = 0xFF00D1FF.toInt()
        const val ORANGE = 0xFFFF6A1A.toInt()
        const val RED = 0xFFEF4444.toInt()
        const val AMBER = 0xFFF59E0B.toInt()
        const val GREEN = 0xFF22C55E.toInt()

        /** Eight-point Turkish compass label. */
        fun compass(deg: Float): String {
            val names = arrayOf("K", "KD", "D", "GD", "G", "GB", "B", "KB")
            return names[(((deg % 360 + 360) % 360) / 45f).roundToInt() % 8]
        }
    }

    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
    private val oval = RectF()
    private val clock = SimpleDateFormat("HH:mm", Locale.ROOT)

    /** Design-grid unit for the current frame. */
    var s = 1f
        private set

    fun begin(area: RectF) { s = min(area.width() / 800f, area.height() / 360f) }

    /** Runs [block] with the grid unit scaled by [k] (pictures drawn into small boxes). */
    fun withScale(k: Float, block: () -> Unit) {
        val old = s
        s = old * k
        try { block() } finally { s = old }
    }

    /** Scale that fits a picture designed for w × h grid units into [r] (never above 1). */
    fun fit(r: RectF, w: Float, h: Float): Float = min(1f, min(r.width() / (w * s), r.height() / (h * s)))

    /**
     * Value card that grows with its box: label top-left, caption top-right, the value as
     * large as the box allows (centred in big boxes) with its unit after it.
     */
    fun slot(c: Canvas, r: RectF, label: String, rd: Reading) {
        panel(c, r.left, r.top, r.right, r.bottom)
        val pad = 14 * s
        val labelPx = min(21 * s, r.height() * 0.2f)
        var capW = 0f
        if (rd.caption != null) {
            text.textSize = labelPx
            capW = text.measureText(rd.caption) + 10 * s
            fitText(c, rd.caption, r.right - pad, r.top + pad + labelPx * 0.8f, labelPx, r.width() * 0.45f, rd.captionColor, Paint.Align.RIGHT)
        }
        fitText(c, label, r.left + pad, r.top + pad + labelPx * 0.8f, labelPx, r.width() - 2 * pad - capW, MUTED, Paint.Align.LEFT)
        val bodyTop = r.top + pad + labelPx + 4 * s
        val bodyH = r.bottom - pad - bodyTop
        if (bodyH <= 0) return
        val big = r.height() >= 140 * s
        var vPx = bodyH * if (big) 0.8f else 0.92f
        var uPx = if (rd.unit.isEmpty()) 0f else kotlin.math.max(14 * s, vPx * 0.28f)
        val gap = if (rd.unit.isEmpty()) 0f else 8 * s
        text.textSize = vPx
        var vw = text.measureText(rd.value)
        text.textSize = uPx
        var uw = if (uPx > 0) text.measureText(rd.unit) else 0f
        val room = r.width() - 2 * pad
        if (vw + gap + uw > room) {
            val k = room / (vw + gap + uw)
            vPx *= k; uPx *= k; vw *= k; uw *= k
        }
        val total = vw + gap + uw
        val base = bodyTop + (bodyH + vPx * 0.72f) / 2
        val x0 = if (big) r.centerX() - total / 2 else r.left + pad
        text.textAlign = Paint.Align.LEFT
        text.textSize = vPx
        text.color = if (rd.value == "--") MUTED else rd.color
        c.drawText(rd.value, x0, base, text)
        if (uPx > 0) {
            text.textSize = uPx
            text.color = MUTED
            c.drawText(rd.unit, x0 + vw + gap, base, text)
        }
    }

    fun text(c: Canvas, value: String, x: Float, y: Float, size: Float, color: Int,
             align: Paint.Align = Paint.Align.LEFT): Float {
        text.textAlign = align
        text.textSize = size * s
        text.color = color
        c.drawText(value, x, y, text)
        return text.measureText(value)
    }

    /** Text sized in pixels (not grid units), shrunk to fit a width. */
    fun fitText(c: Canvas, value: String, x: Float, y: Float, sizePx: Float, maxWidth: Float, color: Int,
                align: Paint.Align = Paint.Align.CENTER) {
        text.textAlign = align
        text.textSize = sizePx
        text.color = color
        val w = text.measureText(value)
        if (w > maxWidth && w > 0) text.textSize = sizePx * maxWidth / w
        c.drawText(value, x, y, text)
    }

    /** Clock on the left of the top row; returns the x where the next item may start. */
    fun clock(c: Canvas, area: RectF): Float {
        val w = text(c, clock.format(Date()), area.left + 18 * s, area.top + 32 * s, 30f, TEXT)
        return area.left + 18 * s + w + 24 * s
    }

    /** A small coloured status word in the top row. */
    fun status(c: Canvas, x: Float, area: RectF, value: String, color: Int): Float =
        x + text(c, value, x, area.top + 32 * s, 22f, color) + 22 * s

    fun panel(c: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int = PANEL) {
        fill.color = color
        c.drawRoundRect(l, t, r, b, 14 * s, 14 * s, fill)
    }

    /** Labelled value card. */
    fun tile(c: Canvas, l: Float, t: Float, r: Float, b: Float, label: String, value: String, color: Int = TEXT) {
        panel(c, l, t, r, b)
        text(c, label, l + 14 * s, t + 26 * s, 19f, MUTED)
        fitText(c, value, l + 14 * s, b - 14 * s, min(40 * s, (b - t) * 0.45f), r - l - 28 * s, color, Paint.Align.LEFT)
    }

    /** Grid of tiles filling a rectangle. */
    fun tiles(c: Canvas, l: Float, t: Float, r: Float, b: Float, cols: Int, items: List<Triple<String, String, Int>>) {
        if (items.isEmpty()) return
        val rows = (items.size + cols - 1) / cols
        val gap = 12 * s
        val w = (r - l - gap * (cols - 1)) / cols
        val h = (b - t - gap * (rows - 1)) / rows
        items.forEachIndexed { i, (label, value, color) ->
            val x = l + (i % cols) * (w + gap)
            val y = t + (i / cols) * (h + gap)
            tile(c, x, y, x + w, y + h, label, value, color)
        }
    }

    /** Big centred number with a unit and an optional small caption. */
    fun bigNumber(c: Canvas, value: String, unit: String, caption: String?, captionColor: Int,
                  cx: Float, top: Float, width: Float, height: Float, color: Int = TEXT) {
        val base = top + height * 0.68f
        fitText(c, value, cx, base, min(height * 0.66f, width * 0.5f), width * 0.95f, color)
        text.textSize = 26 * s
        val unitW = text.measureText("$unit ")
        text(c, unit, cx + unitW / 2 - 6 * s, base + 36 * s, 26f, MUTED, Paint.Align.RIGHT)
        if (caption != null) text(c, caption, cx + unitW / 2 + 4 * s, base + 36 * s, 20f, captionColor)
    }

    /** Segmented bar 0..scale; segments past [red] are red, past 85 % of it amber. */
    fun segmentBar(c: Canvas, l: Float, t: Float, r: Float, b: Float, value: Double?, scale: Double, red: Double) {
        val segments = 30
        val gap = 3 * s
        val seg = (r - l - gap * (segments - 1)) / segments
        for (i in 0 until segments) {
            val at = (i + 0.5) * scale / segments
            val lit = value != null && value.isFinite() && at <= value
            val color = when { at >= red -> RED; at >= red * 0.85 -> AMBER; else -> CYAN }
            fill.color = if (lit) color else if (at >= red) 0xFF4A1A1A.toInt() else TRACK
            val x = l + i * (seg + gap)
            c.drawRect(x, t, x + seg, b, fill)
        }
    }

    /**
     * RPM number with a segmented bar. In a wide, low strip the number sits on the left and
     * the bar beside it; in a box the number is big with the bar under it.
     */
    fun rpmBox(c: Canvas, r: RectF, rpm: Double?, red: Double, scale: Double) {
        val color = if (rpm == null) MUTED else if (rpm >= red) RED else TEXT
        val value = rpm?.roundToInt()?.toString() ?: "--"
        if (r.width() > r.height() * 4) {
            val h = r.height()
            fitText(c, value, r.left + 18 * s, r.top + h * 0.62f, h * 0.6f, 130 * s, color, Paint.Align.LEFT)
            text(c, "dev/dk", r.left + 18 * s, r.bottom - h * 0.1f, 16f, MUTED)
            segmentBar(c, r.left + 160 * s, r.top + h * 0.3f, r.right - 18 * s, r.bottom - h * 0.3f, rpm, scale, red)
            return
        }
        withScale(fit(r, 380f, 200f)) {
            val barH = 34 * s
            val barTop = r.bottom - 14 * s - barH
            text(c, "dev/dk · kırmızı çizgi ${red.roundToInt()}", r.left + 16 * s, r.top + 28 * s, 20f, MUTED)
            val numH = barTop - (r.top + 36 * s) - 8 * s
            fitText(c, value, r.left + 14 * s, r.top + 36 * s + numH * 0.88f, numH, r.width() - 28 * s, color, Paint.Align.LEFT)
            segmentBar(c, r.left + 16 * s, barTop, r.right - 16 * s, barTop + barH, rpm, scale, red)
        }
    }

    /**
     * Lean dial (±60°, amber past 30°, red past 45°) with max markers and the value under
     * the pivot. [lean] is degrees, + right.
     */
    fun leanDial(c: Canvas, x: Float, y: Float, w: Float, h: Float, lean: Float?, maxLeft: Float, maxRight: Float) {
        val valueRoom = 60 * s
        val cx = x + w / 2
        val cy = y + h - valueRoom
        val r = min(w * 0.42f, cy - y - 14 * s)
        oval.set(cx - r, cy - r, cx + r, cy + r)
        val thick = 20 * s
        stroke.strokeWidth = thick
        stroke.strokeCap = Paint.Cap.BUTT
        fun arc(from: Float, to: Float, color: Int) { stroke.color = color; c.drawArc(oval, from - 90, to - from, false, stroke) }
        arc(-60f, -45f, RED); arc(-45f, -30f, AMBER); arc(-30f, 30f, TRACK); arc(30f, 45f, AMBER); arc(45f, 60f, RED)
        stroke.strokeCap = Paint.Cap.ROUND

        stroke.strokeWidth = 6 * s
        stroke.color = ORANGE
        for (m in floatArrayOf(-abs(maxLeft), abs(maxRight))) {
            if (!m.isFinite() || abs(m) < 1) continue
            val a = Math.toRadians((m.coerceIn(-60f, 60f) - 90).toDouble())
            c.drawLine(cx + cos(a).toFloat() * (r - thick), cy + sin(a).toFloat() * (r - thick),
                cx + cos(a).toFloat() * (r + thick), cy + sin(a).toFloat() * (r + thick), stroke)
        }
        val endX = r * 0.866f
        val endY = cy - r * 0.5f + thick + 26 * s
        text(c, "MAKS SOL", cx - endX, endY, 18f, MUTED, Paint.Align.CENTER)
        text(c, "MAKS SAĞ", cx + endX, endY, 18f, MUTED, Paint.Align.CENTER)
        text(c, deg(maxLeft), cx - endX, endY + 36 * s, 34f, ORANGE, Paint.Align.CENTER)
        text(c, deg(maxRight), cx + endX, endY + 36 * s, 34f, ORANGE, Paint.Align.CENTER)

        if (lean == null || !lean.isFinite()) return
        val color = when { abs(lean) >= 45 -> RED; abs(lean) >= 30 -> AMBER; else -> CYAN }
        val a = Math.toRadians((lean.coerceIn(-60f, 60f) - 90).toDouble())
        stroke.color = color
        stroke.strokeWidth = 10 * s
        c.drawLine(cx, cy, cx + cos(a).toFloat() * (r - thick), cy + sin(a).toFloat() * (r - thick), stroke)
        fill.color = color
        c.drawCircle(cx, cy, 12 * s, fill)
        val v = abs(lean).roundToInt()
        val side = if (v == 0) "" else if (lean < 0) "SOL " else "SAĞ "
        text(c, "$side$v°", cx, cy + valueRoom - 6 * s, 46f, TEXT, Paint.Align.CENTER)
    }

    private fun deg(v: Float) = if (v.isFinite()) "${abs(v).roundToInt()}°" else "0°"

    /** Centred grey message (e.g. "not connected"). */
    fun message(c: Canvas, area: RectF, line1: String, line2: String? = null) {
        val cx = area.centerX()
        fitText(c, line1, cx, area.centerY(), 30 * s, area.width() * 0.9f, MUTED)
        if (line2 != null) fitText(c, line2, cx, area.centerY() + 40 * s, 22 * s, area.width() * 0.9f, MUTED)
    }

    fun one(v: Double?, digits: Int = 0, suffix: String = ""): String =
        if (v == null || !v.isFinite()) "--" else String.format(Locale.ROOT, "%.${digits}f", v) + suffix
}
