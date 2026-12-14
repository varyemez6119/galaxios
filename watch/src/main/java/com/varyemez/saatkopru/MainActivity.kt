package com.varyemez.saatkopru

import android.Manifest
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.SwipeToDismissBox
import androidx.wear.compose.material.Text
import androidx.wear.compose.foundation.rememberSwipeToDismissBoxState
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private val screen = mutableStateOf("ana")

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        BridgeService.start(this)
        if (checkSelfPermission(Manifest.permission.BODY_SENSORS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            backgroundSensors.launch(Manifest.permission.BODY_SENSORS_BACKGROUND)
        }
    }

    private val backgroundSensors = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.getStringExtra("ekran")?.let { screen.value = it }
        permissions.launch(
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.POST_NOTIFICATIONS,
                Manifest.permission.BODY_SENSORS,
                Manifest.permission.ACTIVITY_RECOGNITION,
            )
        )
        setContent { MaterialTheme { App(screen.value) { screen.value = it } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("ekran")?.let { screen.value = it }
    }
}

@Composable
fun App(screen: String, go: (String) -> Unit) {
    val state = rememberSwipeToDismissBoxState()
    SwipeToDismissBox(
        state = state,
        backgroundKey = "ana",
        contentKey = screen,
        hasBackground = screen != "ana",
        onDismissed = { go("ana") },
    ) { background ->
        if (background || screen == "ana") Home(go) else when (screen) {
            "bildirim" -> NotificationsScreen(go)
            "muzik" -> MusicScreen()
            "hava" -> WeatherScreen()
            "yol" -> NavigationScreen()
            "saglik" -> HealthScreen()
            "ayarlar" -> SettingsScreen()
            else -> if (screen.startsWith("n:")) NotificationDetail(screen.drop(2).toInt(), go) else Home(go)
        }
    }
}

@Composable
private fun Page(content: ScalingLazyListScope.() -> Unit) {
    ScalingLazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}

