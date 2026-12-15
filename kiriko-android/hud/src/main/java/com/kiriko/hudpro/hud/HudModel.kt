package com.kiriko.hudpro.hud

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Renk temaları. Renkler android.graphics ARGB tamsayılarıdır; hem Canvas hem Compose tarafında kullanılır. */
enum class HudTheme(
    val title: String,
    val description: String,
    val primary: Int,
    val secondary: Int,
    val accent: Int,
    val lineWeight: Float = 1f
) {
    GLASS("Glass", "Yarı saydam cam paneller", 0xFFC8F2FF.toInt(), 0xFF9DABFF.toInt(), 0xFFFFFFFF.toInt()),
    IRON("Iron Man esintili", "İç içe holografik halkalar", 0xFFFF5F61.toInt(), 0xFF77F3FF.toInt(), 0xFFFFD36B.toInt()),
    PILOT("Pilot", "Yeşil ufuk çizgisi ve kokpit ızgarası", 0xFF80FF92.toInt(), 0xFFC8FFD0.toInt(), 0xFFE8FFE0.toInt()),
    KIRIKO("Kiriko", "Elektrik mavisi ve turuncu gösterge yayları", 0xFF28BDFF.toInt(), 0xFFFF8A35.toInt(), 0xFFFFFFFF.toInt()),
    CYBERPUNK("Cyberpunk", "Pembe, mavi, mor, sarı ve cyan", 0xFFFF0080.toInt(), 0xFF00FFFF.toInt(), 0xFFFCEE09.toInt()),
    MINIMAL("Minimal", "İnce beyaz çizgiler", 0xFFFFFFFF.toInt(), 0xFFBFC9D5.toInt(), 0xFFFFFFFF.toInt(), .6f),
    TACTICAL("Askeri / Taktik", "Gece görüşü fosfor yeşili, mil-dot nişangah, kehribar uyarılar",
        0xFF39FF14.toInt(), 0xFFA6FF6E.toInt(), 0xFFFFB000.toInt(), .9f),
    SPORT("Spor telemetri", "Beyaz ince hatlar, köşeleri kesik çerçeve, mavi hız yayı",
        0xFFF4F6F8.toInt(), 0xFF3FA9F5.toInt(), 0xFFFF8A3D.toInt(), .8f),
    JET("Savaş uçağı", "Soluk fosfor yeşili jet HUD'u, yön şeridi ve kehribar kilit işaretleri",
        0xFF8FE3A0.toInt(), 0xFFE4F4E4.toInt(), 0xFFFFB547.toInt(), .75f)
}

/** Gösterge türleri. [width]/[height], ekranın kısa kenarına göre temel boyuttur. */
enum class WidgetType(val title: String, val width: Float, val height: Float) {
    FRAME("Tema nişangahı", .55f, .55f),
    SPEED("Hız (GPS)", .42f, .34f),
    COMPASS("Pusula şeridi", .80f, .16f),
    HORIZON("Yapay ufuk", .40f, .40f),
    ALTITUDE("İrtifa", .38f, .13f),
    GFORCE("G-kuvveti", .30f, .30f),
    CLOCK("Saat", .36f, .13f),
    BATTERY("Pil", .30f, .10f),
    COORDS("Konum", .62f, .12f),
    TILT("Eğim / yatış", .40f, .12f),
    PRESSURE("Basınç", .34f, .12f),
    WORLD_HORIZON("Gerçek ufuk çizgisi (kamera)", .9f, .12f),
    MAX("Maksimumlar", .62f, .13f),
    MEDIA("Çalan müzik", .62f, .13f),
    SPEED_LIMIT("Hız limiti", .2f, .2f),
    RPM("Devir (OBD)", .42f, .34f),
    COOLANT("Su sıcaklığı (OBD)", .38f, .13f),
    THROTTLE("Gaz kelebeği (OBD)", .38f, .13f),
    ENGINE_LOAD("Motor yükü (OBD)", .38f, .13f),
    FUEL("Yakıt seviyesi (OBD)", .38f, .13f),
    VOLTAGE("Akü voltajı (OBD)", .34f, .12f),
    INTAKE("Emme havası (OBD)", .38f, .13f),
    MINIMAP("Mini harita (rota)", .42f, .42f),
    PERF("Performans paneli (telefon)", .66f, .66f),
    CPU("İşlemci (CPU)", .62f, .30f),
    GPU("Grafik işlemci (GPU)", .62f, .24f),
    RAM("Bellek (RAM)", .62f, .24f),
    STORAGE("Depolama", .62f, .13f),
    NETWORK("Ağ hızı", .62f, .24f),
    PHONE_TEMP("Telefon sıcaklığı / güç", .62f, .13f),
    HEART("Nabız (Galaxy Watch)", .38f, .13f),
    VEHICLE("Araç simgesi (motor / araba / uçak)", .5f, .3f)
}

