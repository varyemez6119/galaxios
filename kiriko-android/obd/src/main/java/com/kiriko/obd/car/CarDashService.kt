package com.kiriko.obd.car

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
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
import com.kiriko.obd.BleTransport
import com.kiriko.obd.ClassicTransport
import com.kiriko.obd.Conn
import com.kiriko.obd.Dtc
import com.kiriko.obd.ObdEngine
import com.kiriko.obd.ObdState
import com.kiriko.obd.Pids
import com.kiriko.obd.Profile
import com.kiriko.obd.R
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** Android Auto entry. Side-loaded, so any host may bind (the screen only shows the rider's own readings). */
class CarDashService : CarAppService() {
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    override fun onCreateSession(sessionInfo: SessionInfo): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen {
            ObdEngine.init(carContext)
            return ObdCarScreen(carContext)
        }
    }
}

/** The rider's pages (edited on the phone under "Araç ekranı") with a status row and alert banner. */
internal class ObdCarScreen(context: CarContext) : SlotDashScreen(context) {

    override fun onActive(active: Boolean) {}

    override fun extraActions(): List<Action> = listOf(
        iconAction(R.drawable.ic_car_link) {
            val s = ObdEngine.state.value
            if (s.conn != Conn.IDLE) { ObdEngine.disconnect("Araç ekranından kesildi."); toast("OBD bağlantısı kesildi.") }
            else toast(reconnect(carContext))
            invalidate()
        },
        iconAction(R.drawable.ic_car_reset) { ObdEngine.resetTrip(); toast("Yolculuk sayaçları sıfırlandı.") },
    )

    override fun render(canvas: Canvas, area: RectF, page: Int) {
        p.begin(area)
        val s = p.s
        val st = ObdEngine.state.value
        var x = p.clock(canvas, area)
        x = when (st.conn) {
            Conn.CONNECTED -> p.status(canvas, x, area, "OBD ✓ ${st.adapter}".trim(), DashPaint.GREEN)
            Conn.CONNECTING -> p.status(canvas, x, area, "OBD bağlanıyor…", DashPaint.AMBER)
            Conn.IDLE -> p.status(canvas, x, area, "OBD bağlı değil", DashPaint.MUTED)
        }
        st.voltage?.let { p.status(canvas, x, area, String.format("%.1f V", it), if (it < 12.0) DashPaint.AMBER else DashPaint.CYAN) }

        val top = area.top + 44 * s
        var bottom = area.bottom - 8 * s
        if (st.alerts.isNotEmpty()) {
            p.panel(canvas, area.left + 12 * s, bottom - 44 * s, area.right - 12 * s, bottom, 0xFF5A1414.toInt())
            p.fitText(canvas, "⚠ " + st.alerts.joinToString("  ·  "), area.centerX(), bottom - 14 * s, 24 * s,
                area.width() - 48 * s, DashPaint.TEXT)
            bottom -= 54 * s
        }
        if (!st.connected) {
            val hint = if (st.conn == Conn.CONNECTING) st.message.ifEmpty { "Adaptör aranıyor…" }
                else "Sağ üstteki 🔗 düğmesi son kullanılan adaptöre bağlanır"
            p.message(canvas, RectF(area.left, top, area.right, bottom), if (st.conn == Conn.CONNECTING) "Bağlanıyor…" else "OBD bağlı değil", hint)
            return
        }
        drawSlots(canvas, area.left + 12 * s, top, area.right - 12 * s, bottom)
    }

    companion object {
        /** Reconnects to the adapter last used on the phone; returns a message for the car screen. */
        @SuppressLint("MissingPermission")
        fun reconnect(context: Context): String {
            val prefs = context.getSharedPreferences("obd", Context.MODE_PRIVATE)
            val profile = Profile.entries.getOrElse(prefs.getInt("profile", 0)) { Profile.CAR }
            val protocol = prefs.getInt("protocol", 0)
            return try {
                when (prefs.getString("last_kind", null)) {
                    "wifi" -> {
                        ObdEngine.connectWifi(prefs.getString("host", "192.168.0.10")!!, prefs.getInt("port", 35000), profile, protocol)
                        "Wi-Fi adaptöre bağlanılıyor…"
                    }
                    "bt", "ble" -> {
                        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager?)?.adapter
                        if (adapter == null || !adapter.isEnabled) return "Telefonun Bluetooth'u kapalı."
                        val device = adapter.getRemoteDevice(prefs.getString("last_bt", null) ?: return "Kayıtlı adaptör yok.")
                        val ble = prefs.getString("last_kind", null) == "ble"
                        ObdEngine.connect(if (ble) BleTransport(context, device) else ClassicTransport(device), profile, protocol)
                        "${device.name ?: device.address} adaptörüne bağlanılıyor…"
                    }
                    "demo" -> { ObdEngine.connectDemo(profile); "Demo modu başladı." }
                    else -> "Önce telefondaki Kiriko OBD'den adaptöre bir kez bağlanın."
                }
            } catch (_: SecurityException) {
                "Bluetooth izni yok: telefonda Kiriko OBD'yi açıp izin verin."
            } catch (_: IllegalArgumentException) {
                "Kayıtlı adaptör adresi geçersiz."
            }
        }
    }
}

