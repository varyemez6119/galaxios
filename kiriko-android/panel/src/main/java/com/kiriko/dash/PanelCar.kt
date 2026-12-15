package com.kiriko.dash

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Build
import androidx.car.app.CarContext
import androidx.car.app.model.Action
import com.kiriko.dash.car.CarItem
import com.kiriko.dash.car.CarPage
import com.kiriko.dash.car.DashPaint
import com.kiriko.dash.car.Reading
import com.kiriko.dash.car.SlotDashScreen
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Kiriko Panel on the car screen: the rider's pages (edited on the phone, long-press the
 * app icon › "Araç ekranı") under a status row. Phone readings come from [RideEngine]
 * through [CarBus], OBD from the web app's adapter connection.
 */
internal class PanelCarScreen(context: CarContext) : SlotDashScreen(context) {
    private val ride = RideEngine.get(context)

    init { PanelWatch.ensure(context) }

    override fun onActive(active: Boolean) {
        if (active) {
            CarBus.carActive = true
            ride.setCarActive(true)
            // Location keeps flowing with the phone locked or the app closed.
            try {
                val service = Intent(carContext, RideService::class.java)
                if (Build.VERSION.SDK_INT >= 26) carContext.startForegroundService(service) else carContext.startService(service)
            } catch (_: RuntimeException) {
                // Background start refused (Android 12+): the dashboard still works while the host keeps us visible.
            }
        } else {
            CarBus.carActive = false
            CarBus.phone = null
            ride.setCarActive(false)
            if (!ride.isRiding) carContext.stopService(Intent(carContext, RideService::class.java))
        }
    }

    override fun extraActions(): List<Action> = listOf(
        iconAction(R.drawable.ic_car_level) {
            toast(if (ride.calibrateIfStill()) "Yatış ve ufuk sıfırlandı." else "Sıfırlamak için motor dik ve dururken basın.")
        },
    )