data class HudWidget(
    val id: String,
    val type: WidgetType,
    val x: Float,
    val y: Float,
    val scale: Float = 1f,
    val rotation: Float = 0f,
    val look: WidgetLook = WidgetLook.CLASSIC
)

/** Göstergenin çizim biçimi; bir göstergede hangilerinin seçilebildiğini [WidgetType.looks] söyler. */
enum class WidgetLook(val title: String) {
    CLASSIC("Klasik"), RING("Halka"), ECG("EKG"), VIEWFINDER("Vizör"), TAPE("Şerit"), RADAR("Radar"),
    MOTO("Motosiklet"), CAR("Araba"), PLANE("Uçak")
}

/** Halka görünümü, değer aralığı belli göstergelerde anlamlı. */
private val viewfinderTypes = setOf(
    WidgetType.SPEED, WidgetType.RPM, WidgetType.ALTITUDE, WidgetType.CLOCK, WidgetType.BATTERY,
    WidgetType.TILT, WidgetType.PRESSURE, WidgetType.MAX, WidgetType.GFORCE, WidgetType.COMPASS,
    WidgetType.CPU, WidgetType.GPU, WidgetType.RAM, WidgetType.STORAGE, WidgetType.NETWORK, WidgetType.PHONE_TEMP,
    WidgetType.SPEED_LIMIT
)

private val ringTypes = setOf(
    WidgetType.HEART, WidgetType.COOLANT, WidgetType.THROTTLE, WidgetType.ENGINE_LOAD,
    WidgetType.FUEL, WidgetType.VOLTAGE, WidgetType.INTAKE
)

/** İlk eleman varsayılan görünüm. */
fun WidgetType.looks(): List<WidgetLook> = buildList {
    if (this@looks == WidgetType.VEHICLE) {
        add(WidgetLook.MOTO); add(WidgetLook.CAR); add(WidgetLook.PLANE)
        return@buildList
    }
    add(WidgetLook.CLASSIC)
    if (this@looks in ringTypes) add(WidgetLook.RING)
    if (this@looks == WidgetType.HEART) add(WidgetLook.ECG)
    if (this@looks in ringTypes || this@looks in viewfinderTypes) add(WidgetLook.VIEWFINDER)
    if (this@looks == WidgetType.SPEED || this@looks == WidgetType.ALTITUDE) add(WidgetLook.TAPE)
    if (this@looks == WidgetType.MINIMAP) add(WidgetLook.RADAR)
}

/** Görünüme göre temel en ve boy (ekranın kısa kenarına oran): halka kare, EKG geniş ve alçak. */
fun HudWidget.baseWidth(): Float = when (look) {
    WidgetLook.RING -> .26f
    WidgetLook.ECG -> .46f
    WidgetLook.VIEWFINDER -> .24f
    WidgetLook.TAPE -> .16f
    else -> type.width
}

fun HudWidget.baseHeight(): Float = when (look) {
    WidgetLook.RING -> .26f
    WidgetLook.ECG -> .17f
    WidgetLook.VIEWFINDER -> .56f
    WidgetLook.TAPE -> .5f
    else -> type.height
}