@Composable
private fun NavChip(label: String, secondary: String? = null, onClick: () -> Unit) {
    Chip(
        onClick = onClick,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        secondaryLabel = secondary?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        colors = ChipDefaults.secondaryChipColors(),
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun linkText(s: LinkState) = when (s) {
    LinkState.KAPALI -> "Kapalı"
    LinkState.ESLESME_BEKLENIYOR -> "Eşleşme bekleniyor"
    LinkState.BAGLANIYOR -> "iPhone aranıyor…"
    LinkState.BAGLI -> "Bağlı"
}

@Composable
private fun Home(go: (String) -> Unit) {
    val link by AppState.link.collectAsState()
    val phone by AppState.phoneName.collectAsState()
    val battery by AppState.phoneBattery.collectAsState()
    val notes by AppState.notifications.collectAsState()
    val media by AppState.media.collectAsState()
    val weather by AppState.weather.collectAsState()
    val nav by AppState.navigation.collectAsState()
    val steps by AppState.stepsToday.collectAsState()
    Page {
        item {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("SaatKöprü", fontWeight = FontWeight.Bold)
                Text(
                    linkText(link) + (phone?.let { " · $it" } ?: ""),
                    color = if (link == LinkState.BAGLI) Color(0xFF6BD46B) else Color(0xFFFFB74D),
                    fontSize = 12.sp, textAlign = TextAlign.Center,
                )
                battery?.let { (level, charging) ->
                    Text("iPhone %$level${if (charging) " ⚡" else ""}", fontSize = 12.sp, color = Color.LightGray)
                }
            }
        }
        if (nav != null) item { NavChip("➜ ${nav!!.instruction}", "${nav!!.distance} m") { go("yol") } }
        item { NavChip("Bildirimler", if (notes.isEmpty()) "Yok" else "${notes.size} bildirim") { go("bildirim") } }
        item { NavChip("Müzik", if (media.available) media.title.ifBlank { "Çalmıyor" } else "Çalan yok") { go("muzik") } }
        item {
            NavChip("Hava durumu", weather?.let { "${it.temp.roundToInt()}° ${WeatherText.of(it.code)}" } ?: "Bekleniyor") { go("hava") }
        }
        item { NavChip("Yol tarifi", if (nav == null) "Kapalı" else nav!!.destination) { go("yol") } }
        item { NavChip("Sağlık", "$steps adım") { go("saglik") } }
        item { NavChip("Ayarlar") { go("ayarlar") } }
    }
}

@Composable
private fun NotificationsScreen(go: (String) -> Unit) {
    val notes by AppState.notifications.collectAsState()
    val fmt = remember { SimpleDateFormat("HH:mm", Locale("tr")) }
    Page {
        item { Text("Bildirimler", fontWeight = FontWeight.Bold) }
        if (notes.isEmpty()) item { Text("iPhone'dan bildirim yok", color = Color.Gray, textAlign = TextAlign.Center) }
        items(notes, key = { it.uid }) { n ->
            NavChip(n.title.ifBlank { n.appName }, "${fmt.format(Date(n.time))} · ${n.appName}") { go("n:${n.uid}") }
        }
    }
}

@Composable
private fun NotificationDetail(uid: Int, go: (String) -> Unit) {
    val notes by AppState.notifications.collectAsState()
    val n = notes.firstOrNull { it.uid == uid }
    Page {
        if (n == null) {
            item { Text("Bildirim silindi", color = Color.Gray) }
            return@Page
        }
        item { Text(n.appName, fontSize = 12.sp, color = Color.LightGray) }
        item { Text(n.title, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center) }
        item { Text(n.message, textAlign = TextAlign.Start, modifier = Modifier.padding(horizontal = 8.dp)) }
        n.positive?.let { label ->
            item {
                Chip(onClick = { AppState.phone?.performAction(uid, 0); go("bildirim") },
                    label = { Text(label) }, colors = ChipDefaults.primaryChipColors(), modifier = Modifier.fillMaxWidth())
            }
        }
        n.negative?.let { label ->
            item {
                Chip(onClick = { AppState.phone?.performAction(uid, 1); go("bildirim") },
                    label = { Text(label) }, colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun RoundButton(text: String, size: Int = 44, primary: Boolean = false, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.size(size.dp),
        colors = if (primary) ButtonDefaults.primaryButtonColors() else ButtonDefaults.secondaryButtonColors(),
    ) { Text(text, fontSize = (size / 2.4).sp) }
}

@Composable
private fun MusicScreen() {
    val media by AppState.media.collectAsState()
    val send: (Int) -> Unit = { AppState.phone?.mediaCommand(it) }
    Column(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(media.title.ifBlank { "Çalan yok" }, fontWeight = FontWeight.Bold, maxLines = 2,
            textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
        Text(media.artist, fontSize = 12.sp, color = Color.LightGray, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton("⏮") { send(4) }
            RoundButton(if (media.playing) "⏸" else "▶", size = 56, primary = true) { send(2) }
            RoundButton("⏭") { send(3) }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            RoundButton("−", size = 36) { send(6) }
            RoundButton("+", size = 36) { send(5) }
        }
    }
}

@Composable
private fun WeatherScreen() {
    val w by AppState.weather.collectAsState()
    Page {
        val weather = w
        if (weather == null) {
            item { Text("Hava durumu iPhone uygulamasından gelir", textAlign = TextAlign.Center, color = Color.Gray) }
            return@Page
        }
        item { Text(weather.city.ifBlank { "Konum" }, fontSize = 13.sp, color = Color.LightGray) }
        item {
            Text("${WeatherText.icon(weather.code)} ${weather.temp.roundToInt()}°", fontSize = 40.sp, fontWeight = FontWeight.Bold)
        }
        item { Text(WeatherText.of(weather.code)) }
        item { Text("En yüksek ${weather.high.roundToInt()}° · En düşük ${weather.low.roundToInt()}°", fontSize = 12.sp) }
        items(weather.hourly.take(12)) { (hour, temp, code) ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("%02d:00".format(hour), fontSize = 13.sp)
                Text("${WeatherText.icon(code)} ${temp.roundToInt()}°", fontSize = 13.sp)
            }
        }
    }
}

private fun arrowFor(text: String): String {
    val t = text.lowercase(Locale("tr"))
    return when {
        "dönel" in t || "roundabout" in t -> "⟳"
        "u dön" in t || "u-turn" in t -> "⮌"
        "hafif sağ" in t || "slight right" in t || "sağda kal" in t || "keep right" in t -> "↗"
        "hafif sol" in t || "slight left" in t || "solda kal" in t || "keep left" in t -> "↖"
        "sağ" in t || "right" in t -> "↱"
        "sol" in t || "left" in t -> "↰"
        "varış" in t || "hedef" in t || "arrive" in t || "destination" in t -> "⚑"
        else -> "↑"
    }
}

@Composable
private fun NavigationScreen() {
    val nav by AppState.navigation.collectAsState()
    val n = nav
    Column(
        Modifier.fillMaxSize().padding(14.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (n == null) {
            Text("Rota yok", fontWeight = FontWeight.Bold)
            Text("iPhone'da SaatKöprü'de bir yer arayıp Başlat'a bas", textAlign = TextAlign.Center, fontSize = 12.sp, color = Color.Gray)
            return@Column
        }
        Text(arrowFor(n.instruction), fontSize = 54.sp, color = Color(0xFF4FC3F7))
        Text(if (n.distance >= 1000) "%.1f km".format(n.distance / 1000.0) else "${n.distance} m",
            fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text(n.instruction, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        Text("${"%.1f".format(n.remaining / 1000.0)} km · varış ${n.eta}", fontSize = 11.sp, color = Color.LightGray)
    }
}

@Composable
private fun HealthScreen() {
    val hr by AppState.heartRate.collectAsState()
    val steps by AppState.stepsToday.collectAsState()
    val companion by AppState.companionConnected.collectAsState()
    Page {
        item { Text("Sağlık", fontWeight = FontWeight.Bold) }
        item { Text("❤ ${hr ?: "--"} nabız", fontSize = 24.sp) }
        item { Text("👣 $steps adım (bugün)", fontSize = 18.sp) }
        item {
            Text(
                if (companion) "Apple Sağlık'a aktarılıyor" else "iPhone uygulaması bağlanınca Apple Sağlık'a aktarılır",
                fontSize = 11.sp, color = Color.Gray, textAlign = TextAlign.Center,
            )
        }
        item { Text("Nabız 10 dakikada bir ölçülür", fontSize = 11.sp, color = Color.Gray) }
    }
}

@Composable
private fun SettingsScreen() {
    val link by AppState.link.collectAsState()
    val companion by AppState.companionConnected.collectAsState()
    var showBonded by remember { mutableStateOf(false) }
    val bonded = remember(showBonded) { AppState.phone?.bondedDevices().orEmpty() }
    Page {
        item { Text("Ayarlar", fontWeight = FontWeight.Bold) }
        item { Text("Bluetooth: ${linkText(link)}", fontSize = 12.sp) }
        item { Text("iPhone uygulaması: ${if (companion) "bağlı" else "bağlı değil"}", fontSize = 12.sp) }
        item {
            NavChip("Telefonumu bul", "iPhone çalar") {
                AppState.phone?.send(JSONObject().put("t", "findPhone"))
            }
        }
        item { NavChip("Eşleşmiş iPhone'u seç", "Daha önce eşleştiysen") { showBonded = !showBonded } }
        if (showBonded) {
            items(bonded) { (name, address) ->
                NavChip(name, address) { AppState.phone?.useBonded(address); showBonded = false }
            }
        }
        item {
            NavChip("Yeniden eşleştir", "iPhone'u unutur") { AppState.phone?.forget() }
        }
    }
}
