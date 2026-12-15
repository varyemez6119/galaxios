package com.kiriko.sensorpro.watch

import android.content.Context
import android.os.SystemClock
import com.kiriko.sensorpro.SensorApp
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * KIRIKO SENSOR PRO on the Galaxy Watch: artificial horizon with speed and lean, a G circle,
 * records. While the watch app is
 * open the phone sensors run as for the screen. Vibration: a new lean record (≥ 20°).
 */
internal object AppWatchSource : WatchLink.Source {
    private lateinit var app: Context
    private var attached = false
    private var recL = 0f
    private var recR = 0f
    private var recAt = 0L

    fun ensure(context: Context) {
        app = context.applicationContext
        WatchLink.start(app, this)
    }

    private val session get() = (app as SensorApp).session

    override fun open(open: Boolean) {
        if (open && !attached) { session.attachScreen(); attached = true }
        else if (!open && attached) { session.detachScreen(); attached = false }
    }

    private fun leanText(v: Float): String {
        if (!v.isFinite()) return "--"
        val n = abs(v).roundToInt()
        return (if (n == 0) "" else if (v < 0) "SOL " else "SAĞ ") + "$n°"
    }
    private fun num(v: Float) = if (v.isFinite()) v.toDouble() else 0.0
    private fun g(v: Float) = if (v.isFinite()) String.format(Locale.ROOT, "%.2f", abs(v)) else "--"

    override fun live(): JSONObject {
        val t = session.telemetry
        val s = t.sensors
        val o = JSONObject().put("title", "Sensor Pro")
        if (!s.sensorReady) return o.put("ok", false).put("msg", "Sensörler başlıyor…\nTelefonda KIRIKO SENSOR PRO")
        val fix = t.gps.fix
        val rec = t.rides.active != null
        o.put("ok", true)
            .put("status", (if (fix != null) "GPS ✓" else "GPS aranıyor") + if (rec) "  ● KAYIT" else "")
            .put("statusColor", if (rec) WatchLink.RED else if (fix != null) WatchLink.GREEN else WatchLink.AMBER)
        val lean = s.roll
        // Own look on the watch: artificial horizon + G circle (Kiriko Panel uses the lean ring).
        o.put("horizon", JSONObject().put("roll", num(lean)).put("pitch", num(s.pitch)))
        o.put("gball", JSONObject().put("lat", num(s.lateralG)).put("lon", num(s.longitudinalG))
            .put("pLat", num(s.peaks.lateralG)).put("pAcc", num(s.peaks.accelG)).put("pBrk", num(s.peaks.brakeG)))
        val speed = fix?.takeIf { it.hasSpeed() }?.speed?.times(3.6f)
        o.put("big", speed?.roundToInt()?.toString() ?: "--").put("bigColor", if (speed != null) WatchLink.TEXT else WatchLink.MUTED).put("unit", "km/h")
        o.put("sub", leanText(lean)).put("subColor", when { abs(lean) >= 45 -> WatchLink.RED; abs(lean) >= 30 -> WatchLink.AMBER; else -> WatchLink.TEXT })
        o.put("pairs", JSONArray().put(WatchLink.pair("Eğim", if (s.pitch.isFinite()) "${s.pitch.roundToInt()}°" else "--"))
            .put(WatchLink.pair("Rakım", if (t.altitude.isFinite()) "${t.altitude.roundToInt()} m" else "--")))
        o.put("page2", JSONArray()
            .put(WatchLink.pair("Maks sol", leanText(-abs(s.peaks.leanLeft)), WatchLink.ORANGE))
            .put(WatchLink.pair("Maks sağ", leanText(abs(s.peaks.leanRight)), WatchLink.ORANGE))
            .put(WatchLink.pair("Basınç", if (s.pressure.isFinite()) String.format(Locale.ROOT, "%.0f hPa", s.pressure) else "--"))
            .put(WatchLink.pair("Telefon ısısı", if (s.batteryTemperature.isFinite()) "${s.batteryTemperature.roundToInt()}°C" else "--")))
        return o
    }

    override fun events(): List<JSONObject> {
        if (!this::app.isInitialized) return emptyList()
        val p = session.telemetry.sensors.peaks
        val l = abs(p.leanLeft).takeIf { it.isFinite() } ?: 0f
        val r = abs(p.leanRight).takeIf { it.isFinite() } ?: 0f
        if (l < recL - 1 || r < recR - 1) { recL = l; recR = r }          // records were reset
        val side = when { l >= 20 && l > recL + 1 -> "SOL ${l.roundToInt()}°"; r >= 20 && r > recR + 1 -> "SAĞ ${r.roundToInt()}°"; else -> null }
        val now = SystemClock.elapsedRealtime()
        if (side == null || now - recAt < 3000) return emptyList()
        recAt = now; recL = l; recR = r
        return listOf(WatchLink.event("tap", "Yatış rekoru: $side"))
    }
}