data class HudLayout(
    val name: String,
    val theme: HudTheme,
    val opacity: Float,
    val widgets: List<HudWidget>,
    /** Yatay kullanım için ayrı yerleşim; boşsa varsayılan yatay yerleşim kullanılır. */
    val landscapeWidgets: List<HudWidget> = emptyList(),
    /** Ekran üstü (overlay) pencere için ayrı, sade yerleşim; boşsa varsayılan sade yerleşim. */
    val overlayWidgets: List<HudWidget> = emptyList(),
    /** Android Auto (araç / MotoPlay ekranı) için ayrı yerleşim; boşsa temanın varsayılan araç yerleşimi. */
    val carWidgets: List<HudWidget> = emptyList()
) {
    fun overlayWidgetsOrDefault(): List<HudWidget> = overlayWidgets.ifEmpty { defaultOverlayWidgets }

    fun carWidgetsOrDefault(): List<HudWidget> = carWidgets.ifEmpty { defaultCarWidgets(theme) }

    fun widgetsFor(landscape: Boolean): List<HudWidget> =
        if (!landscape) widgets else landscapeWidgets.ifEmpty { defaultLandscapeWidgets }

    fun withWidgets(landscape: Boolean, list: List<HudWidget>): HudLayout =
        if (landscape) copy(landscapeWidgets = list) else copy(widgets = list)
}

/** AR modunda GPS konumuyla işaretlenen yer. */
data class Waypoint(val id: String, val name: String, val latitude: Double, val longitude: Double)

enum class NightMode(val title: String) { OFF("Kapalı"), ON("Açık"), AUTO("Otomatik") }

data class HudSettings(
    val speedLimit: Int = 0,
    val speedSound: Boolean = true,
    val nightMode: NightMode = NightMode.AUTO,
    val overlayKeepScreenOn: Boolean = true,
    val pitchOffset: Float = 0f,
    val rollOffset: Float = 0f,
    /** Son bağlanılan OBD adaptörünün Bluetooth adresi. */
    val obdAddress: String? = null,
    val obdName: String? = null,
    val obdAutoConnect: Boolean = true,
    /** OBD bağlıyken hız göstergesi araçtan gelen hızı kullansın (GPS yerine). */
    val useObdSpeed: Boolean = true,
    val rpmMax: Int = 7000,
    /** Mini haritada harita zemini (internetten indirilir, önbelleğe alınır). */
    val mapTiles: Boolean = true,
    /** Mini haritanın yarıçapı (m); hız arttıkça otomatik büyür. */
    val mapRadiusM: Int = 350,
    /** Ekran üstü HUD: false = taşınabilir küçük pencere, true = tam ekran (dokunuşlar alta geçer). */
    val overlayFullScreen: Boolean = false
)

/** Uygulama genelindeki ayarlar; değişiklikler anında sensör katmanına ve çizime yansır. */
object Settings {
    val flow = kotlinx.coroutines.flow.MutableStateFlow(HudSettings())
    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val raw = context.applicationContext.getSharedPreferences("hud_settings", Context.MODE_PRIVATE)
            .getString("settings", null) ?: return
        runCatching {
            val o = JSONObject(raw)
            flow.value = HudSettings(
                speedLimit = o.optInt("speedLimit", 0),
                speedSound = o.optBoolean("speedSound", true),
                nightMode = NightMode.entries.firstOrNull { it.name == o.optString("nightMode") } ?: NightMode.AUTO,
                overlayKeepScreenOn = o.optBoolean("overlayKeepScreenOn", true),
                pitchOffset = o.optDouble("pitchOffset", 0.0).toFloat(),
                rollOffset = o.optDouble("rollOffset", 0.0).toFloat(),
                obdAddress = o.optString("obdAddress").ifEmpty { null },
                obdName = o.optString("obdName").ifEmpty { null },
                obdAutoConnect = o.optBoolean("obdAutoConnect", true),
                useObdSpeed = o.optBoolean("useObdSpeed", true),
                rpmMax = o.optInt("rpmMax", 7000),
                mapTiles = o.optBoolean("mapTiles", true),
                mapRadiusM = o.optInt("mapRadiusM", 350),
                overlayFullScreen = o.optBoolean("overlayFullScreen", false)
            )
        }
    }

    /** Geri yüklemeden sonra ayarları dosyadan yeniden okur. */
    fun reload(context: Context) {
        loaded = false
        flow.value = HudSettings()
        load(context)
    }

    fun update(context: Context, change: (HudSettings) -> HudSettings) {
        load(context)
        val s = change(flow.value)
        flow.value = s
        val o = JSONObject().put("speedLimit", s.speedLimit).put("speedSound", s.speedSound)
            .put("nightMode", s.nightMode.name).put("overlayKeepScreenOn", s.overlayKeepScreenOn)
            .put("pitchOffset", s.pitchOffset.toDouble()).put("rollOffset", s.rollOffset.toDouble())
            .put("obdAddress", s.obdAddress ?: "").put("obdName", s.obdName ?: "")
            .put("obdAutoConnect", s.obdAutoConnect).put("useObdSpeed", s.useObdSpeed).put("rpmMax", s.rpmMax)
            .put("mapTiles", s.mapTiles).put("mapRadiusM", s.mapRadiusM)
            .put("overlayFullScreen", s.overlayFullScreen)
        context.applicationContext.getSharedPreferences("hud_settings", Context.MODE_PRIVATE)
            .edit().putString("settings", o.toString()).apply()
    }
}

