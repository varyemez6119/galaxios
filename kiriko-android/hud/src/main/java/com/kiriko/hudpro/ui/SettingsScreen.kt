package com.kiriko.hudpro.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.kiriko.hudpro.hud.Backup
import com.kiriko.hudpro.obd.ObdManager
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.kiriko.hudpro.hud.HudSensors
import com.kiriko.hudpro.hud.NightMode
import com.kiriko.hudpro.hud.Settings
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val settings by Settings.flow.collectAsState()
    val data by hudData()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { HudSensors.refreshMedia() }

    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TextButton(onClick = onBack) { Text("← Menü") }
        Text("Ayarlar", style = MaterialTheme.typography.headlineMedium)

        Section("Ufuk kalibrasyonu") {
            Text("Telefon tutucuda tam dik durmuyorsa, normal sürüş duruşundayken \"Sıfırla\"ya bas. " +
                "Eğim ve yatış bu duruşa göre sıfırdan ölçülür.")
            Text("Şu an: eğim %+d°, yatış %+d°  ·  kayıtlı fark: %+d° / %+d°".format(
                data.pitch.roundToInt(), data.roll.roundToInt(),
                settings.pitchOffset.roundToInt(), settings.rollOffset.roundToInt()),
                style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { HudSensors.calibrate(context) }) { Text("Sıfırla") }
                OutlinedButton(onClick = { HudSensors.clearCalibration(context) }) { Text("Kalibrasyonu sil") }
            }
        }

        Section("Hız uyarısı") {
            Text(if (settings.speedLimit == 0) "Kapalı" else "Limit: ${settings.speedLimit} km/h — aşılınca hız göstergesi kırmızı yanıp söner")
            Slider(
                settings.speedLimit.toFloat(),
                { v -> Settings.update(context) { it.copy(speedLimit = (v / 10).roundToInt() * 10) } },
                valueRange = 0f..200f, steps = 19
            )
            SwitchRow("Sesli uyarı (bip)", settings.speedSound) { on -> Settings.update(context) { it.copy(speedSound = on) } }
            Text("İpucu: editörden \"Hız limiti\" levhası göstergesini de ekleyebilirsin.", style = MaterialTheme.typography.bodySmall)
        }

        Section("Gece modu") {
            Text("Göstergeler göz almayan kırmızı tonlara geçer ve kısılır.")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NightMode.entries.forEach { mode ->
                    FilterChip(settings.nightMode == mode, { Settings.update(context) { it.copy(nightMode = mode) } },
                        label = { Text(mode.title) })
                }
            }
            Text(
                "Işık sensörü: " + (data.lux?.let { "${it.roundToInt()} lux" } ?: "yok") +
                    "  ·  şu an " + if (data.night) "gece" else "gündüz",
                style = MaterialTheme.typography.bodySmall
            )
        }

        Section("Maksimum değerler") {
            Text("Hız: ${data.maxSpeed.roundToInt()} km/h   G: ${"%.2f".format(data.maxG)}")
            Text("Yatış: sol ${data.maxLeanLeft.roundToInt()}°, sağ ${data.maxLeanRight.roundToInt()}°")
            Text("G ve yatış yalnızca 8 km/h üstünde sayılır; elde sallamak rekor sayılmaz.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { HudSensors.resetMax() }) { Text("Sıfırla") }
        }

        Section("Müzik bilgisi") {
            Text("\"Çalan müzik\" göstergesi için bildirim erişimi gerekir. Yalnızca çalan şarkının adı okunur; " +
                "bildirim içerikleri okunmaz.")
            Text(
                if (data.mediaAccess) "Erişim açık" + (data.mediaTitle?.let { " · çalan: $it" } ?: "") else "Erişim kapalı",
                color = if (data.mediaAccess) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
            OutlinedButton(onClick = {
                context.startActivity(Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }) { Text("Bildirim erişimi ayarını aç") }
        }

        Section("Ekran üstü HUD") {
            SwitchRow("Çalışırken ekranı açık tut", settings.overlayKeepScreenOn) { on ->
                Settings.update(context) { it.copy(overlayKeepScreenOn = on) }
            }
        }

        ObdSection()
        BackupSection()
    }
}

/** ELM327 Bluetooth OBD-II adaptörü: eşleştirilmiş cihazdan seç, bağlan, araç verilerini HUD'a aktar. */
@Composable
private fun ObdSection() {
    val context = LocalContext.current
    val settings by Settings.flow.collectAsState()
    val data by hudData()
    var permission by remember { mutableStateOf(ObdManager.hasPermission(context)) }
    var devices by remember { mutableStateOf(ObdManager.pairedDevices(context)) }
    var menu by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permission = ObdManager.hasPermission(context)
        devices = ObdManager.pairedDevices(context)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        permission = ObdManager.hasPermission(context)
        devices = ObdManager.pairedDevices(context)
    }

    var wifiMode by remember { mutableStateOf(settings.obdAddress?.startsWith(ObdManager.WIFI_PREFIX) == true) }
    var host by remember {
        mutableStateOf(settings.obdAddress?.takeIf { it.startsWith(ObdManager.WIFI_PREFIX) }
            ?.removePrefix(ObdManager.WIFI_PREFIX)?.substringBeforeLast(':') ?: "192.168.0.10")
    }
    var port by remember {
        mutableStateOf(settings.obdAddress?.takeIf { it.startsWith(ObdManager.WIFI_PREFIX) }
            ?.substringAfterLast(':') ?: "35000")
    }

    Section("Araç bağlantısı (OBD-II)") {
        Text("ELM327 uyumlu OBD adaptörünü aracın OBD soketine tak ve kontağı aç.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(!wifiMode, { wifiMode = false }, label = { Text("Bluetooth") })
            FilterChip(wifiMode, { wifiMode = true }, label = { Text("Wi-Fi") })
        }
        Text(data.obdStatus, color = if (data.obdConnected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant)
        if (data.obdConnected) {
            Text(
                listOfNotNull(
                    data.rpm?.let { "${it.roundToInt()} rpm" },
                    data.obdSpeed?.let { "${it.roundToInt()} km/h" },
                    data.coolantC?.let { "su ${it.roundToInt()}°C" },
                    data.voltage?.let { "%.1f V".format(it) }
                ).joinToString("  ·  ").ifEmpty { "Veri bekleniyor…" },
                style = MaterialTheme.typography.bodySmall
            )
        }
        if (wifiMode) {
            Text("1) Telefonun Wi-Fi ayarlarından adaptörün ağına bağlan (genelde \"WiFi_OBDII\", \"V-LINK\" gibi bir ad). " +
                "\"İnternet yok\" uyarısı çıkarsa \"bağlı kal\" seç.\n2) Adres ve port genelde 192.168.0.10 : 35000 " +
                "(bazılarında 192.168.1.10 veya port 23). 3) Bağlan.",
                style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(host, { host = it.trim().take(40) }, label = { Text("IP adresi") }, singleLine = true,
                    modifier = Modifier.weight(1f))
                OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Port") }, singleLine = true,
                    modifier = Modifier.width(110.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = host.isNotBlank() && port.isNotBlank(), onClick = {
                    ObdManager.connect(context, ObdManager.wifiDevice(host, port.toIntOrNull() ?: 35000))
                }) { Text("Bağlan") }
                if (ObdManager.isRunning || data.obdConnected) {
                    OutlinedButton(onClick = { ObdManager.disconnect() }) { Text("Kes") }
                }
                OutlinedButton(onClick = { context.startActivity(Intent(AndroidSettings.ACTION_WIFI_SETTINGS)) }) {
                    Text("Wi-Fi ayarları")
                }
            }
        } else {
        Text("Adaptörü önce telefonun Bluetooth ayarlarından eşleştir (PIN genelde 1234 veya 0000), sonra burada seç.",
            style = MaterialTheme.typography.bodySmall)
        when {
            !permission -> Button(onClick = {
                if (Build.VERSION.SDK_INT >= 31) request.launch(Manifest.permission.BLUETOOTH_CONNECT)
            }) { Text("Bluetooth izni ver") }
            !ObdManager.bluetoothEnabled(context) -> {
                Text("Bluetooth kapalı.", color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = { context.startActivity(Intent(AndroidSettings.ACTION_BLUETOOTH_SETTINGS)) }) {
                    Text("Bluetooth ayarlarını aç")
                }
            }
            else -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box {
                        Button(onClick = { devices = ObdManager.pairedDevices(context); menu = true }) {
                            Text(settings.obdName?.let { "Cihaz: $it" } ?: "Adaptör seç")
                        }
                        DropdownMenu(menu, onDismissRequest = { menu = false }) {
                            if (devices.isEmpty()) DropdownMenuItem(text = { Text("Eşleştirilmiş cihaz yok") }, onClick = { menu = false })
                            devices.forEach { device ->
                                DropdownMenuItem(text = { Text(device.name) }, onClick = {
                                    menu = false
                                    ObdManager.connect(context, device)
                                })
                            }
                        }
                    }
                    if (ObdManager.isRunning || data.obdConnected) {
                        OutlinedButton(onClick = { ObdManager.disconnect() }) { Text("Kes") }
                    } else if (settings.obdAddress != null) {
                        OutlinedButton(onClick = { ObdManager.autoConnect(context) }) { Text("Bağlan") }
                    }
                }
            }
        }
        }
        if (settings.obdAddress != null) {
            TextButton(onClick = { ObdManager.forget(context) }) { Text("Adaptörü unut (${settings.obdName ?: ""})") }
        }
        SwitchRow("Uygulama açılınca otomatik bağlan", settings.obdAutoConnect) { on ->
            Settings.update(context) { it.copy(obdAutoConnect = on) }
        }
        SwitchRow("Hızı araçtan al (GPS yerine)", settings.useObdSpeed) { on ->
            Settings.update(context) { it.copy(useObdSpeed = on) }
        }
        Text("Devir saati üst sınırı: ${settings.rpmMax} rpm (kırmızı bölge %85'ten sonra)",
            style = MaterialTheme.typography.labelMedium)
        Slider(settings.rpmMax.toFloat(), { v -> Settings.update(context) { it.copy(rpmMax = (v / 500).roundToInt() * 500) } },
            valueRange = 4000f..16000f, steps = 23)
        Text("Editörde \"(OBD)\" ile biten göstergeleri ekleyebilirsin: devir, su sıcaklığı, gaz, yük, yakıt, akü, emme havası. " +
            "Kiriko nişangahının sağ yayı ve askeri tema da OBD bağlıyken devri gösterir.",
            style = MaterialTheme.typography.bodySmall)
    }
}

