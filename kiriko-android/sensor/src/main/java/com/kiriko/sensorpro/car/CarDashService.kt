package com.kiriko.sensorpro.car

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.model.Action
import androidx.car.app.validation.HostValidator
import com.kiriko.sensorpro.R
import com.kiriko.sensorpro.SensorApp
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Android Auto entry. Side-loaded, so any host may bind (the screen only shows the rider's own readings). */
class CarDashService : CarAppService() {
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    override fun onCreateSession(sessionInfo: SessionInfo): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = SensorCarScreen(carContext)
    }
}

/** The rider's pages (edited on the phone under "Araç ekranı") with a status row on top. */
internal class SensorCarScreen(context: CarContext) : SlotDashScreen(context) {
    private val session = (context.applicationContext as SensorApp).session
    private var attached = false

    override fun onActive(active: Boolean) {
        if (active && !attached) { session.attachScreen(); attached = true }
        else if (!active && attached) { session.detachScreen(); attached = false }
    }

    override fun extraActions(): List<Action> = listOf(
        iconAction(R.drawable.ic_car_level) {
            val speed = session.telemetry.gps.fix?.takeIf { it.hasSpeed() }?.speed?.times(3.6f) ?: 0f
            if (speed > 3f) toast("Sıfırlamak için motor dik ve dururken basın.")
            else { session.telemetry.sensors.calibrateMount(); toast("Montaj sıfırlandı: yatış ve eğim 0°.") }
        },
        iconAction(R.drawable.ic_car_reset) {
            session.telemetry.sensors.resetPeaks()
            toast("Rekorlar sıfırlandı.")
        },
    )

    override fun render(canvas: Canvas, area: RectF, page: Int) {
        p.begin(area)
        val s = p.s
        val sensors = session.telemetry.sensors
        val fix = session.telemetry.gps.fix
        var x = p.clock(canvas, area)
        if (sensors.headingReady) {
            val h = session.telemetry.compassHeading
            x = p.status(canvas, x, area, "${DashPaint.compass(h)} ${h.roundToInt()}°", DashPaint.CYAN)
        }
        x = p.status(canvas, x, area, if (fix != null) "GPS ✓" else "GPS aranıyor", if (fix != null) DashPaint.GREEN else DashPaint.AMBER)
        if (!sensors.calibrated) x = p.status(canvas, x, area, "Montaj sıfırı yok: dikken ⊙", DashPaint.AMBER)
        if (session.telemetry.rides.active != null) p.status(canvas, x, area, "● KAYIT", DashPaint.RED)
        drawSlots(canvas, area.left + 12 * s, area.top + 44 * s, area.right - 12 * s, area.bottom - 8 * s)
    }
}

/** Everything a Sensor Pro box can show. */
internal object AppCarCatalog {
    fun defaults() = listOf(
        CarPage("Sürüş", "two4", listOf("speed", "lean", "lat_g", "lon_g", "pitch", "altitude")),
        CarPage("G-Kuvveti", "big4", listOf("g_circle", "lat_g", "peak_lat", "peak_accel", "peak_brake")),
        CarPage("Rakım", "six", listOf("altitude", "rel_alt", "vspeed", "pressure", "heading", "phone_temp")),
    )

