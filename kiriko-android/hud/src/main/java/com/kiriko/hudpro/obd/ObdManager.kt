package com.kiriko.hudpro.obd

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import java.io.Closeable
import java.net.InetSocketAddress
import java.net.Socket
import com.kiriko.hudpro.hud.HudSensors
import com.kiriko.hudpro.hud.Settings
import com.kiriko.hudpro.ui.granted
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/** Eşleştirilmiş Bluetooth cihazı (listeleme için). */
data class ObdDevice(val name: String, val address: String)

/**
 * ELM327 uyumlu Bluetooth (klasik SPP) veya Wi-Fi (TCP, genelde 192.168.0.10:35000) OBD-II adaptörüne bağlanır ve standart PID'leri sırayla sorgular:
 * devir, hız, su sıcaklığı, motor yükü, gaz kelebeği, emme havası sıcaklığı, yakıt seviyesi ve akü voltajı.
 * Değerler HudSensors üzerinden tüm HUD'lara akar. Bağlantı koparsa otomatik yeniden dener.
 *
 * Not: Yalnızca OBD-II/EOBD standardı desteklenir. Bazı motosikletler ve eski araçlar üreticiye özel
 * protokol kullanır; onlarda adaptör "NO DATA" döndürebilir.
 */
@SuppressLint("MissingPermission")
object ObdManager {
    private val SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    const val WIFI_PREFIX = "wifi://"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    /** Açık bağlantı: Bluetooth soketi veya Wi-Fi TCP soketi. */
    @Volatile private var connection: Closeable? = null

    fun hasPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || context.granted(Manifest.permission.BLUETOOTH_CONNECT)

    private fun adapter(context: Context): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun bluetoothEnabled(context: Context) = adapter(context)?.isEnabled == true

    /** Telefonda eşleştirilmiş cihazlar; OBD adaptörleri genelde "OBDII", "OBD", "ELM", "V-LINK" adıyla görünür. */
    fun pairedDevices(context: Context): List<ObdDevice> {
        if (!hasPermission(context)) return emptyList()
        return runCatching {
            adapter(context)?.bondedDevices.orEmpty()
                .map { ObdDevice(it.name ?: it.address, it.address) }
                .sortedByDescending { d -> listOf("obd", "elm", "vlink", "v-link", "car").any { d.name.lowercase().contains(it) } }
        }.getOrDefault(emptyList())
    }

    val isRunning: Boolean get() = job?.isActive == true

    /** Wi-Fi adaptör adresi kayıtta "wifi://host:port" olarak tutulur. */
    fun wifiDevice(host: String, port: Int) = ObdDevice("Wi-Fi $host:$port", "$WIFI_PREFIX$host:$port")

    /** Kayıtlı adaptör varsa ve otomatik bağlanma açıksa bağlan. */
    fun autoConnect(context: Context) {
        val settings = Settings.flow.value
        val address = settings.obdAddress ?: return
        if (!settings.obdAutoConnect || isRunning) return
        val wifi = address.startsWith(WIFI_PREFIX)
        if (wifi || (hasPermission(context) && bluetoothEnabled(context))) {
            connect(context, ObdDevice(settings.obdName ?: address, address))
        }
    }

    fun connect(context: Context, device: ObdDevice) {
        val app = context.applicationContext
        disconnect()
        Settings.update(app) { it.copy(obdAddress = device.address, obdName = device.name) }
        job = scope.launch {
            var attempt = 0
            while (isActive) {
                status("Bağlanıyor: ${device.name}…", connected = false)
                try {
                    if (device.address.startsWith(WIFI_PREFIX)) {
                        val (host, port) = device.address.removePrefix(WIFI_PREFIX).let {
                            it.substringBeforeLast(':') to (it.substringAfterLast(':').toIntOrNull() ?: 35000)
                        }
                        val s = openWifi(app, host, port)
                        connection = s
                        session(s.getInputStream(), s.getOutputStream(), device.name)
                    } else {
                        val bluetooth = adapter(app) ?: error("Bluetooth yok")
                        if (!bluetooth.isEnabled) error("Bluetooth kapalı")
                        bluetooth.cancelDiscovery()
                        val s = bluetooth.getRemoteDevice(device.address).createRfcommSocketToServiceRecord(SPP)
                        connection = s
                        s.connect()
                        session(s.inputStream, s.outputStream, device.name)
                    }
                } catch (e: Exception) {
                    if (!isActive) break
                    status("Bağlantı yok (${e.message ?: e.javaClass.simpleName}); yeniden denenecek", connected = false)
                }
                closeSocket()
                clearValues()
                attempt++
                delay(if (attempt < 3) 3000L else 10000L)
            }
        }
    }

    fun disconnect() {
        job?.cancel()
        job = null
        closeSocket()
        clearValues()
        status("Bağlı değil", connected = false)
    }

