package com.kiriko.obd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothSearching
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DeveloperBoard
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiriko.obd.Conn
import com.kiriko.obd.Elm
import com.kiriko.obd.MainActivity
import com.kiriko.obd.ObdEngine
import com.kiriko.obd.ObdState
import com.kiriko.obd.Profile

private data class Tab(val id: String, val title: String, val icon: ImageVector)

private fun tabsFor(s: ObdState) = buildList {
    add(Tab("dash", "Gösterge", Icons.Filled.Speed))
    add(Tab("live", "Canlı", Icons.Filled.List))
    add(Tab("dtc", "Arızalar", Icons.Filled.Warning))
    add(Tab("pro", "Modüller", Icons.Filled.DeveloperBoard))
    add(Tab("service", "Servis", Icons.Filled.Build))
    add(Tab("car", "Araç", Icons.Filled.DirectionsCar))
}

@Composable
fun App(s: ObdState, act: MainActivity) {
    var tabId by rememberSaveable { mutableStateOf("dash") }
    val tabs = tabsFor(s)
    if (tabs.none { it.id == tabId }) tabId = "dash"
    // Modüller sekmesi açıkken canlı okuma durur, adaptör UDS kipinde kalır
    val proOpen = s.connected && tabId == "pro"
    DisposableEffect(proOpen) {
        ObdEngine.proActive = proOpen
        onDispose { ObdEngine.proActive = false }
    }
    Column(Modifier.fillMaxSize().background(K.bg)) {
        Header(s)
        if (s.connected && s.alerts.isNotEmpty()) Row(
            Modifier.fillMaxWidth().background(K.red.copy(alpha = .9f)).clickable { ObdEngine.ackAlerts() }.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("⚠ " + s.alerts.joinToString(" · "), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text("TAMAM", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Black)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (s.conn == Conn.CONNECTED) when (tabId) {
                "dash" -> DashScreen(s, act)
                "live" -> LiveTab(s)
                "service" -> ServiceScreen(s, act)
                "dtc" -> if (s.heavy) J1939DtcScreen(s) else DtcScreen(s)
                "pro" -> ModulesScreen(s, act)
                else -> VehicleScreen(s, act)
            } else ConnectScreen(s, act)
        }
        if (s.conn == Conn.CONNECTED) NavigationBar(containerColor = K.card, modifier = Modifier.navigationBarsPadding().height(64.dp)) {
            tabs.forEach { t ->
                val dtcDot = t.id == "dtc" && (if (s.heavy) (s.jActive.orEmpty().size > 0) else (s.stored.orEmpty().size + s.pending.orEmpty().size) > 0)
                val modDot = t.id == "pro" && s.modules.any { (it.dtcs?.size ?: 0) > 0 }
                NavigationBarItem(
                    selected = tabId == t.id, onClick = { tabId = t.id },
                    icon = {
                        Box {
                            Icon(t.icon, t.title)
                            if (dtcDot || modDot) Box(Modifier.size(8.dp).align(Alignment.TopEnd).background(K.red, CircleShape))
                        }
                    },
                    label = { Text(t.title, fontSize = 10.sp, maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = K.orange, selectedTextColor = K.orange, indicatorColor = K.orange.copy(alpha = .12f),
                        unselectedIconColor = K.muted, unselectedTextColor = K.muted,
                    ),
                )
            }
        }
    }
    BtPicker(act)
}

@Composable
private fun Header(s: ObdState) {
    Row(
        Modifier.fillMaxWidth().background(K.card).statusBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("KIRIKO OBD", color = K.text, fontWeight = FontWeight.Black, fontSize = 18.sp, letterSpacing = 3.sp)
                Spacer(Modifier.width(6.dp))
                Text("PRO", color = K.orange, fontWeight = FontWeight.Black, fontSize = 11.sp, letterSpacing = 2.sp)
            }
            if (s.adapter.isNotEmpty() && s.conn != Conn.IDLE)
                Text(s.adapter + if (s.conn == Conn.CONNECTED) " · " + s.profile.title else "", color = K.muted, fontSize = 11.sp, maxLines = 1)
        }
        when (s.conn) {
            Conn.CONNECTED -> {
                KPill("Bağlı", K.green)
                Spacer(Modifier.width(8.dp))
                SmallButton("Kes", K.red) { ObdEngine.disconnect("Bağlantı kesildi.") }
            }
            Conn.CONNECTING -> {
                CircularProgressIndicator(Modifier.size(18.dp), color = K.orange, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                SmallButton("İptal", K.muted) { ObdEngine.disconnect() }
            }
            Conn.IDLE -> KPill("Bağlı değil", K.muted)
        }
    }
}

@Composable
fun SmallButton(text: String, color: Color, enabled: Boolean = true, onClick: () -> Unit) {
    val c = if (enabled) color else K.muted.copy(alpha = .4f)
    Box(
        Modifier.border(1.dp, c.copy(alpha = .5f), RoundedCornerShape(10.dp))
            .background(c.copy(alpha = .1f), RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) { Text(text.uppercase(java.util.Locale.forLanguageTag("tr")), color = c, fontWeight = FontWeight.Black, fontSize = 12.sp, letterSpacing = 1.sp) }
}

@Composable
fun Chip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = if (selected) K.orange else K.muted
    Box(
        modifier.border(1.dp, c.copy(alpha = if (selected) .8f else .3f), RoundedCornerShape(50))
            .background(if (selected) K.orange.copy(alpha = .12f) else Color.Transparent, RoundedCornerShape(50))
            .clickable(onClick = onClick).padding(horizontal = if (modifier == Modifier) 14.dp else 6.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (selected) K.orange else K.text, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false) }
}

@Composable
private fun BigButton(text: String, sub: String, icon: ImageVector, color: Color, enabled: Boolean, onClick: () -> Unit) {
    val c = if (enabled) color else K.muted
    Row(
        Modifier.fillMaxWidth().border(1.dp, c.copy(alpha = .4f), RoundedCornerShape(14.dp))
            .background(c.copy(alpha = .08f), RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = c, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(12.dp))
        Column {
            Text(text, color = K.text, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(sub, color = K.muted, fontSize = 12.sp)
        }
    }
}

private fun profileNote(p: Profile) = when (p) {
    Profile.CAR -> "OBD-II (2001 sonrası benzinli, 2004 sonrası dizel). CAN hatlı araçlarda motor dışındaki modüller (ABS, hava yastığı, şanzıman, gösterge…) de taranır."
    Profile.MOTO -> "Euro 4/5 motosikletlerin çoğu OBD verir; ama soket genelde markaya özeldir (Honda 4/6 pin, Yamaha 3/4 pin, KTM 6 pin, Kawasaki 6 pin vb.) — uygun dönüştürücü kablo gerekir. Bağlanmazsa protokolü elle dene (çoğu ISO 14230 KWP ya da CAN 500k); elle seçilen protokolde motor OBD vermese de modül modunda bağlanır ve Modüller sekmesinden test keşfi yapılır."
    Profile.HEAVY -> "SAE J1939: kamyon, çekici, otobüs, iş makinesi, traktör, jeneratör. 9 pinli Deutsch soket için dönüştürücü kablo ve 24 V destekli adaptör gerekir (12 V adaptör 24 V'ta yanabilir). Adaptör J1939 desteklemeli (gerçek ELM327 v1.4b+ / OBDLink). Modüller sekmesi aynı hatta 29 bit UDS ile beyinleri tarar ve test keşfi yapar."
}

/** Elle protokol seçimi: 0 otomatik. HEAVY için 10 = 250k, 11 = 500k. */
private fun protocolsFor(p: Profile): List<Pair<Int, String>> =
    if (p == Profile.HEAVY) listOf(10 to "J1939 250 kbps (standart)", 11 to "J1939 500 kbps (yeni araçlar)")
    else listOf(0 to "Otomatik") + (1..9).map { it to "$it · ${Elm.PROTOCOLS[it]}" }

@Composable
private fun ConnectScreen(s: ObdState, act: MainActivity) {
    val prefs = act.prefs
    var host by remember { mutableStateOf(prefs.getString("host", "192.168.0.10")!!) }
    var port by remember { mutableStateOf(prefs.getInt("port", 35000).toString()) }
    var profile by remember { mutableStateOf(Profile.entries.getOrElse(prefs.getInt("profile", 0)) { Profile.CAR }) }
    var protocol by remember { mutableIntStateOf(prefs.getInt("protocol", 0)) }
    var protoMenu by remember { mutableStateOf(false) }
    val protos = protocolsFor(profile)
    if (protos.none { it.first == protocol }) protocol = protos.first().first
    act.profile = profile; act.protocol = protocol
    val busy = s.conn == Conn.CONNECTING
    val btError by act.btError
    fun save() = prefs.edit().putInt("profile", profile.ordinal).putInt("protocol", protocol).apply()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (s.message.isNotEmpty() || btError.isNotEmpty()) {
            val text = btError.ifEmpty { s.message }
            KCard(tint = if (busy) K.blue else K.orange) { Text(text, color = K.text, fontSize = 14.sp) }
        }

        KCard {
            KLabel("Araç tipi")
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Profile.entries.forEach { p -> Chip(p.chip, profile == p, Modifier.weight(1f)) { profile = p; save() } }
            }
            Spacer(Modifier.height(8.dp))
            Text(profileNote(profile), color = K.muted, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                KLabel("Protokol", modifier = Modifier.weight(1f))
                Text(protos.firstOrNull { it.first == protocol }?.second ?: "", color = K.blue, fontSize = 13.sp,
                    modifier = Modifier.clickable { protoMenu = true }.padding(6.dp))
            }
        }

        KCard {
            KLabel("Wi-Fi adaptör")
            Spacer(Modifier.height(6.dp))
            Text("Telefonun Wi-Fi ayarlarından adaptörün ağına bağlan (WiFi_OBDII, V-LINK…). \"İnternet yok\" uyarısında bağlı kal'ı seç.",
                color = K.muted, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(host, { host = it.trim() }, "Adres", Modifier.weight(1f), KeyboardType.Uri)
                Field(port, { port = it.filter(Char::isDigit).take(5) }, "Port", Modifier.width(100.dp), KeyboardType.Number)
            }
            Spacer(Modifier.height(10.dp))
            BigButton("Wi-Fi ile bağlan", "$host:$port", Icons.Filled.Wifi, K.orange, !busy && host.isNotEmpty() && port.isNotEmpty()) {
                val p = port.toIntOrNull() ?: 35000
                prefs.edit().putString("host", host).putInt("port", p).putString("last_kind", "wifi").apply()
                ObdEngine.connectWifi(host, p, profile, protocol)
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("192.168.0.10" to 35000, "192.168.0.123" to 35000, "192.168.4.1" to 35000).forEach { (h, p) ->
                    Text(h, color = K.blue, fontSize = 11.sp, modifier = Modifier.clickable { host = h; port = p.toString() }.padding(4.dp))
                }
            }
        }

        KCard {
            KLabel("Bluetooth adaptör")
            Spacer(Modifier.height(10.dp))
            BigButton("Klasik Bluetooth", "Eşleştirilmiş ELM327 / OBDLink", Icons.Filled.Bluetooth, K.blue, !busy) { act.chooseBluetooth(false) }
            Spacer(Modifier.height(8.dp))
            BigButton("Bluetooth LE", "Vgate iCar, Veepeak BLE vb. — tarar", Icons.Filled.BluetoothSearching, K.blue, !busy) { act.chooseBluetooth(true) }
        }

        BigButton("Demo modu", "Araç olmadan dene (${profile.title})", Icons.Filled.PlayArrow, K.green, !busy) {
            prefs.edit().putString("last_kind", "demo").apply()
            ObdEngine.connectDemo(profile)
        }
        BigButton("Araç ekranı", "Android Auto sayfalarını ve kutularını düzenle", Icons.Filled.DirectionsCar, K.orange, true) {
            act.startActivity(android.content.Intent(act, com.kiriko.obd.car.CarScreenActivity::class.java))
        }
    }
    if (protoMenu) AlertDialog(
        onDismissRequest = { protoMenu = false }, containerColor = K.card,
        title = { Text("Protokol", color = K.text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                protos.forEach { (n, label) ->
                    Text(label, color = if (n == protocol) K.orange else K.text, fontSize = 14.sp,
                        modifier = Modifier.fillMaxWidth().clickable { protocol = n; save(); protoMenu = false }.padding(vertical = 10.dp))
                }
            }
        },
        confirmButton = { TextButton({ protoMenu = false }) { Text("Kapat", color = K.orange) } },
    )
}

