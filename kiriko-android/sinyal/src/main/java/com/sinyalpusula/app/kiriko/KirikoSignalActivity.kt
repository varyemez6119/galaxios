package com.sinyalpusula.app.kiriko

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.location.Location
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.sinyalpusula.app.MainActivity
import com.sinyalpusula.app.data.CellReader
import com.sinyalpusula.app.data.HeadingProvider
import com.sinyalpusula.app.data.LocationProvider
import com.sinyalpusula.app.data.OpenCelliDClient
import com.sinyalpusula.app.model.CellRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt

// iPhone'daki Kiriko temasının renkleri
private val Bg = Color(0xFF050505)
private val CardC = Color(0xFF121214)
private val StatC = Color(0xFF1C1C1E)
private val BorderC = Color(0xFF222222)
private val Muted = Color(0xFF8A8A8E)
private val Orange = Color(0xFFFF5F1F)
private val Blue = Color(0xFF00D1FF)
private val Red = Color(0xFFFF3B30)
private val Yellow = Color(0xFFFFCC00)

private data class Op(val mnc: Int, val name: String, val color: Color)

private val OPS = listOf(
    Op(1, "Turkcell", Color(0xFFFFC20E)),
    Op(2, "Vodafone", Color(0xFFE60000)),
    Op(3, "Türk Telekom", Color(0xFF00A0E3)),
)

private data class Tower(
    val id: String, val lat: Double, val lon: Double, val radio: String,
    val cells: Int, val samples: Int, val range: Int,
    val distance: Float = 0f, val bearing: Float = 0f,
)

/** Sinyal Pusulası: iPhone'daki Kiriko "Sinyal" sayfasının birebir Android karşılığı. */
class KirikoSignalActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Configuration.getInstance().load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))
        Configuration.getInstance().userAgentValue = packageName
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Orange, background = Bg, surface = CardC)) {
                SignalScreen(openAdvanced = { startActivity(Intent(this, MainActivity::class.java)) })
            }
        }
    }
}

private fun fmtDist(m: Float): String =
    if (m < 1000) "${m.roundToInt()} m"
    else String.format(Locale("tr", "TR"), if (m < 10000) "%.2f km" else "%.1f km", m / 1000)

private fun dirName(deg: Float): String {
    val names = listOf("K", "KD", "D", "GD", "G", "GB", "B", "KB")
    return names[(((deg % 360 + 360 + 22.5f) / 45).toInt()) % 8]
}

private fun radioLabel(r: String) = if (r == "NR") "5G" else r

private fun group(cells: List<com.sinyalpusula.app.data.AreaCell>): List<Tower> {
    data class Acc(var lat: Double = 0.0, var lon: Double = 0.0, var w: Double = 0.0, var n: Int = 0,
                   var samples: Int = 0, var range: Int = 0, var radio: String = "")
    val acc = linkedMapOf<String, Acc>()
    for (c in cells) {
        val key = when (c.radio) {
            "LTE" -> "L${c.cellId / 256}"
            "NR" -> "N${c.cellId / 4096}"
            else -> "${c.radio}-${(c.lat * 2000).roundToInt()}-${(c.lon * 2000).roundToInt()}"
        }
        val w = maxOf(1, c.samples).toDouble()
        val a = acc.getOrPut(key) { Acc() }
        a.lat += c.lat * w; a.lon += c.lon * w; a.w += w; a.n++; a.samples += c.samples
        a.range = maxOf(a.range, c.range); a.radio = c.radio
    }
    return acc.map { (k, a) -> Tower(k, a.lat / a.w, a.lon / a.w, a.radio, a.n, a.samples, a.range) }
}

private fun measure(t: Tower, from: Location): Tower {
    val to = Location("t").apply { latitude = t.lat; longitude = t.lon }
    val b = (from.bearingTo(to) + 360) % 360
    return t.copy(distance = from.distanceTo(to), bearing = b)
}

