package com.sinyalpusula.app

import android.app.Application
import android.content.Context
import android.location.Location
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sinyalpusula.app.data.AreaCell
import com.sinyalpusula.app.data.CellReader
import com.sinyalpusula.app.data.CoverageSample
import com.sinyalpusula.app.data.CoverageRepo
import com.sinyalpusula.app.data.Alerts
import com.sinyalpusula.app.data.AlertSettings
import com.sinyalpusula.app.data.Gradient
import com.sinyalpusula.app.data.SignalGradient
import com.sinyalpusula.app.data.EstimatedTower
import com.sinyalpusula.app.data.SignalPoint
import com.sinyalpusula.app.data.TowerEstimator
import android.location.LocationManager
import com.sinyalpusula.app.data.HeadingProvider
import com.sinyalpusula.app.data.LocationProvider
import com.sinyalpusula.app.data.Lookup
import com.sinyalpusula.app.data.OpenCelliDClient
import com.sinyalpusula.app.model.CellRecord
import com.sinyalpusula.app.model.TowerLocation
import kotlinx.coroutines.Dispatchers
import kotlin.math.roundToInt
import com.sinyalpusula.app.data.OpenCelliDUpload
import com.sinyalpusula.app.data.EventLog
import com.sinyalpusula.app.data.BestSpot
import com.sinyalpusula.app.data.NetStatus
import com.sinyalpusula.app.data.SiteGeometry
import com.sinyalpusula.app.data.TowerBook
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToLong

data class TowerMarker(
    val key: String,
    val lat: Double,
    val lon: Double,
    val isServing: Boolean,
    val tech: String,
    val dbm: Int,
    /** Operatör kodu (MNC); bilinmiyorsa null. */
    val mnc: Int? = null,
    /** Kendi operatörünün kulesi mi. */
    val own: Boolean = true,
    /** OpenCelliD'den değil, kendi ölçümlerinden bulunan kule; değer yarıçap (m). */
    val savedRadiusM: Int? = null,
)

/** Veri için kullanılmayan diğer SIM'in bağlı hücresi. */
data class SimSignal(val name: String, val tech: String?, val dbm: Int?, val band: String?)

/** Bağlı hücrenin bir anlık sinyal ölçümü (grafik için). */
data class SignalSample(val timeMs: Long, val dbm: Int, val cellKey: String?)

