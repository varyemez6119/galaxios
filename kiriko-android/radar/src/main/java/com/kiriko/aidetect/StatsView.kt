package com.kiriko.aidetect

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Alt panel: 3 sayfa (Istatistik / Plakalar / Sayac). Dokununca sayfa degisir. */
class StatsView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val dp = resources.displayMetrics.density

    data class Row(val label: String, val value: String, val color: Int)
    data class ListRow(val icon: String, val title: String, val sub: String, val value: String, val valueColor: Int)

    private var title = ""
    private var page = 0
    private var pages = 4
    private var list: List<ListRow>? = null
    private var counts: List<Pair<Int, Int>> = emptyList() // cls -> adet
    private var plates: List<PlateEntry>? = null
    private var footer: List<Row> = emptyList()
    private var emptyText = ""
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val titleP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Style.TEXT; textSize = 16f * dp; typeface = Typeface.DEFAULT_BOLD
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Style.TEXT; textSize = 14.5f * dp }
    private val muted = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Style.MUTED; textSize = 14f * dp }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Style.MUTED; textSize = 12.5f * dp; textAlign = Paint.Align.RIGHT }
    private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 16f * dp; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.RIGHT
    }
    private val plateP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; textSize = 14.5f * dp; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15f * dp }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    fun update(title: String, page: Int, c: Map<Int, Int>, footer: List<Row>, emptyText: String) {
        this.title = title; this.page = page
        counts = c.entries.sortedByDescending { it.value }.map { it.key to it.value }
        plates = null; list = null
        this.footer = footer; this.emptyText = emptyText
        invalidate()
    }

    fun updateList(title: String, page: Int, rows: List<ListRow>, footer: List<Row>, emptyText: String) {
        this.title = title; this.page = page
        list = rows; plates = null
        this.footer = footer; this.emptyText = emptyText
        invalidate()
    }

    fun updatePlates(title: String, page: Int, entries: List<PlateEntry>, footer: List<Row>, emptyText: String) {
        this.title = title; this.page = page
        plates = entries; list = null
        this.footer = footer; this.emptyText = emptyText
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val pad = 16 * dp
        val right = width - pad

        // baslik + bar ikonu
        p.color = Style.ACCENT
        val by = 30 * dp
        listOf(7f, 11f, 15f).forEachIndexed { i, h ->
            canvas.drawRect(pad + i * 5.5f * dp, by - h * dp, pad + i * 5.5f * dp + 3.5f * dp, by, p)
        }
        canvas.drawText(title, pad + 24 * dp, by, titleP)
        // sayfa noktalari
        for (i in 0 until pages) {
            p.color = if (i == page) Style.ACCENT else Style.DIVIDER
            canvas.drawCircle(right - (pages - 1 - i) * 14 * dp - 4 * dp, by - 6 * dp, 4 * dp, p)
        }
        p.color = Style.DIVIDER
        canvas.drawRect(pad, 42 * dp, right, 43 * dp, p)

        val footerTop = height - (footer.size * 28 + 20) * dp
        val rowH = 27 * dp
        val maxRows = ((footerTop - 50 * dp) / rowH).toInt().coerceAtLeast(1)
        var y = 66 * dp

        val pl = plates
        val ls = list
        if (ls != null) {
            if (ls.isEmpty()) canvas.drawText(emptyText, pad + 8 * dp, y, muted)
            for (r in ls.take(maxRows)) {
                canvas.drawText(r.icon, pad, y, icon)
                canvas.drawText(r.title, pad + 26 * dp, y, text)
                val tw = text.measureText(r.title)
                canvas.drawText(r.sub, pad + 34 * dp + tw + small.measureText(r.sub), y, small)
                value.color = r.valueColor
                canvas.drawText(r.value, right, y, value)
                y += rowH
            }
        } else if (pl != null) {
            if (pl.isEmpty()) canvas.drawText(emptyText, pad + 8 * dp, y, muted)
            for (e in pl.take(maxRows)) {
                // plaka rozeti
                val tw = plateP.measureText(e.text)
                val r = RectF(pad, y - 16 * dp, pad + tw + 26 * dp, y + 5 * dp)
                p.color = Color.WHITE
                canvas.drawRoundRect(r, 4 * dp, 4 * dp, p)
                if (e.watched) {
                    p.color = Style.RED; p.style = Paint.Style.STROKE; p.strokeWidth = 3 * dp
                    canvas.drawRoundRect(r, 4 * dp, 4 * dp, p)
                    p.style = Paint.Style.FILL
                }
                p.color = if (e.turkish) Color.parseColor("#1446A0") else Color.parseColor("#7A7F8C")
                canvas.drawRoundRect(RectF(r.left, r.top, r.left + 10 * dp, r.bottom), 4 * dp, 4 * dp, p)
                canvas.drawRect(RectF(r.left + 6 * dp, r.top, r.left + 10 * dp, r.bottom), p)
                canvas.drawText(e.text, r.left + 16 * dp, y, plateP)
                val vi = Classes.indexOf(e.vehicle)
                canvas.drawText(Style.iconFor(e.vehicle), r.right + 8 * dp, y, icon)
                if (vi >= 0) canvas.drawText(L.cap(L.name(vi)), r.right + 30 * dp, y, muted)
                val extra = buildString {
                    e.kmh?.let { append("%.0f km/h  ".format(Locale.US, it)) }
                    if (e.lat != null) append("📍 ")
                }
                canvas.drawText(extra + clock.format(Date(e.lastSeen)), right, y, small)
                y += rowH
            }
        } else {
            if (counts.isEmpty()) canvas.drawText(emptyText, pad + 8 * dp, y, muted)
            val total = counts.sumOf { it.second }.coerceAtLeast(1)
            for ((cls, n) in counts.take(maxRows)) {
                val key = Classes.en[cls]
                val c = Style.colorFor(key)
                p.color = c
                canvas.drawCircle(pad + 6 * dp, y - 5 * dp, 5 * dp, p)
                canvas.drawText(Style.iconFor(key), pad + 20 * dp, y, icon)
                canvas.drawText(L.rowName(cls), pad + 48 * dp, y, text)
                p.alpha = 150
                val barMax = right - pad - 48 * dp - 50 * dp
                canvas.drawRoundRect(
                    RectF(pad + 48 * dp, y + 4 * dp, pad + 48 * dp + barMax * n / total, y + 6.5f * dp),
                    2 * dp, 2 * dp, p
                )
                value.color = Style.TEXT
                canvas.drawText(n.toString(), right, y, value)
                y += rowH
            }
        }

        // alt bilgi
        p.color = Style.DIVIDER
        canvas.drawRect(pad, footerTop, right, footerTop + 1 * dp, p)
        var fy = footerTop + 28 * dp
        for (r in footer) {
            canvas.drawText(r.label, pad, fy, muted)
            value.color = r.color
            canvas.drawText(r.value, right, fy, value)
            fy += 28 * dp
        }
    }
}