/** Tüm verinin tek dosyaya yedeklenmesi / geri yüklenmesi. */
@Composable
private fun BackupSection() {
    val context = LocalContext.current
    var result by remember { mutableStateOf<String?>(null) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) result = Backup.export(context, uri).message
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val r = Backup.restore(context, uri)
        result = r.message
        // Ekran yeniden kurulunca yukarıdaki mesaj kaybolur; Toast görünür kalır.
        android.widget.Toast.makeText(context.applicationContext, r.message, android.widget.Toast.LENGTH_LONG).show()
        // Geri yüklenen tasarımın her yerde görünmesi için ekranı yeniden kur.
        if (r.ok) (context as? Activity)?.recreate()
    }
    Section("Yedekleme") {
        Text("Tasarımlar, kayıtlı tasarımlar, ayarlar, AR panelleri, yer işaretleri ve sürüş kayıtları tek bir dosyaya " +
            "yedeklenir. Release sürümüne geçmeden veya telefon değiştirmeden önce yedek al.",
            style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { exporter.launch(timestampName("KirikoHUD-yedek") + ".json") }) { Text("Yedek al") }
            OutlinedButton(onClick = { importer.launch(arrayOf("application/json", "*/*")) }) { Text("Geri yükle") }
        }
        result?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onChange)
    }
}
