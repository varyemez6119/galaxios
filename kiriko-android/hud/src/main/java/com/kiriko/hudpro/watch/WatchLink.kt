package com.kiriko.hudpro.watch

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONArray
import org.json.JSONObject

/**
 * Phone side of the Kiriko watch app (Galaxy Watch / Wear OS). The watch says hello every
 * few seconds while its screen is open; meanwhile live readings go out twice a second.
 * Alert events (vibrations) go out whenever the source has one, watch app open or not.
 */
object WatchLink {
    const val LIVE = "/kiriko/live"
    const val ALERT = "/kiriko/alert"
    const val HELLO = "/kiriko/hello"
    const val HEART = "/kiriko/hr"

    interface Source {
        /** The watch app opened (true) or closed (false): start or stop what feeds [live]. */
        fun open(open: Boolean)
        /** What the watch shows; see GaugeView on the watch for the fields. */
        fun live(): JSONObject
        /** One-off events since the last call: {"kind": "shift" | "tap" | "alarm" | "long", "text"}. */
        fun events(): List<JSONObject>
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private var source: Source? = null
    @Volatile private var lastHello = 0L
    private var wasOpen = false
    private var nodes: List<Node> = emptyList()
    private var nodesAt = -60_000L

    private val loop = object : Runnable {
        override fun run() {
            try { tick() } catch (e: Exception) { android.util.Log.w("KirikoWatch", "watch link", e) }
            main.postDelayed(this, 500)
        }
    }

    /** Starts the bridge once per process. */
    fun start(context: Context, src: Source) {
        main.post {
            if (source != null) return@post
            app = context.applicationContext
            source = src
            main.post(loop)
        }
    }

    fun hello() { lastHello = SystemClock.elapsedRealtime() }

    @Volatile private var bpm = 0
    @Volatile private var bpmAt = 0L
    @Volatile private var bpmMax = 0

    /** {"hr": beats per minute} from the watch's heart sensor (HeartService, every 2 s). */
    fun heart(data: ByteArray) {
        val hr = try { JSONObject(String(data)).optInt("hr", 0) } catch (_: Exception) { 0 }
        if (hr in 30..230) {
            if (hr != bpm) android.util.Log.d("KirikoWatch", "nabız $hr")
            bpm = hr; bpmAt = SystemClock.elapsedRealtime()
            if (hr > bpmMax) bpmMax = hr
        }
    }

    /** Last pulse from the watch, 0 when none came in the last 15 s. */
    fun heartRate(): Int = if (SystemClock.elapsedRealtime() - bpmAt < 15_000) bpm else 0

    /** Highest pulse since the app started. */
    fun heartMax(): Int = bpmMax

    private fun tick() {
        val src = source ?: return
        val now = SystemClock.elapsedRealtime()
        val open = now - lastHello < 8000
        if (open != wasOpen) { wasOpen = open; src.open(open) }
        if (now - nodesAt > 30_000 || nodes.isEmpty() && now - nodesAt > 5_000) {
            nodesAt = now
            Wearable.getNodeClient(app).connectedNodes.addOnSuccessListener { nodes = it }
        }
        val events = src.events()
        if (nodes.isEmpty()) return
        events.forEach { send(ALERT, it) }
        if (open) send(LIVE, src.live())
    }

    private fun send(path: String, o: JSONObject) {
        val client = Wearable.getMessageClient(app)
        val bytes = o.toString().toByteArray()
        nodes.forEach { client.sendMessage(it.id, path, bytes) }
    }

    // ---- helpers for sources ----
    const val TEXT = 0xFFF2F3F5.toInt()
    const val MUTED = 0xFF8A8A8E.toInt()
    const val CYAN = 0xFF00D1FF.toInt()
    const val ORANGE = 0xFFFF6A1A.toInt()
    const val RED = 0xFFEF4444.toInt()
    const val AMBER = 0xFFF59E0B.toInt()
    const val GREEN = 0xFF22C55E.toInt()

    fun pair(label: String, value: String, color: Int = TEXT): JSONArray = JSONArray().put(label).put(value).put(color)
    fun event(kind: String, text: String): JSONObject = JSONObject().put("kind", kind).put("text", text)
}

/** Wakes the phone app when the watch app opens (also with the phone app closed). */
class WatchHello : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            WatchLink.HEART -> WatchLink.heart(event.data ?: ByteArray(0))
            WatchLink.HELLO -> {
                AppWatchSource.ensure(applicationContext)
                WatchLink.hello()
            }
        }
    }
}
