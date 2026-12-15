package com.kiriko.aidetect.watch

import android.content.Context
import android.os.SystemClock
import com.kiriko.aidetect.Classes
import com.kiriko.aidetect.L
import com.kiriko.aidetect.car.RadarBus
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Kiriko AI Radar on the Galaxy Watch: last plate read, vehicles and people in view.
 * The camera runs on the phone, so the screen needs the phone app open. A watch-list hit
 * vibrates the watch (three long buzzes) even with the watch app closed.
 */
internal object AppWatchSource : WatchLink.Source {
    private var lastAlarmAt = -1L
    private val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT)

    fun ensure(context: Context) {
        if (lastAlarmAt < 0) lastAlarmAt = RadarBus.alarmAt
        WatchLink.start(context.applicationContext, this)
    }

    override fun open(open: Boolean) { RadarBus.watchActive = open }

    override fun live(): JSONObject {
        val o = JSONObject().put("title", "AI Radar")
        val now = SystemClock.elapsedRealtime()
        val st = RadarBus.stats?.takeIf { now - it.at < 3000 }
            ?: return o.put("ok", false).put("msg", "Kamera kapalı\nTelefonda Kiriko AI Radar'ı aç,\nekranı açık bırak")
        o.put("ok", true).put("status", String.format(Locale.ROOT, "KAMERA ✓  %.0f fps", st.fps)).put("statusColor", WatchLink.GREEN)
        val plates = RadarBus.recent
        val last = plates.firstOrNull()
        if (last == null) {
            o.put("big", "--").put("bigColor", WatchLink.MUTED).put("unit", "son plaka").put("sub", "Henüz plaka yok").put("subColor", WatchLink.MUTED)
        } else {
            val veh = Classes.indexOf(last.vehicle).let { if (it >= 0) L.cap(L.name(it)) else last.vehicle }
            o.put("big", last.text).put("bigColor", if (last.watched) WatchLink.RED else WatchLink.TEXT).put("unit", "son plaka")
                .put("sub", "$veh · ${time.format(Date(last.lastSeen))}").put("subColor", WatchLink.MUTED)
        }
        o.put("pairs", JSONArray().put(WatchLink.pair("Araç", st.vehicles.toString(), WatchLink.CYAN))
            .put(WatchLink.pair("İnsan", st.people.toString(), WatchLink.ORANGE)))
        o.put("page2", JSONArray()
            .put(WatchLink.pair("Okunan", plates.size.toString()))
            .put(WatchLink.pair("Aranan", plates.count { it.watched }.toString(), if (plates.any { it.watched }) WatchLink.RED else WatchLink.TEXT))
            .put(WatchLink.pair("Nesne", st.objects.toString()))
            .put(WatchLink.pair("Hız", String.format(Locale.ROOT, "%.0f fps", st.fps))))
        val alarm = RadarBus.alarm
        if (alarm != null && now - RadarBus.alarmAt < 20_000) o.put("alert", "ARANAN: $alarm")
        return o
    }

    override fun events(): List<JSONObject> {
        val at = RadarBus.alarmAt
        if (at == lastAlarmAt) return emptyList()
        lastAlarmAt = at
        val text = RadarBus.alarm ?: return emptyList()
        return listOf(WatchLink.event("alarm", "ARANAN PLAKA: $text"))
    }
}
