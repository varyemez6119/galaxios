package com.kiriko.aidetect

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.util.Size
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var preview: PreviewView
    private lateinit var overlay: OverlayView
    private lateinit var stats: StatsView
    private lateinit var titleView: TextView
    private lateinit var modelView: TextView
    private lateinit var btnRecord: TextView
    private lateinit var confLabel: TextView
    private lateinit var prefs: SharedPreferences
    private lateinit var composer: Composer
    private lateinit var recorder: DashboardRecorder
    private lateinit var alarm: Alarm
    private lateinit var geo: GeoTracker

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val io: ExecutorService = Executors.newSingleThreadExecutor()
    @Volatile private var detector: Detector? = null
    private val tracker = Tracker()
    private val plateReader = PlateReader()
    private var camera: Camera? = null
    private var frameBmp: Bitmap? = null

    @Volatile private var conf = 0.30f
    @Volatile private var paused = false
    @Volatile private var enabled: Set<Int> = emptySet()
    @Volatile private var page = 0            // 0 istatistik, 1 plakalar, 2 sayac, 3 hiz
    @Volatile private var lineFrac = 0.5f
    @Volatile private var speedA = 0.40f
    @Volatile private var speedB = 0.65f
    @Volatile private var platesOn = true
    @Volatile private var zone: RectF? = null
    @Volatile private var zoneOn = false
    private var geoOn = false
    private var fastMode = true
    private var front = false
    private var lastFrame = 0L
    private var fpsAvg = 0f
    private var frameNo = 0
    private var lastInferMs = 0f
    private var lastCounts: Map<Int, Int> = emptyMap()

    // Sayac (UI thread)
    private val lineCounts = HashMap<Int, Int>()
    private var downCount = 0
    private var upCount = 0

    // Plaka kayitlari + alarm listesi (UI thread)
    private val plateLog = ArrayList<PlateEntry>()
    private val plateByTrack = HashMap<Int, PlateEntry>()
    private val historyFile by lazy { File(filesDir, "plaka_gecmisi.csv") }
    private var watchlist: Set<String> = emptySet()
    private val watchCooldown = HashMap<String, Long>()

    // Guvenlik alani (UI thread)
    private var zoneInside: Set<Int> = emptySet()
    private var lastZoneAlarm = 0L

    // Hiz olcumu (UI thread)
    private data class SpeedRec(val trackId: Int, val cls: Int, val kmh: Float, val time: Long)
    private var speedDist = 10f
    private val speedFirst = HashMap<Int, Pair<Int, Long>>()
    private val speedLog = ArrayList<SpeedRec>()
    private val speedById = HashMap<Int, Pair<Float, Long>>()

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else Toast.makeText(this, L.t("Kamera izni gerekli", "Camera permission required"), Toast.LENGTH_LONG).show()
    }
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val locPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { geoOn = true; prefs.edit().putBoolean("geo", true).apply(); geo.start() }
        else Toast.makeText(this, L.t("Konum izni verilmedi", "Location permission denied"), Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.kiriko.aidetect.watch.AppWatchSource.ensure(this)   // Galaxy Watch link
        Classes.load(this)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        alarm = Alarm(this)
        geo = GeoTracker(this)
        loadPrefs()

        // Android 15+ kenardan kenara: sistem cubuklari icin bosluk birak
        val root = findViewById<View>(R.id.root)
        val basePad = root.paddingLeft
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
            v.setPadding(basePad + bars.left, basePad + bars.top, basePad + bars.right, basePad + bars.bottom)
            insets
        }

        preview = findViewById(R.id.preview)
        overlay = findViewById(R.id.overlay)
        stats = findViewById(R.id.stats)
        titleView = findViewById(R.id.title)
        modelView = findViewById(R.id.modelName)
        btnRecord = findViewById(R.id.btnRecord)
        confLabel = findViewById(R.id.confLabel)
        preview.scaleType = PreviewView.ScaleType.FIT_CENTER
        preview.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        composer = Composer(preview, overlay, stats)
        recorder = DashboardRecorder(this, composer)

        overlay.onLineMoved = { i, f ->
            when (page) {
                2 -> { lineFrac = f; prefs.edit().putFloat("lineFrac", f).apply() }
                3 -> {
                    if (i == 0) speedA = f else speedB = f
                    prefs.edit().putFloat("speedA", speedA).putFloat("speedB", speedB).apply()
                }
            }
        }
        overlay.onZoom = { factor -> zoomBy(factor) }
        overlay.onZoomReset = { camera?.cameraControl?.setZoomRatio(1f) }
        overlay.zone = zone
        overlay.zoneArmed = zoneOn
        overlay.onZoneDrawn = { r ->
            zone = r; zoneOn = true; overlay.zoneArmed = true
            prefs.edit().putString("zone", "${r.left},${r.top},${r.right},${r.bottom}").putBoolean("zoneOn", true).apply()
            askNotifications()
            Toast.makeText(this, L.t("Güvenlik alanı kuruldu 🔒", "Secure zone armed 🔒"), Toast.LENGTH_SHORT).show()
        }
        applyLines()

        stats.setOnClickListener { setPage((page + 1) % 4) }

        plateReader.onPlate = { id, text, vehicle, tr -> runOnUiThread { addPlate(id, text, vehicle, tr) } }

        val seek = findViewById<SeekBar>(R.id.confSeek)
        seek.max = 80
        seek.progress = ((conf * 100).toInt() - 10).coerceIn(0, 80)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                conf = (p + 10) / 100f
                updateTexts()
                if (fromUser) prefs.edit().putFloat("conf2", conf).apply()
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })

        val btnPause = findViewById<TextView>(R.id.btnPause)
        btnPause.setOnClickListener {
            paused = !paused
            btnPause.text = if (paused) "▶" else "⏸"
            overlay.paused = paused
            overlay.invalidate()
            refreshStats()
        }
        findViewById<TextView>(R.id.btnSwitch).setOnClickListener {
            front = !front
            tracker.reset(); plateReader.reset()
            startCamera()
        }
        findViewById<TextView>(R.id.btnPhoto).setOnClickListener { takePhoto() }
        btnRecord.setOnClickListener { toggleRecording() }
        findViewById<TextView>(R.id.btnSettings).setOnClickListener { showSettings() }
        findViewById<TextView>(R.id.btnVideo).setOnClickListener { startActivity(Intent(this, ScanActivity::class.java)) }

        updateTexts()
        refreshStats(L.t("Yükleniyor", "Loading"))
        if (intent.getBooleanExtra("maptest", false)) {
            startActivity(Intent(this, MapActivity::class.java).putExtra("demo", intent.getBooleanExtra("mapdemo", true)))
        }
        if (intent.getBooleanExtra("platetest", false)) {
            executor.execute { Bench.plateTest() }
        }
        if (intent.getBooleanExtra("bench", false)) {
            executor.execute { Bench.run(this, intent.getStringExtra("backend")) }
            return
        }
        loadModel()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            permission.launch(Manifest.permission.CAMERA)
        }

        // Gelistirici testleri
        if (intent.getBooleanExtra("selftest", false)) {
            root.postDelayed({ takePhoto(); toggleRecording() }, 3000)
            root.postDelayed({ if (recorder.isRecording) toggleRecording() }, 7000)
        }
        intent.getStringExtra("fakeplate")?.let { raw ->
            root.postDelayed({
                val p = PlateReader.parse(raw)
                if (p != null) addPlate(-999, p.first, "car", p.second)
            }, 3000)
        }
    }

    override fun onResume() {
        super.onResume()
        if (geoOn) geo.start()
    }

    private fun loadModel() {
        val size = if (fastMode) 320 else 416
        executor.execute {
            try {
                val old = detector
                detector = null
                old?.close()
                detector = Detector(this, "kiriko_vision.onnx", inputSize = size)
                tracker.reset()
            } catch (e: Throwable) {
                Log.e(TAG, "model", e)
                runOnUiThread { refreshStats(L.t("Model hatası", "Model error")) }
            }
        }
    }

    // ---------------- Ayarlar ----------------

    private fun loadPrefs() {
        prefs = getSharedPreferences("settings", MODE_PRIVATE)
        L.tr = prefs.getString("lang", "tr") == "tr"
        conf = prefs.getFloat("conf2", 0.30f)
        page = prefs.getInt("page", 0).coerceIn(0, 3)
        lineFrac = prefs.getFloat("lineFrac", 0.5f)
        speedA = prefs.getFloat("speedA", 0.40f)
        speedB = prefs.getFloat("speedB", 0.65f)
        speedDist = prefs.getFloat("speedDist", 10f)
        platesOn = prefs.getBoolean("plates", true)
        fastMode = prefs.getBoolean("fast", true)
        geoOn = prefs.getBoolean("geo", false) && geo.hasPermission()
        zoneOn = prefs.getBoolean("zoneOn", false)
        zone = prefs.getString("zone", null)?.split(',')?.mapNotNull { it.toFloatOrNull() }
            ?.takeIf { it.size == 4 }?.let { RectF(it[0], it[1], it[2], it[3]) }
        if (zone == null) zoneOn = false
        watchlist = prefs.getStringSet("watchlist", emptySet())!!.toSet()
        enabled = prefs.getString("classes2", null)?.let { s ->
            if (s.isEmpty()) emptySet() else s.split(',').mapNotNull { it.toIntOrNull() }.filter { it < Classes.size }.toSet()
        } ?: (0 until Classes.size).toSet()
    }

    private fun saveClasses() = prefs.edit().putString("classes2", enabled.sorted().joinToString(",")).apply()

    private fun updateTexts() {
        confLabel.text = L.t("Güven: ", "Conf: ") + "%.2f".format(Locale.US, conf)
        if (!recorder.isRecording) titleView.text = L.t("KİRİKO AI RADAR", "KIRIKO AI RADAR")
        findViewById<TextView>(R.id.cardTitle).text = L.t("Radar Görüşü", "Radar View")
        modelView.text = "Kiriko Vision · " + if (fastMode) L.t("Hızlı", "Fast") else L.t("Hassas", "Precise")
    }

    private fun applyLines() {
        overlay.lines = when (page) {
            2 -> listOf(GuideLine(lineFrac, Style.AMBER, null))
            3 -> listOf(GuideLine(speedA, Style.ACCENT, "A"), GuideLine(speedB, Style.ACCENT, "B"))
            else -> emptyList()
        }
    }

    private fun setPage(p: Int) {
        page = p
        prefs.edit().putInt("page", p).apply()
        applyLines()
        refreshStats()
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !alarm.canNotify()) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    private fun info(msg: String) {
        dialog().setMessage(msg).setPositiveButton(L.t("Tamam", "OK"), null).show()
    }

    private fun onOff(b: Boolean) = if (b) L.t("Açık", "On") else L.t("Kapalı", "Off")

    private fun filterSummary() = when {
        enabled.size == Classes.size -> L.t("Tümü (${Classes.size})", "All (${Classes.size})")
        enabled == L.vehiclesPeople() -> L.t("Araçlar + İnsanlar", "Vehicles + People")
        else -> L.t("${enabled.size} tür seçili", "${enabled.size} selected")
    }

    private fun showSettings() {
        val zoneState = when { zone == null -> L.t("Yok", "None"); zoneOn -> L.t("Açık 🔒", "On 🔒"); else -> L.t("Kapalı", "Off") }
        val items = arrayOf(
            L.t("Dil: Türkçe", "Language: English"),
            L.t("Mod: ", "Mode: ") + if (fastMode) L.t("Hızlı (akıcı)", "Fast (smooth)") else L.t("Hassas (daha doğru, yavaş)", "Precise (more accurate, slower)"),
            L.t("Plaka okuma: ", "Plate reading: ") + onOff(platesOn),
            L.t("🚨 Aranan plakalar: ", "🚨 Watched plates: ") + watchlist.size,
            L.t("🔒 Güvenlik alanı: ", "🔒 Secure zone: ") + zoneState,
            L.t("🚀 Hız ölçümü (A-B arası ", "🚀 Speed check (A-B distance ") + "%.1f m)".format(Locale.US, speedDist),
            L.t("📍 Plaka konum kaydı: ", "📍 Plate location log: ") + onOff(geoOn),
            L.t("🗺 Plaka haritası", "🗺 Plate map"),
            L.t("🎞 Video dosyası analiz et", "🎞 Analyze a video file"),
            L.t("Nesne filtresi: ", "Object filter: ") + filterSummary(),
            L.t("Çizgi sayacı: ", "Line counter: ") + onOff(page == 2),
            L.t("Sayaçları sıfırla", "Reset counters"),
            L.t("Plaka geçmişini paylaş", "Share plate history"),
            L.t("Plaka geçmişini temizle", "Clear plate history"),
            L.t("Araç ekranı (Android Auto)", "Car screen (Android Auto)"),
        )
        dialog().setTitle(L.t("Ayarlar", "Settings"))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        L.tr = !L.tr
                        prefs.edit().putString("lang", if (L.tr) "tr" else "en").apply()
                        updateTexts(); refreshStats(); overlay.invalidate()
                        showSettings()
                    }
                    1 -> {
                        fastMode = !fastMode
                        prefs.edit().putBoolean("fast", fastMode).apply()
                        updateTexts(); loadModel(); showSettings()
                    }
                    2 -> {
                        platesOn = !platesOn
                        prefs.edit().putBoolean("plates", platesOn).apply()
                        showSettings()
                    }
                    3 -> showWatchlist()
                    4 -> showZoneMenu()
                    5 -> showSpeedMenu()
                    6 -> toggleGeo()
                    7 -> startActivity(Intent(this, MapActivity::class.java))
                    8 -> startActivity(Intent(this, ScanActivity::class.java))
                    9 -> showFilter()
                    10 -> {
                        setPage(if (page == 2) 0 else 2)
                        if (page == 2) Toast.makeText(this, L.t("Çizgiyi parmağınla sürükleyerek taşıyabilirsin", "Drag the line to move it"), Toast.LENGTH_LONG).show()
                        showSettings()
                    }
                    11 -> { resetCounter(); Toast.makeText(this, L.t("Sayaçlar sıfırlandı", "Counters reset"), Toast.LENGTH_SHORT).show() }
                    12 -> sharePlates()
                    13 -> confirmClearPlates()
                    14 -> startActivity(Intent(this, com.kiriko.aidetect.car.CarScreenActivity::class.java))
                }
            }
            .setNegativeButton(L.t("Kapat", "Close"), null)
            .show()
    }

    private fun showWatchlist() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            minLines = 4
            setText(watchlist.sorted().joinToString("\n"))
            hint = "34ABC123\n06XY4521"
            setTextColor(Style.TEXT); setHintTextColor(Style.MUTED)
        }
        dialog().setTitle(L.t("Aranan plakalar", "Watched plates"))
            .setMessage(L.t(
                "Her satıra bir plaka yaz. Kamera bu plakalardan birini okursa alarm çalar, bildirim gelir ve fotoğraf kaydedilir.",
                "One plate per line. When the camera reads one of these, an alarm sounds, you get a notification and a photo is saved."
            ))
            .setView(input)
            .setPositiveButton(L.t("Kaydet", "Save")) { _, _ ->
                watchlist = Watchlist.parse(input.text.toString())
                prefs.edit().putStringSet("watchlist", watchlist).apply()
                if (watchlist.isNotEmpty()) askNotifications()
                // mevcut kayitlari yeniden isaretle
                plateLog.forEach { it.watched = Watchlist.match(it.text, watchlist) != null }
                refreshStats(); showSettings()
            }
            .setNegativeButton(L.t("Vazgeç", "Cancel")) { _, _ -> showSettings() }
            .show()
    }

    private fun showZoneMenu() {
        val items = arrayOf(
            L.t("✏ Alanı çiz", "✏ Draw zone"),
            L.t("Alarm: ", "Alarm: ") + onOff(zoneOn),
            L.t("Alanı sil", "Delete zone"),
        )
        dialog().setTitle(L.t("Güvenlik alanı", "Secure zone"))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        setPage(0); overlay.zoneEdit = true
                        info(L.t("Parmağınla alanı çiz. Bu alana insan veya araç girerse alarm çalar ve fotoğraf kaydedilir. Telefonu sabit bir yere koy.",
                            "Draw the zone with your finger. If a person or vehicle enters it, an alarm sounds and a photo is saved. Keep the phone still."))
                    }
                    1 -> {
                        if (zone == null) { overlay.zoneEdit = true; return@setItems }
                        zoneOn = !zoneOn; overlay.zoneArmed = zoneOn; overlay.zoneBreach = false; overlay.invalidate()
                        prefs.edit().putBoolean("zoneOn", zoneOn).apply()
                        if (zoneOn) askNotifications()
                        showZoneMenu()
                    }
                    2 -> {
                        zone = null; zoneOn = false; overlay.zone = null; overlay.zoneArmed = false; overlay.zoneBreach = false
                        prefs.edit().remove("zone").putBoolean("zoneOn", false).apply()
                    }
                }
            }
            .setNegativeButton(L.t("Geri", "Back")) { _, _ -> showSettings() }
            .show()
    }

    private fun showSpeedMenu() {
        val items = arrayOf(
            if (page == 3) L.t("Hız ölçümünü kapat", "Turn speed check off") else L.t("Hız ölçümünü aç", "Turn speed check on"),
            L.t("A-B mesafesi: ", "A-B distance: ") + "%.1f m".format(Locale.US, speedDist),
            L.t("Hız kayıtlarını sıfırla", "Reset speed records"),
        )
        dialog().setTitle(L.t("Hız ölçümü", "Speed check"))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        setPage(if (page == 3) 0 else 3)
                        if (page == 3) info(L.t("A ve B çizgilerini yolda bildiğin iki noktaya (örn. iki şerit çizgisi, direk) sürükle ve ⚙ > Hız ölçümü > A-B mesafesi kısmına aradaki gerçek mesafeyi gir. Araç iki çizgiyi geçince yaklaşık hızı hesaplanır. Telefon sabit olmalı; sonuç tahminidir.",
                            "Drag lines A and B onto two known points on the road and set the real distance under ⚙ > Speed check > A-B distance. The approximate speed is computed when a vehicle passes both. Keep the phone still; results are estimates."))
                    }
                    1 -> {
                        val input = EditText(this).apply {
                            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                            setText("%.1f".format(Locale.US, speedDist)); setTextColor(Style.TEXT)
                        }
                        dialog().setTitle(L.t("A-B arası mesafe (metre)", "A-B distance (meters)"))
                            .setView(input)
                            .setPositiveButton(L.t("Kaydet", "Save")) { _, _ ->
                                input.text.toString().replace(',', '.').toFloatOrNull()?.takeIf { it in 1f..500f }?.let {
                                    speedDist = it; prefs.edit().putFloat("speedDist", it).apply()
                                }
                                showSpeedMenu()
                            }
                            .setNegativeButton(L.t("Vazgeç", "Cancel"), null)
                            .show()
                    }
                    2 -> { speedLog.clear(); speedFirst.clear(); speedById.clear(); refreshStats() }
                }
            }
            .setNegativeButton(L.t("Geri", "Back")) { _, _ -> showSettings() }
            .show()
    }

    private fun toggleGeo() {
        if (geoOn) {
            geoOn = false; geo.stop(); prefs.edit().putBoolean("geo", false).apply()
            Toast.makeText(this, L.t("Plaka konum kaydı kapatıldı", "Plate location log off"), Toast.LENGTH_SHORT).show()
            return
        }
        dialog().setTitle(L.t("Plaka konum kaydı", "Plate location log"))
            .setMessage(L.t(
                "Okunan her plakanın yanına telefonun GPS konumu yazılır ve haritada gösterilir. Konum sadece uygulama açıkken alınır ve telefonda saklanır.\n\nNot: Başkalarına ait plakaları konumuyla toplamak KVKK kapsamında kişisel veri işleme sayılabilir; kendi alanın/işin için kullan.",
                "Each plate read is tagged with the phone's GPS position and shown on a map. Location is only used while the app is open and stays on the phone.\n\nNote: collecting other people's plates with locations may count as personal data processing under privacy law."
            ))
            .setPositiveButton(L.t("Aç", "Turn on")) { _, _ ->
                if (geo.hasPermission()) { geoOn = true; prefs.edit().putBoolean("geo", true).apply(); geo.start() }
                else locPermission.launch(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            .setNegativeButton(L.t("Vazgeç", "Cancel"), null)
            .show()
    }

    private fun showFilter() {
        val names = (0 until Classes.size).map { "${Style.iconFor(Classes.en[it])}  ${L.cap(L.name(it))}" }.toTypedArray()
        val checked = BooleanArray(names.size) { it in enabled }
        dialog().setTitle(L.t("Gösterilecek nesneler", "Objects to show"))
            .setMultiChoiceItems(names, checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(L.t("Tamam", "OK")) { _, _ ->
                enabled = checked.indices.filter { checked[it] }.toSet()
                saveClasses(); showSettings()
            }
            .setNeutralButton(L.t("Araç+İnsan", "Vehicles+People")) { _, _ ->
                enabled = L.vehiclesPeople(); saveClasses(); showSettings()
            }
            .setNegativeButton(L.t("Tümü", "All")) { _, _ ->
                enabled = (0 until Classes.size).toSet(); saveClasses(); showSettings()
            }
            .show()
    }

    private fun resetCounter() {
        lineCounts.clear(); downCount = 0; upCount = 0
        refreshStats()
    }

    // ---------------- Plakalar ----------------

    private fun addPlate(trackId: Int, text: String, vehicle: String, turkish: Boolean) {
        val now = System.currentTimeMillis()
        val loc = if (geoOn) geo.fresh() else null
        val speed = speedById[trackId]?.first
        val existing = plateByTrack[trackId]
        val entry: PlateEntry
        var isNew = false
        if (existing != null && existing.text == text) {
            existing.lastSeen = now; existing.reads++
            entry = existing
        } else if (existing != null) {
            // ayni arac icin daha iyi okuma: kaydi duzelt
            val i = plateLog.indexOf(existing)
            entry = existing.copy(text = text, turkish = turkish, lastSeen = now, reads = existing.reads + 1)
            if (i >= 0) plateLog[i] = entry else plateLog.add(0, entry)
            plateByTrack[trackId] = entry
        } else {
            val same = plateLog.firstOrNull { it.text == text && now - it.lastSeen < 120_000 }
            if (same != null) {
                same.lastSeen = now; same.reads++; plateByTrack[trackId] = same
                plateLog.remove(same); plateLog.add(0, same)
                entry = same
            } else {
                entry = PlateEntry(text, vehicle, now, now, 1, turkish)
                plateLog.add(0, entry)
                plateByTrack[trackId] = entry
                if (plateLog.size > 200) plateLog.removeAt(plateLog.size - 1)
                isNew = true
            }
        }
        if (loc != null && entry.lat == null) { entry.lat = loc.latitude; entry.lon = loc.longitude }
        com.kiriko.aidetect.car.RadarBus.plates(plateLog)
        if (speed != null && entry.kmh == null) entry.kmh = speed

        if (isNew) {
            val line = listOf(
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(now)), text, vehicle,
                if (turkish) "TR" else "?", entry.lat?.toString() ?: "", entry.lon?.toString() ?: "",
                entry.kmh?.let { "%.0f".format(Locale.US, it) } ?: ""
            ).joinToString(";") + "\n"
            io.execute { try { historyFile.appendText(line) } catch (_: Exception) {} }
            if (page == 0) overlay.flash()
        }

        // Aranan plaka?
        val hit = Watchlist.match(text, watchlist)
        Log.i(TAG, "plate '$text' track=$trackId new=$isNew watch=${watchlist.size} hit=$hit loc=${loc != null}")
        if (hit != null) {
            entry.watched = true
            val last = watchCooldown[hit.first] ?: 0L
            if (now - last > 60_000) {
                watchCooldown[hit.first] = now
                val veh = Classes.indexOf(vehicle).let { if (it >= 0) L.cap(L.name(it)) else vehicle }
                val exact = if (hit.second) "" else L.t(" (benzer)", " (similar)")
                overlay.alarm(L.t("🚨 ARANAN PLAKA: ", "🚨 WATCHED: ") + text + exact)
                com.kiriko.aidetect.car.RadarBus.alarm(text + exact + " · " + veh)
                alarm.fire(L.t("🚨 Aranan plaka görüldü", "🚨 Watched plate seen"), "$text$exact · $veh · ${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(now))}")
                takePhoto(silent = true)
            }
        }
        refreshStats()
    }

    private fun sharePlates() {
        io.execute {
            val body = if (historyFile.exists()) historyFile.readText() else ""
            runOnUiThread {
                if (body.isBlank()) {
                    Toast.makeText(this, L.t("Henüz kayıtlı plaka yok", "No plates recorded yet"), Toast.LENGTH_SHORT).show()
                } else {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "Kiriko AI Radar - " + L.t("Plaka geçmişi", "Plate history"))
                        putExtra(Intent.EXTRA_TEXT, L.t("Tarih;Plaka;Araç;Tür;Enlem;Boylam;km/h\n", "Date;Plate;Vehicle;Type;Lat;Lon;km/h\n") + body)
                    }
                    startActivity(Intent.createChooser(send, L.t("Paylaş", "Share")))
                }
            }
        }
    }

    private fun confirmClearPlates() {
        dialog().setTitle(L.t("Plaka geçmişi silinsin mi?", "Delete plate history?"))
            .setMessage(L.t("Kaydedilen tüm plakalar (konumlarıyla birlikte) kalıcı olarak silinir.", "All recorded plates (with locations) will be permanently deleted."))
            .setPositiveButton(L.t("Sil", "Delete")) { _, _ ->
                plateLog.clear(); plateByTrack.clear(); plateReader.reset()
                io.execute { historyFile.delete() }
                refreshStats()
            }
            .setNegativeButton(L.t("Vazgeç", "Cancel"), null)
            .show()
    }

    // ---------------- Guvenlik alani / hiz ----------------

    private fun onZone(inside: Map<Int, Int>) {
        overlay.zoneBreach = inside.isNotEmpty()
        val newcomers = inside.keys - zoneInside
        zoneInside = inside.keys
        val now = System.currentTimeMillis()
        if (newcomers.isNotEmpty() && now - lastZoneAlarm > 8_000) {
            lastZoneAlarm = now
            val who = newcomers.mapNotNull { inside[it] }.distinct().joinToString(", ") { L.cap(L.name(it)) }
            overlay.alarm(L.t("🔒 ALAN İHLALİ: ", "🔒 ZONE BREACH: ") + who.uppercase(if (L.tr) Locale.forLanguageTag("tr") else Locale.US))
            alarm.fire(L.t("🔒 Güvenlik alanı ihlali", "🔒 Secure zone breach"), "$who · ${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(now))}")
            takePhoto(silent = true)
        }
    }

    private fun onSpeedCrossing(c: Crossing) {
        val first = speedFirst[c.trackId]
        if (first == null) { speedFirst[c.trackId] = c.line to c.t; return }
        if (first.first == c.line) return
        speedFirst.remove(c.trackId)
        val dt = (c.t - first.second) / 1000f
        if (dt < 0.15f) return
        val kmh = speedDist / dt * 3.6f
        if (kmh < 1f || kmh > 300f) return
        val now = System.currentTimeMillis()
        speedLog.add(0, SpeedRec(c.trackId, c.cls, kmh, now))
        if (speedLog.size > 100) speedLog.removeAt(speedLog.size - 1)
        speedById[c.trackId] = kmh to now
        plateByTrack[c.trackId]?.let { if (it.kmh == null) it.kmh = kmh }
        overlay.flash()
        // eski yarim olcumleri temizle
        val cut = SystemClock.elapsedRealtime() - 30_000
        speedFirst.entries.removeAll { it.value.second < cut }
    }

    // ---------------- Foto / video ----------------

    private fun flashScreen() {
        val f = findViewById<View>(R.id.flash)
        f.alpha = 0.8f
        f.animate().alpha(0f).setDuration(250).start()
    }

    private fun takePhoto(silent: Boolean = false) {
        if (preview.width == 0) return
        val bmp = composer.snapshot(1080)
        if (!silent) flashScreen()
        io.execute {
            val msg = try {
                L.t("Kaydedildi: ", "Saved: ") + Gallery.savePhoto(this, bmp)
            } catch (e: Exception) {
                Log.e(TAG, "photo", e); L.t("Kaydedilemedi: ", "Save failed: ") + e.message
            } finally { bmp.recycle() }
            if (!silent) runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun toggleRecording() {
        if (recorder.isRecording) { stopRecording(); return }
        try {
            recorder.start()
        } catch (e: Exception) {
            Log.e(TAG, "record", e)
            Toast.makeText(this, L.t("Kayıt başlatılamadı: ", "Could not record: ") + e.message, Toast.LENGTH_LONG).show()
            return
        }
        btnRecord.text = "■"
        overlay.recording = true
        tickRecTimer()
    }

    private fun stopRecording() {
        val label = recorder.stop()
        recorder.currentFrame?.recycle(); recorder.currentFrame = null
        btnRecord.text = "●"
        overlay.recording = false
        titleView.setTextColor(Style.ACCENT)
        updateTexts()
        Toast.makeText(
            this,
            if (label != null) L.t("Video kaydedildi: ", "Video saved: ") + label else L.t("Video boş, silindi", "Empty video discarded"),
            Toast.LENGTH_LONG
        ).show()
    }

    private fun tickRecTimer() {
        if (!recorder.isRecording) return
        val s = (System.currentTimeMillis() - recorder.startedAt) / 1000
        titleView.text = "● REC %02d:%02d".format(Locale.US, s / 60, s % 60)
        titleView.setTextColor(Style.RED)
        titleView.postDelayed({ tickRecTimer() }, 500)
    }

    // ---------------- Kamera ----------------

    private fun zoomBy(factor: Float) {
        val cam = camera ?: return
        val z = cam.cameraInfo.zoomState.value ?: return
        cam.cameraControl.setZoomRatio((z.zoomRatio * factor).coerceIn(z.minZoomRatio, z.maxZoomRatio))
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val ratio = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .build()
            val previewUc = Preview.Builder().setResolutionSelector(ratio).build().also {
                it.surfaceProvider = preview.surfaceProvider
            }
            // Plaka okuyabilmek icin yuksek cozunurluk; dondurme CameraX'te yapilir
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(
                            ResolutionStrategy(Size(1440, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                        ).build()
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setOutputImageRotationEnabled(true)
                .build()
            analysis.setAnalyzer(executor, ::analyze)

            val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            try {
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, selector, previewUc, analysis).also { cam ->
                    cam.cameraInfo.zoomState.observe(this) { z -> overlay.zoom = z.zoomRatio; overlay.invalidate() }
                }
            } catch (e: Exception) {
                Log.e(TAG, "bind", e)
                Toast.makeText(this, L.t("Kamera açılamadı: ", "Camera failed: ") + e.message, Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** Kareyi yeniden kullanilan bitmap'e kopyalar (her karede 6 MB ayirmamak icin). */
    private fun frameOf(image: ImageProxy): Bitmap {
        val p = image.planes[0]
        val w = image.width; val h = image.height
        if (p.pixelStride == 4 && p.rowStride == w * 4) {
            var b = frameBmp
            if (b == null || b.width != w || b.height != h) {
                b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); frameBmp = b
            }
            p.buffer.rewind()
            b.copyPixelsFromBuffer(p.buffer)
            return b
        }
        return image.toBitmap().also { frameBmp = it }
    }

    private fun analyze(image: ImageProxy) {
        val det = detector
        if (det == null || paused) { image.close(); return }
        val bmp = try { frameOf(image) } finally { image.close() }

        val t0 = SystemClock.elapsedRealtime()
        val allowed = enabled
        val raw = det.detect(bmp, conf).filter { it.cls in allowed }
        val pg = page
        val lines = when (pg) {
            2 -> floatArrayOf(lineFrac * bmp.height)
            3 -> floatArrayOf(speedA * bmp.height, speedB * bmp.height)
            else -> null
        }
        val crossings = ArrayList<Crossing>()
        val dets = tracker.update(raw, lines, crossings, t0)
        val ms = (SystemClock.elapsedRealtime() - t0).toFloat()
        if (platesOn) plateReader.submit(bmp, dets)

        // Guvenlik alani: nesnenin "ayak" noktasi alanin icinde mi?
        val z = zone
        val inside = HashMap<Int, Int>()
        if (zoneOn && z != null) {
            for (d in dets) {
                if (d.name != "person" && d.name != "bicycle" && d.name !in PlateReader.VEHICLES) continue
                var fx = d.box.centerX() / bmp.width
                if (front) fx = 1f - fx
                val fy = d.box.bottom / bmp.height
                if (z.contains(fx, fy)) inside[d.id] = d.cls
            }
        }

        val now = SystemClock.elapsedRealtime()
        if (lastFrame != 0L) {
            val inst = 1000f / (now - lastFrame).coerceAtLeast(1)
            fpsAvg = if (fpsAvg == 0f) inst else fpsAvg * 0.9f + inst * 0.1f
        }
        lastFrame = now

        if (++frameNo % 30 == 0) Log.i(TAG, "fps=%.1f %dx%d pre=%.1f infer=%.1f total=%.0f".format(Locale.US, fpsAvg, bmp.width, bmp.height, det.lastPreMs, det.lastInferMs, ms))
        val counts = dets.groupingBy { it.cls }.eachCount()
        val w = bmp.width; val h = bmp.height
        val plates = if (platesOn) plateReader.plateById else emptyMap()
        com.kiriko.aidetect.car.RadarBus.publish(bmp, dets, plates, counts, fpsAvg)   // Android Auto screen
        val mirrored = front
        val zoneActive = zoneOn && z != null
        runOnUiThread {
            if (paused) return@runOnUiThread
            for (c in crossings) {
                when (pg) {
                    2 -> {
                        lineCounts[c.cls] = (lineCounts[c.cls] ?: 0) + 1
                        if (c.down) downCount++ else upCount++
                        overlay.flash()
                    }
                    3 -> onSpeedCrossing(c)
                }
            }
            if (zoneActive) onZone(inside) else if (overlay.zoneBreach) { overlay.zoneBreach = false; zoneInside = emptySet() }
            val nowWall = System.currentTimeMillis()
            speedById.entries.removeAll { nowWall - it.value.second > 6_000 }
            overlay.fps = fpsAvg
            overlay.setResults(dets, plates, speedById.mapValues { it.value.first }, w, h, mirrored)
            lastInferMs = ms
            lastCounts = counts
            refreshStats()
            if (recorder.isRecording) {
                recorder.currentFrame?.recycle()
                recorder.currentFrame = preview.bitmap
                recorder.writeFrame()
            }
        }
    }

    private fun refreshStats(statusOverride: String? = null) {
        val status = statusOverride ?: if (paused) L.t("Durduruldu", "Paused") else L.t("Çalışıyor", "Running")
        val running = statusOverride == null && !paused
        val statusRow = StatsView.Row(L.t("Durum", "Status"), status, if (running) Style.GREEN else Style.AMBER)
        val speedRow = StatsView.Row(L.t("İşlem Hızı", "Processing Speed"), "%.1f FPS".format(Locale.US, if (paused) 0f else fpsAvg), Style.AMBER)
        when (page) {
            1 -> stats.updatePlates(
                L.t("Plaka Radarı", "Plate Radar"), page, plateLog,
                listOf(
                    StatsView.Row(L.t("Okunan plaka", "Plates read"), "${plateLog.size}", Style.TEXT),
                    StatsView.Row(L.t("Aranan liste", "Watchlist"), "${watchlist.size}" + if (plateLog.any { it.watched }) " · 🚨" else "", if (plateLog.any { it.watched }) Style.RED else Style.TEXT),
                    StatsView.Row(L.t("Plaka okuma", "Plate reading"), onOff(platesOn) + if (geoOn) " · 📍" else "", if (platesOn) Style.GREEN else Style.AMBER),
                ),
                if (platesOn) L.t("Araç bekleniyor… (yakınlaştırmak için iki parmak)", "Waiting for vehicles… (pinch to zoom)")
                else L.t("Plaka okuma kapalı (⚙ Ayarlar)", "Plate reading is off (⚙ Settings)")
            )
            2 -> stats.update(
                L.t("Çizgi Sayacı", "Line Counter"), page, lineCounts,
                listOf(
                    StatsView.Row(L.t("Toplam geçen", "Total crossed"), "${downCount + upCount}", Style.TEXT),
                    StatsView.Row(L.t("↓ Aşağı  /  ↑ Yukarı", "↓ Down  /  ↑ Up"), "$downCount / $upCount", Style.ACCENT),
                    speedRow, statusRow,
                ),
                L.t("Henüz çizgiyi geçen yok", "Nothing crossed yet")
            )
            3 -> {
                val clock = SimpleDateFormat("HH:mm:ss", Locale.US)
                val rows = speedLog.map { r ->
                    val name = Classes.en[r.cls]
                    val plate = plateByTrack[r.trackId]?.text
                    StatsView.ListRow(
                        Style.iconFor(name), L.cap(L.name(r.cls)) + " #${r.trackId}",
                        (plate?.let { "$it · " } ?: "") + clock.format(Date(r.time)),
                        "%.0f km/h".format(Locale.US, r.kmh),
                        when { r.kmh > 90 -> Style.RED; r.kmh > 50 -> Style.AMBER; else -> Style.GREEN }
                    )
                }
                val avg = if (speedLog.isEmpty()) 0f else speedLog.map { it.kmh }.average().toFloat()
                stats.updateList(
                    L.t("Hız Ölçümü", "Speed Check"), page, rows,
                    listOf(
                        StatsView.Row(L.t("A-B mesafesi", "A-B distance"), "%.1f m".format(Locale.US, speedDist), Style.ACCENT),
                        StatsView.Row(L.t("Ölçülen / Ortalama", "Measured / Average"), "${speedLog.size} / %.0f km/h".format(Locale.US, avg), Style.TEXT),
                        StatsView.Row(L.t("En yüksek", "Highest"), "%.0f km/h".format(Locale.US, speedLog.maxOfOrNull { it.kmh } ?: 0f), Style.AMBER),
                    ),
                    L.t("A ve B çizgisini geçen araç bekleniyor…", "Waiting for a vehicle to pass A and B…")
                )
            }
            else -> stats.update(
                L.t("Tespit İstatistikleri", "Detection Statistics"), page, lastCounts,
                listOf(
                    speedRow,
                    StatsView.Row(L.t("Model Süresi", "Inference"), "%.0f ms".format(Locale.US, lastInferMs), Style.TEXT),
                    statusRow,
                ),
                L.t("Nesne bulunamadı", "No objects")
            )
        }
    }

    override fun onPause() {
        super.onPause()
        if (recorder.isRecording) stopRecording()
        geo.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.execute { detector?.close() }
        executor.shutdown()
        io.shutdown()
        plateReader.close()
        alarm.close()
    }

    companion object { private const val TAG = "KirikoRadar" }
}