@Composable
private fun SignalScreen(openAdvanced: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("sinyalpusula", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()

    var mnc by remember { mutableIntStateOf(prefs.getInt("kiriko_mnc", 1)) }
    var apiKey by remember { mutableStateOf(prefs.getString("api_key", "") ?: "") }
    var radioFilter by remember { mutableStateOf("Hepsi") }
    var towers by remember { mutableStateOf(listOf<Tower>()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var location by remember { mutableStateOf<Location?>(null) }
    var lastFetch by remember { mutableStateOf<Location?>(null) }
    var heading by remember { mutableFloatStateOf(0f) }
    var tech by remember { mutableStateOf("—") }
    var simOp by remember { mutableStateOf("") }
    var path by remember { mutableStateOf("—") }
    var serving by remember { mutableStateOf<CellRecord?>(null) }
    var showKey by remember { mutableStateOf(false) }
    var recenter by remember { mutableIntStateOf(0) }
    var hasPerm by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
    }

    val op = OPS.first { it.mnc == mnc }
    val visible = if (radioFilter == "Hepsi") towers else towers.filter { it.radio == radioFilter }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        hasPerm = r[Manifest.permission.ACCESS_FINE_LOCATION] == true
    }
    LaunchedEffect(Unit) {
        if (!hasPerm) permLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.READ_PHONE_STATE))
    }

    fun fetch(loc: Location) {
        val key = apiKey.trim()
        if (key.isEmpty() || loading) return
        loading = true; error = null; lastFetch = loc
        scope.launch {
            val lat = loc.latitude; val lon = loc.longitude
            val dLat = 0.0085; val dLon = 0.0085 / maxOf(0.2, cos(Math.toRadians(lat)))
            val cells = withContext(Dispatchers.IO) {
                OpenCelliDClient(key).cellsInArea(lat - dLat, lon - dLon, lat + dLat, lon + dLon, "286", mnc.toString())
            }
            loading = false
            when {
                cells == null -> { error = "Kuleler alınamadı. İnternet bağlantısını ve API anahtarını kontrol et."; lastFetch = null }
                cells.isEmpty() -> { error = "Bu çevrede kayıtlı kule yok."; towers = emptyList() }
                else -> towers = group(cells).map { measure(it, loc) }.sortedBy { it.distance }
            }
        }
    }

    // Konum ve pusula
    DisposableEffect(hasPerm) {
        val lp = LocationProvider(ctx)
        val hp = HeadingProvider(ctx)
        if (hasPerm) lp.start { l ->
            location = l
            towers = towers.map { measure(it, l) }.sortedBy { it.distance }
            val lf = lastFetch
            if (lf == null || lf.distanceTo(l) > 600) fetch(l)
        }
        hp.start { heading = it }
        onDispose { lp.stop(); hp.stop() }
    }

    // Şebeke türü (5G / 4.5G) ve veri bağlantısı
    DisposableEffect(Unit) {
        val tm = ctx.getSystemService(TelephonyManager::class.java)
        var cb: TelephonyCallback? = null
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
            val c = object : TelephonyCallback(), TelephonyCallback.DisplayInfoListener {
                override fun onDisplayInfoChanged(info: TelephonyDisplayInfo) {
                    tech = when {
                        info.networkType == TelephonyManager.NETWORK_TYPE_NR -> "5G"
                        info.overrideNetworkType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA ||
                            info.overrideNetworkType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED -> "5G (NSA)"
                        info.overrideNetworkType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO -> "4.5G"
                        info.overrideNetworkType == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA -> "4G+"
                        info.networkType == TelephonyManager.NETWORK_TYPE_LTE -> "4G / LTE"
                        info.networkType == TelephonyManager.NETWORK_TYPE_UNKNOWN -> "Şebeke yok"
                        else -> "3G"
                    }
                }
            }
            runCatching { tm.registerTelephonyCallback(ctx.mainExecutor, c); cb = c }
        }
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val ncb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(n: android.net.Network, caps: NetworkCapabilities) {
                path = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Hücresel veri"
                    else -> "Bağlı"
                }
            }
            override fun onLost(n: android.net.Network) { path = "İnternet yok" }
        }
        runCatching { cm.registerDefaultNetworkCallback(ncb) }
        onDispose {
            cb?.let { runCatching { tm.unregisterTelephonyCallback(it) } }
            runCatching { cm.unregisterNetworkCallback(ncb) }
        }
    }

    // Bağlı hücrenin sinyal gücü (Android'e özel: iPhone bunu vermiyor)
    LaunchedEffect(hasPerm) {
        if (!hasPerm) return@LaunchedEffect
        val reader = CellReader(ctx)
        while (true) {
            serving = runCatching { reader.read().firstOrNull { it.isServing } }.getOrNull()
            val tm = ctx.getSystemService(TelephonyManager::class.java)
            simOp = runCatching { tm.networkOperatorName ?: "" }.getOrDefault("")
            if (tech == "—" || tech == "Şebeke yok") {
                val nt = runCatching {
                    if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED)
                        tm.dataNetworkType else TelephonyManager.NETWORK_TYPE_UNKNOWN
                }.getOrDefault(TelephonyManager.NETWORK_TYPE_UNKNOWN)
                val guess = when (nt) {
                    TelephonyManager.NETWORK_TYPE_NR -> "5G"
                    TelephonyManager.NETWORK_TYPE_LTE -> "4G / LTE"
                    TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_HSPA,
                    TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
                    TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
                    else -> serving?.tech?.let { t -> when (t) { "NR", "5G NR" -> "5G"; "LTE" -> "4G / LTE"; "WCDMA", "UMTS" -> "3G"; "GSM" -> "2G"; else -> t } }
                }
                if (guess != null) tech = guess
            }
            delay(3000)
        }
    }

    LaunchedEffect(mnc) {
        prefs.edit().putInt("kiriko_mnc", mnc).apply()
        towers = emptyList(); lastFetch = null
        location?.let { fetch(it) }
    }

    Column(
        Modifier.fillMaxSize().background(Bg).systemBarsPadding()
    ) {
        // Başlık çubuğu (iPhone'daki gibi ortada başlık, sağda anahtar)
        Box(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 8.dp)) {
            Text("Sinyal Pusulası", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                modifier = Modifier.align(Alignment.Center))
            Row(Modifier.align(Alignment.CenterEnd)) {
                IconButton(onClick = openAdvanced) { Icon(Icons.Filled.Tune, "Gelişmiş", tint = Orange) }
                IconButton(onClick = { showKey = true }) { Icon(Icons.Filled.Key, "Anahtar", tint = Orange) }
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Segmented(OPS.map { it.name }, OPS.indexOfFirst { it.mnc == mnc }) { mnc = OPS[it].mnc }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile("Şebeke", if (simOp.isNotBlank() && tech != "—") "$tech · $simOp" else tech, Blue, Modifier.weight(1f))
                StatTile("Veri", path, Color.White, Modifier.weight(1f))
            }

            if (apiKey.isBlank()) {
                KCard(tint = Yellow) {
                    Text("OpenCelliD anahtarı gerekli", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text("Kule konumları için ücretsiz OpenCelliD anahtarı gir. Günde 1.000 sorgu hakkı var.",
                        color = Color.White, fontSize = 13.sp)
                    Text("Anahtar al: opencellid.org", color = Orange, fontSize = 14.sp,
                        modifier = Modifier.clickable {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://opencellid.org/register.php")))
                        })
                    Button(onClick = { showKey = true }, colors = ButtonDefaults.buttonColors(containerColor = Orange)) {
                        Text("Anahtarı gir")
                    }
                }
            }

            Pointer(visible.firstOrNull(), heading, op, loading)

            KCard(padding = 0.dp) {
                Box(Modifier.fillMaxWidth().height(280.dp).clip(RoundedCornerShape(16.dp))) {
                    TowerMapView(visible, location, op.color, recenter)
                    LocateButton(Modifier.align(Alignment.BottomEnd).padding(10.dp)) { recenter++ }
                }
            }

            Segmented(listOf("Hepsi", "LTE", "5G", "UMTS", "GSM"),
                listOf("Hepsi", "LTE", "NR", "UMTS", "GSM").indexOf(radioFilter)) {
                radioFilter = listOf("Hepsi", "LTE", "NR", "UMTS", "GSM")[it]
            }

            error?.let { Text(it, color = Red, fontSize = 13.sp) }

            KCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Yakındaki ${op.name} kuleleri", color = Color.White, fontWeight = FontWeight.Bold,
                        fontSize = 17.sp, modifier = Modifier.weight(1f))
                    if (loading) CircularProgressIndicator(Modifier.size(18.dp), color = Muted, strokeWidth = 2.dp)
                    IconButton(onClick = { location?.let { lastFetch = null; fetch(it) } }) {
                        Icon(Icons.Filled.Refresh, "Yenile", tint = Orange)
                    }
                }
                if (visible.isEmpty() && !loading) {
                    Text(if (location == null) "Konum bekleniyor…" else "Liste boş.", color = Muted, fontSize = 13.sp)
                }
                visible.take(12).forEach { t ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                        Text(radioLabel(t.radio), color = op.color, fontWeight = FontWeight.Bold, fontSize = 12.sp,
                            modifier = Modifier.width(44.dp))
                        Text(fmtDist(t.distance), color = Color.White, fontSize = 15.sp)
                        Spacer(Modifier.width(8.dp))
                        Text("${t.bearing.roundToInt()}° ${dirName(t.bearing)}", color = Muted, fontSize = 12.sp)
                        Spacer(Modifier.weight(1f))
                        Text("${t.cells} anten", color = Muted, fontSize = 12.sp)
                    }
                }
            }

            // iPhone'daki "Field Test" kartının yerinde Android'de gerçek ölçüm var
            KCard(tint = Blue) {
                Text("Bağlı olduğun kule", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                val s = serving
                if (s == null) {
                    Text(if (hasPerm) "Hücre bilgisi okunuyor… (Telefon izni gerekli olabilir)" else "Konum izni ver.",
                        color = Color.White, fontSize = 13.sp)
                } else {
                    val dbm = s.rsrp ?: s.dbm
                    val col = when { dbm >= -85 -> Color(0xFF34C759); dbm >= -100 -> Yellow; else -> Red }
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("$dbm", color = col, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                        Text(" dBm", color = Muted, fontSize = 14.sp, modifier = Modifier.padding(bottom = 6.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(s.qualityLabel(), color = col, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(bottom = 6.dp))
                    }
                    Text(listOfNotNull(s.tech, s.band?.toString(), s.cid?.let { "CID $it" }, s.pci?.let { "PCI $it" })
                        .joinToString(" · "), color = Muted, fontSize = 12.sp)
                }
                Text("-80 dBm iyi, -100 dBm zayıf, -110 dBm altı çok zayıf.", color = Color.White, fontSize = 13.sp)
                Text("Not: OpenCelliD konumları ölçümlerin ortalamasıdır; gerçek kule yerinden 100–300 m sapabilir.",
                    color = Muted, fontSize = 12.sp)
            }
        }
    }

    if (showKey) {
        var text by remember { mutableStateOf(apiKey) }
        AlertDialog(
            onDismissRequest = { showKey = false },
            containerColor = CardC,
            title = { Text("OpenCelliD API anahtarı", color = Color.White) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(text, { text = it }, singleLine = true, placeholder = { Text("pk.xxxxxxxx") },
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, color = Color.White),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false))
                    Text("Anahtar sadece bu telefonda saklanır.", color = Muted, fontSize = 12.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    apiKey = text.trim()
                    prefs.edit().putString("api_key", apiKey).apply()
                    showKey = false
                    location?.let { lastFetch = null; fetch(it) }
                }) { Text("Kaydet", color = Orange) }
            },
            dismissButton = { TextButton(onClick = { showKey = false }) { Text("Vazgeç", color = Muted) } },
        )
    }
}

