package com.kiriko.obd

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.kiriko.obd.ui.App
import com.kiriko.obd.ui.KirikoTheme
import kotlinx.coroutines.launch
import java.io.File

/** Bluetooth cihaz seçim penceresinde gösterilen satır. */
data class BtDevice(val device: BluetoothDevice, val name: String, val ble: Boolean)

class MainActivity : ComponentActivity() {
    companion object {
        /** Uygulama ekranda mı (uyarı sesi burada, değilse bildirim olarak verilir). */
        @Volatile var visible = false
    }

    /** null: pencere kapalı; boş liste + scanning: BLE taraması sürüyor. */
    val btDevices = mutableStateOf<List<BtDevice>?>(null)
    val btScanning = mutableStateOf(false)
    val btError = mutableStateOf("")
    private var pendingBle: Boolean? = null
    /** Bağlan ekranında seçili araç tipi ve protokol (Bluetooth bağlantısı için). */
    var profile = Profile.CAR
    var protocol = 0
    private val handler = Handler(Looper.getMainLooper())
    private var scanCallback: ScanCallback? = null

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val ble = pendingBle ?: return@registerForActivityResult
        pendingBle = null
        if (result.values.all { it }) chooseBluetooth(ble)
        else btError.value = "Bluetooth izni verilmedi."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ObdEngine.init(this)
        if (prefs.getBoolean("bridge_on", false) && !ElmBridge.status.value.running) ElmBridge.start(prefs.getBoolean("bridge_lan", false))
        lifecycleScope.launch {
            var shown = emptySet<String>()
            ObdEngine.state.collect { s ->
                val fresh = s.alerts.toSet() - shown
                shown = s.alerts.toSet()
                if (fresh.isNotEmpty() && visible && ObdEngine.alertConfig.sound) beep()
                // Bağlıyken ekran kapanmasın (araçta gösterge olarak kullanılır)
                if (s.conn != Conn.IDLE) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        setContent {
            KirikoTheme {
                val s by ObdEngine.state.collectAsState()
                App(s, this)
            }
        }
    }

    val prefs get() = getSharedPreferences("obd", Context.MODE_PRIVATE)

    private fun btPermissions(ble: Boolean): Array<String> = when {
        Build.VERSION.SDK_INT >= 31 -> if (ble) arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            else arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
        ble -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        else -> emptyArray()
    }

    @SuppressLint("MissingPermission")
    fun chooseBluetooth(ble: Boolean) {
        btError.value = ""
        val need = btPermissions(ble).filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) { pendingBle = ble; permissions.launch(need.toTypedArray()); return }
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager?)?.adapter
        if (adapter == null || !adapter.isEnabled) { btError.value = "Telefonun Bluetooth'unu aç."; return }
        if (!ble) {
            val bonded = adapter.bondedDevices.map { BtDevice(it, it.name ?: it.address, false) }
                .sortedByDescending { d -> listOf("OBD", "ELM", "VLINK", "V-LINK", "VGATE", "KONNWEI", "VEEPEAK").any { d.name.uppercase().contains(it) } }
            if (bonded.isEmpty()) { btError.value = "Eşleştirilmiş cihaz yok. Telefonun Bluetooth ayarlarından adaptörü eşleştir (PIN çoğunlukla 1234 veya 0000)."; return }
            btDevices.value = bonded
            return
        }
        val scanner = adapter.bluetoothLeScanner ?: run { btError.value = "BLE taraması başlatılamadı."; return }
        stopScan()
        val found = LinkedHashMap<String, BtDevice>()
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) {
                val d = result.device
                val name = d.name ?: result.scanRecord?.deviceName ?: return // isimsiz reklamları atla
                if (found.put(d.address, BtDevice(d, name, true)) == null) btDevices.value = found.values.toList()
            }
            override fun onScanFailed(errorCode: Int) { btScanning.value = false; btError.value = "BLE taraması başarısız ($errorCode)." }
        }
        scanCallback = cb
        btDevices.value = emptyList()
        btScanning.value = true
        scanner.startScan(cb)
        handler.postDelayed({ stopScan() }, 8000)
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        val cb = scanCallback ?: return
        scanCallback = null
        btScanning.value = false
        try {
            (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager?)?.adapter?.bluetoothLeScanner?.stopScan(cb)
        } catch (_: RuntimeException) {}
    }

    fun pick(d: BtDevice?) {
        stopScan()
        btDevices.value = null
        if (d != null) {
            // Android Auto's "Bağlan" button reconnects to the last adapter without the phone.
            prefs.edit().putString("last_kind", if (d.ble) "ble" else "bt").putString("last_bt", d.device.address).apply()
            ObdEngine.connect(if (d.ble) BleTransport(this, d.device) else ClassicTransport(d.device), profile, protocol)
        }
    }

    override fun onResume() { super.onResume(); visible = true }
    override fun onPause() { visible = false; super.onPause() }

    private fun beep() {
        try { android.media.ToneGenerator(android.media.AudioManager.STREAM_ALARM, 90).startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, 600) } catch (_: RuntimeException) {}
        val v = if (Build.VERSION.SDK_INT >= 31) (getSystemService(android.os.VibratorManager::class.java))?.defaultVibrator
            else @Suppress("DEPRECATION") (getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator?)
        if (Build.VERSION.SDK_INT >= 26) v?.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 300, 150, 300), -1))
    }

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { startMonitorNow() }

    fun startMonitor() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else startMonitorNow()
    }

    private fun startMonitorNow() {
        if (ObdEngine.state.value.conn == Conn.IDLE) { android.widget.Toast.makeText(this, "Arka planda izleme için önce bağlan.", android.widget.Toast.LENGTH_LONG).show(); return }
        ContextCompat.startForegroundService(this, Intent(this, MonitorService::class.java))
    }

    fun stopMonitor() { stopService(Intent(this, MonitorService::class.java)) }

    fun shareText(text: String, title: String) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text); putExtra(Intent.EXTRA_SUBJECT, title)
        }, title))
    }

    fun shareReport(s: ObdState) {
        try {
            val dir = File(filesDir, "reports").apply { mkdirs() }
            val f = File(dir, "kiriko-rapor-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.ROOT).format(java.util.Date()) + ".pdf")
            Report.writePdf(Report.lines(s), f)
            val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, "Raporu paylaş"))
        } catch (e: Exception) { android.widget.Toast.makeText(this, "Rapor oluşturulamadı: ${e.message}", android.widget.Toast.LENGTH_LONG).show() }
    }

    fun share(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Kaydı paylaş"))
    }

    override fun onDestroy() {
        stopScan()
        if (isFinishing) ObdEngine.disconnect()
        super.onDestroy()
    }
}