    /** Settings ekranından "unut": otomatik bağlanma da durur. */
    fun forget(context: Context) {
        disconnect()
        Settings.update(context) { it.copy(obdAddress = null, obdName = null) }
    }

    /**
     * Wi-Fi adaptörün ağında internet olmadığı için Android trafiği mobil veriye yönlendirebilir;
     * soketi doğrudan Wi-Fi ağı üzerinden açıyoruz.
     */
    private fun openWifi(context: Context, host: String, port: Int): Socket {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val wifi = cm?.allNetworks?.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: error("Wi-Fi bağlı değil; önce adaptörün Wi-Fi ağına bağlan")
        val socket = wifi.socketFactory.createSocket()
        socket.connect(InetSocketAddress(host, port), 5000)
        socket.tcpNoDelay = true
        return socket
    }

    private suspend fun session(input: InputStream, output: OutputStream, deviceName: String) {
        // ELM327 kurulumu: sıfırla, yankı/satır/boşluk/başlık kapalı, protokolü otomatik bul.
        for (cmd in listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0")) {
            command(input, output, cmd, if (cmd == "ATZ") 3000 else 1500)
            delay(if (cmd == "ATZ") 800 else 100)
        }
        // İlk sorgu protokol aramasını tetikler; uzun sürebilir.
        val probe = command(input, output, "0100", 8000)
        if (!probe.contains("4100")) {
            status("Adaptör bağlı ama araç yanıt vermiyor (kontak açık mı?)", connected = true)
        } else {
            status("Bağlı: $deviceName", connected = true)
        }

        var cycle = 0
        while (true) {
            // Sık değişenler her turda, yavaş değişenler 10 turda bir.
            query(input, output, "010C")?.let { b -> if (b.size >= 2) set { it.copy(rpm = ((b[0] * 256 + b[1]) / 4f)) } }
            query(input, output, "010D")?.let { b ->
                if (b.isNotEmpty()) {
                    val speed = b[0].toFloat()
                    set { it.copy(obdSpeed = speed) }
                    HudSensors.obdSpeedUpdated(speed)
                }
            }
            query(input, output, "0111")?.let { b -> if (b.isNotEmpty()) set { it.copy(throttle = b[0] * 100f / 255f) } }
            query(input, output, "0104")?.let { b -> if (b.isNotEmpty()) set { it.copy(engineLoad = b[0] * 100f / 255f) } }
            if (cycle % 10 == 0) {
                query(input, output, "0105")?.let { b -> if (b.isNotEmpty()) set { it.copy(coolantC = b[0] - 40f) } }
                query(input, output, "010F")?.let { b -> if (b.isNotEmpty()) set { it.copy(intakeC = b[0] - 40f) } }
                query(input, output, "012F")?.let { b -> if (b.isNotEmpty()) set { it.copy(fuelPct = b[0] * 100f / 255f) } }
                val volt = command(input, output, "ATRV", 1500)
                Regex("(\\d+(\\.\\d+)?)V").find(volt)?.groupValues?.get(1)?.toFloatOrNull()?.let { v -> set { it.copy(voltage = v) } }
            }
            cycle++
        }
    }

    /** Bir PID sorgular; "41 xx" yanıtındaki veri baytlarını döndürür. Desteklenmiyorsa null. */
    private fun query(input: InputStream, output: OutputStream, pid: String): IntArray? {
        val raw = command(input, output, pid, 1500)
        val expected = "4" + pid.substring(1, 2) + pid.substring(2).uppercase()
        val index = raw.indexOf(expected)
        if (index < 0) return null
        val hex = raw.substring(index + expected.length).takeWhile { it.isLetterOrDigit() }
        if (hex.length < 2) return null
        return IntArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toIntOrNull(16) ?: 0 }
    }

    /** Komut gönderir, '>' istemine kadar okur; boşluksuz, büyük harfli yanıt döndürür. */
    private fun command(input: InputStream, output: OutputStream, cmd: String, timeoutMs: Long): String {
        while (input.available() > 0) input.read()
        output.write("$cmd\r".toByteArray())
        output.flush()
        val buffer = StringBuilder()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (input.available() > 0) {
                val c = input.read()
                if (c < 0) throw IOException("Bağlantı kapandı")
                if (c.toChar() == '>') break
                buffer.append(c.toChar())
            } else Thread.sleep(5)
        }
        return buffer.toString().uppercase().replace(" ", "").replace("\r", "").replace("\n", "")
    }

    private fun set(change: (com.kiriko.hudpro.hud.HudData) -> com.kiriko.hudpro.hud.HudData) = HudSensors.publishObd(change)

    private fun status(text: String, connected: Boolean) = set { it.copy(obdStatus = text, obdConnected = connected) }

    private fun clearValues() = set {
        it.copy(rpm = null, obdSpeed = null, coolantC = null, intakeC = null, engineLoad = null, throttle = null,
            fuelPct = null, voltage = null)
    }

    private fun closeSocket() {
        runCatching { connection?.close() }
        connection = null
    }
}
