package com.kiriko.hudpro.nav

import android.annotation.SuppressLint
import android.content.Context
import com.kiriko.hudpro.hud.HudSensors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Mini haritada gösterilen rotayı tutar ve GPS konumuna göre rotanın ne kadarının gidildiğini hesaplar
 * (gidilen kısım haritada soluk çizilir). Dönüş talimatı veya sesli yönlendirme yoktur.
 */
@SuppressLint("StaticFieldLeak")
object Navigator {
    val route = MutableStateFlow<Route?>(null)

    /** Rotada gidilen mesafe (m). */
    @Volatile var alongM = 0.0
        private set

    private var app: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var index = 0

    fun init(context: Context) {
        if (app != null) return
        app = context.applicationContext
        route.value = Route.load(context)
        scope.launch {
            HudSensors.state
                .map { it.latitude to it.longitude }
                .distinctUntilChanged()
                .collect { (lat, lon) -> if (lat != null && lon != null) update(LatLon(lat, lon)) }
        }
    }

    fun show(context: Context, newRoute: Route) {
        init(context)
        Route.save(context, newRoute)
        index = 0
        alongM = 0.0
        route.value = newRoute
    }

    fun clear(context: Context) {
        Route.save(context, null)
        route.value = null
        alongM = 0.0
    }

    /** Konuma en yakın rota parçasını bulur (önceki konumun çevresinde, gerekirse tüm rotada). */
    private fun update(pos: LatLon) {
        val r = route.value ?: return
        val pts = r.points
        if (pts.size < 2) return
        val cum = r.cumulative
        var bestI = 0
        var bestT = 0.0
        var bestD = Double.MAX_VALUE
        val k = cos(Math.toRadians(pos.lat)) * 111_320.0
        fun search(from: Int, to: Int) {
            for (i in from..to) {
                val a = pts[i]
                val b = pts[i + 1]
                val ax = (a.lon - pos.lon) * k
                val ay = (a.lat - pos.lat) * 110_540.0
                val dx = (b.lon - pos.lon) * k - ax
                val dy = (b.lat - pos.lat) * 110_540.0 - ay
                val len2 = dx * dx + dy * dy
                val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
                val px = ax + dx * t
                val py = ay + dy * t
                val d = sqrt(px * px + py * py)
                if (d < bestD) { bestD = d; bestI = i; bestT = t }
            }
        }
        search((index - 30).coerceAtLeast(0), (index + 600).coerceAtMost(pts.lastIndex - 1))
        if (bestD > 60) search(0, pts.lastIndex - 1)
        index = bestI
        alongM = cum[bestI] + (cum[bestI + 1] - cum[bestI]) * bestT
    }
}