/** Ekran üstü pencerenin en/boy oranı (genişlik / yükseklik). */
const val OVERLAY_ASPECT = 1.6f

val defaultOverlayWidgets: List<HudWidget> = listOf(
    HudWidget("o-speed", WidgetType.SPEED, .27f, .52f, 1.9f),
    HudWidget("o-clock", WidgetType.CLOCK, .74f, .3f, 1.35f),
    HudWidget("o-compass", WidgetType.COMPASS, .74f, .7f, .75f)
)

/** Android Auto ekranının (göstergenin çizildiği alan) yaklaşık en/boy oranı: 800 x 360. */
const val CAR_ASPECT = 2.2f

/**
 * Her temanın araç ekranı (Android Auto) için kendi varsayılan göstergeleri: geniş ve alçak ekrana göre
 * yerleştirilmiş, eldivenle uzaktan okunacak kadar büyük. Kimlikler sabit (editörde seçim için).
 */
fun defaultCarWidgets(theme: HudTheme): List<HudWidget> {
    fun c(type: WidgetType, x: Float, y: Float, scale: Float) = HudWidget("c-${type.name.lowercase()}", type, x, y, scale)
    return when (theme) {
        // Sade cam kartlar: büyük hız, yanında hava basıncı / irtifa / eğim.
        HudTheme.GLASS -> listOf(
            c(WidgetType.CLOCK, .5f, .1f, .9f), c(WidgetType.SPEED, .27f, .56f, 2f),
            c(WidgetType.PRESSURE, .76f, .36f, 1.1f), c(WidgetType.ALTITUDE, .76f, .58f, 1.1f), c(WidgetType.TILT, .76f, .8f, 1.1f)
        )
        // Halkalar: G-kuvveti, ortada hız, sağda ufuk, altta rekorlar.
        HudTheme.IRON -> listOf(
            c(WidgetType.COMPASS, .5f, .09f, 1f), c(WidgetType.GFORCE, .14f, .55f, 1.5f), c(WidgetType.SPEED, .5f, .56f, 1.6f),
            c(WidgetType.HORIZON, .86f, .55f, 1.1f), c(WidgetType.MAX, .5f, .92f, .9f)
        )
        // Kokpit: ortada nişangah, solda hız, sağda irtifa ve eğim.
        HudTheme.PILOT -> listOf(
            c(WidgetType.COMPASS, .5f, .09f, 1f), c(WidgetType.FRAME, .5f, .56f, 1.3f), c(WidgetType.SPEED, .15f, .56f, 1.4f),
            c(WidgetType.ALTITUDE, .85f, .42f, 1.1f), c(WidgetType.TILT, .85f, .62f, 1.1f), c(WidgetType.CLOCK, .85f, .84f, .9f)
        )
        // Neon: üstte çalan müzik, hız, G-kuvveti, ufuk.
        HudTheme.CYBERPUNK -> listOf(
            c(WidgetType.MEDIA, .5f, .09f, 1f), c(WidgetType.SPEED, .2f, .56f, 1.6f), c(WidgetType.GFORCE, .52f, .56f, 1.4f),
            c(WidgetType.HORIZON, .83f, .52f, 1.1f), c(WidgetType.CLOCK, .83f, .9f, .8f)
        )
        // Yalnızca gerekenler: kocaman hız, saat ve yön.
        HudTheme.MINIMAL -> listOf(
            c(WidgetType.SPEED, .3f, .52f, 2.2f), c(WidgetType.CLOCK, .76f, .36f, 1.2f), c(WidgetType.COMPASS, .76f, .7f, .9f)
        )
        // Gece görüşü: mil-dot nişangah, hız, ufuk, koordinat.
        HudTheme.TACTICAL -> listOf(
            c(WidgetType.COMPASS, .5f, .09f, 1f), c(WidgetType.CLOCK, .89f, .1f, .7f), c(WidgetType.FRAME, .5f, .56f, 1.2f),
            c(WidgetType.SPEED, .15f, .56f, 1.4f), c(WidgetType.HORIZON, .85f, .52f, 1f), c(WidgetType.COORDS, .5f, .93f, .9f)
        )
        // Spor telemetri: solda harita, ortada G, sağda büyük hız yayı.
        HudTheme.SPORT -> listOf(
            c(WidgetType.CLOCK, .88f, .1f, .8f), c(WidgetType.MINIMAP, .15f, .55f, 1.15f), c(WidgetType.GFORCE, .43f, .55f, 1.2f),
            c(WidgetType.SPEED, .76f, .56f, 1.6f), c(WidgetType.ALTITUDE, .43f, .92f, .9f)
        )
        // Jet: ortada nişangah ve yön şeridi, solda hız, sağda irtifa ve eğim.
        HudTheme.JET -> listOf(
            c(WidgetType.SPEED, .07f, .55f, 1.6f).copy(look = WidgetLook.TAPE), c(WidgetType.FRAME, .35f, .55f, 1.25f),
            c(WidgetType.ALTITUDE, .63f, .55f, 1.6f).copy(look = WidgetLook.TAPE),
            c(WidgetType.MINIMAP, .85f, .52f, 1.05f).copy(look = WidgetLook.RADAR)
        )
        // Kiriko ve diğerleri: hız, yapay ufuk, yatış ve irtifa, rekorlar.
        else -> listOf(
            c(WidgetType.COMPASS, .5f, .09f, 1.1f), c(WidgetType.BATTERY, .1f, .09f, .7f), c(WidgetType.CLOCK, .89f, .09f, .8f),
            c(WidgetType.SPEED, .19f, .56f, 1.7f), c(WidgetType.HORIZON, .5f, .55f, 1.2f), c(WidgetType.TILT, .81f, .44f, 1.1f),
            c(WidgetType.ALTITUDE, .81f, .64f, 1.1f), c(WidgetType.MAX, .5f, .93f, 1f)
        )
    }
}

