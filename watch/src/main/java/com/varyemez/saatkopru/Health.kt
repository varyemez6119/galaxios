package com.varyemez.saatkopru

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * Nabız ve adımları ölçer, iPhone'a gönderilene kadar saklar.
 * Nabız 10 dakikada bir yaklaşık yarım dakika ölçülür; adım sayacı sürekli açıktır.
 */
class Health(context: Context) {

    private val sensors = context.getSystemService(SensorManager::class.java)
    private val prefs = context.getSharedPreferences("health", Context.MODE_PRIVATE)
    private var hrListener: SensorEventListener? = null

    private val stepListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) = onStepCounter(e.values[0].toLong())
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    fun start() {
        sensors.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)?.let {
            runCatching {
                sensors.registerListener(stepListener, it, SensorManager.SENSOR_DELAY_NORMAL, 60_000_000)
            }
        }
        AppState.stepsToday.value = todaySteps()
    }

    fun stop() {
        runCatching { sensors.unregisterListener(stepListener) }
        stopHeartRate()
    }

    /** Nabzı en fazla 40 sn ölçer; geçerli ilk okumadan sonra 10 sn daha bekleyip sonuncuyu kaydeder. */
    fun measureHeartRate(onDone: () -> Unit) {
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_HEART_RATE) ?: return onDone()
        stopHeartRate()
        var last = 0
        var firstAt = 0L
        val start = System.currentTimeMillis()
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val bpm = e.values[0].toInt()
                val now = System.currentTimeMillis()
                if (bpm in 30..230 && e.accuracy >= SensorManager.SENSOR_STATUS_ACCURACY_LOW) {
                    last = bpm
                    if (firstAt == 0L) firstAt = now
                }
                val done = (firstAt != 0L && now - firstAt > 10_000) || now - start > 40_000
                if (done) {
                    stopHeartRate()
                    if (last > 0) {
                        AppState.heartRate.value = last
                        add("hr", JSONArray().put(now / 1000).put(last))
                    }
                    onDone()
                }
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        hrListener = listener
        val ok = runCatching { sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL) }.getOrDefault(false)
        if (!ok) { hrListener = null; onDone() }
    }

    private fun stopHeartRate() {
        hrListener?.let { runCatching { sensors.unregisterListener(it) } }
        hrListener = null
    }

    private fun onStepCounter(counter: Long) {
        val now = System.currentTimeMillis()
        val lastCounter = prefs.getLong("counter", -1)
        val lastTime = prefs.getLong("counterTime", now)
        prefs.edit().putLong("counter", counter).putLong("counterTime", now).apply()
        if (lastCounter < 0) return
        // Saat yeniden başlarsa sayaç sıfırlanır
        val delta = if (counter >= lastCounter) counter - lastCounter else counter
        if (delta <= 0 || delta > 50_000) return
        add("steps", JSONArray().put(lastTime / 1000).put(now / 1000).put(delta))
        val day = dayKey()
        val today = if (prefs.getString("day", "") == day) prefs.getInt("today", 0) else 0
        prefs.edit().putString("day", day).putInt("today", today + delta.toInt()).apply()
        AppState.stepsToday.value = today + delta.toInt()
    }

    private fun todaySteps() = if (prefs.getString("day", "") == dayKey()) prefs.getInt("today", 0) else 0

    private fun dayKey(): String {
        val c = Calendar.getInstance()
        return "${c.get(Calendar.YEAR)}-${c.get(Calendar.DAY_OF_YEAR)}"
    }

    @Synchronized
    private fun add(kind: String, record: JSONArray) {
        val list = JSONArray(prefs.getString(kind, "[]"))
        list.put(record)
        // En fazla ~2 haftalık kayıt
        val trimmed = if (list.length() > 3000) JSONArray().also { t ->
            for (i in list.length() - 3000 until list.length()) t.put(list.get(i))
        } else list
        prefs.edit().putString(kind, trimmed.toString()).apply()
    }

    /** iPhone'a gidecek bekleyen kayıtlar. */
    @Synchronized
    fun pending(): JSONObject? {
        val hr = JSONArray(prefs.getString("hr", "[]"))
        val steps = JSONArray(prefs.getString("steps", "[]"))
        if (hr.length() == 0 && steps.length() == 0) return null
        // Bir mesajda en fazla 200 kayıt; kalanı onaydan sonra gider
        fun head(a: JSONArray) = JSONArray().also { for (i in 0 until minOf(200, a.length())) it.put(a.get(i)) }
        return JSONObject().put("t", "health").put("hr", head(hr)).put("steps", head(steps))
    }

    /** iPhone kaydettiğini bildirdi: gönderilenleri sil. */
    @Synchronized
    fun acknowledge(hrCount: Int, stepCount: Int) {
        fun drop(kind: String, n: Int) {
            val a = JSONArray(prefs.getString(kind, "[]"))
            val rest = JSONArray()
            for (i in n until a.length()) rest.put(a.get(i))
            prefs.edit().putString(kind, rest.toString()).apply()
        }
        drop("hr", hrCount)
        drop("steps", stepCount)
    }
}
