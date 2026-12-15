package com.kiriko.hudpro

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiriko.hudpro.hud.ActiveLayout
import com.kiriko.hudpro.hud.HudLayout
import com.kiriko.hudpro.hud.HudSensors
import com.kiriko.hudpro.hud.HudStore
import com.kiriko.hudpro.hud.HudTheme
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import com.kiriko.hudpro.nav.MapTiles
import com.kiriko.hudpro.nav.Navigator
import com.kiriko.hudpro.obd.ObdManager
import com.kiriko.hudpro.ui.NavScreen
import com.kiriko.hudpro.record.CameraSession
import com.kiriko.hudpro.record.RecordingService
import com.kiriko.hudpro.ar.ArCoreScreen
import com.kiriko.hudpro.ar.arCoreSupported
import com.kiriko.hudpro.ui.ArScreen
import com.kiriko.hudpro.ui.CameraHudScreen
import com.kiriko.hudpro.ui.EditorScreen
import com.kiriko.hudpro.ui.LiveHudCanvas
import com.kiriko.hudpro.ui.OverlayScreen
import com.kiriko.hudpro.ui.RidesScreen
import com.kiriko.hudpro.ui.SettingsScreen
import com.kiriko.hudpro.ui.VideoHudScreen
import com.kiriko.hudpro.ui.hudData

class MainActivity : ComponentActivity() {
    private lateinit var store: HudStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.kiriko.hudpro.watch.AppWatchSource.ensure(this)   // Galaxy Watch link
        enableEdgeToEdge()
        store = HudStore(this)
        val initial = store.activeLayout()
        ActiveLayout.flow.value = initial
        MapTiles.init(this)
        Navigator.init(this)

        setContent {
            var layout by remember { mutableStateOf(initial) }
            // Android Auto ekranında tema değişirse telefondaki ekran da onu gösterir.
            LaunchedEffect(Unit) { ActiveLayout.flow.collect { if (it != null && it != layout) layout = it } }
            // Uygulamanın kendi renkleri de seçili HUD temasına uyar.
            MaterialTheme(colorScheme = schemeFor(layout.theme)) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    App(layout, store) {
                        layout = it
                        ActiveLayout.flow.value = it
                        store.saveActive(it)
                    }
                }
            }
        }
    }


    override fun onStart() {
        super.onStart()
        HudSensors.acquire(this)
        // Kayıtlı OBD adaptörü varsa arka planda bağlanmayı dene.
        ObdManager.autoConnect(this)
    }

    override fun onStop() {
        HudSensors.release()
        super.onStop()
    }
}

/** HUD temasından koyu bir Material renk şeması üretir: vurgu rengi tema rengi, yüzeyler ona doğru hafif tonlanır. */
private fun schemeFor(theme: HudTheme): ColorScheme {
    val primary = Color(theme.primary)
    val secondary = Color(theme.secondary)
    fun tint(base: Long, amount: Float) = lerp(Color(base), primary, amount)
    return darkColorScheme(
        primary = primary,
        onPrimary = Color(0xFF04070B),
        primaryContainer = tint(0xFF0A0F16, .35f),
        onPrimaryContainer = Color.White,
        secondary = secondary,
        onSecondary = Color(0xFF04070B),
        tertiary = Color(theme.accent),
        background = tint(0xFF06090E, .04f),
        onBackground = Color(0xFFE6EDF3),
        surface = tint(0xFF0C1219, .06f),
        onSurface = Color(0xFFE6EDF3),
        surfaceVariant = tint(0xFF18212B, .12f),
        onSurfaceVariant = Color(0xFFC3CDD7),
        surfaceContainerLowest = tint(0xFF080C12, .05f),
        surfaceContainerLow = tint(0xFF0F151D, .07f),
        surfaceContainer = tint(0xFF131A23, .09f),
        surfaceContainerHigh = tint(0xFF18202A, .11f),
        surfaceContainerHighest = tint(0xFF1C2530, .13f),
        outline = primary.copy(alpha = .55f),
        outlineVariant = primary.copy(alpha = .25f)
    )
}

private enum class Page { MENU, CAMERA, OVERLAY, AR, EDITOR, RIDES, SETTINGS, VIDEO_HUD, NAV }