data class UiState(
    val hasPermission: Boolean = false,
    val hasApiKey: Boolean = false,
    val cells: List<CellRecord> = emptyList(),
    val myLat: Double? = null,
    val myLon: Double? = null,
    val headingDeg: Float = 0f,
    val servingTower: TowerLocation? = null,
    val distanceMeters: Float? = null,
    val bearingDeg: Float? = null,
    val towers: List<TowerMarker> = emptyList(),
    /** Bağlı kule bulunamadıysa nedeni ("Kayıtlı değil", "Anahtar geçersiz"...). */
    val lookupError: String? = null,
    /** Bağlı kule kendi kaydından değil de aynı kulenin başka anteninden bulunduysa true. */
    val servingFromSibling: Boolean = false,
    /** Son 5 dakikanın sinyal ölçümleri. */
    val history: List<SignalSample> = emptyList(),
    /** Bağlı kule ölçümlerden tahmin edilerek bulunduysa true. */
    val servingEstimated: Boolean = false,
    /** Bağlı kule için son tahmin (güvenilir olmasa da; ekranda durum göstermek için). */
    val estimate: EstimatedTower? = null,
    /** Bağlı kuleye ait kayıtlı ölçüm sayısı. */
    val siteSamples: Int = 0,
    val recording: Boolean = false,
    /** Kapsama kaydının tüm noktaları. Yalnızca yeni nokta eklenince değişir. */
    val coverage: List<CoverageSample> = emptyList(),
    /** GPS yeterince hassas değilse kayıt bekler. */
    val gpsAccuracyM: Float? = null,
    /** Son yürüyüşe göre sinyalin güçlendiği yön. */
    val gradient: Gradient? = null,
    /** OpenCelliD'ye bu zamana kadarki ölçümler gönderildi. */
    val uploadedUntil: Long = 0L,
    val uploadBusy: Boolean = false,
    val uploadMessage: String? = null,
    /** Haritada tüm operatörlerin kuleleri mi gösteriliyor. */
    val allOperators: Boolean = false,
    /** Sesli yön bulma açık mı. */
    val beep: Boolean = false,
    /** İnternet var mı (yoksa harita önbellekten). */
    val online: Boolean = true,
    /** Ölçümlerden yeri bulunup saklanan kule sayısı. */
    val savedTowers: Int = 0,
    /** Ev içi modu: konumsuz, en iyi değere göre sıcak/soğuk. */
    val indoor: Boolean = false,
    val indoorBest: Int? = null,
    val indoorBestAt: Long = 0L,
    /** Kayıtlarda sinyalin en güçlü olduğu yer (2 km içinde) ve ona yön/uzaklık. */
    val bestSpot: BestSpot? = null,
    val bestDistance: Float? = null,
    val bestBearing: Float? = null,
    /** Bağlı antenin baktığı yön (ölçümlerden) ve kaç ölçüme dayandığı. */
    val antennaAzimuth: Float? = null,
    val antennaSamples: Int = 0,
    /** Durum çubuğundaki ağ gösterimi gerçek bağlantıdan farklıysa açıklaması (5G NSA, 4G+). */
    val netNote: String? = null,
    /** İkinci (ve sonraki) SIM'lerin sinyali. */
    val otherSims: List<SimSignal> = emptyList(),
)

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("sinyalpusula", Context.MODE_PRIVATE)

    private val cellReader = CellReader(app)
    private val netStatus = NetStatus(app)
    private var simReaders: List<Pair<String, CellReader>> = emptyList()
    private var bestKey: String? = null
    private val locationProvider = LocationProvider(app)
    private val headingProvider = HeadingProvider(app)
    private var client = OpenCelliDClient(prefs.getString("api_key", "") ?: "")

    private val coverageStore = CoverageRepo.init(app)
    private val _uiState = MutableStateFlow(
        UiState(
            hasApiKey = client.hasKey,
            recording = prefs.getBoolean("recording", false),
            beep = prefs.getBoolean("beep", false),
            coverage = coverageStore.all,
            uploadedUntil = prefs.getLong("ocid_uploaded_until", 0L),
            allOperators = prefs.getBoolean("all_operators", false),
            savedTowers = TowerBook.apply { init(app) }.all().size,
        )
    )
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val towerCache = mutableMapOf<String, TowerLocation>()
    private val pending = mutableSetOf<String>()
    /** Başarısız sorgular: hücre -> (tekrar denenebileceği an, neden). Hakları boşa harcamamak için. */
    private val failures = mutableMapOf<String, Pair<Long, String>>()
    private var cellLoop: Job? = null

    private var lastFix: Location? = null
    private val recentTrack = ArrayDeque<Triple<Long, SignalPoint, String?>>()
    /** Kule kimliği -> son tahmin. */
    private val estimates = mutableMapOf<String, EstimatedTower>()
    private val estimating = mutableSetOf<String>()
    private val triedSites = mutableSetOf<String>()

    // Çevredeki kayıtlı hücreler (getInArea). Bir alan bir kez sorgulanır.
    private var areaCells: List<AreaCell> = emptyList()
    private var areaFetchedFor: String? = null
    /** Tüm operatörler (yalnızca istenince sorgulanır). */
    private var otherCells: List<AreaCell> = emptyList()
    private var otherFetchedFor: String? = null
    private var areaNextTry = 0L
    private var areaPending = false

    /**
     * Sinyal gücünü bip sesine çevirir: güçlendikçe incelir ve sıklaşır.
     * Sesi arka plan servisi çalar; telefon cepteyken ve ekran kapalıyken de sürer.
     */
    fun setBeep(on: Boolean) {
        prefs.edit().putBoolean("beep", on).apply()
        _uiState.value = _uiState.value.copy(beep = on)
        RecordingService.sync(getApplication())
    }

    // ---- Ev içi modu: konumsuz, sadece en iyi değere göre sıcak/soğuk ----
    private val indoorSamples = ArrayDeque<Int>()

    fun setIndoor(on: Boolean) {
        indoorSamples.clear()
        _uiState.value = _uiState.value.copy(indoor = on, indoorBest = null, indoorBestAt = 0L)
    }

    fun resetIndoorBest() {
        indoorSamples.clear()
        _uiState.value = _uiState.value.copy(indoorBest = null, indoorBestAt = 0L)
    }

    /** Anlık sıçramalar yanıltmasın diye son iki ölçümün ortalaması en iyiyle karşılaştırılır. */
    private fun updateIndoor(serving: CellRecord?) {
        val st = _uiState.value
        if (!st.indoor) return
        val dbm = serving?.dbm?.takeIf { it != 0 } ?: return
        indoorSamples.addLast(dbm)
        while (indoorSamples.size > 2) indoorSamples.removeFirst()
        val smooth = indoorSamples.average().roundToInt()
        if (st.indoorBest == null || smooth > st.indoorBest) {
            _uiState.value = st.copy(indoorBest = smooth, indoorBestAt = System.currentTimeMillis())
        }
    }

    fun setAllOperators(on: Boolean) {
        prefs.edit().putBoolean("all_operators", on).apply()
        _uiState.value = _uiState.value.copy(allOperators = on)
        areaNextTry = 0L
        maybeFetchArea()
        recompute()
    }

    fun clearSavedTowers() {
        TowerBook.clear()
        _uiState.value = _uiState.value.copy(savedTowers = 0)
        recompute()
    }

    private val connectivity = app.getSystemService(android.net.ConnectivityManager::class.java)
    private val netCallback = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: android.net.Network) { setOnline(true) }
        override fun onLost(network: android.net.Network) { setOnline(connectivity.activeNetwork != null) }
    }

    private fun setOnline(on: Boolean) = viewModelScope.launch {
        if (_uiState.value.online != on) _uiState.value = _uiState.value.copy(online = on)
        if (on) { areaNextTry = 0L; maybeFetchArea() }
    }

    fun setApiKey(key: String) {
        prefs.edit().putString("api_key", key.trim()).apply()
        client = OpenCelliDClient(key.trim())
        towerCache.clear()
        pending.clear()
        failures.clear()
        areaCells = emptyList()
        areaFetchedFor = null
        otherCells = emptyList()
        otherFetchedFor = null
        areaNextTry = 0L
        _uiState.value = _uiState.value.copy(hasApiKey = client.hasKey)
    }

    init {
        runCatching { connectivity.registerDefaultNetworkCallback(netCallback) }
        EventLog.init(app)
        if (connectivity.activeNetwork == null) _uiState.value = _uiState.value.copy(online = false)
        // Kaydı servis yapar; ekran yeni noktaları ve servisin açık/kapalı durumunu buradan izler
        viewModelScope.launch {
            CoverageRepo.samples.collect { list ->
                val grew = list.size > _uiState.value.coverage.size
                _uiState.value = _uiState.value.copy(coverage = list)
                if (grew) list.lastOrNull()?.siteKey?.let { estimateSite(it) } else recompute()
            }
        }
        viewModelScope.launch {
            // Servis bildirimden durdurulunca kayıt ve ses ayarları da kapanmış olur
            RecordingService.runningState.collect { on ->
                _uiState.value = _uiState.value.copy(
                    recording = on && prefs.getBoolean("recording", false),
                    beep = on && prefs.getBoolean("beep", false),
                )
            }
        }
        // Uygulama kayıt/ses açıkken kapatıldıysa (ör. telefon yeniden başladı) devam et
        RecordingService.sync(app)
    }

    fun setRecording(on: Boolean) {
        prefs.edit().putBoolean("recording", on).apply()
        _uiState.value = _uiState.value.copy(recording = on)
        RecordingService.sync(getApplication())
    }

    fun alertSettings(): AlertSettings = Alerts.settings(getApplication())

    fun saveAlertSettings(s: AlertSettings) = Alerts.save(getApplication(), s)

    fun clearCoverage() {
        CoverageRepo.clear(getApplication())
        estimates.clear()
        recompute()
    }

    /** Henüz gönderilmemiş, gönderilebilir ölçümleri OpenCelliD'ye yollar. Yalnızca kullanıcı isteyince. */
    fun uploadCoverage() {
        val st = _uiState.value
        if (st.uploadBusy) return
        val key = prefs.getString("api_key", "").orEmpty()
        if (key.isBlank()) {
            _uiState.value = st.copy(uploadMessage = "Önce OpenCelliD anahtarını gir")
            return
        }
        _uiState.value = st.copy(uploadBusy = true, uploadMessage = "Gönderiliyor…")
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { OpenCelliDUpload.upload(key, st.coverage, st.uploadedUntil) }
            val (until, msg) = when (r) {
                is OpenCelliDUpload.Result.Ok ->
                    r.lastTimeMs to (if (r.sent == 0) "Gönderilecek yeni ölçüm yok" else "${r.sent} ölçüm gönderildi. Teşekkürler!")
                is OpenCelliDUpload.Result.Failed ->
                    r.lastTimeMs to (if (r.sent > 0) "${r.sent} gönderildi, sonra hata: ${r.message}" else r.message)
            }
            prefs.edit().putLong("ocid_uploaded_until", until).apply()
            _uiState.value = _uiState.value.copy(uploadBusy = false, uploadMessage = msg, uploadedUntil = until)
        }
    }

    /** Dışa aktarılan dosya (paylaşım için uygulamanın önbellek klasöründe). */
    fun exportCoverage(gpx: Boolean): java.io.File? {
        if (coverageStore.size == 0) return null
        val dir = java.io.File(getApplication<Application>().cacheDir, "export").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        return if (gpx) coverageStore.exportGpx(dir) else coverageStore.exportCsv(dir)
    }

    fun onPermissionResult(granted: Boolean) {
        _uiState.value = _uiState.value.copy(hasPermission = granted)
        if (granted) start()
    }

    fun start() {
        if (!cellReader.hasPermission()) {
            _uiState.value = _uiState.value.copy(hasPermission = false)
            return
        }
        _uiState.value = _uiState.value.copy(hasPermission = true)

        locationProvider.start { loc -> onLocation(loc) }
        if (headingProvider.isAvailable) {
            headingProvider.start { deg ->
                _uiState.value = _uiState.value.copy(headingDeg = deg)
            }
        }
        netStatus.start { note -> _uiState.value = _uiState.value.copy(netNote = note) }
        // Veri SIM'i dışındaki etkin SIM'ler (çift SIM)
        val dataSub = NetStatus.dataSubId()
        simReaders = NetStatus.activeSims(getApplication()).filter { it.first != dataSub }
            .map { (sub, _, name) -> name to CellReader(getApplication(), sub) }
        if (simReaders.isEmpty()) _uiState.value = _uiState.value.copy(otherSims = emptyList())
        startCellLoop()
    }

    fun stop() {
        cellLoop?.cancel()
        cellLoop = null
        locationProvider.stop()
        headingProvider.stop()
        netStatus.stop()
    }

    private fun startCellLoop() {
        if (cellLoop != null) return
        cellLoop = viewModelScope.launch {
            var tick = 0
            while (true) {
                val cells = cellReader.read()
                onCells(cells)
                if (simReaders.isNotEmpty() && tick++ % 2 == 0) {
                    _uiState.value = _uiState.value.copy(otherSims = simReaders.map { (name, r) ->
                        val c = r.read().firstOrNull { it.isServing && it.dbm != 0 }
                        SimSignal(name, c?.tech, c?.dbm, c?.band?.label)
                    })
                }
                delay(2000)
            }
        }
    }

    private fun onCells(cells: List<CellRecord>) {
        onCellsInner(cells)
        val st = _uiState.value
        SignalWidget.push(getApplication(), cells.firstOrNull { it.isServing }, st.distanceMeters, st.servingEstimated)
    }

    private fun onCellsInner(cells: List<CellRecord>) {
        val now = System.currentTimeMillis()
        val serving = cells.firstOrNull { it.isServing }
        val history = _uiState.value.history.filter { now - it.timeMs <= HISTORY_MS } +
            listOfNotNull(serving?.takeIf { it.dbm != 0 }?.let { SignalSample(now, it.dbm, it.lookupKey() ?: it.pci?.toString()) })
        _uiState.value = _uiState.value.copy(cells = cells, history = history)
        updateIndoor(serving)
        maybeFetchArea()
        // Kayıt servisi açıksa uyarıları o verir
        if (!RecordingService.running) {
            Alerts.check(getApplication(), cells)
            EventLog.observe(getApplication(), cells, lastFix)
        }
        updateGradient()
        // Uygulama açılınca, daha önce kaydedilmiş ölçümlerden bir kez tahmin yap
        serving?.siteKey()?.let { if (triedSites.add(it)) estimateSite(it) }
        // Tam kimlikli hücreleri OpenCelliD'den çek
        cells.filter { it.isLocatable }.forEach { cell ->
            val key = cell.lookupKey() ?: return@forEach
            if (towerCache.containsKey(key) || pending.contains(key)) return@forEach
            if (!client.hasKey) return@forEach
            val failed = failures[key]
            if (failed != null && System.currentTimeMillis() < failed.first) return@forEach
            pending.add(key)
            val requestClient = client
            viewModelScope.launch {
                val result = withContext(Dispatchers.IO) { requestClient.lookup(cell) }
                pending.remove(key)
                if (requestClient !== client) return@launch  // bu arada anahtar değişti
                when (result) {
                    is Lookup.Found -> {
                        towerCache[key] = result.tower
                        failures.remove(key)
                    }
                    is Lookup.Failed -> failures[key] =
                        (System.currentTimeMillis() + result.retryAfterMs) to result.message
                }
                recompute()
            }
        }
        recompute()
    }

    private fun onLocation(loc: Location) {
        // Kayıt için yalnızca GPS konumu; ağ konumu yüzlerce metre şaşabilir
        if (loc.provider == LocationManager.GPS_PROVIDER) lastFix = loc
        _uiState.value = _uiState.value.copy(
            myLat = loc.latitude, myLon = loc.longitude,
            gpsAccuracyM = lastFix?.takeIf { System.currentTimeMillis() - it.time < 10_000 }?.accuracy,
        )
        maybeFetchArea()
        updateGradient()
        recompute()
    }

    /**
     * Konumun çevresindeki (~2 × 2 km) kayıtlı hücreleri bir kez çeker. 0,02°'lik ızgarada
     * yeni bir kareye geçilince yeniden sorgulanır; hata olursa 10 dakika beklenir.
     */
    private fun maybeFetchArea() {
        val state = _uiState.value
        val lat = state.myLat ?: return
        val lon = state.myLon ?: return
        val serving = state.cells.firstOrNull { it.isServing } ?: return
        val mcc = serving.mcc ?: return
        val mnc = serving.mnc ?: return
        if (!client.hasKey || areaPending) return
        val cell = "${(lat / 0.02).roundToLong()}-${(lon / 0.02).roundToLong()}"
        val ownGrid = "$mcc-$mnc-$cell"
        val allGrid = "$mcc-*-$cell"
        // Önce kendi operatörün (50 hücre sınırı başkalarıyla dolmasın), istenirse sonra hepsi
        val all = ownGrid == areaFetchedFor && state.allOperators
        val grid = if (all) allGrid else ownGrid
        if (grid == (if (all) otherFetchedFor else areaFetchedFor) || System.currentTimeMillis() < areaNextTry) return

        areaPending = true
        val requestClient = client
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                // Sunucu en fazla 4 km² kabul ediyor (kendi hesabıyla); güvenli pay: ~1,7 × 1,7 km
                val dLat = 0.0075
                val dLon = 0.0075 / cos(Math.toRadians(lat)).coerceAtLeast(0.2)
                requestClient.cellsInArea(lat - dLat, lon - dLon, lat + dLat, lon + dLon, mcc, if (all) null else mnc)
            }
            areaPending = false
            if (requestClient !== client) return@launch
            if (result == null) {
                areaNextTry = System.currentTimeMillis() + 10 * 60_000L
            } else if (all) {
                otherCells = result
                otherFetchedFor = grid
            } else {
                areaCells = result
                areaFetchedFor = grid
            }
            recompute()
            maybeFetchArea()
        }
    }

    /**
     * Son 90 saniyede yürünen yoldaki ölçümlerden sinyalin güçlendiği yönü bulur
     * (kayıt kapalıyken de çalışır). Her 3 m'de bir nokta tutulur.
     */
    private fun updateGradient() {
        val fix = lastFix
        val serving = _uiState.value.cells.firstOrNull { it.isServing && it.dbm != 0 }
        val now = System.currentTimeMillis()
        if (fix != null && serving != null && now - fix.time < 5_000 && fix.accuracy <= 20f) {
            val prev = recentTrack.lastOrNull()
            val d = FloatArray(1)
            if (prev != null) Location.distanceBetween(prev.second.lat, prev.second.lon, fix.latitude, fix.longitude, d)
            // Kule değişince eski kulenin ölçümleri yanıltır
            if (prev != null && prev.third != serving.siteKey()) recentTrack.clear()
            if (prev == null || d[0] >= 3f || prev.third != serving.siteKey()) {
                recentTrack.addLast(Triple(now, SignalPoint(fix.latitude, fix.longitude, serving.dbm), serving.siteKey()))
            }
        }
        while (recentTrack.isNotEmpty() && now - recentTrack.first().first > 90_000) recentTrack.removeFirst()
        val g = SignalGradient.fit(recentTrack.map { it.second })
        if (g != _uiState.value.gradient) _uiState.value = _uiState.value.copy(gradient = g)
    }

    /** Bu kuleye ait kayıtlı ölçümlerden kule yerini arka planda yeniden tahmin eder. */
    private fun estimateSite(site: String) {
        if (!estimating.add(site)) return
        val points = coverageStore.all.filter { it.siteKey == site }
        viewModelScope.launch {
            // Çok nokta varsa eşit aralıklarla en fazla 600 tanesi kullanılır (hız için)
            val step = maxOf(1, points.size / 600)
            val input = points.filterIndexed { i, _ -> i % step == 0 }.map { SignalPoint(it.lat, it.lon, it.dbm) }
            val result = withContext(Dispatchers.Default) { TowerEstimator.estimate(input) }
            estimating.remove(site)
            if (result != null) estimates[site] = result else estimates.remove(site)
            if (result != null && TowerBook.offer(site, result)) {
                _uiState.value = _uiState.value.copy(savedTowers = TowerBook.all().size)
            }
            recompute()
        }
        // Henüz yeterli ölçüm yoksa da sayı ekranda güncellensin
        recompute()
    }

    /** Harita markerlarını ve bağlı kuleye yön/mesafeyi yeniden hesaplar. */
    private fun recompute() {
        val state = _uiState.value
        val servingCell = state.cells.firstOrNull { it.isServing && it.isLocatable }
        val servingEnb = servingCell?.takeIf { it.tech == "LTE" }?.cid?.div(256)
        val myMnc = state.cells.firstOrNull { it.isServing }?.mnc?.toIntOrNull()

        // Çevredeki kayıtlı kuleler: aynı eNB'nin antenleri tek kule olarak birleştirilir
        val area = if (state.allOperators) {
            areaCells + otherCells.filter { o -> areaCells.none { it.cellId == o.cellId && it.mnc == o.mnc } }
        } else areaCells
        val sites = area.groupBy { c -> "${c.mnc}-" + (c.enb?.let { e -> "enb$e" } ?: "cell${c.cellId}") }
        val siteMarkers = sites.map { (key, list) ->
            TowerMarker(
                key = key,
                lat = list.map { it.lat }.average(),
                lon = list.map { it.lon }.average(),
                isServing = servingEnb != null && list.first().enb == servingEnb && (myMnc == null || list.first().mnc == myMnc),
                tech = list.first().radio,
                dbm = 0,
                mnc = list.first().mnc,
                own = myMnc == null || list.first().mnc == myMnc,
            )
        }
        val directMarkers = state.cells.mapNotNull { cell ->
            val key = cell.lookupKey() ?: return@mapNotNull null
            val t = towerCache[key] ?: return@mapNotNull null
            TowerMarker(key, t.lat, t.lon, cell.isServing, cell.tech, cell.dbm, mnc = cell.mnc?.toIntOrNull())
        }
        val site = state.cells.firstOrNull { it.isServing }?.siteKey()
        // Kendi ölçümlerinden bulunan kuleler (bağlı olunan hariç: o ayrıca çiziliyor)
        val savedMarkers = TowerBook.all().filter { it.site != site }.map {
            TowerMarker("saved-${it.site}", it.lat, it.lon, false, it.site.substringAfterLast('-'), 0, savedRadiusM = it.radiusM)
        }
        val markers = (directMarkers + siteMarkers.filter { site ->
            // Doğrudan bulunan bir hücreyle aynı yerdeyse ikinci kez çizme
            directMarkers.none { abs(it.lat - site.lat) < 1e-4 && abs(it.lon - site.lon) < 1e-4 }
        } + savedMarkers).distinctBy { it.key }

        val direct = servingCell?.lookupKey()?.let { towerCache[it] }
        val sibling = if (direct == null && servingEnb != null) {
            siteMarkers.firstOrNull { it.isServing }?.let { TowerLocation(it.lat, it.lon, 0) }
        } else null
        val estimate = site?.let { estimates[it] }
        val estimated = if (direct == null && sibling == null) {
            estimate?.takeIf { it.usable }?.let { TowerLocation(it.lat, it.lon, it.radiusM.toInt()) }
                ?: site?.let { TowerBook.get(it) }?.let { TowerLocation(it.lat, it.lon, it.radiusM) }
        } else null
        val servingTower = direct ?: sibling ?: estimated
        val lookupError = if (servingTower == null) servingCell?.lookupKey()?.let { failures[it]?.second } else null

        var distance: Float? = null
        var bearing: Float? = null
        if (servingTower != null && state.myLat != null && state.myLon != null) {
            val me = Location("me").apply {
                latitude = state.myLat; longitude = state.myLon
            }
            val tw = Location("tw").apply {
                latitude = servingTower.lat; longitude = servingTower.lon
            }
            distance = me.distanceTo(tw)
            bearing = (me.bearingTo(tw) + 360f) % 360f
        }

        // En iyi sinyal noktası: ölçüm sayısı ya da konum (~50 m) değişince yeniden hesaplanır
        var best = state.bestSpot
        val opKey = servingCell?.let { "${it.mcc}-${it.mnc}" }
        if (state.myLat != null && state.myLon != null) {
            val key = "${state.coverage.size}|$opKey|${(state.myLat / 0.0005).roundToLong()}|${(state.myLon / 0.0005).roundToLong()}"
            if (key != bestKey) {
                bestKey = key
                best = SiteGeometry.bestSpot(state.coverage, state.myLat, state.myLon, operator = opKey)
            }
        }
        var bestDist: Float? = null
        var bestBear: Float? = null
        if (best != null && state.myLat != null && state.myLon != null) {
            val r = FloatArray(2)
            Location.distanceBetween(state.myLat, state.myLon, best.lat, best.lon, r)
            bestDist = r[0]; bestBear = (r[1] + 360f) % 360f
        }
        // Bağlı antenin yönü: kule yeri biliniyorsa, o antene bağlıyken alınan ölçümlerden
        val cellKey = servingCell?.lookupKey()
        val antennaPts = if (cellKey != null) state.coverage.filter { it.cellKey == cellKey } else emptyList()
        val azimuth = servingTower?.let { SiteGeometry.antennaAzimuth(antennaPts, it.lat, it.lon) }

        _uiState.value = state.copy(
            bestSpot = best,
            bestDistance = bestDist,
            bestBearing = bestBear,
            antennaAzimuth = azimuth,
            antennaSamples = antennaPts.size,
            towers = markers,
            servingTower = servingTower,
            distanceMeters = distance,
            bearingDeg = bearing,
            lookupError = lookupError,
            servingFromSibling = sibling != null,
            servingEstimated = estimated != null,
            estimate = estimate,
            siteSamples = site?.let { s -> state.coverage.count { it.siteKey == s } } ?: 0,
        )
    }

    private companion object {
        const val HISTORY_MS = 5 * 60_000L

    }

    override fun onCleared() {
        stop()
        runCatching { connectivity.unregisterNetworkCallback(netCallback) }
        super.onCleared()
    }
}