@Composable
private fun Pointer(t: Tower?, heading: Float, op: Op, loading: Boolean) {
    KCard(tint = op.color) {
        if (t != null) {
            val target = t.bearing - heading
            val angle by animateFloatAsState(target, label = "ok")
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(64.dp).border(2.dp, BorderC, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Navigation, null, tint = op.color, modifier = Modifier.size(38.dp).rotate(angle))
                }
                Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    Text("En yakın ${op.name} kulesi", color = Muted, fontSize = 11.sp)
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(fmtDist(t.distance), color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(10.dp))
                        Text("${t.bearing.roundToInt()}° · ${dirName(t.bearing)} · ${radioLabel(t.radio)}",
                            color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp))
                    }
                    Text("Telefonu düz tut, ok kuleyi gösterir.", color = Muted, fontSize = 10.sp)
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Filled.Navigation, null, tint = Muted, modifier = Modifier.size(28.dp))
                Text(if (loading) "Kuleler aranıyor…" else "Kule bulunduğunda ok burada yönü gösterir.",
                    color = Muted, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun LocateButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.clip(RoundedCornerShape(50)).background(Color(0xE60A0A0C))
            .border(1.dp, Blue.copy(alpha = 0.5f), RoundedCornerShape(50))
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Filled.MyLocation, null, tint = Blue, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text("Konumum", color = Blue, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
    }
}