/** Everything a Kiriko OBD box can show. */
internal object AppCarCatalog {
    private val st: ObdState get() = ObdEngine.state.value

    fun defaults() = listOf(
        CarPage("Gösterge", "two4", listOf("rpm_bar", "speed", "coolant", "throttle", "load", "consumption")),
        CarPage("Arıza", "one", listOf("faults")),
        CarPage("Yolculuk", "six", listOf("trip_km", "trip_time", "trip_fuel", "trip_avg", "max_speed", "max_rpm")),
    )

    @Suppress("UNUSED_PARAMETER")
    fun items(context: Context): List<CarItem> {
        fun pid(id: Int, digits: Int = 0) = ObdEngine.state.value.v(id)?.let { String.format("%.${digits}f", it) } ?: "--"
        fun temp(id: Int, hot: Double) = { val v = st.v(id); Reading(pid(id), "°C", if (v != null && v >= hot) DashPaint.RED else DashPaint.TEXT) }
        return listOf(
            CarItem("rpm", "Devir", {
                val rpm = st.v(Pids.RPM)
                Reading(rpm?.roundToInt()?.toString() ?: "--", "dev/dk", if (rpm != null && rpm >= redline(st)) DashPaint.RED else DashPaint.TEXT)
            }),
            CarItem("rpm_bar", "Devir + çubuk", wide = true) { c, r, p -> rpmGauge(c, r, p, st) },
            CarItem("speed", "Hız", { Reading(st.v(Pids.SPEED)?.roundToInt()?.toString() ?: "--", "km/h", caption = "OBD") }),
            CarItem("boost", "Turbo basıncı", {
                val map = st.v(Pids.MAP)
                val boost = map?.let { (it - (st.v(Pids.BARO) ?: 101.3)) / 100.0 }
                Reading(boost?.let { String.format("%+.2f", it) } ?: "--", "bar",
                    if (boost != null && boost > 0.05) DashPaint.ORANGE else DashPaint.TEXT,
                    caption = if (boost == null) null else if (boost > 0.05) "BOOST" else "vakum")
            }),
            CarItem("map", "Manifold basıncı", { Reading(pid(Pids.MAP), "kPa") }),
            CarItem("coolant", "Su sıcaklığı", temp(Pids.COOLANT, 105.0)),
            CarItem("intake", "Emme havası", temp(Pids.INTAKE, 60.0)),
            CarItem("oil", "Yağ sıcaklığı", temp(Pids.OIL, 130.0)),
            CarItem("ambient", "Dış hava", { Reading(pid(Pids.AMBIENT), "°C") }),
            CarItem("throttle", "Gaz kelebeği", { Reading(pid(Pids.THROTTLE), "%") }),
            CarItem("load", "Motor yükü", { Reading(pid(Pids.LOAD), "%") }),
            CarItem("timing", "Ateşleme avansı", { Reading(pid(Pids.TIMING, 1), "°") }),
            CarItem("maf", "Hava akışı (MAF)", { Reading(pid(Pids.MAF, 1), "g/s") }),
            CarItem("fuel_level", "Yakıt seviyesi", {
                val v = st.v(Pids.FUEL_LEVEL)
                Reading(pid(Pids.FUEL_LEVEL), "%", if (v != null && v < 15) DashPaint.AMBER else DashPaint.TEXT)
            }),
            CarItem("consumption", "Tüketim", {
                val per100 = st.per100
                if (per100 != null) Reading(String.format("%.1f", per100), "L/100", DashPaint.CYAN)
                else Reading(st.fuelRate?.let { String.format("%.1f", it) } ?: "--", "L/sa", DashPaint.CYAN)
            }),
            CarItem("voltage", "Akü voltajı", {
                val v = st.voltage
                Reading(v?.let { String.format("%.1f", it) } ?: "--", "V", if (v != null && v < 12.0) DashPaint.AMBER else DashPaint.CYAN)
            }),
            CarItem("mil", "Arıza lambası", {
                val codes = (st.stored.orEmpty() + st.pending.orEmpty()).distinct().size
                when {
                    st.mil == true -> Reading("YANIYOR", color = DashPaint.RED, caption = "$codes kod", captionColor = DashPaint.RED)
                    st.mil == false -> Reading("Sönük", color = DashPaint.GREEN, caption = if (codes > 0) "$codes kod" else null)
                    else -> Reading("--")
                }
            }),
            CarItem("faults", "Arıza kodları", wide = true) { c, r, p -> faults(c, r, p, st) },
            CarItem("trip_km", "Mesafe", { Reading(String.format("%.1f", st.tripKm), "km") }),
            CarItem("trip_time", "Süre", { Reading(duration(st.tripSeconds)) }),
            CarItem("trip_fuel", "Yakıt (yolculuk)", { Reading(String.format("%.2f", st.tripLiters), "L") }),
            CarItem("trip_avg", "Ortalama", {
                Reading(if (st.tripKm > 0.5) String.format("%.1f", st.tripLiters / st.tripKm * 100) else "--", "L/100", DashPaint.CYAN)
            }),
            CarItem("max_speed", "En yüksek hız", { Reading("${st.maxSpeed.roundToInt()}", "km/h", DashPaint.ORANGE) }),
            CarItem("max_rpm", "En yüksek devir", { Reading("${st.maxRpm.roundToInt()}", "dev/dk", DashPaint.ORANGE) }),
        )
    }

