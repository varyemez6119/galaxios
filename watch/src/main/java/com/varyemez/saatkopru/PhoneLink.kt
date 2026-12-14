package com.varyemez.saatkopru

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.ArrayDeque

/**
 * iPhone ile tek Bluetooth LE bağlantısı.
 *
 *  - Saat, iPhone'a GATT istemcisi olarak bağlanır: bildirimler (ANCS) ve müzik (AMS) buradan gelir.
 *  - Saat aynı anda bir GATT sunucusu açar: iPhone'daki SaatKöprü uygulaması sağlık verisini
 *    buradan okur, hava durumu ve yol tarifini buraya yazar.
 *
 * Tüm Bluetooth işleri tek bir iş parçacığında (ana döngü) ve sırayla yapılır.
 */
@SuppressLint("MissingPermission")
class PhoneLink(private val context: Context) {

    interface Listener {
        fun onNotification(n: PhoneNotification, alert: Boolean)
        fun onNotificationRemoved(uid: Int)
        fun onMessage(json: JSONObject)
        fun onCompanionSubscribed()
    }

    var listener: Listener? = null

    private val tag = "PhoneLink"
    private val handler = Handler(Looper.getMainLooper())
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter = manager.adapter
    private val prefs = context.getSharedPreferences("link", Context.MODE_PRIVATE)

    private var gatt: BluetoothGatt? = null
    private var server: BluetoothGattServer? = null
    private var advertising = false
    private var started = false
    private var discoverAttempts = 0

    private var savedAddress: String?
        get() = prefs.getString("phone", null)
        set(value) = prefs.edit().putString("phone", value).apply()

    // ---------------------------------------------------------------- başlat / durdur

