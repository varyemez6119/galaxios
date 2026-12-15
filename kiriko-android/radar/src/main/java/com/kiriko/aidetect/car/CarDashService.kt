package com.kiriko.aidetect.car

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.validation.HostValidator
import com.kiriko.aidetect.L
import com.kiriko.aidetect.PlateReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min

/** Android Auto entry. Side-loaded, so any host may bind (the screen only shows the rider's own camera). */
class CarDashService : CarAppService() {
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    override fun onCreateSession(sessionInfo: SessionInfo): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = RadarCarScreen(carContext)
    }
}

/** The rider's pages (edited on the phone under ⚙ › Araç ekranı) with a status row and the watch-list alarm. */
internal class RadarCarScreen(context: CarContext) : SlotDashScreen(context) {
    override val frameMs = 80L

    override fun onActive(active: Boolean) {
        RadarBus.carActive = active
        if (!active) RadarBus.clear()
    }

    override fun render(canvas: Canvas, area: RectF, page: Int) {
        p.begin(area)
        val s = p.s
        val frame = AppCarCatalog.live()
        var x = p.clock(canvas, area)
        x = p.status(canvas, x, area, if (frame != null) "KAMERA ✓" else "Kamera kapalı", if (frame != null) DashPaint.GREEN else DashPaint.AMBER)
        if (frame != null) p.status(canvas, x, area, String.format(Locale.ROOT, "%.0f fps", frame.fps), DashPaint.MUTED)

        val top = area.top + 44 * s
        var bottom = area.bottom - 8 * s
        val alarm = RadarBus.alarm
        if (alarm != null && SystemClock.elapsedRealtime() - RadarBus.alarmAt < 20_000) {
            p.panel(canvas, area.left + 12 * s, bottom - 48 * s, area.right - 12 * s, bottom, DashPaint.RED)
            p.fitText(canvas, "🚨 ARANAN PLAKA: $alarm", area.centerX(), bottom - 15 * s, 28 * s, area.width() - 48 * s, DashPaint.TEXT)
            bottom -= 56 * s
        }
        drawSlots(canvas, area.left + 12 * s, top, area.right - 12 * s, bottom)
    }
}