private fun dotIcon(ctx: Context, color: Int, ring: Int): BitmapDrawable {
    val d = ctx.resources.displayMetrics.density
    val size = (28 * d).toInt()
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.color = color; c.drawCircle(size / 2f, size / 2f, size / 2f - 2 * d, p)
    p.style = Paint.Style.STROKE; p.strokeWidth = 2 * d; p.color = ring
    c.drawCircle(size / 2f, size / 2f, size / 2f - 2 * d, p)
    // anten simgesi: küçük siyah direk ve dalgalar
    p.color = android.graphics.Color.BLACK; p.strokeWidth = 2.2f * d
    c.drawLine(size / 2f, size * 0.34f, size / 2f, size * 0.72f, p)
    c.drawArc(size * 0.30f, size * 0.24f, size * 0.70f, size * 0.64f, 200f, 140f, false, p)
    return BitmapDrawable(ctx.resources, bmp)
}

private fun darkFilter(): ColorMatrixColorFilter {
    // önce gri tona çevir, sonra ters çevir, sonra hafif mavi-koyu ton
    val gray = ColorMatrix().apply { setSaturation(0f) }
    val invert = ColorMatrix(floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f))
    val dim = ColorMatrix(floatArrayOf(
        0.75f, 0f, 0f, 0f, -8f,
        0f, 0.78f, 0f, 0f, -6f,
        0f, 0f, 0.85f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f))
    gray.postConcat(invert); gray.postConcat(dim)
    return ColorMatrixColorFilter(gray)
}

