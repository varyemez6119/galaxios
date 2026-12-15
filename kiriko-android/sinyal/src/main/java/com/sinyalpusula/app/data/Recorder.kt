package com.sinyalpusula.app.data

import android.content.Context
import android.location.Location
import android.location.LocationManager
import com.sinyalpusula.app.model.CellRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Kapsama kaydının tek sahibi. Hem ekran (ViewModel) hem arka plan servisi aynı depoyu kullanır;
 * kaydı yalnızca servis yapar, ekran buradaki akıştan okur.
 */
object CoverageRepo {

    private var store: CoverageStore? = null
    private val _samples = MutableStateFlow<List<CoverageSample>>(emptyList())
    val samples: StateFlow<List<CoverageSample>> = _samples.asStateFlow()

    @Synchronized
    fun init(context: Context): CoverageStore =
        store ?: CoverageStore(context.applicationContext).also {
            store = it
            _samples.value = it.all
        }

    @Synchronized
    fun clear(context: Context) {
        init(context).clear()
        _samples.value = emptyList()
    }

    /**
     * GPS yeterince hassasken ve son noktadan en az 8 m uzaklaşınca bağlı hücrenin sinyalini
     * konumla birlikte kaydeder. Kaydedildiyse true.
     */
    @Synchronized
    fun maybeRecord(context: Context, fix: Location?, cells: List<CellRecord>): Boolean {
        val s = init(context)
        if (fix == null || fix.provider != LocationManager.GPS_PROVIDER) return false
        if (System.currentTimeMillis() - fix.time > 5_000 || !fix.hasAccuracy() || fix.accuracy > MAX_ACCURACY_M) return false
        val serving = cells.firstOrNull { it.isServing && it.dbm != 0 } ?: return false
        s.last?.let { prev ->
            val d = FloatArray(1)
            Location.distanceBetween(prev.lat, prev.lon, fix.latitude, fix.longitude, d)
            if (d[0] < MIN_STEP_M) return false
        }
        s.add(
            CoverageSample(
                timeMs = System.currentTimeMillis(), lat = fix.latitude, lon = fix.longitude,
                accuracyM = fix.accuracy, dbm = serving.dbm, tech = serving.tech,
                cellKey = serving.lookupKey(), siteKey = serving.siteKey(), pci = serving.pci, rsrq = serving.rsrq,
            )
        )
        _samples.value = s.all
        return true
    }

    const val MAX_ACCURACY_M = 25f
    const val MIN_STEP_M = 8f
}
