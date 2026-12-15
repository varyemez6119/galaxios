package com.kiriko.obd

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.kiriko.obd.car.AppCarCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Sends live readings to the Kiriko OBD watch app (Galaxy Watch / Wear OS) twice a second
 * while an adapter is connected, and one-off alert events (shift point, new warning, MIL on)
 * that make the watch vibrate even when its app is closed. Needs nothing on the phone UI.
 */
object WatchBridge {
    const val LIVE = "/obd/live"
    const val ALERT = "/obd/alert"

    @Volatile private var started = false
    private var nodes: List<Node> = emptyList()
    private var nodesAt = 0L
    private var wasConnected = false
    private var shiftArmed = true
    private var lastAlerts = emptySet<String>()
    private var lastMil = false

    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            while (true) {
                try { tick(app) } catch (_: Exception) { /* no watch, Play services missing, … */ }
                delay(500)
            }
        }
    }

    private fun tick(context: Context) {
        val st = ObdEngine.state.value
        val connected = st.connected
        if (!connected && !wasConnected) return          // idle: nothing to send
        val now = System.currentTimeMillis()
        if (now - nodesAt > 30_000 || nodes.isEmpty() && now - nodesAt > 5_000) {
            nodes = Tasks.await(Wearable.getNodeClient(context).connectedNodes, 5, TimeUnit.SECONDS)
            nodesAt = now
        }
        if (nodes.isEmpty()) { wasConnected = connected; return }

        send(context, LIVE, live(st).toString())
        if (connected) events(st).forEach { send(context, ALERT, it.toString()) }
        else { shiftArmed = true; lastAlerts = emptySet(); lastMil = false }
        wasConnected = connected
    }

    private fun send(context: Context, path: String, json: String) {
        val client = Wearable.getMessageClient(context)
        nodes.forEach { client.sendMessage(it.id, path, json.toByteArray()) }
    }

    private fun live(st: ObdState): JSONObject {
        val o = JSONObject()
            .put("conn", st.conn.name)
            .put("adapter", st.adapter)
            .put("red", AppCarCatalog.redline(st))
        fun put(key: String, v: Double?) { if (v != null && v.isFinite()) o.put(key, v) }
        put("rpm", st.v(Pids.RPM))
        put("speed", st.v(Pids.SPEED))
        put("coolant", st.v(Pids.COOLANT))
        put("intake", st.v(Pids.INTAKE))
        put("oil", st.v(Pids.OIL))
        put("throttle", st.v(Pids.THROTTLE))
        put("fuel", st.v(Pids.FUEL_LEVEL))
        put("volt", st.voltage)
        st.v(Pids.MAP)?.let { put("boost", (it - (st.v(Pids.BARO) ?: 101.3)) / 100.0) }
        st.mil?.let { o.put("mil", it) }
        o.put("codes", (st.stored.orEmpty() + st.pending.orEmpty()).distinct().size)
        o.put("alerts", JSONArray(st.alerts))
        return o
    }

    /** Edge-triggered events: each fires once until the condition clears. */
    private fun events(st: ObdState): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        val rpm = st.v(Pids.RPM)
        val red = AppCarCatalog.redline(st)
        if (rpm != null) {
            if (shiftArmed && rpm >= red * 0.9) { out += event("shift", "Vites: ${rpm.toInt()} dev/dk"); shiftArmed = false }
            else if (rpm < red * 0.8) shiftArmed = true
        }
        val alerts = st.alerts.toSet()
        (alerts - lastAlerts).forEach { out += event("alarm", it) }
        lastAlerts = alerts
        val mil = st.mil == true
        if (mil && !lastMil) out += event("mil", "Arıza lambası yandı")
        lastMil = mil
        return out
    }

    private fun event(kind: String, text: String) = JSONObject().put("kind", kind).put("text", text)
}