/** Sabit kimlikler; editörde seçim yatayda da çalışsın diye her çağrıda yeniden üretilmez. */
val defaultLandscapeWidgets: List<HudWidget> = listOf(
    HudWidget("l-compass", WidgetType.COMPASS, .5f, .1f, .9f),
    HudWidget("l-battery", WidgetType.BATTERY, .09f, .08f, .7f),
    HudWidget("l-clock", WidgetType.CLOCK, .89f, .08f, .7f),
    HudWidget("l-world", WidgetType.WORLD_HORIZON, .5f, .5f),
    HudWidget("l-frame", WidgetType.FRAME, .5f, .52f, .8f),
    HudWidget("l-speed", WidgetType.SPEED, .13f, .6f, 1.05f),
    HudWidget("l-horizon", WidgetType.HORIZON, .87f, .6f, .85f),
    HudWidget("l-alt", WidgetType.ALTITUDE, .13f, .9f, .75f),
    HudWidget("l-tilt", WidgetType.TILT, .87f, .9f, .75f)
)

/** Gerçek dünyada bir yöne sabitlenen AR paneli. yaw: kuzeyden saat yönünde, pitch: ufkun üstü pozitif. */
data class ArPanel(
    val id: String,
    val type: WidgetType,
    val yaw: Float,
    val pitch: Float,
    val sizeDeg: Float = 26f
)

/** Uygulama içinde düzenlenen etkin yerleşim; overlay servisi değişiklikleri buradan anında görür. */
object ActiveLayout {
    val flow = kotlinx.coroutines.flow.MutableStateFlow<HudLayout?>(null)
}

fun newId(): String = UUID.randomUUID().toString().take(8)