/** Everything an AI Radar box can show. */
internal object AppCarCatalog {
    private val src = android.graphics.Rect()
    private val dst = RectF()
    private val box = RectF()
    private val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT)

    fun defaults() = listOf(
        CarPage("Kamera", "one", listOf("camera")),
        CarPage("Plakalar", "one", listOf("plates")),
    )

    /** The latest frame if the phone analysed one in the last 3 s. */
    fun live(): RadarBus.Frame? = RadarBus.frame?.takeIf { SystemClock.elapsedRealtime() - it.at < 3000 }

    @Suppress("UNUSED_PARAMETER")
    fun items(context: Context): List<CarItem> {
        fun count(pick: (String) -> Boolean) = live()?.dets?.count { pick(it.name) }?.toString() ?: "--"
        return listOf(
            CarItem("camera", "Kamera görüntüsü", wide = true) { c, r, p -> camera(c, r, p) },
            CarItem("plates", "Son plakalar", wide = true) { c, r, p -> plates(c, r, p) },
            CarItem("last_plate", "Son plaka", {
                val e = RadarBus.recent.firstOrNull()
                if (e == null) Reading("--") else Reading(e.text, color = if (e.watched) DashPaint.RED else DashPaint.TEXT,
                    caption = time.format(Date(e.lastSeen)))
            }),
            CarItem("vehicles", "Araç (şimdi)", { Reading(count { it in PlateReader.VEHICLES }, color = DashPaint.CYAN) }),
            CarItem("people", "İnsan (şimdi)", { Reading(count { it == "person" }, color = DashPaint.ORANGE) }),
            CarItem("objects", "Toplam nesne", { Reading(count { true }) }),
            CarItem("plate_count", "Okunan plaka", { Reading(RadarBus.recent.size.toString()) }),
            CarItem("fps", "Analiz hızı", { Reading(live()?.let { String.format(Locale.ROOT, "%.0f", it.fps) } ?: "--", "fps") }),
        )
    }

    /** Live picture fitted into [r], boxes mapped from analysis-frame pixels, counts in the corner. */
    private fun camera(c: Canvas, r: RectF, p: DashPaint) {
        val s = p.s
        val frame = live()
        if (frame == null) {
            p.message(c, r, "Telefonda Kiriko AI Radar açık değil", "Kamera telefonda çalışır: uygulamayı açın, ekranı açık bırakın")
            return
        }
        val bmp = frame.bitmap
        val k = min((r.width() - 8 * s) / bmp.width, (r.height() - 8 * s) / bmp.height)
        val w = bmp.width * k
        val h = bmp.height * k
        dst.set(r.centerX() - w / 2, r.centerY() - h / 2, r.centerX() + w / 2, r.centerY() + h / 2)
        src.set(0, 0, bmp.width, bmp.height)
        c.drawBitmap(bmp, src, dst, null)
        val f = k * frame.scale
        val ts = min(1f, w / (600 * s))
        p.stroke.strokeWidth = 3 * s
        for (d in frame.dets) {
            box.set(dst.left + d.box.left * f, dst.top + d.box.top * f, dst.left + d.box.right * f, dst.top + d.box.bottom * f)
            val vehicle = d.name in PlateReader.VEHICLES
            val color = if (vehicle) DashPaint.CYAN else if (d.name == "person") DashPaint.ORANGE else DashPaint.GREEN
            p.stroke.color = color
            c.drawRect(box, p.stroke)
            val plate = frame.plates[d.id]
            val label = L.cap(L.name(d.cls)) + if (plate != null) " · $plate" else ""
            p.text.textSize = 18 * s * ts
            val tw = p.text.measureText(label) + 12 * s * ts
            p.fill.color = color
            c.drawRect(box.left, box.top - 24 * s * ts, box.left + tw, box.top, p.fill)
            p.text(c, label, box.left + 6 * s * ts, box.top - 6 * s * ts, 18f * ts, DashPaint.BACKGROUND)
        }
        val counts = frame.counts.entries.sortedByDescending { it.value }.take(4)
            .joinToString("  ") { "${L.cap(L.name(it.key))} ${it.value}" }
        if (counts.isNotEmpty()) {
            p.text.textSize = 20 * s * ts
            val cw = p.text.measureText(counts) + 20 * s * ts
            p.panel(c, dst.left + 8 * s, dst.top + 8 * s, dst.left + 8 * s + cw, dst.top + 8 * s + 32 * s * ts, 0xCC0B0B0D.toInt())
            p.text(c, counts, dst.left + 18 * s, dst.top + 8 * s + 23 * s * ts, 20f * ts, DashPaint.TEXT)
        }
    }

    /** Latest plate reads, watched ones in red. */
    private fun plates(c: Canvas, r: RectF, p: DashPaint) {
        val s = p.s
        val list = RadarBus.recent
        if (list.isEmpty()) {
            p.message(c, r, "Henüz okunan plaka yok", "Plaka okuma telefondaki kamerayla yapılır")
            return
        }
        val rowH = min(50 * s, (r.height() - 8 * s) / 3)
        val k = rowH / (50 * s)
        var y = r.top + 6 * s
        for (e in list) {
            if (y + rowH > r.bottom) break
            p.panel(c, r.left + 6 * s, y, r.right - 6 * s, y + rowH - 6 * s, if (e.watched) 0xFF5A1414.toInt() else DashPaint.TRACK)
            p.fitText(c, e.text, r.left + 18 * s, y + rowH * 0.64f, 28 * s * k, r.width() * 0.4f,
                if (e.watched) DashPaint.RED else DashPaint.TEXT, Paint.Align.LEFT)
            val veh = com.kiriko.aidetect.Classes.indexOf(e.vehicle).let { if (it >= 0) L.cap(L.name(it)) else e.vehicle }
            val info = listOfNotNull(veh, e.kmh?.let { "${it.toInt()} km/h" }, time.format(Date(e.lastSeen)),
                if (e.watched) "ARANAN" else null).joinToString(" · ")
            p.fitText(c, info, r.right - 18 * s, y + rowH * 0.62f, 22 * s * k, r.width() * 0.52f, DashPaint.MUTED, Paint.Align.RIGHT)
            y += rowH
        }
    }
}