@Composable
private fun App(layout: HudLayout, store: HudStore, onLayoutChange: (HudLayout) -> Unit) {
    var page by rememberSaveable { mutableStateOf(Page.MENU) }
    BackHandler(page != Page.MENU) { page = Page.MENU }
    val back = { page = Page.MENU }
    when (page) {
        Page.NAV -> NavScreen(layout, onLayoutChange, onOpenCamera = { page = Page.CAMERA }, onBack = back)
        Page.CAMERA -> CameraHudScreen(layout, back)
        Page.OVERLAY -> OverlayScreen(layout, onLayoutChange, back) { page = Page.EDITOR }
        Page.AR -> {
            val context = LocalContext.current
            var compass by rememberSaveable { mutableStateOf(!arCoreSupported(context)) }
            if (compass) ArScreen(layout, store, back, onSixDof = if (arCoreSupported(context)) ({ compass = false }) else null)
            else ArCoreScreen(layout, back) { compass = true }
        }
        Page.EDITOR -> EditorScreen(layout, store, onLayoutChange, back)
        Page.RIDES -> RidesScreen(back)
        Page.SETTINGS -> SettingsScreen(back)
        Page.VIDEO_HUD -> VideoHudScreen(layout, back)
        Page.MENU -> Menu(layout) { page = it }
    }
}

@Composable
private fun Menu(layout: HudLayout, open: (Page) -> Unit) {
    val configuration = LocalConfiguration.current
    val aspect = configuration.screenWidthDp.toFloat() / configuration.screenHeightDp.coerceAtLeast(1)
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("KIRIKO", fontSize = 42.sp, fontWeight = FontWeight.Bold)
        Text("HUD PRO  /  V" + "2.2", fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
        val rideActive by RecordingService.rideActive.collectAsState()
        if (CameraSession.recording || rideActive) {
            val context = LocalContext.current
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF5A1018))) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (CameraSession.recording) "● Video kaydı sürüyor" else "● Sürüş kaydı sürüyor",
                        Modifier.weight(1f), color = Color.White
                    )
                    TextButton(onClick = { open(if (CameraSession.recording) Page.CAMERA else Page.RIDES) }) { Text("Aç") }
                    TextButton(onClick = {
                        if (CameraSession.recording) CameraSession.stopRecording() else RecordingService.stopRide(context)
                    }) { Text("Durdur") }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.height(210.dp).aspectRatio(aspect).clip(RoundedCornerShape(16.dp))
                    .background(Brush.verticalGradient(listOf(Color(0xFF1A2A3D), Color(0xFF070910))))
                    .clickable { open(Page.EDITOR) }
            ) { LiveHudCanvas(layout, Modifier.fillMaxSize()) }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Etkin tasarım", style = MaterialTheme.typography.labelMedium)
                Text(layout.name, style = MaterialTheme.typography.titleMedium)
                Text("${layout.theme.title} teması", style = MaterialTheme.typography.bodySmall)
                Text("${layout.widgets.size} gösterge", style = MaterialTheme.typography.bodySmall)
            }
        }
        ModeCard("Mini Harita", "HUD'da GoPro tarzı harita; istersen GPX/KML veya sürüş kaydından rota çizgisi.") {
            open(Page.NAV)
        }
        ModeCard("Canlı Kamera HUD", "Kamera görüntüsü üzerinde göstergeler, HUD'lu fotoğraf ve video kaydı.") { open(Page.CAMERA) }
        ModeCard("Ekran Üstü HUD", "Diğer uygulamaların üstünde göstergeler; telefonun CPU, RAM, GPU, ağ performans paneli.") { open(Page.OVERLAY) }
        ModeCard("3D AR Modu", "Gerçek dünyada bir yöne sabitlenen, perspektifle hareket eden holografik paneller.") { open(Page.AR) }
        ModeCard("HUD Tasarım Editörü", "Gösterge seç, taşı, döndür, boyutlandır; dikey ve yatay tasarım; kaydet.") { open(Page.EDITOR) }
        ModeCard("Sürüş Kayıtları", "Video ile kaydedilen hız, rota, yatış ve G verileri; GPX dışa aktarım.") { open(Page.RIDES) }
        ModeCard("Videoya HUD Ekle", "Başka kamerayla çekilmiş videoya sürüş kaydı veya GPX verisinden HUD bas.") { open(Page.VIDEO_HUD) }
        ModeCard("Ayarlar", "Ufuk kalibrasyonu, hız uyarısı, gece modu, maksimumlar, müzik bilgisi.") { open(Page.SETTINGS) }
    }
}

@Composable
private fun ModeCard(title: String, description: String, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Text(description, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
