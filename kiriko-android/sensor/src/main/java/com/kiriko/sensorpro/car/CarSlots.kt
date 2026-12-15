package com.kiriko.sensorpro.car

import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import androidx.car.app.CarContext
import org.json.JSONArray
import org.json.JSONObject

/** What a box shows: a value with unit, colour and an optional small caption top-right. */
data class Reading(
    val value: String,
    val unit: String = "",
    val color: Int = DashPaint.TEXT,
    val caption: String? = null,
    val captionColor: Int = DashPaint.MUTED,
)

/**
 * One choice in the box catalogue. Either a plain value ([reading]) drawn as a card, or a
 * picture of its own ([draw]: dial, bar, list, camera). [wide] marks pictures that need a
 * big box to be readable.
 */
class CarItem(
    val id: String,
    val label: String,
    val reading: (() -> Reading)? = null,
    val wide: Boolean = false,
    val draw: ((Canvas, RectF, DashPaint) -> Unit)? = null,
)

/** A car page: a name (shown on the page button), a layout and the item id of each box ("" = empty). */
data class CarPage(val name: String, val layout: String, val slots: List<String>)

class CarLayout(val id: String, val label: String, val size: Int)

/** Fixed box arrangements, chosen per page on the phone. */
object CarLayouts {
    val all = listOf(
        CarLayout("one", "Tek büyük kutu", 1),
        CarLayout("two", "2 büyük kutu", 2),
        CarLayout("big2", "1 büyük + 2 küçük", 3),
        CarLayout("big4", "1 büyük + 4 küçük", 5),
        CarLayout("one4", "Üstte geniş + altta 4 küçük", 5),
        CarLayout("two4", "Üstte 2 büyük + altta 4 küçük", 6),
        CarLayout("two1", "Üstte 2 büyük + altta şerit", 3),
        CarLayout("four", "4 eşit kutu", 4),
        CarLayout("six", "6 eşit kutu", 6),
    )

    fun of(id: String): CarLayout = all.firstOrNull { it.id == id } ?: all[3]

    /** Box rectangles for [id] inside l..r × t..b, in reading order (big ones first). */
    fun rects(id: String, l: Float, t: Float, r: Float, b: Float, gap: Float): List<RectF> {
        val w = r - l
        val strip = (b - t) * 0.28f
        fun grid(cols: Int, rows: Int, x0: Float, y0: Float, x1: Float, y1: Float): List<RectF> {
            val cw = (x1 - x0 - gap * (cols - 1)) / cols
            val ch = (y1 - y0 - gap * (rows - 1)) / rows
            return List(cols * rows) { i ->
                val x = x0 + (i % cols) * (cw + gap)
                val y = y0 + (i / cols) * (ch + gap)
                RectF(x, y, x + cw, y + ch)
            }
        }
        return when (of(id).id) {
            "one" -> listOf(RectF(l, t, r, b))
            "two" -> grid(2, 1, l, t, r, b)
            "big2" -> listOf(RectF(l, t, l + w * 0.55f - gap / 2, b)) + grid(1, 2, l + w * 0.55f + gap / 2, t, r, b)
            "big4" -> listOf(RectF(l, t, l + w * 0.45f - gap / 2, b)) + grid(2, 2, l + w * 0.45f + gap / 2, t, r, b)
            "one4" -> listOf(RectF(l, t, r, b - strip - gap)) + grid(4, 1, l, b - strip, r, b)
            "two4" -> grid(2, 1, l, t, r, b - strip - gap) + grid(4, 1, l, b - strip, r, b)
            "two1" -> grid(2, 1, l, t, r, b - strip * 0.8f - gap) + listOf(RectF(l, b - strip * 0.8f, r, b))
            "four" -> grid(2, 2, l, t, r, b)
            else -> grid(3, 2, l, t, r, b)
        }
    }
}

/**
 * The rider's page list, saved on the phone. The settings screen and the car screen run in
 * the same process, so [version] tells the car screen to pick up a change at once.
 */
object CarScreenStore {
    private const val PREFS = "car_screen"
    private const val KEY = "pages"
    const val MAX_PAGES = 8

    @Volatile var version = 0
        private set
    @Volatile private var cache: List<CarPage>? = null

    fun load(context: Context): List<CarPage> {
        cache?.let { return it }
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        val pages = raw?.let { runCatching { parse(it) }.getOrNull() }?.takeIf { it.isNotEmpty() }
            ?: AppCarCatalog.defaults()
        cache = pages
        return pages
    }

    fun save(context: Context, pages: List<CarPage>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, toJson(pages)).apply()
        cache = pages
        version++
    }

    fun reset(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
        cache = null
        version++
    }

    fun parse(raw: String): List<CarPage> {
        val arr = JSONArray(raw)
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val slots = o.optJSONArray("slots") ?: JSONArray()
            CarPage(o.optString("name", "Sayfa ${i + 1}"), o.optString("layout", "big4"),
                List(slots.length()) { slots.optString(it, "") })
        }.take(MAX_PAGES)
    }

    fun toJson(pages: List<CarPage>): String = JSONArray().apply {
        pages.forEach { pg ->
            put(JSONObject().put("name", pg.name).put("layout", pg.layout).put("slots", JSONArray(pg.slots)))
        }
    }.toString()
}

/**
 * Car dashboard made of the rider's pages. Subclasses draw their status row and call
 * [drawSlots] for the boxes.
 */
abstract class SlotDashScreen(context: CarContext) : SurfaceDashScreen(context) {
    protected val p = DashPaint()
    private val items: Map<String, CarItem> by lazy { AppCarCatalog.items(carContext).associateBy { it.id } }
    private var pages = CarScreenStore.load(context)
    private var seen = CarScreenStore.version

    override fun pageNames(): List<String> = pages.map { it.name }

    /** Picks up changes made on the phone while the car screen is open. */
    private fun refresh() {
        if (seen == CarScreenStore.version) return
        seen = CarScreenStore.version
        pages = CarScreenStore.load(carContext)
        if (page >= pages.size) setPage(0)
        invalidate()
    }

    protected fun drawSlots(c: Canvas, l: Float, t: Float, r: Float, b: Float) {
        refresh()
        val pg = pages.getOrNull(page) ?: return
        val rects = CarLayouts.rects(pg.layout, l, t, r, b, 12 * p.s)
        rects.forEachIndexed { i, rect ->
            val item = items[pg.slots.getOrNull(i).orEmpty()]
            if (item == null) { p.panel(c, rect.left, rect.top, rect.right, rect.bottom, 0xFF111114.toInt()); return@forEachIndexed }
            val draw = item.draw
            if (draw != null) {
                p.panel(c, rect.left, rect.top, rect.right, rect.bottom)
                draw(c, rect, p)
            } else {
                p.slot(c, rect, item.label, item.reading?.invoke() ?: Reading("--"))
            }
        }
    }
}
