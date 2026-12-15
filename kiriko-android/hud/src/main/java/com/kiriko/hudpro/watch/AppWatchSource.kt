package com.kiriko.hudpro.watch

import android.content.Context
import android.os.SystemClock
import com.kiriko.hudpro.hud.HudSensors
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Kiriko HUD Pro on the Galaxy Watch: RPM ring when OBD is connected (lean ring otherwise),
 * speed (red over the speed limit), lean, RPM / coolant or G / altitude. While the watch app
 * is open the HUD sensors run. Vibrations: shift point (90 % of the RPM limit), speed limit
 * exceeded, new lean record (≥ 20°).
 */
internal object AppWatchSource : WatchLink.Source {
    private lateinit var app: Context
    private var acquired = false
    private var shiftArmed = true
    private var overLimit = false
    private var recL = 0f
    private var recR = 0f
    private var recAt = 0L

    fun ensure(context: Context) {
        app = context.applicationContext
        WatchLink.start(app, this)
    }

    override fun open(open: Boolean) {
        if (open && !acquired) { HudSensors.acquire(app); acquired = true }
        else if (!open && acquired) { HudSensors.release(); acquired = false }
    }

    private fun leanText(v: Float): String {
        val n = abs(v).roundToInt()
        return (if (n == 0) "" else if (v < 0) "SOL " else "SAĞ ") + "$n°"
    }
    private fun num(v: Float?) = if (v != null && v.isFinite()) v.toDouble() else 0.0
    private fun whole(v: Float?) = if (v != null && v.isFinite()) v.roundToInt().toString() else "--"

    override fun live(): JSONObject {
        val d = HudSensors.state.value
        val o = JSONObject().put("title", "HUD Pro")
        if (!d.hasOrientation && d.speedKmh == null) return o.put("ok", false).put("msg", "Sensörler başlıyor…\nTelefonda Kiriko HUD Pro")
        val fix = d.speedKmh != null
        o.put("ok", true)
            .put("status", if (d.obdConnected) "OBD ✓  " + (if (fix) "GPS ✓" else "GPS yok") else if (fix) "GPS ✓" else "GPS aranıyor")
            .put("statusColor", if (fix || d.obdConnected) WatchLink.GREEN else WatchLink.AMBER)
        if (d.obdConnected && d.rpm != null) {
            val red = d.rpmMax.toDouble()
            val max = maxOf(3000.0, Math.ceil(red / 1000.0) * 1000 + if (red >= 9000) 2000 else 1000)
            o.put("ring", JSONObject().put("type", "arc").put("value", num(d.rpm)).put("max", max).put("red", red))
        } else {
            o.put("ring", JSONObject().put("type", "lean").put("value", num(d.roll))
                .put("maxL", num(d.maxLeanLeft)).put("maxR", num(d.maxLeanRight)))
        }
        val speed = d.displaySpeed
        o.put("big", whole(speed)).put("bigColor", if (speed == null) WatchLink.MUTED else if (d.overLimit) WatchLink.RED else WatchLink.TEXT)
            .put("unit", if (d.speedLimit > 0) "km/h · sınır ${d.speedLimit}" else "km/h")
        o.put("sub", if (d.hasOrientation) leanText(d.roll) else "--")
            .put("subColor", when { abs(d.roll) >= 45 -> WatchLink.RED; abs(d.roll) >= 30 -> WatchLink.AMBER; else -> WatchLink.TEXT })
        val pairs = JSONArray()
        if (d.obdConnected) {
            pairs.put(WatchLink.pair("Devir", whole(d.rpm), if ((d.rpm ?: 0f) >= d.rpmMax) WatchLink.RED else WatchLink.TEXT))
            pairs.put(WatchLink.pair("Su", d.coolantC?.let { "${it.roundToInt()}°" } ?: "--", if ((d.coolantC ?: 0f) >= 105) WatchLink.RED else WatchLink.TEXT))
        } else {
            pairs.put(WatchLink.pair("Yanal G", String.format(Locale.ROOT, "%.2f", abs(d.gLateral))))
            pairs.put(WatchLink.pair("Rakım", d.altitude?.let { "${it.roundToInt()} m" } ?: "--"))
        }
        o.put("pairs", pairs)
        o.put("page2", JSONArray()
            .put(WatchLink.pair("Maks sol", leanText(-abs(d.maxLeanLeft)), WatchLink.ORANGE))
            .put(WatchLink.pair("Maks sağ", leanText(abs(d.maxLeanRight)), WatchLink.ORANGE))
            .put(WatchLink.pair("Maks hız", "${d.maxSpeed.roundToInt()}", WatchLink.ORANGE))
            .put(if (d.obdConnected) WatchLink.pair("Akü", d.voltage?.let { String.format(Locale.ROOT, "%.1f V", it) } ?: "--", WatchLink.CYAN)
                else WatchLink.pair("Telefon pili", d.battery?.let { "%$it" } ?: "--")))
        return o
    }

    override fun events(): List<JSONObject> {
        if (!this::app.isInitialized) return emptyList()
        val d = HudSensors.state.value
        val out = mutableListOf<JSONObject>()
        val rpm = d.rpm
        if (d.obdConnected && rpm != null) {
            if (shiftArmed && rpm >= d.rpmMax * 0.9f) { out += WatchLink.event("shift", "Vites: ${rpm.roundToInt()} dev/dk"); shiftArmed = false }
            else if (rpm < d.rpmMax * 0.8f) shiftArmed = true
        }
        if (d.overLimit && !overLimit) out += WatchLink.event("long", "Hız sınırı aşıldı: ${whole(d.displaySpeed)} / ${d.speedLimit}")
        overLimit = d.overLimit
        val l = abs(d.maxLeanLeft)
        val r = abs(d.maxLeanRight)
        if (l < recL - 1 || r < recR - 1) { recL = l; recR = r }          // records were reset
        val side = when { l >= 20 && l > recL + 1 -> "SOL ${l.roundToInt()}°"; r >= 20 && r > recR + 1 -> "SAĞ ${r.roundToInt()}°"; else -> null }
        val now = SystemClock.elapsedRealtime()
        if (side != null && now - recAt > 3000) { out += WatchLink.event("tap", "Yatış rekoru: $side"); recAt = now; recL = l; recR = r }
        return out
    }
}
