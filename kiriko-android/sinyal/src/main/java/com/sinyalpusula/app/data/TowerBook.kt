package com.sinyalpusula.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Ölçümlerden yeri bulunan bir kule. */
data class SavedTower(
    val site: String,
    val lat: Double,
    val lon: Double,
    val radiusM: Int,
    val samples: Int,
    val timeMs: Long,
)

/**
 * Tahmini güvenilir hale gelen kuleleri kalıcı tutar (files/towers.json).
 * Böylece o kuleye bağlı değilken de haritada görünürler ve uygulama açılır açılmaz kullanılır.
 */
object TowerBook {

    private var file: File? = null
    private val towers = LinkedHashMap<String, SavedTower>()

    @Synchronized
    fun init(context: Context) {
        if (file != null) return
        val f = File(context.applicationContext.filesDir, "towers.json")
        file = f
        if (!f.exists()) return
        runCatching {
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val t = SavedTower(o.getString("site"), o.getDouble("lat"), o.getDouble("lon"),
                    o.getInt("r"), o.getInt("n"), o.getLong("t"))
                towers[t.site] = t
            }
        }
    }

    @Synchronized
    fun all(): List<SavedTower> = towers.values.toList()

    @Synchronized
    fun get(site: String): SavedTower? = towers[site]

    /** Yeni tahmin öncekinden daha kesinse (ya da daha çok ölçüme dayanıyorsa) kaydeder. */
    @Synchronized
    fun offer(site: String, e: EstimatedTower): Boolean {
        if (!e.usable) return false
        val old = towers[site]
        val r = e.radiusM.toInt()
        if (old != null && old.radiusM < r && old.samples >= e.samples) return false
        towers[site] = SavedTower(site, e.lat, e.lon, r, e.samples, System.currentTimeMillis())
        write()
        return true
    }

    @Synchronized
    fun clear() {
        towers.clear()
        file?.delete()
    }

    private fun write() {
        val arr = JSONArray()
        towers.values.forEach { t ->
            arr.put(JSONObject().put("site", t.site).put("lat", t.lat).put("lon", t.lon)
                .put("r", t.radiusM).put("n", t.samples).put("t", t.timeMs))
        }
        file?.writeText(arr.toString())
    }
}
