package com.kiriko.hudpro.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kiriko.hudpro.hud.HudLayout
import com.kiriko.hudpro.hud.HudWidget
import com.kiriko.hudpro.hud.Rides
import com.kiriko.hudpro.hud.Settings
import com.kiriko.hudpro.hud.WidgetType
import com.kiriko.hudpro.hud.newId
import com.kiriko.hudpro.nav.LatLon
import com.kiriko.hudpro.nav.Navigator
import com.kiriko.hudpro.nav.Route
import com.kiriko.hudpro.nav.RouteSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Mini harita: GPX/KML dosyasından veya sürüş kaydından bir rota çizgisi açılır; HUD'daki mini harita bu çizgiyi,
 * nerede olduğunu ve gidilen kısmı gösterir. Dönüş talimatı / sesli yönlendirme yoktur.
 */
@Composable
fun NavScreen(layout: HudLayout, onLayoutChange: (HudLayout) -> Unit, onOpenCamera: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val active by Navigator.route.collectAsState()
    val settings by Settings.flow.collectAsState()
    val data by hudData()
    var message by remember { mutableStateOf<String?>(null) }
    var rideMenu by remember { mutableStateOf(false) }
    val rides = remember { Rides.list(context) }
    RequestPermissionsOnce(locationPermissions)

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { RouteSources.fromFile(context, uri, "Dosya rotası") } }
            result.onSuccess { Navigator.show(context, it); message = null }.onFailure { message = it.message }
        }
    }

    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TextButton(onClick = onBack) { Text("← Menü") }
        Text("Mini Harita", style = MaterialTheme.typography.headlineMedium)
        Text("HUD'daki mini harita her zaman nerede olduğunu gösterir. İstersen bir rota çizgisi de açabilirsin: " +
            "haritada rota, gidilen kısım soluk olarak görünür.", style = MaterialTheme.typography.bodySmall)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Rota çizgisi", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                val route = active
                if (route != null) {
                    Text("${route.name}  ·  ${km(route.totalM)}  ·  gidilen ${km(Navigator.alongM)}")
                    RoutePreview(route, data.latitude?.let { lat -> data.longitude?.let { LatLon(lat, it) } })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onOpenCamera) { Text("Kamerada göster") }
                        OutlinedButton(onClick = { Navigator.clear(context) }) { Text("Rotayı kaldır") }
                    }
                } else {
                    Text("Rota yok.", style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("GPX / KML aç") }
                    Box {
                        OutlinedButton(onClick = { rideMenu = true }) { Text("Sürüş kaydından") }
                        DropdownMenu(rideMenu, onDismissRequest = { rideMenu = false }) {
                            val format = SimpleDateFormat("d MMM HH:mm", Locale.forLanguageTag("tr"))
                            val usable = rides.filter { r -> r.samples.count { it.latitude != null } >= 2 }
                            if (usable.isEmpty()) DropdownMenuItem(text = { Text("Konumlu kayıt yok") }, onClick = { rideMenu = false })
                            usable.forEach { ride ->
                                DropdownMenuItem(text = { Text("${format.format(ride.startedAt)} · %.1f km".format(ride.distanceKm)) },
                                    onClick = {
                                        rideMenu = false
                                        val pts = ride.samples.mapNotNull { s -> s.latitude?.let { la -> s.longitude?.let { LatLon(la, it) } } }
                                        Navigator.show(context, Route("Kayıt ${format.format(ride.startedAt)}", pts, "Kayıt"))
                                    })
                            }
                        }
                    }
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Mini harita ayarları", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                val hasMap = layout.widgets.any { it.type == WidgetType.MINIMAP }
                if (hasMap) {
                    OutlinedButton(onClick = {
                        onLayoutChange(layout.copy(
                            widgets = layout.widgets.filterNot { it.type == WidgetType.MINIMAP },
                            landscapeWidgets = layout.landscapeWidgets.filterNot { it.type == WidgetType.MINIMAP }
                        ))
                    }) { Text("Mini haritayı bu temadan kaldır") }
                } else {
                    Button(onClick = {
                        onLayoutChange(layout.copy(
                            widgets = layout.widgets + HudWidget(newId(), WidgetType.MINIMAP, .83f, .53f, .72f),
                            landscapeWidgets = layout.widgetsFor(true) + HudWidget(newId(), WidgetType.MINIMAP, .87f, .3f, .7f)
                        ))
                    }) { Text("Mini haritayı bu temaya ekle") }
                }
                Text("Yalnızca şu anki temanın (${layout.theme.title}) tasarımına eklenir. Editörden taşıyabilirsin.",
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Harita zemini (internetten indirilir)", Modifier.weight(1f))
                    Switch(settings.mapTiles, { on -> Settings.update(context) { it.copy(mapTiles = on) } })
                }
                Text("Yakınlık: ${settings.mapRadiusM} m (hızlandıkça otomatik uzaklaşır)", style = MaterialTheme.typography.labelMedium)
                Slider(settings.mapRadiusM.toFloat(), { v -> Settings.update(context) { it.copy(mapRadiusM = (v / 50).roundToInt() * 50) } },
                    valueRange = 100f..1500f)
            }
        }
    }
}

private fun km(m: Double) = if (m >= 1000) "%.1f km".format(m / 1000) else "${m.roundToInt()} m"

/** Rotanın küçük önizlemesi (kuzey yukarı); konum biliniyorsa nokta olarak gösterilir. */
@Composable
private fun RoutePreview(route: Route, position: LatLon?) {
    val line = MaterialTheme.colorScheme.primary
    val accent = MaterialTheme.colorScheme.tertiary
    Box(Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF0B1118))) {
        Canvas(Modifier.fillMaxSize().padding(14.dp)) {
            val pts = route.points
            if (pts.size < 2) return@Canvas
            val lat0 = pts.map { it.lat }.average()
            val k = cos(Math.toRadians(lat0))
            val minX = pts.minOf { it.lon * k }
            val maxX = pts.maxOf { it.lon * k }
            val minY = pts.minOf { it.lat }
            val maxY = pts.maxOf { it.lat }
            val span = max(max(maxX - minX, maxY - minY), 1e-5)
            val scale = minOf(size.width, size.height) / span.toFloat()
            val ox = (size.width - (maxX - minX).toFloat() * scale) / 2
            val oy = (size.height - (maxY - minY).toFloat() * scale) / 2
            fun at(p: LatLon) = Offset(ox + ((p.lon * k - minX) * scale).toFloat(), size.height - oy - ((p.lat - minY) * scale).toFloat())
            val path = Path()
            pts.forEachIndexed { i, p -> val o = at(p); if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y) }
            drawPath(path, line, style = Stroke(5f))
            drawCircle(Color(0xFF4CFF7A), 9f, at(pts.first()))
            drawCircle(accent, 9f, at(pts.last()))
            position?.let { drawCircle(Color.White, 8f, at(it)) }
        }
    }
}