/**
 * Her temanın kendine has varsayılan tasarımı. Temalar birbirinden bağımsızdır: her biri kendi göstergelerini,
 * yerleşimini ve şeffaflığını ayrı saklar (bkz. HudStore).
 */
fun defaultLayout(theme: HudTheme = HudTheme.KIRIKO, opacity: Float = .9f): HudLayout {
    fun w(type: WidgetType, x: Float, y: Float, scale: Float = 1f) = HudWidget(newId(), type, x, y, scale)
    val widgets = when (theme) {
        // Elektrik mavisi + turuncu: klasik sürüş HUD'u, büyük hız ve yapay ufuk.
        HudTheme.KIRIKO -> listOf(
            w(WidgetType.COMPASS, .5f, .09f), w(WidgetType.CLOCK, .78f, .17f, .8f), w(WidgetType.BATTERY, .2f, .17f, .8f),
            w(WidgetType.FRAME, .5f, .45f), w(WidgetType.SPEED, .27f, .74f), w(WidgetType.HORIZON, .74f, .74f, .8f),
            w(WidgetType.ALTITUDE, .27f, .87f, .85f), w(WidgetType.TILT, .74f, .87f, .85f)
        )
        // Cam kartlar: sade, ortalanmış, okunaklı.
        HudTheme.GLASS -> listOf(
            w(WidgetType.CLOCK, .5f, .09f, .9f), w(WidgetType.BATTERY, .16f, .17f, .7f), w(WidgetType.PRESSURE, .8f, .17f, .75f),
            w(WidgetType.FRAME, .5f, .43f), w(WidgetType.SPEED, .5f, .72f, 1.15f),
            w(WidgetType.ALTITUDE, .27f, .9f, .8f), w(WidgetType.TILT, .73f, .9f, .8f)
        )
        // Halkalar: büyük reaktör nişangahı, iki yanda G ve ufuk.
        HudTheme.IRON -> listOf(
            w(WidgetType.COMPASS, .5f, .07f), w(WidgetType.CLOCK, .22f, .15f, .7f), w(WidgetType.BATTERY, .8f, .15f, .7f),
            w(WidgetType.FRAME, .5f, .41f, 1.35f), w(WidgetType.GFORCE, .18f, .74f, .95f), w(WidgetType.SPEED, .5f, .77f, .95f),
            w(WidgetType.HORIZON, .82f, .74f, .7f), w(WidgetType.MAX, .5f, .92f, .85f)
        )
        // Kokpit: büyük uçuş göstergesi, hız solda, irtifa sağda.
        HudTheme.PILOT -> listOf(
            w(WidgetType.COMPASS, .5f, .08f), w(WidgetType.FRAME, .5f, .42f, 1.5f),
            w(WidgetType.SPEED, .21f, .77f, .85f), w(WidgetType.ALTITUDE, .77f, .72f, .85f),
            w(WidgetType.TILT, .77f, .84f, .85f), w(WidgetType.CLOCK, .5f, .93f, .75f)
        )
        // Neon: köşeli paneller, müzik ve G-kuvveti.
        HudTheme.CYBERPUNK -> listOf(
            w(WidgetType.CLOCK, .5f, .08f), w(WidgetType.BATTERY, .16f, .16f, .7f), w(WidgetType.FRAME, .5f, .41f, 1.15f),
            w(WidgetType.SPEED, .27f, .72f), w(WidgetType.GFORCE, .76f, .71f, .85f), w(WidgetType.MEDIA, .5f, .9f, .9f)
        )
        // En az gösterge: nişangah, hız, saat.
        HudTheme.MINIMAL -> listOf(
            w(WidgetType.CLOCK, .5f, .09f, .8f), w(WidgetType.FRAME, .5f, .45f), w(WidgetType.SPEED, .5f, .8f, .9f)
        )
        // Askeri: büyük mil-dot, pusula, koordinat ve mini harita.
        HudTheme.TACTICAL -> listOf(
            w(WidgetType.COMPASS, .5f, .07f), w(WidgetType.BATTERY, .16f, .15f, .7f), w(WidgetType.CLOCK, .8f, .15f, .7f),
            w(WidgetType.FRAME, .5f, .42f, 1.3f), w(WidgetType.SPEED, .25f, .74f, .9f), w(WidgetType.MINIMAP, .78f, .73f, .7f),
            w(WidgetType.COORDS, .5f, .93f, .9f)
        )
        // Spor telemetri: sağ üstte saat ve irtifa, solda harita, sağ altta hız yayı.
        HudTheme.SPORT -> listOf(
            w(WidgetType.CLOCK, .76f, .07f, .8f), w(WidgetType.ALTITUDE, .76f, .16f, .8f), w(WidgetType.FRAME, .5f, .42f, 1.3f),
            w(WidgetType.MINIMAP, .25f, .76f, .65f), w(WidgetType.SPEED, .72f, .75f, .95f), w(WidgetType.TILT, .5f, .93f, .8f)
        )
        // Jet: yön şeridi ve nişangah, iki yanda hız ve irtifa, altta konum.
        HudTheme.JET -> listOf(
            w(WidgetType.CLOCK, .8f, .07f, .7f), w(WidgetType.FRAME, .5f, .36f, 1.35f),
            w(WidgetType.SPEED, .1f, .36f).copy(look = WidgetLook.TAPE), w(WidgetType.ALTITUDE, .9f, .36f).copy(look = WidgetLook.TAPE),
            w(WidgetType.VEHICLE, .3f, .7f, .75f).copy(look = WidgetLook.PLANE),
            w(WidgetType.MINIMAP, .75f, .7f, .6f).copy(look = WidgetLook.RADAR), w(WidgetType.COORDS, .5f, .84f, .85f)
        )
    }
    return HudLayout(name = theme.title, theme = theme, opacity = opacity, widgets = widgets)
}

