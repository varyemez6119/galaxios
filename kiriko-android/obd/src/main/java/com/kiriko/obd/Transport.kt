package com.kiriko.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** ELM327'ye giden kanal: komut gönder, '>' istemine kadar gelen yanıtı döndür. */
interface Transport {
    val label: String
    fun open()
    fun close()
    fun command(cmd: String, timeoutMs: Int = 8000): String
}

/** ELM327 akışından '>' istemine kadar okur. */
private fun readPrompt(input: InputStream): String {
    val sb = StringBuilder()
    while (true) {
        val b = input.read()
        if (b == -1) throw IOException("Adaptör bağlantıyı kapattı.")
        if (b == '>'.code) return sb.toString()
        if (b != 0) sb.append(b.toChar())
        if (sb.length > 16384) throw IOException("ELM327 yanıtı çok uzun.")
    }
}

private fun drain(input: InputStream) {
    try { while (input.available() > 0) input.read() } catch (_: IOException) {}
}

/**
 * Wi-Fi ELM327 (çoğunlukla 192.168.0.10:35000). Adaptörün ağında internet olmadığı için
 * Android soketi mobil veriden göndermeye çalışabilir; bu yüzden soket Wi-Fi ağına bağlanır.
 */
class WifiTransport(private val context: Context, private val host: String, private val port: Int) : Transport {
    override val label = "Wi-Fi $host:$port"
    private var socket: Socket? = null

    override fun open() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        @Suppress("DEPRECATION")
        val wifi = cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: throw IOException("Telefon bir Wi-Fi ağına bağlı değil. Önce adaptörün ağına (ör. WiFi_OBDII) bağlan.")
        val s = wifi.socketFactory.createSocket()
        try {
            s.connect(InetSocketAddress(host, port), 6000)
        } catch (e: IOException) {
            s.close()
            throw IOException("Adaptöre ulaşılamadı ($host:$port). Wi-Fi ağını ve adresi kontrol et.")
        }
        s.tcpNoDelay = true
        socket = s
    }

    override fun close() { try { socket?.close() } catch (_: IOException) {} }

    override fun command(cmd: String, timeoutMs: Int): String {
        val s = socket ?: throw IOException("Bağlantı yok.")
        s.soTimeout = timeoutMs
        drain(s.getInputStream())
        val out: OutputStream = s.getOutputStream()
        out.write("$cmd\r".toByteArray(Charsets.US_ASCII)); out.flush()
        return try { readPrompt(s.getInputStream()) } catch (e: SocketTimeoutException) {
            throw IOException("ELM327 yanıt vermedi ($cmd).")
        }
    }
}

private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
private fun uuid16(v: Int): UUID = UUID.fromString(String.format(Locale.ROOT, "%08x-0000-1000-8000-00805f9b34fb", v))

/** Klasik Bluetooth (SPP) ELM327. Telefonun Bluetooth ayarlarında önce eşleştirilmeli. */
@SuppressLint("MissingPermission")
class ClassicTransport(private val device: BluetoothDevice) : Transport {
    override val label = "Bluetooth ${device.name ?: device.address}"
    private var socket: BluetoothSocket? = null

    override fun open() {
        val s = device.createRfcommSocketToServiceRecord(SPP)
        socket = s
        try { s.connect() } catch (e: IOException) {
            // Bazı ucuz klonlar SDP kaydı vermez; kanal 1'e doğrudan bağlanmayı dene.
            try { s.close() } catch (_: IOException) {}
            val fallback = try {
                device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                    .invoke(device, 1) as BluetoothSocket
            } catch (_: Exception) { throw IOException("Bluetooth bağlantısı kurulamadı.") }
            socket = fallback
            try { fallback.connect() } catch (_: IOException) {
                throw IOException("Bluetooth bağlantısı kurulamadı. Adaptör takılı ve kontak açık mı?")
            }
        }
    }

    override fun close() { try { socket?.close() } catch (_: IOException) {} }

    override fun command(cmd: String, timeoutMs: Int): String {
        val s = socket ?: throw IOException("Bağlantı yok.")
        val input = s.inputStream
        drain(input)
        s.outputStream.write("$cmd\r".toByteArray(Charsets.US_ASCII)); s.outputStream.flush()
        // RFCOMM okumasında zaman aşımı yok; yanıt gelmezse motor döngüsü soketi kapatır.
        return readPrompt(input)
    }
}