    override fun render(canvas: Canvas, area: RectF, page: Int) {
        p.begin(area)
        val s = p.s
        val phone = CarBus.phone
        var x = p.clock(canvas, area)
        if (phone == null) {
            p.status(canvas, x, area, "Sensörler başlıyor…", DashPaint.MUTED)
        } else {
            val compass = phone.optDouble("compass")
            if (compass.isFinite()) x = p.status(canvas, x, area, "${CarBus.compassLabel(compass)} ${compass.roundToLong()}°", DashPaint.CYAN)
            val fix = !phone.isNull("lat")
            x = p.status(canvas, x, area, if (fix) "GPS ✓" else "GPS aranıyor", if (fix) DashPaint.GREEN else DashPaint.AMBER)
            if (!phone.optBoolean("calibrated")) x = p.status(canvas, x, area, "Yatış sıfırı yok: dikken ⊙", DashPaint.AMBER)
            if (phone.optBoolean("riding")) {
                val sec = ((System.currentTimeMillis() - phone.optLong("rideStart")) / 1000).coerceAtLeast(0)
                p.status(canvas, x, area, String.format(Locale.ROOT, "● KAYIT %d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60), DashPaint.RED)
            }
        }
        drawSlots(canvas, area.left + 12 * s, area.top + 44 * s, area.right - 12 * s, area.bottom - 8 * s)
    }
}

/** Everything a Kiriko Panel box can show. */
internal object PanelCar {
    fun defaults() = listOf(
        CarPage("Sürüş", "two1", listOf("speed", "lean", "rpm_bar")),
        CarPage("Motor", "one4", listOf("rpm_bar", "coolant", "throttle", "fuel", "mil")),
    )

    fun items(context: Context): List<CarItem> {
        val app = context.applicationContext
        fun phone(): JSONObject? = CarBus.phone
        fun obd(): JSONObject? = CarBus.obd()
        fun num(o: JSONObject?, key: String): Double = if (o == null || o.isNull(key)) Double.NaN else o.optDouble(key)
        fun whole(v: Double) = if (v.isFinite()) v.roundToLong().toString() else "--"
        fun deg(v: Double) = if (v.isFinite()) "${abs(v).roundToLong()}°" else "--"
        fun obdValue(key: String, unit: String, hot: Double = Double.MAX_VALUE) = {
            val v = num(obd(), key)
            Reading(whole(v), unit, if (v >= hot) DashPaint.RED else DashPaint.TEXT)
        }
        return listOf(
            CarItem("speed", "Hız", {
                val ph = phone()
                val o = obd()
                when {
                    ph != null && !ph.isNull("lat") -> Reading(whole(ph.optDouble("speed", 0.0)), "km/h", caption = "GPS", captionColor = DashPaint.CYAN)
                    num(o, "vehicleSpeed").isFinite() -> Reading(whole(num(o, "vehicleSpeed")), "km/h", caption = "OBD", captionColor = DashPaint.CYAN)
                    else -> Reading("--", "km/h", caption = "GPS yok", captionColor = DashPaint.AMBER)
                }
            }),
            CarItem("lean", "Yatış ibresi", wide = true) { c, r, p ->
                val ph = phone()
                p.withScale(p.fit(r, 420f, 240f)) {
                    p.leanDial(c, r.left, r.top + 4 * p.s, r.width(), r.height() - 6 * p.s,
                        ph?.optDouble("lean", 0.0)?.toFloat(),
                        num(ph, "maxLeanLeft").toFloat(), num(ph, "maxLeanRight").toFloat())
                }
            },
            CarItem("lean_value", "Yatış açısı", {
                val v = num(phone(), "lean")
                val side = if (!v.isFinite() || v.roundToLong() == 0L) "" else if (v < 0) "SOL " else "SAĞ "
                Reading(if (v.isFinite()) side + deg(v) else "--",
                    color = when { abs(v) >= 45 -> DashPaint.RED; abs(v) >= 30 -> DashPaint.AMBER; else -> DashPaint.TEXT })
            }),
            CarItem("max_left", "Maks yatış sol", { Reading(deg(num(phone(), "maxLeanLeft")), color = DashPaint.ORANGE) }),
            CarItem("max_right", "Maks yatış sağ", { Reading(deg(num(phone(), "maxLeanRight")), color = DashPaint.ORANGE) }),
            CarItem("g_force", "G kuvveti", {
                val v = num(phone(), "gForce")
                Reading(if (v.isFinite()) String.format(Locale.ROOT, "%.2f", v) else "--", "G")
            }),
            CarItem("pitch", "Eğim (ufuk)", { Reading(num(phone(), "horizonPitch").let { if (it.isFinite()) "${it.roundToLong()}°" else "--" }) }),
            CarItem("heading", "Yön", {
                val v = num(phone(), "compass")
                Reading(if (v.isFinite()) "${CarBus.compassLabel(v)} ${v.roundToLong()}°" else "--", color = DashPaint.CYAN)
            }),
            CarItem("altitude", "Rakım", {
                val ph = phone()
                val gps = num(ph, "alt")
                val baro = num(ph, "baroAltitude")
                if (gps.isFinite()) Reading(whole(gps), "m", caption = "GPS") else Reading(whole(baro), "m", caption = if (baro.isFinite()) "barometre" else null)
            }),
            CarItem("pressure", "Basınç", { Reading(num(phone(), "pressure").let { if (it.isFinite()) String.format(Locale.ROOT, "%.1f", it) else "--" }, "hPa") }),
            CarItem("gps_acc", "GPS doğruluğu", { Reading(whole(num(phone(), "accuracy")), "m") }),
            CarItem("ride_time", "Kayıt süresi", {
                val ph = phone()
                if (ph == null || !ph.optBoolean("riding")) Reading("--", caption = "kayıt yok") else {
                    val sec = ((System.currentTimeMillis() - ph.optLong("rideStart")) / 1000).coerceAtLeast(0)
                    Reading(String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60), color = DashPaint.RED)
                }
            }),
            CarItem("ride_km", "Kayıt mesafesi", {
                val ph = phone()
                if (ph == null || !ph.optBoolean("riding")) Reading("--", "km")
                else Reading(String.format(Locale.ROOT, "%.1f", ph.optDouble("rideDistance", 0.0)), "km")
            }),
            CarItem("rpm", "Devir", {
                val v = num(obd(), "rpm")
                Reading(whole(v), "dev/dk", if (v >= CarBus.redline(app)) DashPaint.RED else DashPaint.TEXT)
            }),
            CarItem("rpm_bar", "Devir + çubuk", wide = true) { c, r, p ->
                val o = obd()
                if (o == null) {
                    val state = CarBus.obdState()
                    p.message(c, r, if (state == "connecting" || state == "scanning") "OBD bağlanıyor…" else "OBD bağlı değil",
                        if (r.height() > 120 * p.s) "Telefondaki Kiriko Panel'den bağlanın" else null)
                } else {
                    val red = CarBus.redline(app)
                    p.rpmBox(c, r, num(o, "rpm").takeIf { it.isFinite() }, red.toDouble(), CarBus.rpmScale(red).toDouble())
                }
            },
            CarItem("obd_speed", "Hız (OBD)", obdValue("vehicleSpeed", "km/h")),
            CarItem("coolant", "Su sıcaklığı", obdValue("engineTemp", "°C", 105.0)),
            CarItem("throttle", "Gaz kelebeği", obdValue("throttle", "%")),
            CarItem("load", "Motor yükü", obdValue("load", "%")),
            CarItem("fuel", "Yakıt", {
                val v = num(obd(), "fuelLevel")
                Reading(whole(v), "%", if (v < 15) DashPaint.AMBER else DashPaint.TEXT)
            }),
            CarItem("mil", "Arıza lambası", {
                val o = obd()
                when {
                    o == null -> Reading("--")
                    o.optBoolean("mil") -> Reading("YANIYOR", color = DashPaint.RED, caption = "${o.optInt("dtcCount")} kod", captionColor = DashPaint.RED)
                    else -> Reading("Yok", color = DashPaint.GREEN)
                }
            }),
        )
    }
}
