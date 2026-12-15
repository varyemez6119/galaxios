package com.kiriko.dash

import android.content.Context
import android.os.SystemClock
import com.kiriko.dash.watch.WatchLink
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Kiriko Panel on the Galaxy Watch: lean ring, speed, lean, RPM / G. While the watch app is
 * open the phone sensors run as for the car screen. Vibrations: shift point (OBD RPM at 90 %
 * of the redline), a new lean record during a ride or car-screen session, MIL on.
 */
object PanelWatch : WatchLink.Source {
    private lateinit var app: Context
    private var shiftArmed = true
    private var recL = 0.0
    private var recR = 0.0
    private var recAt = 0L
    private var lastMil = false

    @JvmStatic fun ensure(context: Context) {
        app = context.applicationContext
        WatchLink.start(app, this)
    }

    override fun open(open: Boolean) = RideEngine.get(app).setWatchActive(open)

    private fun num(o: JSONObject?, key: String) = if (o == null || o.isNull(key)) Double.NaN else o.optDouble(key)
    private fun whole(v: Double) = if (v.isFinite()) v.roundToLong().toString() else "--"
    private fun leanText(v: Double): String {
        if (!v.isFinite()) return "--"
        val n = abs(v).roundToLong()
        return (if (n == 0L) "" else if (v < 0) "SOL " else "SAĞ ") + "$n°"
    }
    private fun leanColor(v: Double) = when { abs(v) >= 45 -> WatchLink.RED; abs(v) >= 30 -> WatchLink.AMBER; else -> WatchLink.TEXT }

    override fun live(): JSONObject {
        val o = JSONObject().put("title", "Kiriko Panel")
        val ph = CarBus.phone
        if (ph == null) return o.put("ok", false).put("msg", "Sensörler başlıyor…\nTelefonda Kiriko Panel")
        val obd = CarBus.obd()
        val fix = !ph.isNull("lat")
        val riding = ph.optBoolean("riding")
        o.put("ok", true)
            .put("status", (if (fix) "GPS ✓" else "GPS aranıyor") + if (riding) "  ● KAYIT" else "")
            .put("statusColor", if (riding) WatchLink.RED else if (fix) WatchLink.GREEN else WatchLink.AMBER)
        val lean = num(ph, "lean")
        val maxL = num(ph, "maxLeanLeft")
        val maxR = num(ph, "maxLeanRight")
        o.put("ring", JSONObject().put("type", "lean").put("value", if (lean.isFinite()) lean else 0.0)
            .put("maxL", if (maxL.isFinite()) maxL else 0.0).put("maxR", if (maxR.isFinite()) maxR else 0.0))
        val speed = if (fix) ph.optDouble("speed", 0.0) else num(obd, "vehicleSpeed")
        o.put("big", whole(speed)).put("bigColor", if (speed.isFinite()) WatchLink.TEXT else WatchLink.MUTED).put("unit", "km/h")
        o.put("sub", leanText(lean)).put("subColor", leanColor(lean))
        val g = num(ph, "gForce")
        val gText = if (g.isFinite()) String.format(Locale.ROOT, "%.2f", g) else "--"
        val alt = num(ph, "alt").takeIf { it.isFinite() } ?: num(ph, "baroAltitude")
        val pairs = JSONArray()
        if (obd != null) {
            val rpm = num(obd, "rpm")
            pairs.put(WatchLink.pair("Devir", whole(rpm), if (rpm >= CarBus.redline(app)) WatchLink.RED else WatchLink.TEXT))
            val cool = num(obd, "engineTemp")
            pairs.put(WatchLink.pair("Su", if (cool.isFinite()) "${whole(cool)}°" else "--", if (cool >= 105) WatchLink.RED else WatchLink.TEXT))
        } else {
            pairs.put(WatchLink.pair("G", gText))
            pairs.put(WatchLink.pair("Rakım", if (alt.isFinite()) "${whole(alt)} m" else "--"))
        }
        o.put("pairs", pairs)
        o.put("page2", JSONArray()
            .put(WatchLink.pair("Maks sol", leanText(-abs(maxL)), WatchLink.ORANGE))
            .put(WatchLink.pair("Maks sağ", leanText(abs(maxR)), WatchLink.ORANGE))
            .put(WatchLink.pair("G", gText))
            .put(if (obd != null) WatchLink.pair("Yakıt", num(obd, "fuelLevel").let { if (it.isFinite()) "%${whole(it)}" else "--" })
                else WatchLink.pair("Rakım", if (alt.isFinite()) "${whole(alt)} m" else "--")))
        return o
    }

    override fun events(): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        val obd = CarBus.obd()
        val rpm = num(obd, "rpm")
        val red = CarBus.redline(app).toDouble()
        if (rpm.isFinite()) {
            if (shiftArmed && rpm >= red * 0.9) { out += WatchLink.event("shift", "Vites: ${whole(rpm)} dev/dk"); shiftArmed = false }
            else if (rpm < red * 0.8) shiftArmed = true
        }
        val mil = obd?.optBoolean("mil") == true
        if (mil && !lastMil) out += WatchLink.event("long", "Arıza lambası yandı")
        lastMil = mil

        val ph = CarBus.phone ?: return out
        val l = abs(num(ph, "maxLeanLeft")).takeIf { it.isFinite() } ?: 0.0
        val r = abs(num(ph, "maxLeanRight")).takeIf { it.isFinite() } ?: 0.0
        val now = SystemClock.elapsedRealtime()
        if (l < recL - 1 || r < recR - 1) { recL = l; recR = r }          // records were reset
        val side = when { l >= 20 && l > recL + 1 -> "SOL ${l.roundToLong()}°"; r >= 20 && r > recR + 1 -> "SAĞ ${r.roundToLong()}°"; else -> null }
        if (side != null && now - recAt > 3000) { out += WatchLink.event("tap", "Yatış rekoru: $side"); recAt = now; recL = l; recR = r }
        return out
    }
}