    private fun rpmGauge(c: Canvas, r: RectF, p: DashPaint, st: ObdState) {
        val red = redline(st)
        p.rpmBox(c, r, st.v(Pids.RPM), red, scaleFor(red).toDouble())
    }

    /** MIL state and up to four codes with their description. */
    private fun faults(c: Canvas, r: RectF, p: DashPaint, st: ObdState) {
        val s = p.s
        val codes = (st.stored.orEmpty() + st.pending.orEmpty()).distinct()
        val mil = st.mil == true
        p.fitText(c, if (mil) "ARIZA LAMBASI YANIYOR" else "Arıza lambası sönük", r.left + 16 * s, r.top + 36 * s, 30 * s,
            r.width() - 32 * s, if (mil) DashPaint.RED else DashPaint.GREEN, Paint.Align.LEFT)
        p.fitText(c, when {
            st.scanning -> "Taranıyor…"
            st.stored == null -> "Kodlar henüz okunmadı (telefondan Arızalar › Tara)"
            codes.isEmpty() -> "Kayıtlı arıza kodu yok"
            else -> "${codes.size} kod"
        }, r.left + 16 * s, r.top + 66 * s, 22 * s, r.width() - 32 * s, DashPaint.MUTED, Paint.Align.LEFT)
        var y = r.top + 80 * s
        for (code in codes.take(4)) {
            if (y + 46 * s > r.bottom) break
            p.panel(c, r.left + 8 * s, y, r.right - 8 * s, y + 42 * s, DashPaint.TRACK)
            p.text(c, code, r.left + 20 * s, y + 30 * s, 26f, DashPaint.ORANGE)
            p.fitText(c, Dtc.describe(code), r.left + 134 * s, y + 29 * s, 22 * s, r.width() - 150 * s, DashPaint.TEXT, Paint.Align.LEFT)
            y += 50 * s
        }
    }

    fun redline(st: ObdState): Double {
        val set = ObdEngine.alertConfig.rpmMax
        if (set > 0) return set
        return when (st.profile) { Profile.MOTO -> 10000.0; Profile.HEAVY -> 2500.0; Profile.CAR -> 6500.0 }
    }

    private fun scaleFor(red: Double): Int = max(3000, (ceil(red / 1000.0) * 1000 + if (red >= 9000) 2000 else 1000).toInt())

    private fun duration(sec: Double): String {
        val t = sec.roundToInt()
        return String.format("%d:%02d:%02d", t / 3600, t / 60 % 60, t % 60)
    }
}
