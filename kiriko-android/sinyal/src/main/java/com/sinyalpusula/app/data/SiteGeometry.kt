package com.sinyalpusula.app.data

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Kayıtlarda sinyalin en güçlü olduğu yer. */
data class BestSpot(val lat: Double, val lon: Double, val dbm: Int, val samples: Int)

/** Ölçümlerden çıkarılan yer bilgileri: en iyi sinyal noktası ve anten yönü. */
object SiteGeometry {

    /**
     * [radiusM] içindeki ölçümleri ~20 m'lik karelere toplar ve ortalaması en yüksek kareyi verir.
     * Tek ölçümlük sıçramalar yanıltmasın diye en az 2 ölçümlü kareler tercih edilir.
     * [operator] verilirse ("286-03") yalnızca o operatörün ölçümleri sayılır.
     */
    fun bestSpot(samples: List<CoverageSample>, lat: Double, lon: Double, radiusM: Double = 2000.0, operator: String? = null): BestSpot? {
        val mPerLat = 111_320.0
        val mPerLon = 111_320.0 * cos(Math.toRadians(lat))
        val near = samples.filter { s ->
            (operator == null || s.siteKey?.startsWith("$operator-") == true || s.cellKey?.startsWith("$operator-") == true) &&
                hypot((s.lat - lat) * mPerLat, (s.lon - lon) * mPerLon) <= radiusM
        }
        // Birkaç ölçümle "en iyi yer" demek anlamsız
        if (near.size < 5) return null
        val cells = near.groupBy { ((it.lat * mPerLat) / 20).roundToInt() to ((it.lon * mPerLon) / 20).roundToInt() }
        val ranked = cells.values.map { g ->
            BestSpot(g.map { it.lat }.average(), g.map { it.lon }.average(), g.map { it.dbm }.average().roundToInt(), g.size)
        }
        return ranked.filter { it.samples >= 2 }.maxByOrNull { it.dbm } ?: ranked.maxByOrNull { it.dbm }
    }

    /**
     * Bir antenin (sektörün) baktığı yön: kuleden o antene bağlıyken ölçülen noktalara doğru,
     * sinyal gücüyle ağırlıklı ortalama yön (derece, kuzey = 0). En az [minSamples] ölçüm ve
     * birbirine yakın yönler gerekir; ölçümler kulenin her yanına dağılmışsa null.
     */
    fun antennaAzimuth(samples: List<CoverageSample>, towerLat: Double, towerLon: Double, minSamples: Int = 6): Float? {
        if (samples.size < minSamples) return null
        val mPerLon = cos(Math.toRadians(towerLat))
        var x = 0.0; var y = 0.0; var wSum = 0.0
        for (s in samples) {
            val dx = (s.lon - towerLon) * mPerLon
            val dy = s.lat - towerLat
            if (dx == 0.0 && dy == 0.0) continue
            val a = atan2(dx, dy)
            val w = (s.dbm + 140).coerceAtLeast(1).toDouble()
            x += sin(a) * w; y += cos(a) * w; wSum += w
        }
        if (wSum == 0.0) return null
        // Ortalama vektörün boyu: 1 = hep aynı yön, 0 = her yöne dağınık
        val r = kotlin.math.sqrt(x * x + y * y) / wSum
        if (r < 0.5) return null
        return ((Math.toDegrees(atan2(x, y)) + 360) % 360).toFloat()
    }

    private fun hypot(a: Double, b: Double) = kotlin.math.sqrt(a * a + b * b)
}