/** BLE ELM327 (Vgate, Veepeak BLE vb.). FFE0/FFF0/Nordic UART servislerini dener. */
@SuppressLint("MissingPermission")
class BleTransport(private val context: Context, private val device: BluetoothDevice) : BluetoothGattCallback(), Transport {
    override val label = "BLE ${device.name ?: device.address}"
    private val responses = LinkedBlockingQueue<String>(512)
    private val ready = CountDownLatch(1)
    @Volatile private var gatt: BluetoothGatt? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var rx: BluetoothGattCharacteristic? = null
    @Volatile private var failure: String? = null
    @Volatile private var closed = false

    override fun open() {
        val g = device.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("BLE bağlantısı başlatılamadı.")
        gatt = g
        if (!ready.await(12, TimeUnit.SECONDS)) throw IOException("BLE cihazı yanıt vermedi.")
        failure?.let { throw IOException(it) }
    }

    override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
        if (closed) return
        if (status == BluetoothGatt.GATT_SUCCESS && state == BluetoothProfile.STATE_CONNECTED) {
            if (!g.discoverServices()) fail("BLE servisleri bulunamadı.")
        } else fail("BLE bağlantısı kesildi ($status).")
    }

    @Suppress("DEPRECATION")
    override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
        if (closed) return
        if (status != BluetoothGatt.GATT_SUCCESS) { fail("BLE servisleri okunamadı."); return }
        pick(g, uuid16(0xffe0), uuid16(0xffe1), uuid16(0xffe1))
        if (tx == null) pick(g, uuid16(0xfff0), uuid16(0xfff2), uuid16(0xfff1))
        if (tx == null) pick(g, UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e"),
            UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e"),
            UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e"))
        if (tx == null) {
            // Bilinmeyen servis: yazılabilir + bildirimli ilk karakteristik çiftini kullan.
            for (s in g.services) {
                val w = s.characteristics.firstOrNull { it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0 }
                val n = s.characteristics.firstOrNull { it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 }
                if (w != null && n != null) { tx = w; rx = n; break }
            }
        }
        val r = rx
        if (tx == null || r == null || !g.setCharacteristicNotification(r, true)) {
            fail("Bu BLE cihazında ELM327 UART servisi bulunamadı."); return
        }
        val desc = r.getDescriptor(uuid16(0x2902)) ?: run { fail("BLE bildirim ayarı bulunamadı."); return }
        desc.value = if (r.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        if (!g.writeDescriptor(desc)) fail("BLE bildirimleri etkinleştirilemedi.")
    }

    private fun pick(g: BluetoothGatt, service: UUID, write: UUID, notify: UUID) {
        val s = g.getService(service) ?: return
        val w = s.getCharacteristic(write); val n = s.getCharacteristic(notify)
        if (w != null && n != null) { tx = w; rx = n }
    }

    override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
        if (status == BluetoothGatt.GATT_SUCCESS) ready.countDown() else fail("BLE bildirimleri reddedildi.")
    }

    @Deprecated("Android 12 ve öncesi")
    override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
        // Android 13+ aşağıdaki sürümü çağırır; ikisini birden işlemek yanıtı ikiler.
        @Suppress("DEPRECATION")
        if (android.os.Build.VERSION.SDK_INT < 33) received(c.value)
    }

    override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = received(value)

    private fun received(data: ByteArray?) {
        if (!closed && data != null && data.isNotEmpty()) responses.offer(String(data, Charsets.US_ASCII))
    }

    private fun fail(msg: String) { failure = msg; ready.countDown(); responses.offer("") }

    @Suppress("DEPRECATION")
    override fun command(cmd: String, timeoutMs: Int): String {
        val g = gatt; val t = tx
        if (closed || g == null || t == null || failure != null) throw IOException(failure ?: "Bağlantı yok.")
        responses.clear()
        t.writeType = if (t.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        t.value = "$cmd\r".toByteArray(Charsets.US_ASCII)
        if (!g.writeCharacteristic(t)) throw IOException("BLE komutu gönderilemedi.")
        val sb = StringBuilder()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
        while (sb.length < 16384) {
            val block = responses.poll(maxOf(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)
            if (failure != null || closed) throw IOException(failure ?: "Bağlantı kapandı.")
            if (block == null) break
            val p = block.indexOf('>')
            if (p >= 0) return sb.append(block, 0, p).toString()
            sb.append(block)
        }
        throw IOException("BLE ELM327 yanıt vermedi ($cmd).")
    }

    override fun close() {
        closed = true
        fail("BLE bağlantısı kapatıldı.")
        val g = gatt; gatt = null
        try { g?.disconnect(); g?.close() } catch (_: RuntimeException) {}
    }
}