@SuppressLint("ClickableViewAccessibility")
@Composable
private fun TowerMapView(towers: List<Tower>, location: Location?, nearestColor: Color, recenter: Int) {
    val ctx = LocalContext.current
    val map = remember {
        MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            // OpenStreetMap haritasını koyu temaya çevir (anahtar gerektirmez)
            overlayManager.tilesOverlay.setColorFilter(darkFilter())
            setMultiTouchControls(true)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(14.0)
            controller.setCenter(GeoPoint(39.0, 35.0))
            setOnTouchListener { v, _ -> v.parent?.requestDisallowInterceptTouchEvent(true); false }
        }
    }
    val me = remember {
        MyLocationNewOverlay(GpsMyLocationProvider(ctx), map).apply { enableMyLocation() }
    }
    var centered by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        map.overlays.add(me)
        map.onResume()
        onDispose { me.disableMyLocation(); map.onPause(); map.onDetach() }
    }
    LaunchedEffect(location) {
        val l = location ?: return@LaunchedEffect
        if (!centered) { centered = true; map.controller.setZoom(15.0); map.controller.setCenter(GeoPoint(l.latitude, l.longitude)) }
    }
    LaunchedEffect(recenter) {
        if (recenter > 0) location?.let { map.controller.animateTo(GeoPoint(it.latitude, it.longitude), 16.0, 600L) }
    }
    val nearestIcon = remember(nearestColor) { dotIcon(ctx, nearestColor.toArgb(), android.graphics.Color.WHITE) }
    val otherIcon = remember { dotIcon(ctx, android.graphics.Color.WHITE, android.graphics.Color.DKGRAY) }
    AndroidView({ map }, Modifier.fillMaxSize()) { m ->
        m.overlays.removeAll { it is Marker }
        towers.take(40).withIndex().reversed().forEach { (i, t) ->
            m.overlays.add(Marker(m).apply {
                position = GeoPoint(t.lat, t.lon)
                icon = if (i == 0) nearestIcon else otherIcon
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                title = "${radioLabel(t.radio)} · ${fmtDist(t.distance)} · ${t.cells} anten"
            })
        }
        m.invalidate()
    }
}

@Composable
private fun KCard(tint: Color? = null, padding: androidx.compose.ui.unit.Dp = 12.dp, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(CardC)
            .background((tint ?: Color.Transparent).copy(alpha = if (tint == null) 0f else 0.08f))
            .border(1.dp, tint?.copy(alpha = 0.35f) ?: BorderC, shape)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

@Composable
private fun StatTile(title: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(StatC).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(title, color = Muted, fontSize = 11.sp, maxLines = 1)
        Text(value, color = color, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

/** iOS'taki segmentli seçicinin görünümü. */
@Composable
private fun Segmented(items: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(9.dp)).background(Color(0xFF1C1C1F)).padding(2.dp)
    ) {
        items.forEachIndexed { i, s ->
            Box(
                Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(7.dp))
                    .background(if (i == selected) Color(0xFF636366) else Color.Transparent)
                    .clickable { onSelect(i) },
                contentAlignment = Alignment.Center
            ) {
                Text(s, color = Color.White, fontSize = 13.sp,
                    fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
            }
        }
    }
}