private fun HudWidget.toJson() = JSONObject()
    .put("id", id).put("type", type.name).put("x", x.toDouble()).put("y", y.toDouble())
    .put("scale", scale.toDouble()).put("rotation", rotation.toDouble()).put("look", look.name)

private fun JSONObject.toWidget(): HudWidget? {
    val type = WidgetType.entries.firstOrNull { it.name == optString("type") } ?: return null
    return HudWidget(
        optString("id").ifEmpty { newId() }, type,
        optDouble("x", .5).toFloat(), optDouble("y", .5).toFloat(),
        optDouble("scale", 1.0).toFloat(), optDouble("rotation", 0.0).toFloat(),
        WidgetLook.entries.firstOrNull { it.name == optString("look") }?.takeIf { it in type.looks() } ?: type.looks().first()
    )
}

fun HudLayout.toJson(): JSONObject = JSONObject()
    .put("name", name).put("theme", theme.name).put("opacity", opacity.toDouble())
    .put("widgets", JSONArray().apply { widgets.forEach { put(it.toJson()) } })
    .put("landscape", JSONArray().apply { landscapeWidgets.forEach { put(it.toJson()) } })
    .put("overlay", JSONArray().apply { overlayWidgets.forEach { put(it.toJson()) } })
    .put("car", JSONArray().apply { carWidgets.forEach { put(it.toJson()) } })

fun JSONObject.toLayout(): HudLayout {
    val list = optJSONArray("widgets") ?: JSONArray()
    return HudLayout(
        name = optString("name", "Adsız"),
        theme = HudTheme.entries.firstOrNull { it.name == optString("theme") } ?: HudTheme.KIRIKO,
        opacity = optDouble("opacity", .9).toFloat().coerceIn(0f, 1f),
        widgets = (0 until list.length()).mapNotNull { list.optJSONObject(it)?.toWidget() },
        landscapeWidgets = optJSONArray("landscape")?.let { wide ->
            (0 until wide.length()).mapNotNull { wide.optJSONObject(it)?.toWidget() }
        } ?: emptyList(),
        overlayWidgets = optJSONArray("overlay")?.let { small ->
            (0 until small.length()).mapNotNull { small.optJSONObject(it)?.toWidget() }
        } ?: emptyList(),
        carWidgets = optJSONArray("car")?.let { car ->
            (0 until car.length()).mapNotNull { car.optJSONObject(it)?.toWidget() }
        } ?: emptyList()
    )
}