    fun start() {
        if (started) return
        started = true
        context.registerReceiver(bondReceiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), Context.RECEIVER_EXPORTED)
        openServer()
        val address = savedAddress
        if (address != null && BluetoothAdapter.checkBluetoothAddress(address)) {
            connect(adapter.getRemoteDevice(address), autoConnect = true)
        } else {
            startAdvertising()
        }
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { context.unregisterReceiver(bondReceiver) }
        handler.removeCallbacksAndMessages(null)
        stopAdvertising()
        gatt?.close(); gatt = null
        server?.close(); server = null
        AppState.link.value = LinkState.KAPALI
        AppState.companionConnected.value = false
    }

    /** Daha önce eşlenmiş bir iPhone'u kullan (ör. Galaxios'la eşlenmiş olan). */
    fun useBonded(address: String) {
        savedAddress = address
        stopAdvertising()
        gatt?.close(); gatt = null
        connect(adapter.getRemoteDevice(address), autoConnect = false)
    }

    /** iPhone'u unut ve yeniden eşleşmeyi bekle. */
    fun forget() {
        val address = savedAddress
        savedAddress = null
        gatt?.close(); gatt = null
        if (address != null) {
            runCatching {
                val device = adapter.getRemoteDevice(address)
                device.javaClass.getMethod("removeBond").invoke(device)
            }
        }
        AppState.phoneName.value = null
        startAdvertising()
    }

    fun bondedDevices(): List<Pair<String, String>> =
        adapter.bondedDevices.orEmpty().map { (it.name ?: it.address) to it.address }

    // ---------------------------------------------------------------- reklam (ilk eşleşme)

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            Log.i(tag, "Reklam başladı")
        }

        override fun onStartFailure(errorCode: Int) {
            Log.e(tag, "Reklam başlamadı: $errorCode")
            advertising = false
        }
    }

    private fun startAdvertising() {
        if (advertising) return
        val advertiser = adapter.bluetoothLeAdvertiser ?: return
        runCatching { adapter.name = "SaatKopru" }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true)
            .setTimeout(0)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .build()
        // iPhone, ANCS isteyen aygıtı Ayarlar > Bluetooth'ta gösterir
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceSolicitationUuid(ParcelUuid(Uuids.ANCS))
            .build()
        val response = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .addServiceUuid(ParcelUuid(Uuids.BRIDGE))
            .build()
        advertiser.startAdvertising(settings, data, response, advertiseCallback)
        advertising = true
        AppState.link.value = LinkState.ESLESME_BEKLENIYOR
    }

    private fun stopAdvertising() {
        if (!advertising) return
        runCatching { adapter.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback) }
        advertising = false
    }

    // ---------------------------------------------------------------- istemci bağlantısı

    private fun connect(device: BluetoothDevice, autoConnect: Boolean) {
        AppState.link.value = LinkState.BAGLANIYOR
        discoverAttempts = 0
        ops.clear(); opRunning = false
        gatt = device.connectGatt(context, autoConnect, clientCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private fun scheduleReconnect() {
        handler.postDelayed({
            val address = savedAddress ?: return@postDelayed startAdvertising()
            if (started && gatt == null) connect(adapter.getRemoteDevice(address), autoConnect = true)
        }, 3000)
    }

    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
            val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)
            val g = gatt ?: return
            if (device.address != g.device.address) return
            if (state == BluetoothDevice.BOND_BONDED) {
                Log.i(tag, "Eşleşme tamam")
                savedAddress = device.address
                stopAdvertising()
                handler.postDelayed({ refreshAndDiscover() }, 1500)
            }
        }
    }

    private fun refreshAndDiscover() {
        val g = gatt ?: return
        runCatching { g.javaClass.getMethod("refresh").invoke(g) }
        handler.postDelayed({ gatt?.discoverServices() }, 500)
    }

    private val clientCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                if (g != gatt) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    Log.i(tag, "iPhone'a bağlandı")
                    AppState.phoneName.value = g.device.name
                    g.requestMtu(185)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    Log.i(tag, "iPhone bağlantısı koptu ($status)")
                    g.close()
                    gatt = null
                    ops.clear(); opRunning = false
                    ancsQueue.clear(); ancsPending = null
                    AppState.media.value = Media()
                    AppState.companionConnected.value = false
                    AppState.link.value = if (started) LinkState.BAGLANIYOR else LinkState.KAPALI
                    if (started) scheduleReconnect()
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            handler.post { if (g == gatt) g.discoverServices() }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post {
                if (g != gatt) return@post
                val ancs = g.getService(Uuids.ANCS)
                when {
                    ancs != null -> setUp(g)
                    g.device.bondState == BluetoothDevice.BOND_NONE -> {
                        // iPhone ANCS'yi ancak eşleştikten sonra gösterir
                        Log.i(tag, "Eşleşme isteniyor")
                        g.device.createBond()
                    }
                    g.device.bondState == BluetoothDevice.BOND_BONDED && discoverAttempts++ < 4 ->
                        handler.postDelayed({ refreshAndDiscover() }, 2000)
                }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            handler.post { opDone() }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            handler.post { opDone() }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            handler.post {
                when (c.uuid) {
                    Uuids.ANCS_NOTIFICATION_SOURCE -> onNotificationSource(value)
                    Uuids.ANCS_DATA_SOURCE -> onDataSource(value)
                    Uuids.AMS_ENTITY_UPDATE -> onEntityUpdate(value)
                }
            }
        }
    }

    private fun setUp(g: BluetoothGatt) {
        savedAddress = g.device.address
        stopAdvertising()
        val ancs = g.getService(Uuids.ANCS)
        ancs.getCharacteristic(Uuids.ANCS_DATA_SOURCE)?.let { enqueue(Op.Subscribe(it)) }
        ancs.getCharacteristic(Uuids.ANCS_NOTIFICATION_SOURCE)?.let { enqueue(Op.Subscribe(it)) }
        g.getService(Uuids.AMS)?.let { ams ->
            ams.getCharacteristic(Uuids.AMS_REMOTE_COMMAND)?.let { enqueue(Op.Subscribe(it)) }
            ams.getCharacteristic(Uuids.AMS_ENTITY_UPDATE)?.let {
                enqueue(Op.Subscribe(it))
                enqueue(Op.Write(it, byteArrayOf(2, 0, 2))) // şarkı: sanatçı, ad
                enqueue(Op.Write(it, byteArrayOf(0, 1))) // oynatıcı: çalıyor mu
            }
        }
        AppState.link.value = LinkState.BAGLI
    }

    // ---------------------------------------------------------------- sıralı işlemler

    private sealed class Op {
        class Subscribe(val c: BluetoothGattCharacteristic) : Op()
        class Write(val c: BluetoothGattCharacteristic, val value: ByteArray) : Op()
    }

    private val ops = ArrayDeque<Op>()
    private var opRunning = false
    private val opTimeout = Runnable { opDone() }

    private fun enqueue(op: Op) {
        ops.add(op)
        if (!opRunning) nextOp()
    }

    private fun nextOp() {
        val g = gatt
        val op = ops.poll()
        if (g == null || op == null) { opRunning = false; return }
        opRunning = true
        val ok = when (op) {
            is Op.Subscribe -> {
                g.setCharacteristicNotification(op.c, true)
                val d = op.c.getDescriptor(Uuids.CCCD)
                d != null && g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
            }
            is Op.Write -> g.writeCharacteristic(op.c, op.value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS
        }
        if (!ok) { handler.post { opDone() }; return }
        handler.postDelayed(opTimeout, 5000)
    }

    private fun opDone() {
        handler.removeCallbacks(opTimeout)
        opRunning = false
        nextOp()
    }

    // ---------------------------------------------------------------- ANCS (bildirimler)

    private class AncsRequest(val uid: Int, val flags: Int, val category: Int, val appOnly: String? = null)

    private val ancsQueue = ArrayDeque<AncsRequest>()
    private var ancsPending: AncsRequest? = null
    private val ancsBuffer = ByteArrayOutputStream()
    private val ancsTimeout = Runnable { ancsPending = null; ancsBuffer.reset(); nextAncs() }
    private val appNames = HashMap<String, String>()
    private val waitingForName = HashMap<String, MutableList<PhoneNotification>>()

    private fun onNotificationSource(v: ByteArray) {
        if (v.size < 8) return
        val event = v[0].toInt()
        val flags = v[1].toInt() and 0xFF
        val category = v[2].toInt() and 0xFF
        val uid = le32(v, 4)
        when (event) {
            0, 1 -> { ancsQueue.add(AncsRequest(uid, flags, category)); if (ancsPending == null) nextAncs() }
            2 -> {
                AppState.notifications.value = AppState.notifications.value.filter { it.uid != uid }
                listener?.onNotificationRemoved(uid)
            }
        }
    }

    private fun nextAncs() {
        val req = ancsQueue.poll() ?: return
        val c = gatt?.getService(Uuids.ANCS)?.getCharacteristic(Uuids.ANCS_CONTROL_POINT) ?: return
        ancsPending = req
        ancsBuffer.reset()
        val command = if (req.appOnly != null) {
            byteArrayOf(1) + req.appOnly.toByteArray() + byteArrayOf(0, 0)
        } else {
            byteArrayOf(0) + le32bytes(req.uid) +
                byteArrayOf(0) + // uygulama kimliği
                byteArrayOf(1, 64, 0) + // başlık
                byteArrayOf(3, 0, 1) + // mesaj (256 harf)
                byteArrayOf(6) + byteArrayOf(7) // olumlu / olumsuz eylem adı
        }
        enqueue(Op.Write(c, command))
        handler.postDelayed(ancsTimeout, 4000)
    }

    private fun onDataSource(v: ByteArray) {
        val req = ancsPending ?: return
        ancsBuffer.write(v)
        val b = ancsBuffer.toByteArray()
        val attrs = HashMap<Int, String>()
        var i: Int
        if (req.appOnly != null) {
            if (b.isEmpty() || b[0].toInt() != 1) return
            val zero = b.indexOf(0.toByte())
            if (zero < 0) return
            i = zero + 1
            if (!readAttrs(b, i, 1, attrs)) return
            appNames[req.appOnly] = attrs[0] ?: req.appOnly
            waitingForName.remove(req.appOnly)?.forEach { publish(it.copy(appName = appNames[req.appOnly]!!), true) }
        } else {
            if (b.size < 5 || b[0].toInt() != 0) return
            i = 5
            if (!readAttrs(b, i, 5, attrs)) return
            val appId = attrs[0] ?: ""
            val n = PhoneNotification(
                uid = req.uid,
                category = req.category,
                appId = appId,
                appName = appNames[appId] ?: appId,
                title = attrs[1].orEmpty(),
                message = attrs[3].orEmpty(),
                time = System.currentTimeMillis(),
                positive = attrs[6]?.takeIf { it.isNotBlank() && (req.flags and 0x08) != 0 },
                negative = attrs[7]?.takeIf { it.isNotBlank() && (req.flags and 0x10) != 0 },
            )
            val preExisting = (req.flags and 0x04) != 0
            val silent = (req.flags and 0x01) != 0
            if (appId.isNotEmpty() && appId !in appNames && !preExisting) {
                waitingForName.getOrPut(appId) { mutableListOf() }.add(n)
                if (ancsQueue.none { it.appOnly == appId }) ancsQueue.addFirst(AncsRequest(0, 0, 0, appOnly = appId))
            } else {
                publish(n, alert = !preExisting && !silent)
            }
        }
        handler.removeCallbacks(ancsTimeout)
        ancsPending = null
        ancsBuffer.reset()
        nextAncs()
    }

    private fun publish(n: PhoneNotification, alert: Boolean) {
        AppState.notifications.value =
            (listOf(n) + AppState.notifications.value.filter { it.uid != n.uid }).take(50)
        listener?.onNotification(n, alert)
    }

    /** Öznitelik listesini okur; veri henüz tam gelmediyse false döner. */
    private fun readAttrs(b: ByteArray, start: Int, count: Int, out: MutableMap<Int, String>): Boolean {
        var i = start
        repeat(count) {
            if (i + 3 > b.size) return false
            val id = b[i].toInt() and 0xFF
            val len = (b[i + 1].toInt() and 0xFF) or ((b[i + 2].toInt() and 0xFF) shl 8)
            if (i + 3 + len > b.size) return false
            out[id] = String(b, i + 3, len, Charsets.UTF_8)
            i += 3 + len
        }
        return true
    }

    /** Bildirimdeki düğme: 0 = olumlu (Cevapla), 1 = olumsuz (Reddet / Sil). */
    fun performAction(uid: Int, action: Int) {
        handler.post {
            val c = gatt?.getService(Uuids.ANCS)?.getCharacteristic(Uuids.ANCS_CONTROL_POINT) ?: return@post
            enqueue(Op.Write(c, byteArrayOf(2) + le32bytes(uid) + byteArrayOf(action.toByte())))
        }
    }

    // ---------------------------------------------------------------- AMS (müzik)

    private fun onEntityUpdate(v: ByteArray) {
        if (v.size < 3) return
        val entity = v[0].toInt()
        val attr = v[1].toInt()
        val value = String(v, 3, v.size - 3, Charsets.UTF_8)
        val m = AppState.media.value
        AppState.media.value = when {
            entity == 2 && attr == 0 -> m.copy(artist = value, available = true)
            entity == 2 && attr == 2 -> m.copy(title = value, available = true)
            entity == 0 && attr == 1 -> m.copy(playing = value.substringBefore(',') == "1", available = true)
            else -> m
        }
    }

    /** 0 çal, 1 duraklat, 2 çal/duraklat, 3 sonraki, 4 önceki, 5 ses+, 6 ses- */
    fun mediaCommand(command: Int) {
        handler.post {
            val c = gatt?.getService(Uuids.AMS)?.getCharacteristic(Uuids.AMS_REMOTE_COMMAND) ?: return@post
            enqueue(Op.Write(c, byteArrayOf(command.toByte())))
        }
    }

    // ---------------------------------------------------------------- iPhone uygulamasıyla konuşma (sunucu)

    private var companion: BluetoothDevice? = null
    private var serverMtu = 23
    private val incoming = ByteArrayOutputStream()
    private val outgoing = ArrayDeque<ByteArray>()
    private var sending = false
    private lateinit var toPhone: BluetoothGattCharacteristic

    private fun openServer() {
        server?.close()
        val s = manager.openGattServer(context, serverCallback) ?: return
        val service = BluetoothGattService(Uuids.BRIDGE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        toPhone = BluetoothGattCharacteristic(
            Uuids.TO_PHONE,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        )
        toPhone.addDescriptor(
            BluetoothGattDescriptor(
                Uuids.CCCD,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
            )
        )
        val toWatch = BluetoothGattCharacteristic(
            Uuids.TO_WATCH,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        service.addCharacteristic(toPhone)
        service.addCharacteristic(toWatch)
        s.addService(service)
        server = s
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            handler.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    // İlk eşleşmede iPhone bize bağlanır; biz de aynı bağlantı üzerinden istemci oluruz
                    if (gatt == null && device.type != BluetoothDevice.DEVICE_TYPE_CLASSIC) {
                        stopAdvertising()
                        connect(device, autoConnect = false)
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED && device == companion) {
                    companion = null
                    outgoing.clear(); sending = false
                    AppState.companionConnected.value = false
                }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            handler.post { serverMtu = mtu }
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, c: BluetoothGattCharacteristic) {
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, byteArrayOf())
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, d: BluetoothGattDescriptor) {
            val on = device == companion
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, byteArrayOf(if (on) 1 else 0, 0))
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, d: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray,
        ) {
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            handler.post {
                if (d.characteristic.uuid != Uuids.TO_PHONE) return@post
                if (value.isNotEmpty() && (value[0].toInt() and 1) != 0) {
                    companion = device
                    AppState.companionConnected.value = true
                    listener?.onCompanionSubscribed()
                } else if (device == companion) {
                    companion = null
                    AppState.companionConnected.value = false
                }
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, c: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray,
        ) {
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            handler.post {
                if (c.uuid != Uuids.TO_WATCH || value.isEmpty()) return@post
                // İlk bayt: 1 = son parça. Kalanı JSON metninin bir parçası.
                incoming.write(value, 1, value.size - 1)
                if (value[0].toInt() == 1) {
                    val text = incoming.toString(Charsets.UTF_8.name())
                    incoming.reset()
                    runCatching { JSONObject(text) }
                        .onSuccess { listener?.onMessage(it) }
                        .onFailure { Log.w(tag, "Bozuk mesaj: $text") }
                }
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            handler.post { sending = false; sendNext() }
        }
    }

    /** iPhone uygulamasına JSON gönderir (bağlı değilse atılır). */
    fun send(json: JSONObject) {
        handler.post {
            if (companion == null) return@post
            val bytes = json.toString().toByteArray(Charsets.UTF_8)
            val size = (serverMtu - 3 - 1).coerceAtLeast(19)
            var i = 0
            while (i < bytes.size) {
                val end = minOf(bytes.size, i + size)
                val last: Byte = if (end == bytes.size) 1 else 0
                outgoing.add(byteArrayOf(last) + bytes.copyOfRange(i, end))
                i = end
            }
            sendNext()
        }
    }

    val companionReady: Boolean get() = companion != null

    private fun sendNext() {
        if (sending) return
        val device = companion ?: return
        val packet = outgoing.poll() ?: return
        sending = true
        val result = server?.notifyCharacteristicChanged(device, toPhone, false, packet)
        if (result != BluetoothGatt.GATT_SUCCESS) {
            sending = false
            handler.postDelayed({ sendNext() }, 50)
            outgoing.addFirst(packet)
        }
    }

    // ---------------------------------------------------------------- yardımcılar

    private fun le32(b: ByteArray, i: Int): Int =
        (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) or
            ((b[i + 2].toInt() and 0xFF) shl 16) or ((b[i + 3].toInt() and 0xFF) shl 24)

    private fun le32bytes(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
}