@Composable
fun Field(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier, type: KeyboardType = KeyboardType.Text, single: Boolean = true) =
    OutlinedTextField(
        value, onChange, modifier, label = { Text(label) }, singleLine = single,
        keyboardOptions = KeyboardOptions(keyboardType = type),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = K.orange, unfocusedBorderColor = K.border, focusedLabelColor = K.orange,
            unfocusedLabelColor = K.muted, cursorColor = K.orange, focusedTextColor = K.text, unfocusedTextColor = K.text,
        ),
    )

@Composable
private fun BtPicker(act: MainActivity) {
    val list by act.btDevices
    val scanning by act.btScanning
    val devices = list ?: return
    AlertDialog(
        onDismissRequest = { act.pick(null) },
        containerColor = K.card,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Adaptörü seç", color = K.text)
                if (scanning) { Spacer(Modifier.width(10.dp)); CircularProgressIndicator(Modifier.size(16.dp), color = K.blue, strokeWidth = 2.dp) }
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (devices.isEmpty()) Text(if (scanning) "Aranıyor…" else "Cihaz bulunamadı.", color = K.muted)
                devices.forEach { d ->
                    Column(Modifier.fillMaxWidth().clickable { act.pick(d) }.padding(vertical = 10.dp)) {
                        Text(d.name, color = K.text, fontWeight = FontWeight.Bold)
                        Text(d.device.address, color = K.muted, fontSize = 11.sp)
                    }
                }
            }
        },
        confirmButton = { TextButton({ act.pick(null) }) { Text("Vazgeç", color = K.orange) } },
    )
}
