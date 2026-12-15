package com.kiriko.hudpro.nav

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.cos
import kotlin.math.sqrt

data class LatLon(val lat: Double, val lon: Double)

/** Mini haritada gösterilen rota çizgisi (GPX/KML dosyasından veya sürüş kaydından). */
data class Route(
    val name: String,
    val points: List<LatLon>,
    val source: String
) {
    /** Her noktaya kadar rotanın kümülatif uzunluğu (m). */
    val cumulative: DoubleArray by lazy {
        val out = DoubleArray(points.size)
        for (i in 1 until points.size) out[i] = out[i - 1] + distance(points[i - 1], points[i])
        out
    }
    val totalM: Double get() = cumulative.lastOrNull() ?: 0.0

    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("source", source)
        .put("points", JSONArray().apply { points.forEach { put(JSONArray().put(it.lat).put(it.lon)) } })

    companion object {
        fun fromJson(o: JSONObject): Route {
            val a = o.optJSONArray("points") ?: JSONArray()
            return Route(
                o.optString("name"),
                (0 until a.length()).map { val p = a.getJSONArray(it); LatLon(p.getDouble(0), p.getDouble(1)) },
                o.optString("source")
            )
        }

        private fun file(context: Context) = File(context.filesDir, "route.json")
        fun save(context: Context, route: Route?) {
            if (route == null) file(context).delete() else file(context).writeText(route.toJson().toString())
        }
        fun load(context: Context): Route? = runCatching { fromJson(JSONObject(file(context).readText())) }.getOrNull()
    }
}

/** İki nokta arası mesafe (m), kısa mesafeler için yeterli eşdikdörtgen yaklaşımı. */
fun distance(a: LatLon, b: LatLon): Double {
    val k = cos(Math.toRadians((a.lat + b.lat) / 2))
    val dx = (b.lon - a.lon) * k * 111_320.0
    val dy = (b.lat - a.lat) * 110_540.0
    return sqrt(dx * dx + dy * dy)
}