    fun items(context: Context): List<CarItem> {
        val t = (context.applicationContext as SensorApp).session.telemetry
        val sensors = t.sensors
        fun g(v: Float) = if (v.isFinite()) String.format("%.2f", abs(v)) else "--"
        fun deg(v: Float) = if (v.isFinite()) "${abs(v).roundToInt()}°" else "--"
        fun m(v: Float) = if (v.isFinite()) "${v.roundToInt()}" else "--"
        return listOf(
            CarItem("speed", "Hız", {
                val fix = t.gps.fix
                val speed = fix?.takeIf { it.hasSpeed() }?.speed?.times(3.6f)
                Reading(speed?.roundToInt()?.toString() ?: "--", "km/h", caption = if (fix != null) "GPS" else "GPS yok",
                    captionColor = if (fix != null) DashPaint.CYAN else DashPaint.AMBER)
            }),
            CarItem("lean", "Yatış ibresi", wide = true) { c, r, p ->
                val peaks = sensors.peaks
                p.withScale(p.fit(r, 420f, 240f)) {
                    p.leanDial(c, r.left, r.top + 4 * p.s, r.width(), r.height() - 6 * p.s,
                        if (sensors.sensorReady) sensors.roll else null, peaks.leanLeft, peaks.leanRight)
                }
            },
            CarItem("lean_value", "Yatış açısı", {
                val v = sensors.roll
                val side = if (!v.isFinite() || v.roundToInt() == 0) "" else if (v < 0) "SOL " else "SAĞ "
                Reading(if (sensors.sensorReady) side + deg(v) else "--",
                    color = when { abs(v) >= 45 -> DashPaint.RED; abs(v) >= 30 -> DashPaint.AMBER; else -> DashPaint.TEXT })
            }),
            CarItem("max_left", "Maks yatış sol", { Reading(deg(sensors.peaks.leanLeft), color = DashPaint.ORANGE) }),
            CarItem("max_right", "Maks yatış sağ", { Reading(deg(sensors.peaks.leanRight), color = DashPaint.ORANGE) }),
            CarItem("pitch", "Eğim", { Reading(if (sensors.pitch.isFinite()) "${sensors.pitch.roundToInt()}°" else "--") }),
            CarItem("lat_g", "Yanal G", { Reading(g(sensors.lateralG), "G") }),
            CarItem("lon_g", "Hızlanma / fren", { Reading(g(sensors.longitudinalG), "G",
                caption = if (!sensors.longitudinalG.isFinite()) null else if (sensors.longitudinalG >= 0) "gaz" else "fren") }),
            CarItem("g_circle", "G dairesi", wide = true) { c, r, p -> gCircle(c, r, p, sensors.lateralG, sensors.longitudinalG) },
            CarItem("peak_lat", "Rekor yanal G", { Reading(g(sensors.peaks.lateralG), "G", DashPaint.ORANGE) }),
            CarItem("peak_accel", "Rekor hızlanma", { Reading(g(sensors.peaks.accelG), "G", DashPaint.ORANGE) }),
            CarItem("peak_brake", "Rekor fren", { Reading(g(sensors.peaks.brakeG), "G", DashPaint.ORANGE) }),
            CarItem("altitude", "Rakım", { Reading(m(t.altitude), "m", caption = t.altitudeSource.substringAfter("(", "").substringBefore(")").ifEmpty { null }) }),
            CarItem("rel_alt", "Göreli rakım", { Reading(m(t.relativeAltitude), "m") }),
            CarItem("vspeed", "Dikey hız", { Reading(if (t.verticalSpeed.isFinite()) String.format("%.1f", t.verticalSpeed) else "--", "m/s") }),
            CarItem("pressure", "Basınç", { Reading(if (sensors.pressure.isFinite()) String.format("%.1f", sensors.pressure) else "--", "hPa") }),
            CarItem("heading", "Yön", {
                Reading(if (sensors.headingReady) "${DashPaint.compass(t.compassHeading)} ${t.compassHeading.roundToInt()}°" else "--",
                    color = DashPaint.CYAN)
            }),
            CarItem("phone_temp", "Telefon ısısı", {
                val v = sensors.batteryTemperature
                Reading(if (v.isFinite()) "${v.roundToInt()}" else "--", "°C", if (v >= 45) DashPaint.RED else DashPaint.TEXT)
            }),
        )
    }

    /** G circle: dot = current lateral/longitudinal G (up = acceleration), rings to 1.5 G. */
    private fun gCircle(c: Canvas, r: RectF, p: DashPaint, lat: Float, lon: Float) {
        val s = p.s
        val radius = min(r.width(), r.height()) / 2 - 14 * s
        val cx = r.centerX()
        val cy = r.centerY()
        p.stroke.strokeWidth = 3 * s
        p.stroke.color = DashPaint.TRACK
        for (k in 1..3) c.drawCircle(cx, cy, radius * k / 3, p.stroke)
        c.drawLine(cx - radius, cy, cx + radius, cy, p.stroke)
        c.drawLine(cx, cy - radius, cx, cy + radius, p.stroke)
        p.fitText(c, "1.5 G", cx + 6 * s, cy - radius + 20 * s, 16 * s, radius, DashPaint.MUTED, Paint.Align.LEFT)
        if (lat.isFinite() && lon.isFinite()) {
            val k = radius / 1.5f
            p.fill.color = if (abs(lat) > 0.8f || abs(lon) > 0.8f) DashPaint.RED else DashPaint.ORANGE
            c.drawCircle(cx + (lat * k).coerceIn(-radius, radius), cy + (-lon * k).coerceIn(-radius, radius), 14 * s, p.fill)
        } else {
            p.fitText(c, "G sensörü hazırlanıyor", cx, cy + 8 * s, 20 * s, r.width() * 0.9f, DashPaint.MUTED)
        }
    }
}
