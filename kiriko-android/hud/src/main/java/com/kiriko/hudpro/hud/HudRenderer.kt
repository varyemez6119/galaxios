package com.kiriko.hudpro.hud

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Tüm HUD göstergelerini android.graphics.Canvas üzerine çizer. Aynı sınıf Compose ekranlarında, kamera
 * kaydına gömülen karelerde, ekran üstü overlay'de ve AR panellerinde kullanılır.
 * Bir örnek tek iş parçacığından kullanılmalı (Paint nesneleri paylaşılır).
 */
class HudRenderer {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val selection = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFFFFFF.toInt()
        pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }
    private val path = Path()
    private val rect = RectF()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val dateFormat = SimpleDateFormat("dd MMM yyyy  EEE", Locale.forLanguageTag("tr"))

    private val monoFont = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private val glassFont = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val minimalFont = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private var theme = HudTheme.KIRIKO
    private var alpha = 1f
    private var glow = 1f
    private var p = theme.primary
    private var s = theme.secondary
    private var acc = theme.accent

    /** Kameranın uzun kenar görüş açısı; gerçek ufuk çizgisini doğru yere oturtmak için. */
    var fovLongDeg = 70f

    private fun setPalette(theme: HudTheme, opacity: Float, night: Boolean) {
        this.theme = theme
        // Temaya özgü yazı tipi: cam ve minimal yuvarlak/ince, diğerleri teknik eş aralıklı.
        text.typeface = when (theme) {
            HudTheme.GLASS, HudTheme.SPORT -> glassFont
            HudTheme.MINIMAL -> minimalFont
            else -> monoFont
        }
        if (night) {
            // Gece: göz kamaştırmayan kırmızı tonlar ve kısık parlaklık.
            p = 0xFFFF4A3A.toInt()
            s = 0xFFC23A2E.toInt()
            acc = 0xFFFF7A60.toInt()
            alpha = opacity.coerceIn(0f, 1f) * .75f
        } else {
            p = theme.primary
            s = theme.secondary
            acc = theme.accent
            alpha = opacity.coerceIn(0f, 1f)
        }
    }

    /** Yerleşimi width x height boyutlu bir alana çizer (orijin sol üst). Alan yataysa yatay yerleşim kullanılır. */
    fun drawLayout(
        canvas: Canvas,
        width: Float,
        height: Float,
        layout: HudLayout,
        data: HudData,
        selectedId: String? = null,
        widgets: List<HudWidget>? = null
    ) {
        val unit = min(width, height)
        for (widget in widgets ?: layout.widgetsFor(width > height)) {
            val w = widget.baseWidth() * widget.scale * unit
            val h = widget.baseHeight() * widget.scale * unit
            if (widget.type == WidgetType.WORLD_HORIZON) {
                setPalette(layout.theme, layout.opacity, data.night)
                glow = unit * .006f
                worldHorizon(canvas, width, height, data)
                if (widget.id == selectedId) {
                    selection.strokeWidth = unit * .004f
                    canvas.drawRect(4f, 4f, width - 4f, height - 4f, selection)
                }
                continue
            }
            canvas.save()
            canvas.translate(widget.x * width, widget.y * height)
            canvas.rotate(widget.rotation)
            drawWidget(canvas, widget.type, w, h, layout.theme, layout.opacity, data, widget.look, mirror = widget.x > .5f, rotation = widget.rotation)
            if (widget.id == selectedId) {
                selection.strokeWidth = unit * .004f
                rect.set(-w / 2 - 8, -h / 2 - 8, w / 2 + 8, h / 2 + 8)
                canvas.drawRect(rect, selection)
            }
            canvas.restore()
        }
    }

    /** Tek göstergeyi, merkezi orijinde olacak şekilde w x h alana çizer. */
    fun drawWidget(canvas: Canvas, type: WidgetType, w: Float, h: Float, theme: HudTheme, opacity: Float, data: HudData,
                   look: WidgetLook = WidgetLook.CLASSIC, mirror: Boolean = false, rotation: Float = 0f) {
        setPalette(theme, opacity, data.night)
        if (alpha <= 0.01f) return
        // Parıltı da temaya özgü: minimal yok, cam yumuşak, neon ve gece görüşü güçlü.
        glow = min(w, h) * when (theme) {
            HudTheme.MINIMAL -> 0f
            HudTheme.GLASS -> .015f
            HudTheme.SPORT -> .008f
            HudTheme.JET -> .02f
            HudTheme.CYBERPUNK, HudTheme.TACTICAL -> .05f
            else -> .03f
        }
        if (look == WidgetLook.RING && ring(canvas, w, h, type, data)) return
        if (look == WidgetLook.ECG && type == WidgetType.HEART) { ecg(canvas, w, h, data); return }
        if (look == WidgetLook.VIEWFINDER && viewfinder(canvas, w, h, type, data, mirror, rotation)) return
        if (look == WidgetLook.TAPE && tape(canvas, w, h, type, data, mirror)) return
        if (type == WidgetType.MINIMAP && look == WidgetLook.RADAR) { minimap(canvas, w, h, data, radar = true); return }
        if (type == WidgetType.VEHICLE) { vehicle(canvas, w, h, data, look); return }
        when (type) {
            WidgetType.WORLD_HORIZON -> worldHorizon(canvas, w, h, data, offsetX = -w / 2, offsetY = -h / 2)
            WidgetType.MAX -> readout(canvas, w, h, "MAX",
                "${data.maxSpeed.roundToInt()} km/h  ${"%.1f".format(data.maxG)}G",
                "yatış  sol ${data.maxLeanLeft.roundToInt()}°  ·  sağ ${data.maxLeanRight.roundToInt()}°")
            WidgetType.MEDIA -> readout(canvas, w, h, if (data.mediaPlaying) "▶" else "❚❚",
                data.mediaTitle ?: if (data.mediaAccess) "Müzik çalmıyor" else "Erişim yok",
                data.mediaArtist ?: if (data.mediaAccess) "" else "Ayarlar > Müzik bilgisi")
            WidgetType.SPEED_LIMIT -> speedLimit(canvas, w, h, data)
            WidgetType.RPM -> rpm(canvas, w, h, data)
            WidgetType.COOLANT -> {
                val t = data.coolantC
                val hot = t != null && t >= 105f
                readout(canvas, w, h, "SU", t?.let { "${it.roundToInt()}°C" } ?: "--",
                    obdCaption(data, when { t == null -> "veri yok"; hot -> "AŞIRI SICAK!"; t < 70 -> "soğuk"; else -> "normal" }))
                if (hot && System.currentTimeMillis() % 800 < 500) {
                    line(0xFFFF2D2D.toInt(), 1f, h * .06f)
                    chamfer(-w / 2, -h / 2, w / 2, h / 2, h * .28f)
                    canvas.drawPath(path, stroke)
                    stroke.clearShadowLayer()
                }
            }
            WidgetType.THROTTLE -> barReadout(canvas, w, h, "GAZ", data.throttle, "%", obdCaption(data, "gaz kelebeği"), false)
            WidgetType.ENGINE_LOAD -> barReadout(canvas, w, h, "YÜK", data.engineLoad, "%", obdCaption(data, "motor yükü"),
                (data.engineLoad ?: 0f) > 90f)
            WidgetType.FUEL -> barReadout(canvas, w, h, "YAKIT", data.fuelPct, "%",
                obdCaption(data, if ((data.fuelPct ?: 100f) < 12f) "YAKIT AZ!" else "depo"), (data.fuelPct ?: 100f) < 12f)
            WidgetType.VOLTAGE -> {
                val v = data.voltage
                readout(canvas, w, h, "AKÜ", v?.let { "%.1f V".format(it) } ?: "--",
                    obdCaption(data, when {
                        v == null -> "veri yok"; v < 12.0f -> "DÜŞÜK!"; v > 14.9f -> "YÜKSEK!"
                        v >= 13.2f -> "şarj ediyor"; else -> "motor kapalı"
                    }))
            }
            WidgetType.INTAKE -> readout(canvas, w, h, "EMME", data.intakeC?.let { "${it.roundToInt()}°C" } ?: "--",
                obdCaption(data, "emme havası"))
            WidgetType.MINIMAP -> minimap(canvas, w, h, data)
            WidgetType.PERF -> perfPanel(canvas, w, h, data.sys)
            WidgetType.CPU -> cpuPanel(canvas, w, h, data.sys)
            WidgetType.GPU -> data.sys.let { i ->
                graphPanel(canvas, w, h, "GPU", i?.gpuLoad?.let { pct(it) } ?: "--",
                    listOfNotNull(i?.gpuMhz?.let { "$it MHz" }, i?.gpuTemp?.let { "${it.roundToInt()}°C" })
                        .joinToString("  ").ifEmpty { if (i == null) "ölçülüyor" else "bu telefonda okunamıyor" },
                    i?.gpuHist, null)
            }
            WidgetType.RAM -> data.sys.let { i ->
                graphPanel(canvas, w, h, "RAM", i?.let { pct(it.ramFraction) } ?: "--",
                    i?.let { "${SystemStats.bytes(it.ramUsed)} / ${SystemStats.bytes(it.ramTotal)}" } ?: "ölçülüyor",
                    i?.ramHist, null)
            }
            WidgetType.NETWORK -> data.sys.let { i ->
                graphPanel(canvas, w, h, "AĞ", i?.let { "↓ ${SystemStats.rate(it.netDown)}" } ?: "--",
                    i?.let { "↑ ${SystemStats.rate(it.netUp)}" } ?: "ölçülüyor", i?.netDownHist, i?.netUpHist)
            }
            WidgetType.STORAGE -> data.sys.let { i ->
                barReadout(canvas, w, h, "DEPO", i?.let { it.storageFraction * 100f }, "%",
                    i?.let { "${SystemStats.bytes(it.storageUsed)} / ${SystemStats.bytes(it.storageTotal)} dolu" } ?: "ölçülüyor",
                    (i?.storageFraction ?: 0f) > .9f)
            }
            WidgetType.PHONE_TEMP -> data.sys.let { i ->
                val hot = (i?.cpuTemp ?: 0f) > 80f || (i?.batteryTemp ?: 0f) > 42f
                readout(canvas, w, h, "ISI",
                    i?.let { "CPU ${it.cpuTemp?.roundToInt() ?: "--"}°  PİL ${it.batteryTemp?.let { t -> "%.0f".format(t) } ?: "--"}°" } ?: "--",
                    i?.batteryWatts?.let { if (it >= 0) "%.1f W çekiliyor".format(it) else "%.1f W şarj".format(-it) }
                        ?: if (hot) "SICAK" else "telefon")
            }
            WidgetType.HEART -> {
                val live = data.timeMs == null
                val (bpm, max) = heart(data)
                readout(canvas, w, h, "NABIZ", if (bpm > 0) "♥ $bpm" else "--",
                    when {
                        !live -> "kayıtta yok"
                        bpm > 0 -> if (max > 0) "maks $max  bpm" else "bpm"
                        else -> "saatte HUD Pro'yu aç"
                    })
            }
            WidgetType.FRAME -> frame(canvas, w, h, data)
            WidgetType.VEHICLE -> vehicle(canvas, w, h, data, WidgetLook.MOTO)
            WidgetType.SPEED -> speed(canvas, w, h, data)
            WidgetType.COMPASS -> compass(canvas, w, h, data)
            WidgetType.HORIZON -> horizon(canvas, w, h, data)
            WidgetType.ALTITUDE -> readout(canvas, w, h, "ALT",
                data.altitude?.let { "${it.roundToInt()} m" } ?: "--", data.altitudeSource.ifEmpty { "veri yok" })
            WidgetType.GFORCE -> gForce(canvas, w, h, data)
            WidgetType.CLOCK -> {
                val now = Date(data.timeMs ?: System.currentTimeMillis())
                readout(canvas, w, h, "SAAT", timeFormat.format(now), dateFormat.format(now))
            }
            WidgetType.BATTERY -> battery(canvas, w, h, data)
            WidgetType.COORDS -> coords(canvas, w, h, data)
            WidgetType.TILT -> readout(canvas, w, h, "EĞİM",
                if (data.hasOrientation) "%+d°  %+d°".format(data.pitch.roundToInt(), data.roll.roundToInt()) else "--",
                "eğim  /  yatış")
            WidgetType.PRESSURE -> readout(canvas, w, h, "BASINÇ",
                data.pressureHpa?.let { "%.1f".format(it) } ?: "--", if (data.pressureHpa != null) "hPa" else "sensör yok")
        }
    }

    /** Bir göstergenin arkasına AR için yarı saydam cam panel çizer. */
    fun drawGlassPanel(
        canvas: Canvas, w: Float, h: Float, theme: HudTheme, opacity: Float, highlighted: Boolean, night: Boolean = false
    ) {
        setPalette(theme, opacity, night)
        glow = min(w, h) * .03f
        val cut = min(w, h) * .12f
        chamfer(-w / 2, -h / 2, w / 2, h / 2, cut)
        fill.color = color(p, if (highlighted) .22f else .12f)
        canvas.drawPath(path, fill)
        line(p, if (highlighted) .9f else .6f, min(w, h) * .012f)
        canvas.drawPath(path, stroke)
        stroke.clearShadowLayer()
    }

    /** AR'da GPS ile işaretlenmiş bir yer: iğne simgesi, ad ve mesafe. */
    fun drawWaypoint(canvas: Canvas, w: Float, h: Float, theme: HudTheme, opacity: Float, night: Boolean,
                     name: String, distanceMeters: Float) {
        drawGlassPanel(canvas, w, h, theme, opacity, false, night)
        val pinX = -w / 2 + h * .5f
        fill.color = color(s)
        canvas.drawCircle(pinX, -h * .08f, h * .2f, fill)
        path.reset()
        path.moveTo(pinX - h * .17f, 0f)
        path.lineTo(pinX + h * .17f, 0f)
        path.lineTo(pinX, h * .34f)
        path.close()
        canvas.drawPath(path, fill)
        fill.color = 0xCC000000.toInt()
        canvas.drawCircle(pinX, -h * .08f, h * .08f, fill)
        val textX = -w / 2 + h * .95f
        val maxText = w - h * 1.15f
        textStyle(p, h * .3f, align = Paint.Align.LEFT)
        fitText(name, maxText)
        canvas.drawText(name, textX, -h * .02f, text)
        val distance = if (distanceMeters >= 1000f) "%.1f km".format(distanceMeters / 1000f) else "${distanceMeters.roundToInt()} m"
        textStyle(s, h * .22f, align = Paint.Align.LEFT)
        canvas.drawText(distance, textX, h * .3f, text)
    }

    // ---------------------------------------------------------------- yardımcılar

    private fun color(c: Int, a: Float = 1f): Int {
        val value = (alpha * a * ((c ushr 24) and 0xFF)).roundToInt().coerceIn(0, 255)
        return (c and 0x00FFFFFF) or (value shl 24)
    }

    private fun line(c: Int, a: Float, width: Float, withGlow: Boolean = true) {
        stroke.color = color(c, a)
        stroke.strokeWidth = width * theme.lineWeight
        if (withGlow && glow > 0f) stroke.setShadowLayer(glow, 0f, 0f, color(c, a * .9f))
        else stroke.clearShadowLayer()
    }

    private fun textStyle(c: Int, size: Float, a: Float = 1f, align: Paint.Align = Paint.Align.CENTER) {
        text.color = color(c, a)
        text.textSize = size
        text.textAlign = align
        text.setShadowLayer(size * .25f, 0f, 0f, color(c, a * .8f))
    }

    private fun fitText(value: String, maxWidth: Float) {
        val measured = text.measureText(value)
        if (measured > maxWidth && measured > 0f) text.textSize *= maxWidth / measured
    }

    private fun chamfer(l: Float, t: Float, r: Float, b: Float, cut: Float) {
        path.reset()
        path.moveTo(l + cut, t)
        path.lineTo(r, t)
        path.lineTo(r, b - cut)
        path.lineTo(r - cut, b)
        path.lineTo(l, b)
        path.lineTo(l, t + cut)
        path.close()
    }

    private fun arc(canvas: Canvas, cx: Float, cy: Float, radius: Float, start: Float, sweep: Float) {
        rect.set(cx - radius, cy - radius, cx + radius, cy + radius)
        canvas.drawArc(rect, start, sweep, false, stroke)
    }

    // ---------------------------------------------------------------- göstergeler

    /** Temaya özgü panel çerçevesi; bilgi göstergelerinin (irtifa, saat, pil vb.) zemini. */
    private fun panelFrame(canvas: Canvas, w: Float, h: Float, u: Float = h) {
        val l = -w / 2
        val t = -h / 2
        val r = w / 2
        val b = h / 2
        when (theme) {
            HudTheme.KIRIKO -> {
                chamfer(l, t, r, b, u * .28f)
                fill.color = color(p, .10f)
                canvas.drawPath(path, fill)
                line(p, .85f, u * .035f)
                canvas.drawPath(path, stroke)
            }
            // Buzlu cam: yarı saydam beyaz kart, üstte ışık çizgisi.
            HudTheme.GLASS -> {
                rect.set(l, t, r, b)
                fill.color = color(0xFFFFFFFF.toInt(), .13f)
                canvas.drawRoundRect(rect, u * .35f, u * .35f, fill)
                line(p, .55f, u * .02f, withGlow = false)
                canvas.drawRoundRect(rect, u * .35f, u * .35f, stroke)
                line(0xFFFFFFFF.toInt(), .45f, u * .02f, withGlow = false)
                canvas.drawLine(l + u * .4f, t + u * .08f, r - u * .4f, t + u * .08f, stroke)
            }
            // Kapsül: dışta kalın ana renk, içte ince ikincil çizgi.
            HudTheme.IRON -> {
                rect.set(l, t, r, b)
                fill.color = color(p, .08f)
                canvas.drawRoundRect(rect, u / 2, u / 2, fill)
                line(p, 1f, u * .05f)
                canvas.drawRoundRect(rect, u / 2, u / 2, stroke)
                rect.inset(u * .1f, u * .1f)
                line(s, .55f, u * .018f, withGlow = false)
                canvas.drawRoundRect(rect, u * .4f, u * .4f, stroke)
            }
            // Kokpit: kutu yok, iki yanda köşeli parantez.
            HudTheme.PILOT -> {
                line(p, .9f, u * .03f)
                val k = u * .2f
                canvas.drawLine(l + k, t, l, t, stroke); canvas.drawLine(l, t, l, b, stroke); canvas.drawLine(l, b, l + k, b, stroke)
                canvas.drawLine(r - k, t, r, t, stroke); canvas.drawLine(r, t, r, b, stroke); canvas.drawLine(r, b, r - k, b, stroke)
            }
            // Neon: eğik panel, kayık ikinci çerçeve, köşede sarı blok.
            HudTheme.CYBERPUNK -> {
                val skew = u * .3f
                path.reset()
                path.moveTo(l + skew, t); path.lineTo(r, t); path.lineTo(r - skew, b); path.lineTo(l, b); path.close()
                fill.color = color(p, .12f)
                canvas.drawPath(path, fill)
                canvas.save()
                canvas.translate(u * .07f, u * .07f)
                line(s, .7f, u * .025f)
                canvas.drawPath(path, stroke)
                canvas.restore()
                line(p, 1f, u * .035f)
                canvas.drawPath(path, stroke)
                fill.color = color(acc)
                canvas.drawRect(l + skew, t - u * .08f, l + skew + u * .5f, t, fill)
            }
            // Minimal: yalnızca ince alt çizgi.
            HudTheme.MINIMAL -> {
                line(p, .6f, u * .015f, withGlow = false)
                canvas.drawLine(l, b, r, b, stroke)
            }
            // Spor telemetri: koyu zemin, sol ve üst kenarda köşesi kesik ince çizgi, sağ altta mavi vurgu.
            HudTheme.SPORT -> {
                rect.set(l, t, r, b)
                fill.color = color(0xFF000000.toInt(), .28f)
                canvas.drawRect(rect, fill)
                val c = u * .3f
                path.reset()
                path.moveTo(l, b); path.lineTo(l, t + c); path.lineTo(l + c, t); path.lineTo(r - u * .2f, t)
                line(p, .8f, u * .025f, withGlow = false)
                canvas.drawPath(path, stroke)
                line(s, 1f, u * .06f, withGlow = false)
                canvas.drawLine(r - u * .9f, b, r, b, stroke)
            }
            // Jet: kutu yok; altı çizili veri satırı, uçlarda kısa dikmeler.
            HudTheme.JET -> {
                line(p, .85f, u * .03f)
                canvas.drawLine(l, b, r, b, stroke)
                canvas.drawLine(l, b, l, b - u * .22f, stroke)
                canvas.drawLine(r, b, r, b - u * .22f, stroke)
            }
            // Askeri: koyu zemin ve hedef köşeleri.
            HudTheme.TACTICAL -> {
                rect.set(l, t, r, b)
                fill.color = color(0xFF000000.toInt(), .3f)
                canvas.drawRect(rect, fill)
                line(p, .95f, u * .03f)
                val k = u * .3f
                for ((cx, cy, dx, dy) in listOf(floatArrayOf(l, t, 1f, 1f), floatArrayOf(r, t, -1f, 1f),
                    floatArrayOf(l, b, 1f, -1f), floatArrayOf(r, b, -1f, -1f))) {
                    canvas.drawLine(cx, cy, cx + k * dx, cy, stroke)
                    canvas.drawLine(cx, cy, cx, cy + k * dy, stroke)
                }
            }
        }
        stroke.clearShadowLayer()
    }

    private operator fun FloatArray.component4() = this[3]

    // ---------------------------------------------------------------- halka ve EKG görünümleri

    /** Saatten gelen nabız ve maksimumu. Yalnız canlıda: sonradan basılan videoda o sürüşün nabzı yok. */
    private fun heart(data: HudData): Pair<Int, Int> =
        if (data.timeMs == null) com.kiriko.hudpro.watch.WatchLink.heartRate() to com.kiriko.hudpro.watch.WatchLink.heartMax()
        else 0 to 0

    private class RingSpec(
        val value: Float?, val min: Float, val max: Float, val text: String, val unit: String,
        val label: String, val warn: Boolean, val peak: Float? = null, val note: String? = null
    )

    private fun ringSpec(type: WidgetType, d: HudData): RingSpec? {
        fun pct(v: Float?) = v?.roundToInt()?.toString() ?: "--"
        return when (type) {
            WidgetType.HEART -> heart(d).let { (bpm, max) ->
                RingSpec(bpm.takeIf { it > 0 }?.toFloat(), 40f, 200f, if (bpm > 0) "$bpm" else "--", "bpm", "NABIZ",
                    bpm >= 170, max.takeIf { it > 0 }?.toFloat())
            }
            WidgetType.COOLANT -> RingSpec(d.coolantC, 40f, 120f, pct(d.coolantC), "°C", "SU", (d.coolantC ?: 0f) >= 105f)
            WidgetType.THROTTLE -> RingSpec(d.throttle, 0f, 100f, pct(d.throttle), "%", "GAZ", false)
            WidgetType.ENGINE_LOAD -> RingSpec(d.engineLoad, 0f, 100f, pct(d.engineLoad), "%", "YÜK", (d.engineLoad ?: 0f) > 90f)
            WidgetType.FUEL -> RingSpec(d.fuelPct, 0f, 100f, pct(d.fuelPct), "%", "YAKIT", (d.fuelPct ?: 100f) < 12f)
            WidgetType.VOLTAGE -> RingSpec(d.voltage, 10f, 16f, d.voltage?.let { "%.1f".format(it) } ?: "--", "V", "AKÜ",
                d.voltage?.let { it < 12f || it > 14.9f } ?: false)
            WidgetType.INTAKE -> RingSpec(d.intakeC, -10f, 70f, pct(d.intakeC), "°C", "EMME", false)
            WidgetType.SPEED -> RingSpec(d.displaySpeed, 0f, 240f, pct(d.displaySpeed), "km/h", "HIZ", d.overLimit,
                d.maxSpeed.takeIf { it > 0f })
            WidgetType.ALTITUDE -> RingSpec(d.altitude, 0f, 2000f, pct(d.altitude), "m", "İRTİFA", false,
                note = d.altitudeSource.ifEmpty { null })
            WidgetType.CLOCK -> Calendar.getInstance().let { c ->
                c.timeInMillis = d.timeMs ?: System.currentTimeMillis()
                RingSpec(c.get(Calendar.SECOND).toFloat(), 0f, 59f,
                    "%02d:%02d".format(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE)), dateFormat.format(c.time), "SAAT", false)
            }
            WidgetType.BATTERY -> RingSpec(d.battery?.toFloat(), 0f, 100f, d.battery?.toString() ?: "--", "%", "PİL",
                (d.battery ?: 100) <= 15, note = if (d.charging) "şarj oluyor" else null)
            WidgetType.TILT -> RingSpec(if (d.hasOrientation) abs(d.roll) else null, 0f, 60f,
                if (d.hasOrientation) "%+d°".format(d.roll.roundToInt()) else "--", "yatış", "EĞİM / YATIŞ", abs(d.roll) > 45f,
                note = if (d.hasOrientation) "eğim %+d°".format(d.pitch.roundToInt()) else null)
            WidgetType.PRESSURE -> RingSpec(d.pressureHpa, 950f, 1050f, d.pressureHpa?.let { "%.0f".format(it) } ?: "--",
                if (d.pressureHpa != null) "hPa" else "sensör yok", "BASINÇ", false)
            WidgetType.MAX -> RingSpec(d.maxSpeed, 0f, 240f, d.maxSpeed.roundToInt().toString(), "km/h", "MAKSİMUM", false,
                note = "%.1fG  sol %d°  sağ %d°".format(d.maxG, d.maxLeanLeft.roundToInt(), d.maxLeanRight.roundToInt()))
            WidgetType.GFORCE -> sqrt(d.gLateral * d.gLateral + d.gLongitudinal * d.gLongitudinal).let { g ->
                RingSpec(g, 0f, 1.5f, "%.2f".format(g), "G", "G-KUVVETİ", g > 1.1f, note = "maks %.2f".format(d.maxG))
            }
            WidgetType.COMPASS -> d.heading?.let { Math.floorMod(it.roundToInt(), 360) }.let { hd ->
                val dirs = listOf("K", "KD", "D", "GD", "G", "GB", "B", "KB")
                RingSpec(hd?.toFloat(), 0f, 360f, hd?.let { "%03d°".format(it) } ?: "--",
                    hd?.let { dirs[((it + 22) / 45) % 8] } ?: "", "YÖN", false)
            }
            WidgetType.CPU -> d.sys.let { i ->
                RingSpec(i?.cpuLoad?.times(100f), 0f, 100f, pct(i?.cpuLoad?.times(100f)), "%", "CPU", (i?.cpuLoad ?: 0f) > .9f,
                    note = i?.let { listOfNotNull("${it.cpuMhz} MHz", it.cpuTemp?.let { t -> "${t.roundToInt()}°C" }).joinToString("  ") })
            }
            WidgetType.GPU -> d.sys.let { i ->
                RingSpec(i?.gpuLoad?.times(100f), 0f, 100f, pct(i?.gpuLoad?.times(100f)), "%", "GPU", (i?.gpuLoad ?: 0f) > .9f,
                    note = i?.let { listOfNotNull(it.gpuMhz?.let { m -> "$m MHz" }, it.gpuTemp?.let { t -> "${t.roundToInt()}°C" }).joinToString("  ") }
                        ?.ifEmpty { null })
            }
            WidgetType.RAM -> d.sys.let { i ->
                RingSpec(i?.ramFraction?.times(100f), 0f, 100f, pct(i?.ramFraction?.times(100f)), "%", "RAM", (i?.ramFraction ?: 0f) > .9f,
                    note = i?.let { "${SystemStats.bytes(it.ramUsed)} / ${SystemStats.bytes(it.ramTotal)}" })
            }
            WidgetType.STORAGE -> d.sys.let { i ->
                RingSpec(i?.storageFraction?.times(100f), 0f, 100f, pct(i?.storageFraction?.times(100f)), "%", "DEPO",
                    (i?.storageFraction ?: 0f) > .9f, note = i?.let { "${SystemStats.bytes(it.storageUsed)} / ${SystemStats.bytes(it.storageTotal)}" })
            }
            WidgetType.NETWORK -> d.sys.let { i ->
                // Ölçek logaritmik: 1 kB/s'den 100 MB/s'ye.
                RingSpec(i?.let { log10(it.netDown.coerceAtLeast(1L).toFloat()) }, 3f, 8f, i?.let { SystemStats.rate(it.netDown) } ?: "--",
                    "indirme", "AĞ", false, note = i?.let { "↑ ${SystemStats.rate(it.netUp)}" })
            }
            WidgetType.PHONE_TEMP -> d.sys.let { i ->
                RingSpec(i?.cpuTemp, 20f, 100f, i?.cpuTemp?.roundToInt()?.toString() ?: "--", "°C", "TELEFON ISI",
                    (i?.cpuTemp ?: 0f) > 80f || (i?.batteryTemp ?: 0f) > 42f,
                    note = i?.batteryTemp?.let { "pil %.0f°".format(it) })
            }
            WidgetType.SPEED_LIMIT -> RingSpec(d.displaySpeed, 0f, d.speedLimit.takeIf { it > 0 }?.toFloat() ?: 120f,
                d.speedLimit.takeIf { it > 0 }?.toString() ?: "--", "km/h", "LİMİT", d.overLimit,
                note = d.displaySpeed?.let { "hız ${it.roundToInt()}" })
            WidgetType.RPM -> d.rpm.let { rpm ->
                RingSpec(rpm, 0f, d.rpmMax.toFloat(), rpm?.roundToInt()?.toString() ?: "--", "dev/dk", "DEVİR",
                    rpm != null && rpm > d.rpmMax * .85f)
            }
            else -> null
        }
    }

    /** Altı açık 270° halka: dolan yay, ortada değer, turuncu nokta (varsa) en yüksek değer. */
    private fun ring(canvas: Canvas, w: Float, h: Float, type: WidgetType, data: HudData): Boolean {
        val r = ringSpec(type, data) ?: return false
        val red = 0xFFFF2D2D.toInt()
        val radius = min(w, h) * .36f
        val cy = -h * .06f
        val start = 135f
        val sweep = 270f
        val span = r.max - r.min
        val cap = stroke.strokeCap
        stroke.strokeCap = Paint.Cap.ROUND
        line(p, .22f, radius * .14f, withGlow = false)
        arc(canvas, 0f, cy, radius, start, sweep)
        val frac = r.value?.let { ((it - r.min) / span).coerceIn(0f, 1f) }
        if (frac != null && frac > 0f) {
            line(if (r.warn) red else p, 1f, radius * .14f)
            arc(canvas, 0f, cy, radius, start, sweep * frac)
        }
        stroke.clearShadowLayer()
        stroke.strokeCap = cap
        r.peak?.let { peak ->
            val a = Math.toRadians((start + sweep * ((peak - r.min) / span).coerceIn(0f, 1f)).toDouble())
            fill.color = color(s, 1f)
            canvas.drawCircle((cos(a) * radius).toFloat(), cy + (sin(a) * radius).toFloat(), radius * .1f, fill)
        }
        textStyle(if (r.warn) red else acc, radius * .62f)
        fitText(r.text, radius * 1.3f)
        canvas.drawText(r.text, 0f, cy + radius * .2f, text)
        textStyle(p, radius * .24f, .9f)
        canvas.drawText(r.unit, 0f, cy + radius * .56f, text)
        textStyle(s, radius * .26f)
        canvas.drawText(r.label, 0f, h * .47f, text)
        return true
    }

    /**
     * Kamera vizörü tarzı: kenara doğru bükülen parçalı yay; parçalar alttan değere kadar yanar, uçlara doğru
     * kısalır, içte ve dışta ince yaylar. Ekranın sağındaysa aynalanır (yay dışa, yazılar içe bakar).
     */
    private fun viewfinder(canvas: Canvas, w: Float, h: Float, type: WidgetType, data: HudData, mirror: Boolean,
                           rotation: Float = 0f): Boolean {
        val r = ringSpec(type, data) ?: return false
        val red = 0xFFFF2D2D.toInt()
        val radius = h * .62f
        val edge = -w / 2 + w * .12f
        val cx = edge + radius
        val bottom = 38.0
        val top = 38.0
        val n = 28
        val frac = r.value?.let { ((it - r.min) / (r.max - r.min)).coerceIn(0f, 1f) } ?: 0f
        val lit = (frac * n).roundToInt()
        // Dolum ekranda hep alttan yukarı (yay yataysa soldan sağa) gitsin: aynalama ve döndürmeden sonra
        // yayın i = 0 ucunun ekranda nereye düştüğüne bakılır, gerekirse dolum öbür uçtan başlar.
        val reverse = run {
            val t = Math.toRadians(rotation.toDouble())
            val mx = if (mirror) -1.0 else 1.0
            fun end(deg: Double): Pair<Double, Double> {
                val x = mx * cos(Math.toRadians(deg)); val y = sin(Math.toRadians(deg))
                return (x * cos(t) - y * sin(t)) to (x * sin(t) + y * cos(t))
            }
            val a = end(180.0 - bottom)
            val b = end(180.0 + top)
            if (abs(a.second - b.second) > .35) a.second < b.second else a.first > b.first
        }
        val seg = h * .075f
        canvas.save()
        if (mirror) canvas.scale(-1f, 1f)
        for (i in 0 until n) {
            // Android açıları saat yönünde (y aşağı): 180-bottom alt uç, 180+top üst uç; i = 0 alttan başlar.
            val ang = Math.toRadians(180.0 - bottom + (top + bottom) * i / (n - 1))
            val k = 1f - abs(i - (n - 1) / 2f) / ((n - 1) / 2f)
            val len = seg * (.55f + .45f * k)
            val on = (if (reverse) n - 1 - i else i) < lit
            val hot = r.warn && on && i >= lit - 4
            line(if (hot) red else p, if (on) 1f else .18f, h * .022f, withGlow = on)
            val x0 = cx + cos(ang).toFloat() * radius
            val y0 = sin(ang).toFloat() * radius
            canvas.drawLine(x0, y0, x0 + cos(ang).toFloat() * len * -1f, y0 + sin(ang).toFloat() * len * -1f, stroke)
        }
        stroke.clearShadowLayer()
        line(s, .6f, h * .008f, withGlow = false)
        rect.set(cx - radius * 1.06f, -radius * 1.06f, cx + radius * 1.06f, radius * 1.06f)
        canvas.drawArc(rect, (180 - bottom - 4).toFloat(), (top + bottom + 8).toFloat(), false, stroke)
        line(p, .35f, h * .006f, withGlow = false)
        rect.set(cx - radius * .8f, -radius * .8f, cx + radius * .8f, radius * .8f)
        canvas.drawArc(rect, (180 - bottom + 6).toFloat(), (top + bottom - 12).toFloat(), false, stroke)
        canvas.restore()
        // Yazılar aynalanmaz ve gösterge döndürülse de ekranda düz kalır: yazı bloğu kendi ortası
        // etrafında ters döndürülür, hizası da yayın ekranda hangi yanda kaldığına göre seçilir.
        val d = if (mirror) -1f else 1f
        val blockW = w * .55f
        val rad = Math.toRadians(rotation.toDouble())
        // Yay üstte ya da altta kalınca blok yayın içine girmesin diye yüksekliği kadar içeri kayar.
        val pc = d * (edge + seg * 1.9f) + d * (blockW / 2 + abs(sin(rad)).toFloat() * maxOf(0f, h * .27f - blockW / 2))
        val sx = d * cos(rad).toFloat()
        val align = when {
            sx > .5f -> Paint.Align.LEFT
            sx < -.5f -> Paint.Align.RIGHT
            else -> Paint.Align.CENTER
        }
        val tx = when (align) {
            Paint.Align.LEFT -> pc - blockW / 2
            Paint.Align.RIGHT -> pc + blockW / 2
            else -> pc
        }
        canvas.save()
        canvas.rotate(-rotation, pc, h * .025f)
        textStyle(s, h * .06f, .9f, align)
        canvas.drawText(r.label, tx, -h * .1f, text)
        textStyle(if (r.warn) red else acc, h * .13f, align = align)
        fitText(r.text, w * .8f)
        canvas.drawText(r.text, tx, h * .04f, text)
        textStyle(p, h * .055f, .9f, align)
        canvas.drawText(r.unit, tx, h * .12f, text)
        (r.note ?: r.peak?.let { "maks ${it.roundToInt()}" })?.let {
            textStyle(s, h * .045f, .8f, align)
            fitText(it, w * .7f)
            canvas.drawText(it, tx, h * .2f, text)
        }
        canvas.restore()
        return true
    }

    /** Radar zemini: halkalar, artı, 3 saniyede bir dönen tarama çizgisi ve sönen izi. */
    private fun radarGrid(canvas: Canvas, r: Float, data: HudData) {
        line(p, .25f, r * .012f, withGlow = false)
        canvas.drawCircle(0f, 0f, r * .36f, stroke)
        canvas.drawCircle(0f, 0f, r * .7f, stroke)
        canvas.drawLine(-r, 0f, r, 0f, stroke)
        canvas.drawLine(0f, -r, 0f, r, stroke)
        val sweep = (System.currentTimeMillis() % 3000L) / 3000f * 360f - 90f
        for (i in 0 until 12) {
            val a = Math.toRadians((sweep - i * 3f).toDouble())
            line(p, .7f * (1f - i / 12f), r * .02f, withGlow = i == 0)
            canvas.drawLine(0f, 0f, (cos(a) * r).toFloat(), (sin(a) * r).toFloat(), stroke)
        }
        stroke.clearShadowLayer()
    }

    /** Dikey kayan şerit (jet HUD'u): hız veya irtifa; işaret kutusu ekranın ortasına bakar. */
    private fun tape(canvas: Canvas, w: Float, h: Float, type: WidgetType, data: HudData, mirror: Boolean): Boolean {
        val value: Float?
        val step: Int
        val every: Int
        val span: Float
        val unit: String
        val label: String
        var warn = false
        when (type) {
            WidgetType.SPEED -> { value = data.displaySpeed; step = 5; every = 20; span = 60f; unit = "km/h"; label = "HIZ"; warn = data.overLimit }
            WidgetType.ALTITUDE -> { value = data.altitude; step = 10; every = 50; span = 150f; unit = "m"; label = "İRT" }
            else -> return false
        }
        val red = 0xFFFF2D2D.toInt()
        val l = -w / 2
        val r = w / 2
        val top = -h / 2 + h * .09f
        val bottom = h / 2 - h * .09f
        val inner = if (mirror) l else r
        val dir = if (mirror) 1f else -1f
        val pxPer = (bottom - top) / span
        val v = value ?: 0f
        canvas.save()
        canvas.clipRect(l, top, r, bottom)
        line(p, .8f, h * .008f, withGlow = false)
        canvas.drawLine(inner, top, inner, bottom, stroke)
        var d = (kotlin.math.floor((v - span / 2) / step) * step).toInt()
        while (d <= v + span / 2) {
            if (!(type == WidgetType.SPEED && d < 0)) {
                val y = (v - d) * pxPer
                val major = d % every == 0
                line(p, if (major) .9f else .55f, h * .007f, withGlow = false)
                canvas.drawLine(inner, y, inner + dir * w * if (major) .2f else .11f, y, stroke)
                if (major && abs(y) > h * .075f) {
                    textStyle(p, h * .045f, .85f, if (mirror) Paint.Align.LEFT else Paint.Align.RIGHT)
                    canvas.drawText("$d", inner + dir * w * .27f, y + h * .016f, text)
                }
            }
            d += step
        }
        canvas.restore()
        // Değer kutusu: içe bakan sivri uçlu.
        val bh = h * .05f
        val near = inner + dir * w * .06f
        val far = inner + dir * w * .9f
        path.reset()
        path.moveTo(inner, 0f); path.lineTo(near, -bh); path.lineTo(far, -bh); path.lineTo(far, bh); path.lineTo(near, bh); path.close()
        fill.color = 0xFF000000.toInt()
        canvas.drawPath(path, fill)
        line(if (warn) red else p, 1f, h * .009f)
        canvas.drawPath(path, stroke)
        stroke.clearShadowLayer()
        textStyle(if (warn) red else acc, h * .062f)
        val shown = value?.roundToInt()?.toString() ?: "--"
        fitText(shown, w * .8f)
        canvas.drawText(shown, (near + far) / 2, h * .022f, text)
        textStyle(s, h * .045f, .9f)
        canvas.drawText(label, 0f, -h / 2 + h * .055f, text)
        textStyle(p, h * .04f, .85f)
        canvas.drawText(unit, 0f, h / 2 - h * .02f, text)
        return true
    }

    /**
     * Araç simgesi ve yanında durum satırları (jet HUD'undaki uçak gibi). Motosiklet önden görünür ve
     * yatışla birlikte yatar; araba ve uçak üstten görünür.
     */
    private fun vehicle(canvas: Canvas, w: Float, h: Float, data: HudData, look: WidgetLook) {
        val l = -w / 2
        val side = h * .8f
        val k = side / 2
        val sx = l + k + w * .02f
        fun mv(x: Float, y: Float) = path.moveTo(x * k, y * k)
        fun ln(x: Float, y: Float) = path.lineTo(x * k, y * k)
        canvas.save()
        canvas.translate(sx, 0f)
        path.reset()
        when (look) {
            WidgetLook.PLANE -> {
                val right = listOf(.07f to -.88f, .1f to -.6f, .1f to -.25f, .95f to .18f, .95f to .3f, .1f to .14f,
                    .08f to .6f, .38f to .8f, .38f to .9f, .05f to .84f)
                mv(0f, -1f)
                right.forEach { (x, y) -> ln(x, y) }
                ln(0f, .92f)
                right.reversed().forEach { (x, y) -> ln(-x, y) }
                path.close()
                rect.set(-.05f * k, -.76f * k, .05f * k, -.5f * k)
                path.addOval(rect, Path.Direction.CW)
            }
            WidgetLook.CAR -> {
                rect.set(-.42f * k, -.95f * k, .42f * k, .95f * k)
                path.addRoundRect(rect, .25f * k, .25f * k, Path.Direction.CW)
                mv(-.33f, -.42f); ln(.33f, -.42f); ln(.27f, -.2f); ln(-.27f, -.2f); path.close()
                mv(-.27f, .45f); ln(.27f, .45f); ln(.31f, .62f); ln(-.31f, .62f); path.close()
                for (sxs in listOf(-1f, 1f)) {
                    mv(.42f * sxs, -.32f); ln(.54f * sxs, -.38f)
                    for (wy in listOf(-.75f, .45f)) {
                        rect.set(minOf(.42f * sxs, .5f * sxs) * k, wy * k, maxOf(.42f * sxs, .5f * sxs) * k, (wy + .3f) * k)
                        path.addRect(rect, Path.Direction.CW)
                    }
                }
            }
            else -> {
                // Motosiklet önden: lastik, maşa, far, ön cam, gidon ve aynalar, sürücü.
                canvas.rotate(data.roll.coerceIn(-60f, 60f), 0f, k)
                rect.set(-.1f * k, .35f * k, .1f * k, 1f * k)
                path.addRoundRect(rect, .1f * k, .1f * k, Path.Direction.CW)
                mv(-.12f, .36f); ln(-.09f, .1f)
                mv(.12f, .36f); ln(.09f, .1f)
                path.addCircle(0f, -.02f * k, .13f * k, Path.Direction.CW)
                mv(-.3f, -.15f); ln(-.2f, -.48f); ln(.2f, -.48f); ln(.3f, -.15f)
                mv(-.62f, -.2f); ln(.62f, -.2f)
                for (sxs in listOf(-1f, 1f)) {
                    mv(.5f * sxs, -.2f); ln(.62f * sxs, -.42f)
                    path.addCircle(.66f * sxs * k, -.48f * k, .08f * k, Path.Direction.CW)
                }
                path.addCircle(0f, -.8f * k, .17f * k, Path.Direction.CW)
                mv(-.48f, -.24f); ln(-.38f, -.5f); path.quadTo(0f, -.68f * k, .38f * k, -.5f * k); ln(.48f, -.24f)
            }
        }
        line(p, 1f, h * .014f)
        canvas.drawPath(path, stroke)
        stroke.clearShadowLayer()
        canvas.restore()
        // Durum satırları.
        val g = sqrt(data.gLateral * data.gLateral + data.gLongitudinal * data.gLongitudinal)
        val speed = data.displaySpeed?.roundToInt()?.let { "$it km/h" } ?: "--"
        val obd = data.rpm != null
        val rows = when (look) {
            WidgetLook.PLANE -> listOf(
                "İRT" to (data.altitude?.let { "${it.roundToInt()} m" } ?: "--"),
                "YÖN" to (data.heading?.let { "%03d°".format(Math.floorMod(it.roundToInt(), 360)) } ?: "--"),
                "G" to "%.2f".format(g),
                "SİS" to if ((data.battery ?: 100) > 15) "NORM" else "PİL AZ")
            WidgetLook.CAR -> listOf(
                "HIZ" to speed,
                "YAKIT" to (data.fuelPct?.let { "%${it.roundToInt()}" } ?: "--"),
                "AKÜ" to (data.voltage?.let { "%.1f V".format(it) } ?: "--"),
                "OBD" to if (obd) "OK" else "YOK")
            else -> listOf(
                "HIZ" to speed,
                "YATIŞ" to "%+d°".format(data.roll.roundToInt()),
                "G" to "%.2f".format(g),
                "GPS" to if (data.latitude != null) "OK" else "YOK")
        }
        val tx = l + side + w * .08f
        val rowH = h / (rows.size + .6f)
        rows.forEachIndexed { i, (name, value) ->
            val y = -h / 2 + rowH * (i + 1f)
            // Etiket ve değer aynı boyda; satır sığmazsa ikisi birlikte küçülür.
            val label = "$name: "
            textStyle(p, rowH * .5f, .9f, Paint.Align.LEFT)
            val size = text.textSize * minOf(1f, (w / 2 - tx) / text.measureText(label + value).coerceAtLeast(1f))
            text.textSize = size
            canvas.drawText(label, tx, y, text)
            val lw = text.measureText(label)
            textStyle(s, size, align = Paint.Align.LEFT)
            canvas.drawText(value, tx + lw, y, text)
        }
    }

    /** EKG şekli, bir kalp atışının evresine (0..1) göre: P dalgası, QRS sivrisi, T dalgası. */
    private fun ecgWave(ph: Float): Float = when {
        ph < .10f -> 0f
        ph < .18f -> .15f * sin((ph - .10f) / .08f * Math.PI).toFloat()
        ph < .24f -> 0f
        ph < .27f -> -.2f * (ph - .24f) / .03f
        ph < .31f -> -.2f + 1.2f * (ph - .27f) / .04f
        ph < .35f -> 1f - 1.35f * (ph - .31f) / .04f
        ph < .38f -> -.35f + .35f * (ph - .35f) / .03f
        ph < .48f -> 0f
        ph < .64f -> .28f * sin((ph - .48f) / .16f * Math.PI).toFloat()
        else -> 0f
    }

    /** Nabza özel: atış hızında akan EKG çizgisi, atışta büyüyen kalp, değer ve maksimum. */
    private fun ecg(canvas: Canvas, w: Float, h: Float, data: HudData) {
        val (bpm, max) = heart(data)
        val red = 0xFFFF2D2D.toInt()
        val l = -w / 2
        val r = w / 2
        val t = -h / 2
        val now = System.currentTimeMillis()
        val head = h * .3f
        val period = if (bpm > 0) 60_000f / bpm else 0f
        val beat = if (bpm > 0) (now % period.toLong().coerceAtLeast(1)) / period else .5f
        val baseY = t + h * .36f
        textStyle(red, head * if (beat < .15f) 1.25f else 1f, align = Paint.Align.LEFT)
        canvas.drawText("♥", l + w * .02f, baseY, text)
        val value = if (bpm > 0) "$bpm" else "--"
        val vx = l + w * .14f
        textStyle(acc, head * 1.05f, align = Paint.Align.LEFT)
        canvas.drawText(value, vx, baseY, text)
        val vw = text.measureText(value)
        textStyle(p, head * .45f, .9f, align = Paint.Align.LEFT)
        canvas.drawText("bpm", vx + vw + w * .02f, baseY, text)
        if (max > 0) {
            textStyle(s, head * .45f, .9f, align = Paint.Align.RIGHT)
            canvas.drawText("maks $max", r - w * .02f, baseY, text)
        }
        // Son 3 saniye; en yenisi sağda.
        val base = t + h * .76f
        val amp = h * .27f
        val n = 360
        val nowS = now / 1000.0
        var endY = base
        path.reset()
        for (i in 0..n) {
            val x = l + w * i / n
            val y = if (bpm > 0) {
                val ts = nowS - 3.0 * (1.0 - i.toDouble() / n)
                base - amp * ecgWave(((ts * bpm / 60.0) % 1.0).toFloat())
            } else base
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            endY = y
        }
        line(p, if (bpm > 0) 1f else .35f, h * .035f)
        canvas.drawPath(path, stroke)
        stroke.clearShadowLayer()
        fill.color = color(s, 1f)
        canvas.drawCircle(r, endY, h * .04f, fill)
    }

    private fun readout(canvas: Canvas, w: Float, h: Float, label: String, value: String, caption: String) {
        val l = -w / 2
        panelFrame(canvas, w, h)

        val labelWidth = w * .26f
        textStyle(s, h * .26f, align = Paint.Align.LEFT)
        fitText(label, labelWidth - h * .2f)
        canvas.drawText(label, l + h * .18f, h * .09f, text)
        if (theme != HudTheme.MINIMAL && theme != HudTheme.GLASS) {
            line(s, .6f, h * .02f, withGlow = false)
            canvas.drawLine(l + labelWidth, -h * .28f, l + labelWidth, h * .28f, stroke)
        }

        val valueCenter = l + labelWidth + (w - labelWidth) / 2
        textStyle(acc.takeIf { theme == HudTheme.CYBERPUNK } ?: p, h * .46f)
        fitText(value, w - labelWidth - h * .3f)
        canvas.drawText(value, valueCenter, h * .1f, text)
        textStyle(s, h * .17f, .85f)
        fitText(caption, w - labelWidth - h * .3f)
        canvas.drawText(caption, valueCenter, h * .37f, text)
    }

    private fun speed(canvas: Canvas, w: Float, h: Float, data: HudData) {
        val value = data.displaySpeed
        val caption = when {
            data.speedSource == "OBD" -> "ARAÇ (OBD)"
            !data.locationPermission -> "KONUM İZNİ YOK"
            value == null -> "GPS ARANIYOR"
            else -> data.gpsAccuracy?.let { "GPS ±${it.roundToInt()} m" } ?: "GPS"
        }
        gauge(canvas, w, h, value, 240f, value?.roundToInt()?.toString() ?: "--", "km/h", caption,
            warn = data.overLimit, redFrom = null, mark = data.speedLimit.takeIf { it > 0 }?.toFloat())
    }

    /** Devir saati: üst %15'i kırmızı bölge; %90'ı geçince vites uyarısı olarak yanıp söner. */
    private fun rpm(canvas: Canvas, w: Float, h: Float, data: HudData) {
        val max = data.rpmMax.toFloat().coerceAtLeast(1000f)
        val value = data.rpm
        val shift = value != null && value > max * .9f
        gauge(canvas, w, h, value, max, value?.let { "%,d".format(it.roundToInt()) } ?: "--", "rpm",
            if (data.obdConnected) (if (shift) "VİTES!" else "×1000 = ${max.roundToInt() / 1000}") else "OBD BAĞLI DEĞİL",
            warn = shift, redFrom = max * .85f, mark = null)
    }

    /**
     * Ortak yay gösterge: hız ve devir için. warn=true iken değer kırmızı yanıp söner; redFrom'dan sonrası kırmızı
     * bölge; mark verilirse (ör. hız limiti) yay üstünde kırmızı çizgi.
     */
    private fun gauge(
        canvas: Canvas, w: Float, h: Float, value: Float?, max: Float, label: String, unitLabel: String,
        caption: String, warn: Boolean, redFrom: Float?, mark: Float?
    ) {
        val radius = min(w * .46f, h * .58f)
        val cy = h * .5f - radius * .78f
        val start = 150f
        val sweep = 240f
        val red = 0xFFFF2D2D.toInt()
        line(s, .28f, radius * .07f, withGlow = false)
        arc(canvas, 0f, cy, radius, start, sweep)
        if (redFrom != null) {
            line(red, .55f, radius * .07f, withGlow = false)
            val from = (redFrom / max).coerceIn(0f, 1f)
            arc(canvas, 0f, cy, radius, start + sweep * from, sweep * (1f - from))
        }
        val blinkOn = System.currentTimeMillis() % 800 < 500
        val valueColor = if (warn) red else p
        if (value != null) {
            val arcColor = if (warn) red else if (theme == HudTheme.SPORT) s else p
            line(arcColor, if (warn && !blinkOn) .5f else 1f, radius * .07f)
            arc(canvas, 0f, cy, radius, start, sweep * (value / max).coerceIn(0f, 1f))
        }
        if (mark != null) {
            val a = Math.toRadians((start + sweep * (mark / max).coerceIn(0f, 1f)).toDouble())
            line(red, .9f, radius * .035f, withGlow = false)
            canvas.drawLine((cos(a) * radius * .72f).toFloat(), cy + (sin(a) * radius * .72f).toFloat(),
                (cos(a) * radius * 1.06f).toFloat(), cy + (sin(a) * radius * 1.06f).toFloat(), stroke)
        }
        line(p, .8f, radius * .02f, withGlow = false)
        for (i in 0..12) {
            val angle = Math.toRadians((start + sweep * i / 12f).toDouble())
            val inner = radius * if (i % 2 == 0) .78f else .84f
            val outer = radius * .9f
            canvas.drawLine(
                (cos(angle) * inner).toFloat(), cy + (sin(angle) * inner).toFloat(),
                (cos(angle) * outer).toFloat(), cy + (sin(angle) * outer).toFloat(), stroke
            )
        }
        stroke.clearShadowLayer()
        textStyle(valueColor, radius * .62f, if (warn && !blinkOn) .55f else 1f)
        fitText(label, radius * 1.3f)
        canvas.drawText(label, 0f, cy + radius * .22f, text)
        textStyle(s, radius * .2f, .9f)
        canvas.drawText(unitLabel, 0f, cy + radius * .5f, text)
        textStyle(if (warn) red else s, radius * .15f, .75f)
        fitText(caption, radius * 1.4f)
        canvas.drawText(caption, 0f, cy + radius * .78f, text)
    }

    /** Değer + alt kısımda dolum çubuğu (gaz, yük, yakıt). low/high verilirse sınır dışı kırmızı. */
    private fun barReadout(canvas: Canvas, w: Float, h: Float, label: String, value: Float?, unit: String,
                           caption: String, warn: Boolean) {
        readout(canvas, w, h, label, value?.let { "${it.roundToInt()}$unit" } ?: "--", caption)
        if (value == null) return
        val l = -w / 2 + w * .29f
        val r = w / 2 - h * .25f
        val y = h * .42f
        line(s, .3f, h * .05f, withGlow = false)
        canvas.drawLine(l, y, r, y, stroke)
        line(if (warn) 0xFFFF2D2D.toInt() else p, 1f, h * .05f)
        canvas.drawLine(l, y, l + (r - l) * (value / 100f).coerceIn(0f, 1f), y, stroke)
        stroke.clearShadowLayer()
    }

    // ---------------------------------------------------------------- telefon performansı

    private val red = 0xFFFF2D2D.toInt()
    private fun pct(v: Float) = "${(v * 100).roundToInt()}%"

    /** Görev yöneticisi tarzı çizgi grafik: ızgara, dolgu ve çizgi. Değerler 0..1, en yenisi sağda. */
    private fun sparkline(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, hist: FloatArray?, second: FloatArray?,
                          u: Float, warn: Boolean = false) {
        val gw = r - l
        val gh = b - t
        if (gw <= 0 || gh <= 0) return
        // Izgara (minimal temada yok).
        if (theme != HudTheme.MINIMAL) {
            line(s, if (theme == HudTheme.TACTICAL) .28f else .16f, u * .012f, withGlow = false)
            for (i in 1..3) canvas.drawLine(l, t + gh * i / 4, r, t + gh * i / 4, stroke)
            for (i in 1..5) canvas.drawLine(l + gw * i / 6, t, l + gw * i / 6, b, stroke)
        }
        line(s, .45f, u * .015f, withGlow = false)
        if (theme == HudTheme.MINIMAL) canvas.drawLine(l, b, r, b, stroke) else canvas.drawRect(l, t, r, b, stroke)
        fun plot(values: FloatArray, c: Int, filled: Boolean) {
            val n = values.size
            if (n < 2) return
            path.reset()
            for (i in 0 until n) {
                val x = l + gw * i / (n - 1)
                val y = b - gh * values[i].coerceIn(0f, 1f)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            if (filled) {
                path.lineTo(r, b); path.lineTo(l, b); path.close()
                fill.color = color(c, if (theme == HudTheme.GLASS) .22f else .16f)
                canvas.drawPath(path, fill)
                path.reset()
                for (i in 0 until n) {
                    val x = l + gw * i / (n - 1)
                    val y = b - gh * values[i].coerceIn(0f, 1f)
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
            }
            line(c, 1f, u * .03f)
            canvas.drawPath(path, stroke)
        }
        second?.let { plot(it, acc.takeIf { theme != HudTheme.MINIMAL } ?: s, false) }
        hist?.let { plot(it, if (warn) red else p, true) }
        stroke.clearShadowLayer()
    }

    /** Başlık + büyük değer + alt bilgi satırı, altında geçmiş grafiği (GPU, RAM, ağ). */
    private fun graphPanel(canvas: Canvas, w: Float, h: Float, label: String, value: String, caption: String,
                           hist: FloatArray?, second: FloatArray?, warn: Boolean = false, bottomReserve: Float = 0f) {
        val u = w * .2f
        panelFrame(canvas, w, h, u)
        val l = -w / 2 + u * (if (theme == HudTheme.CYBERPUNK) .55f else .22f)
        val r = w / 2 - u * .22f
        val t = -h / 2
        textStyle(s, u * .26f, align = Paint.Align.LEFT)
        canvas.drawText(label, l, t + u * .38f, text)
        textStyle(if (warn) red else acc.takeIf { theme == HudTheme.CYBERPUNK } ?: p, u * .36f, align = Paint.Align.RIGHT)
        fitText(value, w * .6f)
        canvas.drawText(value, r, t + u * .42f, text)
        textStyle(s, u * .17f, .85f, align = Paint.Align.RIGHT)
        fitText(caption, w * .8f)
        canvas.drawText(caption, r, t + u * .64f, text)
        sparkline(canvas, l, t + u * .78f, r, h / 2 - u * .2f - bottomReserve, hist, second, u, warn)
    }

    /** CPU: toplam yük, frekans, sıcaklık, geçmiş grafiği ve çekirdek başına yük çubukları. */
    private fun cpuPanel(canvas: Canvas, w: Float, h: Float, i: SysInfo?) {
        val u = w * .2f
        val hot = (i?.cpuTemp ?: 0f) > 80f
        val caption = if (i == null) "ölçülüyor" else listOfNotNull(
            "%.2f GHz".format(i.cpuMhz / 1000f),
            i.cpuTemp?.let { "${it.roundToInt()}°C" },
            if (!i.cpuMeasured) "tahmini" else null
        ).joinToString("  ")
        val coresH = u * .55f
        graphPanel(canvas, w, h, "CPU", i?.let { pct(it.cpuLoad) } ?: "--", caption, i?.cpuHist, null, hot, coresH)
        if (i == null) return
        val n = i.coreLoads.size
        val l = -w / 2 + u * (if (theme == HudTheme.CYBERPUNK) .55f else .22f)
        val r = w / 2 - u * .22f
        val top = h / 2 - coresH + u * .08f
        val bottom = h / 2 - u * .06f
        val gap = u * .06f
        val bw = (r - l - gap * (n - 1)) / n
        for (k in 0 until n) {
            val x = l + k * (bw + gap)
            line(s, .4f, u * .012f, withGlow = false)
            canvas.drawRect(x, top, x + bw, bottom, stroke)
            fill.color = color(if (i.coreLoads[k] > .9f) red else p, .85f)
            canvas.drawRect(x, bottom - (bottom - top) * i.coreLoads[k].coerceIn(0f, 1f), x + bw, bottom, fill)
        }
    }

    /** Görev yöneticisi "Performans" sekmesi gibi: CPU, GPU, RAM, depolama, ağ ve ısı satırları. */
    private fun perfPanel(canvas: Canvas, w: Float, h: Float, i: SysInfo?) {
        val u = w * .2f
        panelFrame(canvas, w, h, u)
        val l = -w / 2 + u * (if (theme == HudTheme.CYBERPUNK) .55f else .22f)
        val r = w / 2 - u * .22f
        val t = -h / 2
        textStyle(p, u * .26f, align = Paint.Align.LEFT)
        canvas.drawText("PERFORMANS", l, t + u * .4f, text)
        if (i != null) {
            textStyle(s, u * .17f, .8f, align = Paint.Align.RIGHT)
            val up = i.uptimeMs / 60000
            canvas.drawText("açık ${up / 60} sa ${up % 60} dk", r, t + u * .4f, text)
        }
        data class Row(val label: String, val value: String, val sub: String, val hist: FloatArray?, val second: FloatArray?,
                       val bar: Float?, val warn: Boolean)
        val rows = listOf(
            Row("CPU", i?.let { pct(it.cpuLoad) } ?: "--",
                i?.let { "%.2f GHz".format(it.cpuMhz / 1000f) + (it.cpuTemp?.let { c -> " ${c.roundToInt()}°" } ?: "") } ?: "",
                i?.cpuHist, null, null, (i?.cpuTemp ?: 0f) > 80f),
            Row("GPU", i?.gpuLoad?.let { pct(it) } ?: "--",
                i?.let { listOfNotNull(it.gpuMhz?.let { m -> "$m MHz" }, it.gpuTemp?.let { c -> "${c.roundToInt()}°" }).joinToString(" ") } ?: "",
                i?.gpuHist, null, null, false),
            Row("RAM", i?.let { pct(it.ramFraction) } ?: "--",
                i?.let { "${SystemStats.bytes(it.ramUsed)}/${SystemStats.bytes(it.ramTotal)}" } ?: "",
                i?.ramHist, null, null, (i?.ramFraction ?: 0f) > .92f),
            Row("DEPO", i?.let { pct(it.storageFraction) } ?: "--",
                i?.let { "${SystemStats.bytes(it.storageTotal - it.storageUsed)} boş" } ?: "",
                null, null, i?.storageFraction, (i?.storageFraction ?: 0f) > .9f),
            Row("AĞ", i?.let { SystemStats.rate(it.netDown) } ?: "--",
                i?.let { "↑ ${SystemStats.rate(it.netUp)}" } ?: "",
                i?.netDownHist, i?.netUpHist, null, false),
            Row("PİL", i?.batteryTemp?.let { "%.0f°C".format(it) } ?: "--",
                i?.batteryWatts?.let { if (it >= 0) "%.1f W".format(it) else "şarj %.1f W".format(-it) } ?: "",
                null, null, null, (i?.batteryTemp ?: 0f) > 42f)
        )
        val top = t + u * .62f
        val rowH = (h / 2 - u * .15f - top) / rows.size
        val textW = (r - l) * .42f
        for ((k, row) in rows.withIndex()) {
            val y0 = top + k * rowH
            val mid = y0 + rowH / 2
            textStyle(s, rowH * .3f, align = Paint.Align.LEFT)
            canvas.drawText(row.label, l, mid - rowH * .05f, text)
            textStyle(if (row.warn) red else p, rowH * .34f, align = Paint.Align.RIGHT)
            fitText(row.value, textW * .62f)
            canvas.drawText(row.value, l + textW, mid - rowH * .03f, text)
            textStyle(s, rowH * .2f, .8f, align = Paint.Align.LEFT)
            fitText(row.sub, textW)
            canvas.drawText(row.sub, l, mid + rowH * .3f, text)
            val gl = l + textW + u * .15f
            val gt = y0 + rowH * .14f
            val gb = y0 + rowH * .86f
            if (row.bar != null) {
                line(s, .45f, u * .015f, withGlow = false)
                canvas.drawRect(gl, gt, r, gb, stroke)
                fill.color = color(if (row.warn) red else p, .75f)
                canvas.drawRect(gl, gt, gl + (r - gl) * row.bar.coerceIn(0f, 1f), gb, fill)
            } else if (row.hist != null || row.second != null) {
                sparkline(canvas, gl, gt, r, gb, row.hist, row.second, u * .7f, row.warn)
            } else {
                line(s, .3f, u * .012f, withGlow = false)
                canvas.drawLine(gl, mid, r, mid, stroke)
            }
        }
        stroke.clearShadowLayer()
    }

    private fun obdCaption(data: HudData, normal: String) = if (data.obdConnected) normal else "OBD bağlı değil"

    private var projectedRoute: Any? = null
    private var projectedZoom = -1
    private var projectedX = DoubleArray(0)
    private var projectedY = DoubleArray(0)
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val routePath = Path()
    private val tileRect = RectF()

    /**
     * GoPro tarzı mini harita: gidiş yönü yukarıda, koyu harita zemini, rota çizgisi (gidilen kısım soluk),
     * ortada konum oku ve kenarda kuzey işareti. Hız arttıkça harita uzaklaşır.
     */
    private fun minimap(canvas: Canvas, w: Float, h: Float, data: HudData, radar: Boolean = false) {
        val r = min(w, h) * .48f
        val lat = data.latitude
        val lon = data.longitude
        fill.color = color(0xFF05080D.toInt(), .55f)
        canvas.drawCircle(0f, 0f, r, fill)
        if (radar) radarGrid(canvas, r, data)
        if (lat == null || lon == null) {
            textStyle(s, r * .12f)
            canvas.drawText("GPS BEKLENİYOR", 0f, r * .04f, text)
            line(p, .8f, r * .02f)
            canvas.drawCircle(0f, 0f, r, stroke)
            stroke.clearShadowLayer()
            return
        }
        val settings = Settings.flow.value
        val heading = data.heading ?: 0f
        val speed = data.displaySpeed ?: 0f
        val radiusM = settings.mapRadiusM * (1f + speed / 80f)
        val scale = r / radiusM                                   // px / metre
        val z = (ln(com.kiriko.hudpro.nav.MapTiles.metersPerPixel(lat, 0) * scale) / ln(2.0)).toInt().coerceIn(3, 18)
        val k = (scale * com.kiriko.hudpro.nav.MapTiles.metersPerPixel(lat, z)).toFloat()   // ekran px / dünya px
        val cx = com.kiriko.hudpro.nav.MapTiles.worldX(lon, z)
        val cy = com.kiriko.hudpro.nav.MapTiles.worldY(lat, z)

        canvas.save()
        path.reset()
        path.addCircle(0f, 0f, r, Path.Direction.CW)
        canvas.clipPath(path)
        canvas.rotate(-heading)
        if (settings.mapTiles && !radar) {
            val half = r / k * 1.45
            tilePaint.alpha = (255 * alpha * .9f).roundToInt().coerceIn(0, 255)
            for (tx in ((cx - half) / 256).toInt()..((cx + half) / 256).toInt()) {
                for (ty in ((cy - half) / 256).toInt()..((cy + half) / 256).toInt()) {
                    val bmp = com.kiriko.hudpro.nav.MapTiles.get(z, tx, ty) ?: continue
                    val left = ((tx * 256 - cx) * k).toFloat()
                    val top = ((ty * 256 - cy) * k).toFloat()
                    tileRect.set(left, top, left + 256 * k + 1, top + 256 * k + 1)
                    canvas.drawBitmap(bmp, null, tileRect, tilePaint)
                }
            }
        }
        // Rota: gidilen kısım soluk ikincil renk, kalan kısım kalın ana renk.
        val route = com.kiriko.hudpro.nav.Navigator.route.value
        if (route != null && route.points.size >= 2) {
            val along = com.kiriko.hudpro.nav.Navigator.alongM
            val cum = route.cumulative
            // Rota noktalarının dünya pikselleri zoom başına bir kez hesaplanır.
            if (projectedRoute !== route || projectedZoom != z) {
                projectedX = DoubleArray(route.points.size) { com.kiriko.hudpro.nav.MapTiles.worldX(route.points[it].lon, z) }
                projectedY = DoubleArray(route.points.size) { com.kiriko.hudpro.nav.MapTiles.worldY(route.points[it].lat, z) }
                projectedRoute = route
                projectedZoom = z
            }
            val wx = projectedX
            val wy = projectedY
            fun px(i: Int) = ((wx[i] - cx) * k).toFloat()
            fun py(i: Int) = ((wy[i] - cy) * k).toFloat()
            for (pass in 0..1) {
                routePath.reset()
                var started = false
                for (i in 1 until route.points.size) {
                    // pass 0: gidilmiş parçalar, pass 1: kalan parçalar
                    val passed = cum[i] <= along
                    if (passed != (pass == 0)) {
                        started = false
                        continue
                    }
                    if (!started) {
                        routePath.moveTo(px(i - 1), py(i - 1))
                        started = true
                    }
                    routePath.lineTo(px(i), py(i))
                }
                if (pass == 0) line(s, .45f, r * .035f, withGlow = false) else line(p, 1f, r * .05f)
                canvas.drawPath(routePath, stroke)
            }
            stroke.clearShadowLayer()
            // Varış noktası
            fill.color = color(acc)
            canvas.drawCircle(px(route.points.lastIndex), py(route.points.lastIndex), r * .045f, fill)
        }
        canvas.restore()

        if (radar) {
            // Radar: ortada küçük daire ve artı, menzil yazısı.
            line(p, .9f, r * .02f)
            canvas.drawCircle(0f, 0f, r * .11f, stroke)
            canvas.drawLine(-r * .07f, 0f, r * .07f, 0f, stroke)
            canvas.drawLine(0f, -r * .07f, 0f, r * .07f, stroke)
            stroke.clearShadowLayer()
            textStyle(p, r * .09f, .85f, Paint.Align.LEFT)
            canvas.drawText("${radiusM.roundToInt()} m", r * .38f, -r * .04f, text)
        } else {
        // Konum oku (her zaman yukarı bakar)
        fill.color = color(s)
        fill.setShadowLayer(glow * 2, 0f, 0f, color(s))
        path.reset()
        path.moveTo(0f, -r * .11f)
        path.lineTo(r * .075f, r * .07f)
        path.lineTo(0f, r * .025f)
        path.lineTo(-r * .075f, r * .07f)
        path.close()
        canvas.drawPath(path, fill)
        fill.clearShadowLayer()
        }
        // Çerçeve ve kuzey işareti
        line(p, .85f, r * .025f)
        canvas.drawCircle(0f, 0f, r, stroke)
        stroke.clearShadowLayer()
        val north = Math.toRadians((-heading - 90f).toDouble())
        val nx = (cos(north) * r * .86f).toFloat()
        val ny = (sin(north) * r * .86f).toFloat()
        textStyle(acc, r * .13f)
        canvas.drawText("N", nx, ny + r * .045f, text)
        if (settings.mapTiles && !radar) {
            textStyle(s, r * .06f, .6f)
            canvas.drawText(com.kiriko.hudpro.nav.MapTiles.ATTRIBUTION, 0f, r * .9f, text)
        }
    }


    /** Trafik levhası görünümünde hız limiti; aşılınca dolgu kırmızıya döner. */
    private fun speedLimit(canvas: Canvas, w: Float, h: Float, data: HudData) {
        val r = min(w, h) * .45f
        val warn = data.overLimit && System.currentTimeMillis() % 800 < 500
        fill.color = color(if (warn) 0xFFFF2D2D.toInt() else 0xFFFFFFFF.toInt(), if (warn) .85f else .18f)
        canvas.drawCircle(0f, 0f, r, fill)
        line(0xFFFF2D2D.toInt(), 1f, r * .16f)
        canvas.drawCircle(0f, 0f, r * .92f, stroke)
        stroke.clearShadowLayer()
        val label = if (data.speedLimit > 0) data.speedLimit.toString() else "--"
        textStyle(0xFFFFFFFF.toInt(), r * .78f)
        fitText(label, r * 1.3f)
        canvas.drawText(label, 0f, r * .27f, text)
    }

    /**
     * Kamera görüntüsündeki gerçek ufku çizer: dünyaya göre yatay çizgi, üzerinde pusula yönleri ve
     * ±10/±20° eğim çizgileri. Kamera görüş açısına göre ölçeklenir; telefon nereye bakarsa çizgi gerçekte oradadır.
     */
    private fun worldHorizon(canvas: Canvas, w: Float, h: Float, data: HudData, offsetX: Float = 0f, offsetY: Float = 0f) {
        val r = data.rotation ?: return
        val focal = (max(w, h) / 2f) / tan(Math.toRadians(fovLongDeg / 2.0)).toFloat()
        val cx = offsetX + w / 2
        val cy = offsetY + h / 2
        val pt = FloatArray(2)
        fun project(azimuthDeg: Float, elevationDeg: Float): Boolean {
            val az = Math.toRadians(azimuthDeg.toDouble())
            val el = Math.toRadians(elevationDeg.toDouble())
            val e = (sin(az) * cos(el)).toFloat()
            val n = (cos(az) * cos(el)).toFloat()
            val u = sin(el).toFloat()
            val dx = r[0] * e + r[3] * n + r[6] * u
            val dy = r[1] * e + r[4] * n + r[7] * u
            val dz = r[2] * e + r[5] * n + r[8] * u
            if (-dz < .05f) return false
            pt[0] = cx + focal * dx / -dz
            pt[1] = cy - focal * dy / -dz
            return true
        }
        canvas.save()
        canvas.clipRect(offsetX, offsetY, offsetX + w, offsetY + h)
        val unit = min(w, h)
        // Ufuk çizgisi
        path.reset()
        var drawing = false
        var az = 0f
        while (az <= 360f) {
            if (project(az, 0f)) {
                if (drawing) path.lineTo(pt[0], pt[1]) else path.moveTo(pt[0], pt[1])
                drawing = true
            } else drawing = false
            az += 2f
        }
        line(p, .9f, unit * .005f)
        canvas.drawPath(path, stroke)
        stroke.clearShadowLayer()
        // Yön çentikleri ve etiketleri
        for (deg in 0 until 360 step 10) {
            if (!project(deg.toFloat(), 0f)) continue
            val x0 = pt[0]
            val y0 = pt[1]
            if (!project(deg.toFloat(), if (deg % 30 == 0) 1.6f else .8f)) continue
            line(p, .9f, unit * .004f, withGlow = false)
            canvas.drawLine(x0, y0, pt[0], pt[1], stroke)
            if (deg % 30 == 0 && project(deg.toFloat(), 2.6f)) {
                val label = when (deg) { 0 -> "N"; 90 -> "E"; 180 -> "S"; 270 -> "W"; else -> deg.toString() }
                textStyle(if (label.first().isLetter()) s else p, unit * .032f, .9f)
                canvas.drawText(label, pt[0], pt[1], text)
            }
        }
        // Kameranın baktığı yönde eğim merdiveni
        val camAz = Math.toDegrees(atan2((-r[2]).toDouble(), (-r[5]).toDouble())).toFloat()
        for (el in listOf(-20, -10, 10, 20)) {
            if (!project(camAz - 6f, el.toFloat())) continue
            val ax = pt[0]
            val ay = pt[1]
            if (!project(camAz - 2f, el.toFloat())) continue
            val bx = pt[0]
            val by = pt[1]
            if (!project(camAz + 2f, el.toFloat())) continue
            val c1x = pt[0]
            val c1y = pt[1]
            if (!project(camAz + 6f, el.toFloat())) continue
            line(s, .65f, unit * .003f, withGlow = false)
            canvas.drawLine(ax, ay, bx, by, stroke)
            canvas.drawLine(c1x, c1y, pt[0], pt[1], stroke)
            textStyle(s, unit * .024f, .7f)
            canvas.drawText(el.toString(), pt[0] + unit * .03f, pt[1] + unit * .008f, text)
        }
        canvas.restore()
    }

    private fun compass(canvas: Canvas, w: Float, h: Float, data: HudData) {
        val heading = data.heading
        val span = 90f
        val pxPerDeg = w / span
        val base = h * .1f
        canvas.save()
        canvas.clipRect(-w / 2, -h / 2, w / 2, h / 2)
        line(p, .6f, h * .025f)
        canvas.drawLine(-w / 2, base, w / 2, base, stroke)
        stroke.clearShadowLayer()
        if (heading != null) {
            val first = ((heading - span / 2) / 5f).toInt() * 5 - 5
            var d = first
            while (d <= heading + span / 2 + 5) {
                val x = (d - heading) * pxPerDeg
                val fade = 1f - (abs(x) / (w / 2)).coerceIn(0f, 1f) * .8f
                val major = d % 15 == 0
                line(p, fade, h * if (major) .03f else .018f, withGlow = false)
                canvas.drawLine(x, base, x, base - h * if (major) .22f else .12f, stroke)
                if (major) {
                    val n = Math.floorMod(d, 360)
                    val label = when (n) {
                        0 -> "N"; 45 -> "NE"; 90 -> "E"; 135 -> "SE"
                        180 -> "S"; 225 -> "SW"; 270 -> "W"; 315 -> "NW"
                        else -> n.toString()
                    }
                    val cardinal = label.first().isLetter()
                    textStyle(if (cardinal) s else p, h * if (cardinal) .3f else .22f, fade)
                    canvas.drawText(label, x, base - h * .3f, text)
                }
                d += 5
            }
        }
        canvas.restore()
        // Orta işaret ve sayısal değer
        fill.color = color(s)
        path.reset()
        path.moveTo(0f, base + h * .04f)
        path.lineTo(-h * .1f, base + h * .2f)
        path.lineTo(h * .1f, base + h * .2f)
        path.close()
        canvas.drawPath(path, fill)
        val label = heading?.let { "${Math.floorMod(it.roundToInt(), 360)}°" } ?: "PUSULA YOK"
        textStyle(s, h * .2f)
        canvas.drawText(label, 0f, base + h * .4f, text)
    }

    private fun horizon(canvas: Canvas, w: Float, h: Float, data: HudData) {
        val r = min(w, h) * .42f
        val pxPerDeg = r / 40f
        canvas.save()
        path.reset()
        path.addCircle(0f, 0f, r, Path.Direction.CW)
        canvas.clipPath(path)
        fill.color = color(p, .07f)
        canvas.drawCircle(0f, 0f, r, fill)
        canvas.save()
        canvas.rotate(-data.roll)
        canvas.translate(0f, data.pitch * pxPerDeg)
        fill.color = color(s, .12f)
        canvas.drawRect(-r * 2, 0f, r * 2, r * 4, fill)
        line(p, 1f, r * .03f)
        canvas.drawLine(-r * 1.5f, 0f, r * 1.5f, 0f, stroke)
        stroke.clearShadowLayer()
        for (deg in -80..80 step 10) {
            if (deg == 0) continue
            val y = -deg * pxPerDeg
            val half = r * if (deg % 20 == 0) .32f else .18f
            line(p, .7f, r * .015f, withGlow = false)
            canvas.drawLine(-half, y, half, y, stroke)
            if (deg % 20 == 0) {
                textStyle(p, r * .1f, .8f)
                canvas.drawText(abs(deg).toString(), half + r * .1f, y + r * .035f, text)
            }
        }
        canvas.restore()
        canvas.restore()

        line(p, .8f, r * .025f)
        canvas.drawCircle(0f, 0f, r, stroke)
        // Yatış ölçeği
        for (deg in listOf(-60, -45, -30, -20, -10, 0, 10, 20, 30, 45, 60)) {
            val a = Math.toRadians((deg - 90).toDouble())
            val inner = r * if (deg % 30 == 0) .86f else .91f
            canvas.drawLine((cos(a) * inner).toFloat(), (sin(a) * inner).toFloat(),
                (cos(a) * r).toFloat(), (sin(a) * r).toFloat(), stroke)
        }
        stroke.clearShadowLayer()
        canvas.save()
        canvas.rotate(-data.roll)
        fill.color = color(s)
        path.reset()
        path.moveTo(0f, -r * .84f)
        path.lineTo(-r * .06f, -r * .72f)
        path.lineTo(r * .06f, -r * .72f)
        path.close()
        canvas.drawPath(path, fill)
        canvas.restore()
        // Sabit "uçak" sembolü
        line(s, 1f, r * .045f)
        canvas.drawLine(-r * .45f, 0f, -r * .15f, 0f, stroke)
        canvas.drawLine(-r * .15f, 0f, -r * .07f, r * .08f, stroke)
        canvas.drawLine(r * .45f, 0f, r * .15f, 0f, stroke)
        canvas.drawLine(r * .15f, 0f, r * .07f, r * .08f, stroke)
        stroke.clearShadowLayer()
        fill.color = color(s)
        canvas.drawCircle(0f, 0f, r * .03f, fill)
        if (!data.hasOrientation) {
            textStyle(s, r * .14f)
            canvas.drawText("SENSÖR YOK", 0f, r * .5f, text)
        }
    }

    private fun gForce(canvas: Canvas, w: Float, h: Float, data: HudData) {
        val r = min(w, h) * .4f
        line(p, .45f, r * .02f, withGlow = false)
        canvas.drawCircle(0f, 0f, r, stroke)
        canvas.drawCircle(0f, 0f, r * .5f, stroke)
        canvas.drawLine(-r, 0f, r, 0f, stroke)
        canvas.drawLine(0f, -r, 0f, r, stroke)
        val x = (data.gLateral).coerceIn(-1f, 1f) * r
        val y = (-data.gLongitudinal).coerceIn(-1f, 1f) * r
        fill.color = color(s)
        fill.setShadowLayer(glow * 2, 0f, 0f, color(s))
        canvas.drawCircle(x, y, r * .1f, fill)
        fill.clearShadowLayer()
        val total = sqrt(data.gLateral * data.gLateral + data.gLongitudinal * data.gLongitudinal)
        textStyle(p, r * .26f)
        canvas.drawText("%.2f G".format(total), 0f, r + r * .32f, text)
        textStyle(p, r * .13f, .7f)
        canvas.drawText("0.5", r * .5f + r * .09f, -r * .04f, text)
    }

    private fun battery(canvas: Canvas, w: Float, h: Float, data: HudData) {
        val level = data.battery
        val bodyW = h * 1.6f
        val l = -w / 2 + h * .2f
        rect.set(l, -h * .32f, l + bodyW, h * .32f)
        line(p, .9f, h * .05f)
        canvas.drawRoundRect(rect, h * .08f, h * .08f, stroke)
        stroke.clearShadowLayer()
        fill.color = color(p)
        canvas.drawRect(l + bodyW, -h * .12f, l + bodyW + h * .1f, h * .12f, fill)
        if (level != null) {
            val low = level <= 15
            fill.color = color(if (low) 0xFFFF4040.toInt() else s, .9f)
            val inset = h * .1f
            canvas.drawRect(l + inset, -h * .32f + inset, l + inset + (bodyW - inset * 2) * level / 100f, h * .32f - inset, fill)
        }
        val label = (level?.let { "%$it" } ?: "--") + if (data.charging) " ⚡" else ""
        textStyle(p, h * .55f, align = Paint.Align.LEFT)
        fitText(label, w - bodyW - h * .6f)
        canvas.drawText(label, l + bodyW + h * .3f, h * .2f, text)
    }

    private fun coords(canvas: Canvas, w: Float, h: Float, data: HudData) {
        val lat = data.latitude
        val lon = data.longitude
        val value = if (lat != null && lon != null) "%.5f, %.5f".format(Locale.US, lat, lon) else "--"
        val sats = data.satellitesUsed?.let { "uydu $it/${data.satellitesSeen ?: 0}" } ?: ""
        val acc = data.gpsAccuracy?.let { "±${it.roundToInt()} m" } ?: if (data.locationPermission) "GPS aranıyor" else "konum izni yok"
        readout(canvas, w, h, "GPS", value, listOf(acc, sats).filter { it.isNotEmpty() }.joinToString("   "))
    }

    /**
     * Temanın nişangahı. Süs değil, canlı göstergedir: her tema kendi tarzında hız, yön, irtifa, eğim/yatış,
     * G ve pil bilgisini nişangahın parçalarına işler (yaylar dolar, ufuk çizgileri yatışla döner vb.).
     */
    private fun frame(canvas: Canvas, w: Float, h: Float, data: HudData) {
        val unit = min(w, h) / 110f
        val primary = p
        val secondary = s
        val speedValue = data.displaySpeed
        val speedText = speedValue?.roundToInt()?.toString() ?: "--"
        val headingText = data.heading?.let { "%03d".format(Math.floorMod(it.roundToInt(), 360)) } ?: "---"
        val altText = data.altitude?.roundToInt()?.toString() ?: "--"
        val speedFraction = ((speedValue ?: 0f) / 240f).coerceIn(0f, 1f)
        val batteryFraction = ((data.battery ?: 0) / 100f).coerceIn(0f, 1f)
        val speedColor = if (data.overLimit) 0xFFFF2D2D.toInt() else primary
        val pxPerDeg = unit * 1.1f
        fun seg(x: Float, y: Float, ex: Float, ey: Float, c: Int, weight: Float = .65f, a: Float = 1f) {
            line(c, a, weight * unit)
            canvas.drawLine(x * unit, y * unit, ex * unit, ey * unit, stroke)
        }
        fun ring(radius: Float, start: Float, sweep: Float, c: Int, weight: Float, a: Float = 1f) {
            line(c, a, weight * unit)
            arc(canvas, 0f, 0f, radius * unit, start, sweep)
        }
        fun label(value: String, x: Float, y: Float, size: Float, c: Int, a: Float = 1f,
                  align: Paint.Align = Paint.Align.CENTER, maxWidth: Float = 40f) {
            textStyle(c, size * unit, a, align)
            fitText(value, maxWidth * unit)
            canvas.drawText(value, x * unit, y * unit, text)
        }
        val cardinal = data.heading?.let {
            listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[Math.floorMod(((it + 22.5f) / 45f).toInt(), 8)]
        } ?: ""

        when (theme) {
            // Üç cam panel: hız / yön / irtifa; altlarındaki çubuklar hız, ufuk ve pil.
            HudTheme.GLASS -> {
                val titles = listOf("HIZ", "YÖN", "İRT")
                val values = listOf(speedText, "$headingText°", altText)
                listOf(-34f, 0f, 34f).forEachIndexed { i, cx ->
                    rect.set((cx - 15) * unit, -22 * unit, (cx + 15) * unit, 22 * unit)
                    fill.color = color(primary, .16f)
                    canvas.drawRoundRect(rect, 6 * unit, 6 * unit, fill)
                    line(primary, .75f, .5f * unit)
                    canvas.drawRoundRect(rect, 6 * unit, 6 * unit, stroke)
                    label(titles[i], cx, -12f, 4.5f, secondary, .85f)
                    label(values[i], cx, 3f, 9f, if (i == 0) speedColor else primary, maxWidth = 26f)
                    when (i) {
                        0 -> {
                            seg(cx - 10, 13f, cx + 10, 13f, secondary, .9f, .3f)
                            seg(cx - 10, 13f, cx - 10 + 20 * speedFraction, 13f, secondary, .9f)
                        }
                        1 -> {
                            canvas.save()
                            canvas.translate(cx * unit, 13 * unit)
                            canvas.rotate(-data.roll)
                            seg(-10f, 0f, 10f, 0f, secondary, .9f)
                            canvas.restore()
                        }
                        else -> {
                            seg(cx - 10, 13f, cx + 10, 13f, secondary, .9f, .3f)
                            seg(cx - 10, 13f, cx - 10 + 20 * batteryFraction, 13f, secondary, .9f)
                        }
                    }
                }
            }
            // Dış 6 segment hızla yanar (her biri 40 km/s), iç yaylar yatışla döner, merkezde G noktası.
            HudTheme.IRON -> {
                ring(39f, 0f, 360f, primary, .5f, .3f)
                val lit = (speedFraction * 6f)
                repeat(6) { i ->
                    val fillAmount = (lit - i).coerceIn(0f, 1f)
                    ring(34f, -90f + i * 60f + 5, 50f, primary, 1.8f, .22f)
                    if (fillAmount > 0f) ring(34f, -90f + i * 60f + 5, 50f * fillAmount, speedColor, 1.8f)
                }
                canvas.save()
                canvas.rotate(-data.roll)
                ring(25f, 195f, 140f, secondary, .9f)
                ring(25f, 15f, 140f, secondary, .9f)
                seg(-54f, 0f, -39f, 0f, secondary)
                seg(39f, 0f, 54f, 0f, secondary)
                canvas.restore()
                ring(14f, 0f, 360f, primary, .65f)
                fill.color = color(secondary)
                canvas.drawCircle(data.gLateral.coerceIn(-1f, 1f) * 12 * unit, -data.gLongitudinal.coerceIn(-1f, 1f) * 12 * unit,
                    1.6f * unit, fill)
                label(speedText, 0f, 4f, 10f, speedColor, maxWidth = 24f)
                label("km/h", 0f, 10f, 3.5f, secondary, .8f)
                label("$headingText° $cardinal", 0f, -44f, 5f, primary)
                label("ALT $altText", 0f, 49f, 4.5f, secondary, .85f)
            }
            // Gerçek uçuş göstergesi: eğim merdiveni eğim ve yatışla hareket eder, üstte kayan yön şeridi.
            HudTheme.PILOT -> {
                canvas.save()
                canvas.clipRect(-46 * unit, -26 * unit, 46 * unit, 34 * unit)
                canvas.rotate(-data.roll)
                canvas.translate(0f, data.pitch * pxPerDeg)
                for (deg in -30..30 step 5) {
                    val y = -deg * pxPerDeg / unit
                    val spanX = if (deg == 0) 42f else if (deg % 10 == 0) 19f else 11f
                    seg(-spanX, y, -7f, y, primary, if (deg == 0) .8f else .55f)
                    seg(7f, y, spanX, y, primary, if (deg == 0) .8f else .55f)
                    if (deg != 0 && deg % 10 == 0) label(abs(deg).toString(), spanX + 4f, y + 1.5f, 3.5f, primary, .8f)
                }
                canvas.restore()
                // Yön şeridi
                canvas.save()
                canvas.clipRect(-43 * unit, -40 * unit, 43 * unit, -27 * unit)
                seg(-43f, -31f, 43f, -31f, primary)
                val heading = data.heading
                if (heading != null) {
                    val first = ((heading - 40) / 5f).toInt() * 5 - 5
                    var d = first
                    while (d <= heading + 45) {
                        val x = (d - heading) * 1f
                        seg(x, -31f, x, if (d % 10 == 0) -27.5f else -29f, secondary, .5f)
                        if (d % 30 == 0) label(Math.floorMod(d, 360).toString(), x, -33f, 3.5f, secondary, .85f)
                        d += 5
                    }
                }
                canvas.restore()
                label("$headingText°", 0f, -37.5f, 4f, primary)
                seg(-9f, 1f, -3f, 1f, secondary, 1f)
                seg(3f, 1f, 9f, 1f, secondary, 1f)
                line(secondary, 1f, .45f * unit)
                canvas.drawCircle(0f, 0f, 1.2f * unit, stroke)
                // Hız / irtifa kutuları
                line(primary, .9f, .5f * unit)
                canvas.drawRect(-54 * unit, -4 * unit, -38 * unit, 5 * unit, stroke)
                canvas.drawRect(38 * unit, -4 * unit, 54 * unit, 5 * unit, stroke)
                label(speedText, -46f, 2.8f, 6f, speedColor, maxWidth = 14f)
                label(altText, 46f, 2.8f, 6f, primary, maxWidth = 14f)
                label("SPD", -46f, -6f, 3f, secondary, .8f)
                label("ALT", 46f, -6f, 3f, secondary, .8f)
            }
            // Sol yay hız göstergesi olarak dolar, sağ yay pil; alttaki çubukta yanal G noktası.
            HudTheme.KIRIKO -> {
                ring(38f, 145f, 166f, primary, 3f, .25f)
                ring(38f, 145f, 166f * speedFraction, speedColor, 3f)
                // Sağ yay: OBD bağlıyken devir (kırmızı bölgede kırmızı), değilse pil.
                val rpmFraction = data.rpm?.let { (it / data.rpmMax).coerceIn(0f, 1f) }
                val rightFraction = rpmFraction ?: batteryFraction
                val rightColor = if (rpmFraction != null && rpmFraction > .85f) 0xFFFF2D2D.toInt() else secondary
                ring(38f, 318f, 74f, secondary, 3f, .25f)
                ring(38f, 318f + 74f * (1f - rightFraction), 74f * rightFraction, rightColor, 3f)
                repeat(13) { i ->
                    val litTick = i / 12f <= speedFraction
                    ring(31f, 145f + i * 13.8f, 2.5f, primary, 1.7f, if (litTick) 1f else .35f)
                }
                label(speedText, 0f, 4f, 15f, speedColor, maxWidth = 34f)
                label("km/h", 0f, 12f, 4f, secondary, .85f)
                label("$headingText° $cardinal", 0f, -14f, 5f, primary, .9f)
                label(data.rpm?.let { "${(it / 100).roundToInt() / 10f}k" } ?: "%${data.battery ?: "--"}",
                    41f, 2f, 3.5f, rightColor, .85f, Paint.Align.LEFT)
                seg(-48f, 25f, -25f, 32f, primary, 1.3f)
                seg(25f, 32f, 48f, 25f, secondary, 1.3f)
                seg(-12f, 24f, 12f, 24f, secondary, 1.5f, .45f)
                fill.color = color(secondary)
                canvas.drawCircle(data.gLateral.coerceIn(-1f, 1f) * 12 * unit, 24 * unit, 1.6f * unit, fill)
                label("G %.2f".format(sqrt(data.gLateral * data.gLateral + data.gLongitudinal * data.gLongitudinal)),
                    0f, 31f, 3.5f, secondary, .8f)
            }
            // Köşe parantezleri; tarama çizgileri ufukla birlikte döner; köşelerde sarı veri etiketleri.
            HudTheme.CYBERPUNK -> {
                val blue = 0xFF00BFFF.toInt()
                val purple = 0xFFA855F7.toInt()
                val yellow = acc
                for (dir in listOf(-1f, 1f)) {
                    seg(49 * dir, -23f, 39 * dir, -33f, primary, 1.6f)
                    seg(39 * dir, -33f, 13 * dir, -33f, primary, 1.6f)
                    seg(49 * dir, -23f, 49 * dir, 13f, blue)
                    seg(49 * dir, 13f, 35 * dir, 28f, blue)
                    seg(35 * dir, 28f, 19 * dir, 28f, yellow, 1.3f)
                }
                canvas.save()
                canvas.clipRect(-30 * unit, -22 * unit, 30 * unit, 22 * unit)
                canvas.rotate(-data.roll)
                canvas.translate(0f, data.pitch * pxPerDeg)
                for (height in -18..18 step 6) {
                    line(purple, .6f, .45f * unit, withGlow = false)
                    canvas.drawLine(-40 * unit, height * unit, 40 * unit, height * unit, stroke)
                }
                seg(-40f, 0f, 40f, 0f, secondary, 1f)
                canvas.restore()
                seg(-10f, -24f, 10f, -24f, yellow, 1.3f)
                label("$headingText° $cardinal", 0f, -26f, 4.5f, yellow)
                label("SPD $speedText", -45f, 20f, 4.5f, speedColor, align = Paint.Align.LEFT, maxWidth = 26f)
                label("ALT $altText", 45f, 20f, 4.5f, blue, align = Paint.Align.RIGHT, maxWidth = 26f)
                label("G %.1f".format(sqrt(data.gLateral * data.gLateral + data.gLongitudinal * data.gLongitudinal)),
                    0f, 33f, 4f, yellow)
            }
            // Spor telemetri: köşeleri kesik çerçeve, üstte yön, ortada ufku izleyen artı, solda G topu,
            // sağ altta mavi hız yayı.
            HudTheme.SPORT -> {
                for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
                    seg(50 * sx, 22 * sy, 50 * sx, 44 * sy, primary, .5f, .85f)
                    seg(50 * sx, 44 * sy, 44 * sx, 50 * sy, primary, .5f, .85f)
                    seg(44 * sx, 50 * sy, 22 * sx, 50 * sy, primary, .5f, .85f)
                }
                seg(-40f, -50f, -26f, -50f, secondary, 1.4f)
                // Yön: ince şerit ve değer.
                seg(-18f, -40f, 18f, -40f, primary, .35f, .6f)
                for (k in -3..3) seg(k * 6f, -40f, k * 6f, if (k == 0) -36.5f else -38.5f, primary, .35f, .7f)
                label("$headingText° $cardinal", 0f, -43f, 4.5f, primary)
                // Ufuk artısı.
                canvas.save()
                canvas.rotate(-data.roll)
                seg(-14f, 0f, -5f, 0f, primary, .45f)
                seg(5f, 0f, 14f, 0f, primary, .45f)
                canvas.restore()
                seg(0f, -3f, 0f, 3f, primary, .4f, .7f)
                // G topu.
                line(primary, .55f, .35f * unit, withGlow = false)
                canvas.drawCircle(-36 * unit, 32 * unit, 8 * unit, stroke)
                fill.color = color(0xFFEF4444.toInt())
                canvas.drawCircle((-36 + data.gLateral.coerceIn(-1f, 1f) * 7) * unit,
                    (32 - data.gLongitudinal.coerceIn(-1f, 1f) * 7) * unit, 1.6f * unit, fill)
                label("%.1f G".format(sqrt(data.gLateral * data.gLateral + data.gLongitudinal * data.gLongitudinal)),
                    -26f, 34f, 4.5f, primary, align = Paint.Align.LEFT)
                // Hız yayı: 0-240, her 40'ta sayı, dolan mavi yay ve uçta düğme.
                val cx = 30f
                val cy = 30f
                val rr = 15f
                for (i in 0..12) {
                    val a = Math.toRadians((135 + 270.0 * i / 12))
                    val r1 = if (i % 2 == 0) rr - 2.2f else rr - 1.2f
                    seg(cx + cos(a).toFloat() * r1, cy + sin(a).toFloat() * r1, cx + cos(a).toFloat() * rr, cy + sin(a).toFloat() * rr,
                        primary, .3f, .8f)
                    if (i % 2 == 0) label("${i * 20}", cx + cos(a).toFloat() * (rr + 3.5f), cy + sin(a).toFloat() * (rr + 3.5f) + 1f,
                        2.6f, primary, .8f)
                }
                line(secondary, 1f, 1.6f * unit)
                rect.set((cx - rr + 3f) * unit, (cy - rr + 3f) * unit, (cx + rr - 3f) * unit, (cy + rr - 3f) * unit)
                if (speedFraction > 0f) canvas.drawArc(rect, 135f, 270f * speedFraction, false, stroke)
                val ka = Math.toRadians(135 + 270.0 * speedFraction)
                fill.color = color(secondary)
                canvas.drawCircle((cx + cos(ka).toFloat() * (rr - 3f)) * unit, (cy + sin(ka).toFloat() * (rr - 3f)) * unit, 1.5f * unit, fill)
                label(speedText, cx, cy + 3f, 9f, speedColor, maxWidth = 18f)
                label("km/h", cx, cy + 8f, 3f, primary, .85f)
            }
            // Jet: üstte yön şeridi ve kehribar işaret, ortada boşluklu artı ve köşeli merkez, kehribar
            // çapraz kilit çizgileri, iki yanda altı çizili hız ve irtifa, altta G ve yatış.
            HudTheme.JET -> {
                val amber = acc
                canvas.save()
                canvas.clipRect(-26 * unit, -52 * unit, 26 * unit, -38 * unit)
                seg(-26f, -42f, 26f, -42f, primary, .35f)
                val heading = data.heading
                if (heading != null) {
                    var d = ((heading - 30) / 5f).toInt() * 5 - 5
                    while (d <= heading + 30) {
                        val x = (d - heading) * .8f
                        seg(x, -42f, x, if (d % 10 == 0) -45f else -43.5f, primary, .35f)
                        if (d % 10 == 0) label("%03d".format(Math.floorMod(d, 360)), x, -47f, 2.8f, primary, .9f)
                        d += 5
                    }
                }
                canvas.restore()
                seg(-1.2f, -38.5f, 0f, -40f, amber, .4f); seg(0f, -40f, 1.2f, -38.5f, amber, .4f)
                // Artı: yatay kollar yatışla döner.
                canvas.save()
                canvas.rotate(-data.roll)
                seg(-20f, 0f, -6f, 0f, primary, .45f)
                seg(6f, 0f, 20f, 0f, primary, .45f)
                canvas.restore()
                seg(0f, -20f, 0f, -6f, primary, .45f)
                seg(0f, 6f, 0f, 20f, primary, .45f)
                for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
                    seg(3.5f * sx, 3.5f * sy, 3.5f * sx, 1.5f * sy, primary, .45f)
                    seg(3.5f * sx, 3.5f * sy, 1.5f * sx, 3.5f * sy, primary, .45f)
                    seg(8f * sx, 8f * sy, 11f * sx, 11f * sy, amber, .5f)
                }
                seg(0f, -34f, 0f, -26f, primary, .45f)
                label("AUTO", 2f, -29f, 3.2f, secondary, .9f, Paint.Align.LEFT)
                // Hız ve irtifa iki yandaki şeritlerde (Şerit görünümü).
                if (data.overLimit) label("LİMİT", 10f, 16f, 3.6f, amber, align = Paint.Align.LEFT)
                label("G %.2f   YATIŞ %+d°".format(sqrt(data.gLateral * data.gLateral + data.gLongitudinal * data.gLongitudinal),
                    data.roll.roundToInt()), 0f, 44f, 3.2f, secondary, .9f)
            }
            // İnce artı; yatay kollar gerçek ufku izler, üstte yön altta hız.
            HudTheme.MINIMAL -> {
                canvas.save()
                canvas.rotate(-data.roll)
                canvas.translate(0f, (data.pitch * pxPerDeg).coerceIn(-30 * unit, 30 * unit))
                seg(-39f, 0f, -14f, 0f, primary, .45f)
                seg(14f, 0f, 39f, 0f, primary, .45f)
                canvas.restore()
                seg(0f, -17f, 0f, -9f, secondary, .45f)
                seg(0f, 9f, 0f, 17f, secondary, .45f)
                line(primary, 1f, .45f * unit)
                canvas.drawCircle(0f, 0f, 2 * unit, stroke)
                label("$headingText°", 0f, -22f, 4f, primary, .9f)
                label("$speedText km/h", 0f, 26f, 4f, speedColor, .9f)
            }
            // Askeri: mil-dot artı, hedef parantezleri, azimut/yükselme, kehribar uyarılar, UTC saat.
            HudTheme.TACTICAL -> {
                val amber = acc
                // Mil-dot artı (merkezde boşluk)
                seg(-44f, 0f, -6f, 0f, primary, .5f)
                seg(6f, 0f, 44f, 0f, primary, .5f)
                seg(0f, -36f, 0f, -6f, primary, .5f)
                seg(0f, 6f, 0f, 36f, primary, .5f)
                fill.color = color(primary)
                for (k in listOf(-40, -32, -24, -16, 16, 24, 32, 40)) {
                    canvas.drawCircle(k * unit, 0f, .9f * unit, fill)
                    if (abs(k) <= 32) canvas.drawCircle(0f, k * unit, .9f * unit, fill)
                }
                fill.color = color(amber)
                canvas.drawCircle(0f, 0f, .8f * unit, fill)
                // Hedef parantezleri
                for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
                    seg(22 * sx, 18 * sy, 15 * sx, 18 * sy, secondary, .7f)
                    seg(22 * sx, 18 * sy, 22 * sx, 11 * sy, secondary, .7f)
                }
                // Yatış göstergesi: alt yay + ibre
                ring(42f, 60f, 60f, primary, .45f, .7f)
                for (deg in listOf(-30, -15, 0, 15, 30)) {
                    val a = Math.toRadians((90 + deg).toDouble())
                    seg((cos(a) * 42).toFloat(), (sin(a) * 42).toFloat(), (cos(a) * 45).toFloat(), (sin(a) * 45).toFloat(),
                        primary, .45f)
                }
                val rollA = Math.toRadians((90 - data.roll.coerceIn(-45f, 45f)).toDouble())
                seg((cos(rollA) * 37).toFloat(), (sin(rollA) * 37).toFloat(), (cos(rollA) * 41).toFloat(), (sin(rollA) * 41).toFloat(),
                    amber, .9f)
                // Veri blokları
                label("AZ $headingText $cardinal", 0f, -40f, 4.5f, primary)
                label("SPD ${speedValue?.roundToInt()?.let { "%03d".format(it) } ?: "---"}", -50f, -6f, 4f,
                    if (data.overLimit) amber else primary, align = Paint.Align.LEFT, maxWidth = 24f)
                label("ELV %+03d".format(data.pitch.roundToInt()), 50f, -6f, 4f, primary, align = Paint.Align.RIGHT, maxWidth = 24f)
                label("ALT ${data.altitude?.roundToInt()?.let { "%04d".format(it) } ?: "----"}", -50f, 8f, 3.5f, secondary, .85f,
                    Paint.Align.LEFT, 24f)
                label("BNK %+03d".format(data.roll.roundToInt()), 50f, 8f, 3.5f, secondary, .85f, Paint.Align.RIGHT, 24f)
                val utc = SimpleDateFormat("HH:mm:ss'Z'", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                    .format(Date(data.timeMs ?: System.currentTimeMillis()))
                label(utc, 0f, 52f, 3.8f, secondary, .85f)
                if ((data.battery ?: 100) <= 20) label("LOW BATT", 0f, -48f, 3.5f, amber)
                // OBD bağlıysa motor verisi: devir ve su sıcaklığı (aşırı sıcakta kehribar).
                data.rpm?.let { r ->
                    label("RPM %04d".format(r.roundToInt()), -50f, 20f, 3.5f,
                        if (r > data.rpmMax * .9f) amber else primary, align = Paint.Align.LEFT, maxWidth = 24f)
                }
                data.coolantC?.let { c ->
                    label("ENG %03d°".format(c.roundToInt()), 50f, 20f, 3.5f, if (c >= 105f) amber else primary,
                        align = Paint.Align.RIGHT, maxWidth = 24f)
                }
            }
        }
        stroke.clearShadowLayer()
    }
}