/** Tüm kalıcı ayarlar tek SharedPreferences dosyasında JSON olarak tutulur. */
class HudStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("hud_settings", Context.MODE_PRIVATE)

    /** Seçili temanın tasarımı. */
    fun activeLayout(): HudLayout {
        migrate()
        val theme = HudTheme.entries.firstOrNull { it.name == prefs.getString("active_theme", null) } ?: HudTheme.KIRIKO
        return layoutFor(theme)
    }

    /** Bir temanın kendi tasarımı; hiç düzenlenmediyse o temanın varsayılanı. */
    fun layoutFor(theme: HudTheme): HudLayout {
        prefs.getString("theme_layout_${theme.name}", null)?.let { raw ->
            runCatching { return JSONObject(raw).toLayout().copy(theme = theme) }
        }
        return defaultLayout(theme)
    }

    /** Tasarımı yalnızca kendi temasının yerine yazar ve o temayı etkin yapar; diğer temalar etkilenmez. */
    fun saveActive(layout: HudLayout) {
        prefs.edit()
            .putString("theme_layout_${layout.theme.name}", layout.toJson().toString())
            .putString("active_theme", layout.theme.name)
            .apply()
    }

    /** Bir temayı fabrika ayarına döndürür. */
    fun resetTheme(theme: HudTheme): HudLayout {
        prefs.edit().remove("theme_layout_${theme.name}").apply()
        return defaultLayout(theme)
    }

    /** Eski sürümdeki tek ortak tasarımı, kendi temasının tasarımı olarak taşır. */
    private fun migrate() {
        val old = prefs.getString("active_layout", null) ?: return
        runCatching {
            val layout = JSONObject(old).toLayout()
            if (!prefs.contains("theme_layout_${layout.theme.name}")) {
                prefs.edit().putString("theme_layout_${layout.theme.name}", old).putString("active_theme", layout.theme.name).apply()
            }
        }
        prefs.edit().remove("active_layout").apply()
    }

    fun savedLayouts(): List<HudLayout> {
        val raw = prefs.getString("saved_layouts", null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { array.optJSONObject(it)?.toLayout() }
        }.getOrDefault(emptyList())
    }

    fun saveNamed(layout: HudLayout) {
        val list = savedLayouts().filterNot { it.name == layout.name } + layout
        prefs.edit().putString("saved_layouts", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()).apply()
    }

    fun deleteNamed(name: String) {
        val list = savedLayouts().filterNot { it.name == name }
        prefs.edit().putString("saved_layouts", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()).apply()
    }

    fun arPanels(): List<ArPanel> {
        val raw = prefs.getString("ar_panels", null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val type = WidgetType.entries.firstOrNull { it.name == o.optString("type") } ?: return@mapNotNull null
                ArPanel(o.optString("id").ifEmpty { newId() }, type,
                    o.optDouble("yaw").toFloat(), o.optDouble("pitch").toFloat(), o.optDouble("size", 26.0).toFloat())
            }
        }.getOrDefault(emptyList())
    }

    fun saveArPanels(panels: List<ArPanel>) {
        val array = JSONArray()
        panels.forEach {
            array.put(JSONObject().put("id", it.id).put("type", it.type.name).put("yaw", it.yaw.toDouble())
                .put("pitch", it.pitch.toDouble()).put("size", it.sizeDeg.toDouble()))
        }
        prefs.edit().putString("ar_panels", array.toString()).apply()
    }

    fun waypoints(): List<Waypoint> {
        val raw = prefs.getString("waypoints", null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                Waypoint(o.optString("id"), o.optString("name"), o.optDouble("lat"), o.optDouble("lon"))
            }
        }.getOrDefault(emptyList())
    }

    fun saveWaypoints(list: List<Waypoint>) {
        val array = JSONArray()
        list.forEach {
            array.put(JSONObject().put("id", it.id).put("name", it.name).put("lat", it.latitude).put("lon", it.longitude))
        }
        prefs.edit().putString("waypoints", array.toString()).apply()
    }

    var overlayScale: Float
        get() = prefs.getFloat("overlay_scale", .5f)
        set(value) = prefs.edit().putFloat("overlay_scale", value).apply()

    var overlayX: Int
        get() = prefs.getInt("overlay_x", 40)
        set(value) = prefs.edit().putInt("overlay_x", value).apply()

    var overlayY: Int
        get() = prefs.getInt("overlay_y", 200)
        set(value) = prefs.edit().putInt("overlay_y", value).apply()
}
