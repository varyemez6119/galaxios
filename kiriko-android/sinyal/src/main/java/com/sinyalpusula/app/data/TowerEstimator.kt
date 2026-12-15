package com.sinyalpusula.app.data

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10

/** Ölçümlerden tahmin edilen kule yeri. */
data class EstimatedTower(
    val lat: Double,
    val lon: Double,
    /** %95 güven yarıçapı (m): kule büyük ihtimalle bu çemberin içinde. */
    val radiusM: Double,
    val samples: Int,
    /** Ölçümlerin yayıldığı en uzun mesafe (m). Küçükse tahmin zayıftır. */
    val spreadM: Double,
    /** Ölçümler başka, uzak bir yere de uyuyorsa true: farklı yönlerden ölçüm gerekir. */
    val ambiguous: Boolean = false,
    /** Belirsizse ikinci olası yer. */
    val altLat: Double? = null,
    val altLon: Double? = null,
) {
    /** Haritada kule olarak gösterilecek kadar güvenilir mi. */
    val usable: Boolean get() = !ambiguous && radiusM <= TowerEstimator.MAX_USEFUL_RADIUS_M
}

/** Tahmine giren bir ölçüm. */
data class SignalPoint(val lat: Double, val lon: Double, val dbm: Int)

/**
 * Kulenin yerini sinyal gücünden tahmin eder.
 *
 * Yol kaybı modeli: dBm = A − 10·n·log10(mesafe). n (ortam katsayısı) şehir için ~3 alınır,
 * A (1 m'deki güç) her aday nokta için ölçümlerden en uygun değer olarak hesaplanır.
 * Çevrede kaba bir ızgarada en küçük hata aranır, sonra en iyi noktanın etrafında inceltilir.
 *
 * Tek bir yolda düz giderken ölçüm alınırsa kule yolun iki yanından hangisinde, ayırt edilemez;
 * bu yüzden ölçümlerin farklı yönlere yayılması tahmini çok iyileştirir.
 */
object TowerEstimator {

    private val NEIGHBORS = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)

    private const val N = 3.0
    private const val MIN_DIST_M = 30.0
    const val MIN_SAMPLES = 8
    const val MIN_SPREAD_M = 120.0
    /** Bu yarıçapın üstündeki tahminler haritada kule olarak gösterilmez. */
    const val MAX_USEFUL_RADIUS_M = 600.0

    fun estimate(points: List<SignalPoint>): EstimatedTower? {
        if (points.size < MIN_SAMPLES) return null

        // Yerel düzlem (m): ölçümlerin ortası (0,0)
        val lat0 = points.map { it.lat }.average()
        val lon0 = points.map { it.lon }.average()
        val mPerLat = 111_320.0
        val mPerLon = 111_320.0 * cos(lat0 * PI / 180)
        val xs = DoubleArray(points.size) { (points[it].lon - lon0) * mPerLon }
        val ys = DoubleArray(points.size) { (points[it].lat - lat0) * mPerLat }
        val rs = DoubleArray(points.size) { points[it].dbm.toDouble() }

        var spread = 0.0
        for (i in xs.indices) for (j in i + 1 until xs.size) {
            spread = maxOf(spread, hypot(xs[i] - xs[j], ys[i] - ys[j]))
        }
        if (spread < MIN_SPREAD_M) return null

        // Aday kule noktası için hata kareleri toplamı (A en uygun değere oturtulur)
        val logs = DoubleArray(points.size)
        fun cost(cx: Double, cy: Double): Double {
            var sum = 0.0
            for (i in xs.indices) {
                val d = maxOf(hypot(xs[i] - cx, ys[i] - cy), MIN_DIST_M)
                logs[i] = 10 * N * log10(d)
                sum += rs[i] + logs[i]
            }
            val a = sum / xs.size
            var sse = 0.0
            for (i in xs.indices) {
                val e = rs[i] - (a - logs[i])
                sse += e * e
            }
            return sse
        }

        // Kaba arama: ölçümlerin 3 km çevresi, 50 m adım
        val range = 3000.0
        val coarse = 50.0
        val steps = (2 * range / coarse).toInt() + 1
        val costs = Array(steps) { DoubleArray(steps) }
        var bi = 0; var bj = 0
        for (i in 0 until steps) for (j in 0 until steps) {
            costs[i][j] = cost(-range + i * coarse, -range + j * coarse)
            if (costs[i][j] < costs[bi][bj]) { bi = i; bj = j }
        }
        var bestX = -range + bi * coarse
        var bestY = -range + bj * coarse
        var best = costs[bi][bj]

        // İnce arama: en iyi noktanın 100 m çevresi, 5 m adım
        val cx0 = bestX; val cy0 = bestY
        var x = cx0 - 100
        while (x <= cx0 + 100) {
            var y = cy0 - 100
            while (y <= cy0 + 100) {
                val c = cost(x, y)
                if (c < best) { best = c; bestX = x; bestY = y }
                y += 5.0
            }
            x += 5.0
        }

        // %95 güven bölgesi: gürültü varyansı kalan hatadan kestirilir; hatası en iyiden
        // 5,99·σ² (2 serbestlik dereceli ki-kare) fazla olmayan her nokta kule olabilir.
        val variance = best / maxOf(points.size - 3, 1)
        val limit = best + 5.99 * variance
        // En iyi noktanın bulunduğu bölge (komşuluk yoluyla bağlı ızgara hücreleri)
        val inBasin = Array(steps) { BooleanArray(steps) }
        val stack = ArrayDeque<Int>().apply { add(bi * steps + bj) }
        inBasin[bi][bj] = true
        var radius = coarse
        while (stack.isNotEmpty()) {
            val k = stack.removeLast()
            val i = k / steps; val j = k % steps
            radius = maxOf(radius, hypot(-range + i * coarse - bestX, -range + j * coarse - bestY))
            for ((di, dj) in NEIGHBORS) {
                val ni = i + di; val nj = j + dj
                if (ni in 0 until steps && nj in 0 until steps && !inBasin[ni][nj] && costs[ni][nj] <= limit) {
                    inBasin[ni][nj] = true
                    stack.add(ni * steps + nj)
                }
            }
        }
        // Bölgenin dışında da hatası sınırın altında yer varsa kule orada da olabilir
        // (ör. kulenin etrafında daire çizerken içerde yakın / dışarıda uzak kule).
        var ai = -1; var aj = -1
        for (i in 0 until steps) for (j in 0 until steps) {
            if (!inBasin[i][j] && costs[i][j] <= limit && (ai < 0 || costs[i][j] < costs[ai][aj])) { ai = i; aj = j }
        }
        val ambiguous = ai >= 0

        return EstimatedTower(
            lat = lat0 + bestY / mPerLat,
            lon = lon0 + bestX / mPerLon,
            radiusM = radius.coerceIn(40.0, 2500.0),
            samples = points.size,
            spreadM = spread,
            ambiguous = ambiguous,
            altLat = if (ambiguous) lat0 + (-range + aj * coarse) / mPerLat else null,
            altLon = if (ambiguous) lon0 + (-range + ai * coarse) / mPerLon else null,
        )
    }
}
