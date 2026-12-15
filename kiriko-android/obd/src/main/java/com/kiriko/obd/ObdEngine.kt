package com.kiriko.obd

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileWriter
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class Conn { IDLE, CONNECTING, CONNECTED }

/** Araç tipi: bağlantı sırasında hangi protokol ailesinin deneneceğini belirler. */
enum class Profile(val title: String, val chip: String) {
    CAR("Otomobil", "Otomobil"), MOTO("Motosiklet", "Motosiklet"), HEAVY("Kamyon / İş mak.", "Ağır vasıta")
}

data class Monitor(val name: String, val complete: Boolean)

data class ObdState(
    val conn: Conn = Conn.IDLE,
    val message: String = "",
    val adapter: String = "",
    val elm: String = "",
    val protocol: String = "",
    val profile: Profile = Profile.CAR,
    /** J1939 oturumu (kamyon / iş makinesi). */
    val heavy: Boolean = false,
    val can: Boolean = false,
    val ext: Boolean = false,
    /** K-line (ISO 14230 KWP2000) hattı: modül taraması KWP ile yapılır. */
    val kline: Boolean = false,
    /** Bağlantıyla ilgili kalıcı not (ör. "OBD-II yanıtı yok, yalnızca modül modu"). */
    val note: String? = null,
    val values: Map<Int, Double> = emptyMap(),
    val supported: List<Int> = emptyList(),
    val silent: Set<Int> = emptySet(),
    val voltage: Double? = null,
    val vin: String? = null,
    val diesel: Boolean = false,
    val mil: Boolean? = null,
    val dtcCount: Int? = null,
    val monitors: List<Monitor> = emptyList(),
    val stored: List<String>? = null,
    val pending: List<String>? = null,
    val permanent: List<String>? = null,
    val scanning: Boolean = false,
    val scanAt: Long? = null,
    val clearResult: String? = null,
    val hz: Double = 0.0,
    /** Anlık tüketim L/sa (PID 5E ya da MAF'tan hesap). */
    val fuelRate: Double? = null,
    val tripKm: Double = 0.0,
    val tripLiters: Double = 0.0,
    val tripSeconds: Double = 0.0,
    val maxSpeed: Double = 0.0,
    val maxRpm: Double = 0.0,
    val logging: Boolean = false,
    val logFile: File? = null,
    val logRows: Int = 0,
    // ---- uzman (UDS) ----
    val modules: List<Module> = emptyList(),
    val moduleScan: Float? = null,
    val selected: String? = null,
    val proBusy: String? = null,
    val proLog: List<String> = emptyList(),
    val proWarnings: Set<String> = emptySet(),
    /** Test keşfi ilerlemesi 0..1 (null: çalışmıyor). */
    val discover: Float? = null,
    // ---- J1939 ----
    val jValues: Map<String, Double> = emptyMap(),
    val jActive: List<J1939Dtc>? = null,
    val jPrevious: List<J1939Dtc>? = null,
    val jLamps: J1939Lamps? = null,
    val jSources: Set<Int> = emptySet(),
    // ---- tanı ve servis ----
    /** Adaptör STN çipli (OBDLink): hızlı istek kipi açık. */
    val stn: Boolean = false,
    /** Çoklu PID isteği (tek istekte birden çok değer) çalışıyor. */
    val multiPid: Boolean = false,
    val freeze: FreezeFrame? = null,
    val tests06: List<MonitorTest>? = null,
    val tests06Note: String? = null,
    val info: VehicleInfo = VehicleInfo(),
    val battery: BatteryTest = BatteryTest(),
    /** null: performans ölçümü kapalı. */
    val perf: PerfState? = null,
    val alerts: List<String> = emptyList(),
    /** Güvenlik erişimi açılmış modüller (oturum sürdükçe). */
    val unlocked: Set<String> = emptySet(),
    /** Elle anahtar için bekleyen tohum: modül anahtarı → tohum baytları. */
    val seed: Pair<String, List<Int>>? = null,
    val secResult: String? = null,
    val dm30: List<ScaledTest>? = null,
    val dm30Note: String? = null,
    val serviceResult: String? = null,
    /** Canlı okuma döngüsünde çalışan tek seferlik iş (dondurulmuş kare, akü testi…). */
    val jobBusy: String? = null,
) {
    val connected get() = conn == Conn.CONNECTED
    fun v(pid: Int) = values[pid]
    /** L/100 km; düşük hızda anlamsız olduğundan null. */
    val per100: Double? get() {
        val rate = fuelRate ?: return null
        val speed = values[Pids.SPEED] ?: return null
        return if (speed < 10) null else rate / speed * 100
    }
    val selectedModule get() = modules.firstOrNull { it.key == selected }
}

object ObdEngine {
    private val _state = MutableStateFlow(ObdState())
    val state: StateFlow<ObdState> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private var job: Job? = null
    @Volatile private var transport: Transport? = null
    @Volatile private var wantScan = false
    @Volatile private var wantClear = false
    private lateinit var appContext: Context
    private var log: FileWriter? = null
    private var lastLogAt = 0L

    /** Uzman ekranı açıkken canlı okuma durur, adaptör UDS ayarlarında kalır. */
    @Volatile var proActive = false
    @Volatile private var cancelScan = false
    private val tasks = ConcurrentLinkedQueue<(ProSession) -> Unit>()

    fun init(context: Context) {
        appContext = context.applicationContext
        alertConfig = loadAlerts()
        WatchBridge.start(appContext)
    }

    // ---- tek seferlik işler (canlı okuma döngüsünde, uzman kipi dışında) ----
    private val jobs = ConcurrentLinkedQueue<(Transport) -> Unit>()

    private fun job(busy: String, block: (Transport) -> Unit): Boolean {
        val s = _state.value
        if (!s.connected || s.jobBusy != null) return false
        set { it.copy(jobBusy = busy) }
        jobs.add(block)
        return true
    }

    private fun runJobs(t: Transport) {
        while (true) {
            val j = jobs.poll() ?: break
            try { j(t) } catch (e: IOException) { throw e } catch (e: Exception) {
                set { it.copy(serviceResult = "Hata: ${e.message}") }
            } finally { set { it.copy(jobBusy = null) } }
        }
    }

    // ---- grafik geçmişi ----
    data class Sample(val t: Long, val v: Map<Int, Double>)
    const val KEY_VOLT = -1
    const val KEY_FUEL = -2
    private val history = ArrayDeque<Sample>()
    private var lastSample = 0L
    fun history(): List<Sample> = synchronized(history) { history.toList() }

    private fun addSample(s: ObdState) {
        val now = System.currentTimeMillis()
        if (now - lastSample < 200) return
        lastSample = now
        val v = HashMap(s.values)
        s.voltage?.let { v[KEY_VOLT] = it }
        s.fuelRate?.let { v[KEY_FUEL] = it }
        synchronized(history) {
            history.addLast(Sample(now, v))
            while (history.size > 1500) history.removeFirst()
        }
    }

    // ---- uyarılar ----
    @Volatile var alertConfig = AlertConfig()
    @Volatile private var dtcBase: Int? = null

    private fun loadAlerts(): AlertConfig {
        val p = appContext.getSharedPreferences("obd", Context.MODE_PRIVATE)
        return AlertConfig(p.getBoolean("al_on", true), p.getFloat("al_cool", 108f).toDouble(), p.getFloat("al_volt", 11.8f).toDouble(),
            p.getFloat("al_rpm", 0f).toDouble(), p.getBoolean("al_dtc", true), p.getBoolean("al_sound", true))
    }

    fun saveAlerts(c: AlertConfig) {
        alertConfig = c
        appContext.getSharedPreferences("obd", Context.MODE_PRIVATE).edit().putBoolean("al_on", c.enabled).putFloat("al_cool", c.coolantMax.toFloat())
            .putFloat("al_volt", c.voltMin.toFloat()).putFloat("al_rpm", c.rpmMax.toFloat()).putBoolean("al_dtc", c.newDtc).putBoolean("al_sound", c.sound).apply()
        checkAlerts()
    }

    private fun dtcNow(s: ObdState) = if (s.heavy) s.jActive?.size else (s.stored.orEmpty() + s.pending.orEmpty()).distinct().size

    /** Kod sayısı düşerse (silindi) taban da düşer; artarsa "yeni arıza" uyarısı. */
    private fun checkAlerts() {
        val s = _state.value
        val now = dtcNow(s)
        if (now != null) dtcBase = dtcBase?.let { minOf(it, now) } ?: now
        val a = Alerts.evaluate(s, alertConfig, dtcBase)
        if (a != s.alerts) set { it.copy(alerts = a) }
    }

    /** Uyarıları gördüm: mevcut arıza sayısı yeni taban olur. */
    fun ackAlerts() { dtcBase = dtcNow(_state.value); checkAlerts() }

    private fun set(block: (ObdState) -> ObdState) = _state.update(block)

    fun connectWifi(host: String, port: Int, profile: Profile, protocol: Int) = start(WifiTransport(appContext, host, port), profile, protocol)
    fun connectDemo(profile: Profile) = start(DemoTransport(profile), profile, 0)
    fun connect(t: Transport, profile: Profile, protocol: Int) = start(t, profile, protocol)

    fun disconnect(message: String = "") {
        job?.cancel(); job = null
        transport?.close(); transport = null
        tasks.clear(); jobs.clear()
        perfRun = null
        dtcBase = null
        synchronized(history) { history.clear() }
        stopLog()
        set { it.copy(conn = Conn.IDLE, message = message, scanning = false, proBusy = null, moduleScan = null, jobBusy = null, perf = null, alerts = emptyList()) }
    }

    fun requestScan() { if (_state.value.connected) { wantScan = true; set { it.copy(scanning = true, clearResult = null) } } }
    fun requestClear() { if (_state.value.connected) { wantClear = true; set { it.copy(scanning = true, clearResult = null) } } }
    fun resetTrip() = set { it.copy(tripKm = 0.0, tripLiters = 0.0, tripSeconds = 0.0, maxSpeed = 0.0, maxRpm = 0.0) }

    private fun start(t: Transport, profile: Profile, protocol: Int) {
        disconnect()
        transport = t
        set { ObdState(conn = Conn.CONNECTING, message = "${t.label} bağlanıyor…", adapter = t.label, profile = profile) }
        job = scope.launch {
            try {
                t.open()
                val elm = initElm(t)
                if (profile == Profile.HEAVY) heavySession(t, elm, protocol) else session(t, elm, protocol)
            } catch (e: Exception) {
                if (isActive && transport === t) {
                    t.close(); transport = null; stopLog()
                    set { it.copy(conn = Conn.IDLE, scanning = false, proBusy = null, message = e.message ?: "OBD bağlantısı kesildi.") }
                }
            }
        }
    }

    /** Komut gönderir; yanıt gelmezse (ör. RFCOMM) kanalı kapatarak döngüyü sonlandırır. */
    private fun cmd(t: Transport, c: String, timeout: Int = 4000): String {
        val guard = watchdog.schedule({ t.close() }, timeout + 2000L, TimeUnit.MILLISECONDS)
        try { return t.command(c, timeout) } finally { guard.cancel(false) }
    }

    private fun mode01(t: Transport, pid: Int, width: Int, timeout: Int = 4000): IntArray? =
        Elm.mode01(cmd(t, String.format(Locale.ROOT, "01%02X", pid), timeout), pid, width)

    private fun initElm(t: Transport): String {
        set { it.copy(message = "ELM327 başlatılıyor…") }
        var id = cmd(t, "ATZ", 5000)
        Thread.sleep(300)
        if (!id.uppercase(Locale.ROOT).contains("ELM")) id = cmd(t, "ATI", 3000)
        if (!id.uppercase(Locale.ROOT).contains("ELM") && !cmd(t, "AT", 3000).contains("OK"))
            throw IOException("Cihaz ELM327 komutlarına yanıt vermiyor.")
        val elm = id.split(Regex("[\r\n]+")).map { it.trim() }.lastOrNull { it.uppercase(Locale.ROOT).contains("ELM") } ?: "ELM327"
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0")) cmd(t, c, 3000)
        // OBDLink (STN11xx/STN21xx): "STI" kimliği verir; klonlar "?" der
        val sti = try { cmd(t, "STI", 2000) } catch (e: IOException) { if (transport !== t) throw e; "" }
        val stn = sti.uppercase(Locale.ROOT).contains("STN")
        val label = if (stn) sti.split(Regex("[\r\n>]+")).map { it.trim() }.firstOrNull { it.uppercase(Locale.ROOT).contains("STN") } ?: elm else elm
        set { it.copy(elm = if (stn) "$label · $elm" else elm, stn = stn) }
        return elm
    }

    // =====================================================================  OBD-II (otomobil / motosiklet)

    private fun CoroutineScope.session(t: Transport, elm: String, protocol: Int) {
        cmd(t, if (protocol in 1..9) "ATSP$protocol" else "ATSP0", 3000)
        set { it.copy(message = "Araç protokolü aranıyor (kontak açık olmalı)…") }
        var mask0 = mode01(t, 0x00, 4, 15000)
        if (mask0 == null) { Thread.sleep(1000); mask0 = mode01(t, 0x00, 4, 15000) }
        // Protokol elle seçildiyse OBD-II vermeyen beyinlerle de (ör. K-line motosiklet, marka adresli ECU) devam et:
        // canlı veri olmaz ama Modüller sekmesinden tarama, arıza ve test yapılabilir.
        val obd = mask0 != null
        if (!obd && protocol !in 4..9) throw IOException(
            "Motor beyninden yanıt gelmedi. Kontağı açıp tekrar dene." +
                (if (_state.value.profile == Profile.MOTO) " Motosikletlerde çoğu zaman markaya özel soket ve dönüştürücü kablo gerekir; " +
                    "OBD-II vermeyen motorlar için protokolü elle seç (ör. ISO 14230 hızlı init), bağlantı modül modunda açılır." else "") +
                " Olmazsa Bağlan ekranından protokolü elle seç.")
        cmd(t, "ATAT2", 2000) // uyarlamalı zamanlama: yanıt beklemesini kısaltır (klonlar "?" der)
        val proto = if (obd) Elm.protocolNumber(cmd(t, "ATDPN", 2000)) else protocol
        val can = Elm.isCan(proto)
        val ext = proto == 7 || proto == 9
        val kline = proto == 4 || proto == 5
        if (!obd) {
            set { it.copy(protocol = Elm.PROTOCOLS[proto] ?: "Protokol $proto", can = can, ext = ext, kline = kline,
                note = "Motor beyni OBD-II yanıtı vermedi; modül modunda bağlandı. Canlı veri yok — Modüller sekmesinden tarayıp " +
                    "arıza okuyabilir ve test edebilirsin.", conn = Conn.CONNECTED, message = "") }
        }

        val masks = arrayOfNulls<IntArray>(4)
        masks[0] = mask0
        for (page in 1..3) {
            if (!obd) break
            if (!Elm.supports(masks[page - 1], 32)) break
            masks[page] = mode01(t, page * 0x20, 4)
        }
        fun supports(pid: Int): Boolean {
            if (!obd) return false
            if (pid == 0) return true
            val page = (pid - 1) / 32
            return page < 4 && Elm.supports(masks[page], pid - page * 32)
        }
        val supported = (1..0x80).filter { it % 0x20 != 0 && supports(it) }
        if (obd) {
            set { it.copy(message = "Araç bilgileri okunuyor…", protocol = Elm.PROTOCOLS[proto] ?: "Protokol ${proto ?: "?"}",
                supported = supported, can = can, ext = ext, kline = kline) }
            val vin = try { Elm.vin(cmd(t, "0902", 6000)) } catch (e: IOException) { if (!isActive) throw e; null }
            set { it.copy(vin = vin) }
            readInfo09(t, can)
            readStatus(t, supports(0x01))
            scanCodes(t, can)
            dtcBase = dtcNow(_state.value)
        }

        set { it.copy(conn = Conn.CONNECTED, message = "") }

        val known = supported.filter { Pids.BY_ID.containsKey(it) }
        val fast = Pids.FAST.filter { it in known }
        val slow = known.filter { it !in fast }
        // CAN'da tek istekte birden çok PID: döngü yaklaşık iki kat hızlanır (desteklemeyen adaptörde kendiliğinden kapanır)
        var multi = can
        var multiFails = 0
        val fastGroups = if (can) PidGroups.of(fast) else fast.map { listOf(it) }
        val slowGroups = if (can) PidGroups.of(slow) else slow.map { listOf(it) }
        val suffix = if (_state.value.stn && can) "1" else ""
        set { it.copy(multiPid = can) }
        val misses = HashMap<Int, Int>()
        val values = HashMap<Int, Double>()
        var slowIndex = 0
        var lastVolt = 0L; var lastStatus = System.currentTimeMillis(); var lastTick = System.currentTimeMillis()
        var cycles = 0; var hzAt = System.currentTimeMillis()
        var pro: ProSession? = null
        var lastTp = 0L

        fun store(pid: Int, raw: IntArray?) {
            val p = Pids.BY_ID[pid] ?: return
            if (raw == null) {
                misses[pid] = (misses[pid] ?: 0) + 1
                if (misses[pid]!! >= 4) values.remove(pid)
            } else { misses[pid] = 0; values[pid] = p.calc(raw) }
        }

        fun read(pid: Int) {
            val p = Pids.BY_ID[pid] ?: return
            if ((misses[pid] ?: 0) >= 4) return
            store(pid, mode01(t, pid, p.width))
        }

        fun readGroup(g: List<Int>) {
            val live = g.filter { (misses[it] ?: 0) < 4 }
            if (!multi || live.size <= 1) { live.forEach { read(it) }; return }
            val reply = cmd(t, "01" + live.joinToString("") { String.format(Locale.ROOT, "%02X", it) } + suffix)
            val got = Elm.multi01(reply, live.associateWith { Pids.BY_ID[it]!!.width })
            if (got.isEmpty()) {
                if (++multiFails >= 3) { multi = false; set { it.copy(multiPid = false) } }
                live.forEach { read(it) }; return
            }
            multiFails = 0
            live.forEach { store(it, got[it]) }
        }

        while (isActive) {
            // ---- uzman işlemleri: canlı okuma durur, başlıklar açık ----
            if (proActive || tasks.isNotEmpty() || pro != null) {
                val bus = if (kline) Bus.KLINE else if (ext) Bus.CAN29 else Bus.CAN11
                val p = pro ?: ProSession(bus) { c, ms -> cmd(t, c, ms) }.also { it.enter(); pro = it }
                while (true) {
                    val task = tasks.poll() ?: break
                    try { task(p) } catch (e: IOException) { throw e } catch (e: Exception) {
                        log("! Hata: ${e.message}")
                    } finally { set { it.copy(proBusy = null, proWarnings = p.warnings) } }
                }
                val m = _state.value.selectedModule
                if (proActive && m != null && keepAlive && System.currentTimeMillis() - lastTp > 2000) {
                    lastTp = System.currentTimeMillis()
                    p.testerPresent()
                }
                if (!proActive && tasks.isEmpty()) { p.exit(); pro = null; lastTick = System.currentTimeMillis(); set { it.copy(unlocked = emptySet(), seed = null) } }
                else { Thread.sleep(40); continue }
            }
            runJobs(t)
            if (!obd) {
                wantScan = false; wantClear = false
                val now = System.currentTimeMillis()
                if (now - lastVolt > 4000) { lastVolt = now; Elm.voltage(cmd(t, "ATRV", 2000))?.let { v -> set { it.copy(voltage = v) } } }
                Thread.sleep(100); continue
            }

            if (wantClear) {
                wantClear = false
                val ok = Elm.cleared(cmd(t, "04", 8000))
                set { it.copy(clearResult = if (ok) "Arıza kodları silindi." else "Silme başarısız. Motor kapalı, kontak açık olmalı.") }
                Thread.sleep(500)
                readStatus(t, supports(0x01)); scanCodes(t, can)
            }
            if (wantScan) { wantScan = false; readStatus(t, supports(0x01)); scanCodes(t, can) }

            val perf = perfRun
            if (perf != null && Pids.SPEED in known) {
                // Performans ölçümü: yalnızca hız okunur, örnek aralığı en kısa olsun
                read(Pids.SPEED)
                values[Pids.SPEED]?.let { v -> perf.feed(System.currentTimeMillis(), v); set { it.copy(perf = perf.state) } }
                if (slowIndex++ % 4 == 0) read(Pids.RPM)
            } else {
                fastGroups.forEach { readGroup(it) }
                if (slowGroups.isNotEmpty()) readGroup(slowGroups[slowIndex++ % slowGroups.size])
            }

            val now = System.currentTimeMillis()
            if (now - lastVolt > 4000) {
                lastVolt = now
                Elm.voltage(cmd(t, "ATRV", 2000))?.let { v -> set { it.copy(voltage = v) } }
            }
            if (now - lastStatus > 30_000) { lastStatus = now; readStatus(t, supports(0x01)) }

            cycles++
            val hz = if (now - hzAt > 2000) { val h = cycles * 1000.0 / (now - hzAt); cycles = 0; hzAt = now; h } else null
            val dt = ((now - lastTick) / 1000.0).coerceAtMost(5.0); lastTick = now
            val snapshot = HashMap(values)
            val silent = misses.filterValues { it >= 4 }.keys
            update(snapshot, silent, hz, dt, fuelRate(snapshot, _state.value.diesel))
            Thread.sleep(10)
        }
    }

    private fun update(snapshot: Map<Int, Double>, silent: Set<Int>, hz: Double?, dt: Double, rate: Double?, extra: (ObdState) -> ObdState = { it }) {
        set { s ->
            val speed = snapshot[Pids.SPEED] ?: 0.0
            extra(s.copy(
                values = snapshot, silent = silent, hz = hz ?: s.hz, fuelRate = rate,
                tripKm = s.tripKm + speed * dt / 3600,
                tripLiters = s.tripLiters + (rate ?: 0.0) * dt / 3600,
                tripSeconds = s.tripSeconds + if ((snapshot[Pids.RPM] ?: 0.0) > 0) dt else 0.0,
                maxSpeed = maxOf(s.maxSpeed, speed),
                maxRpm = maxOf(s.maxRpm, snapshot[Pids.RPM] ?: 0.0),
            ))
        }
        writeLog(_state.value)
        addSample(_state.value)
        checkAlerts()
    }

    /** L/sa: varsa PID 5E, yoksa MAF ve stokiyometrik oran ile. */
    private fun fuelRate(v: Map<Int, Double>, diesel: Boolean): Double? {
        v[Pids.FUEL_RATE]?.let { return it }
        val maf = v[Pids.MAF] ?: return null
        // benzin: 14.7 hava/yakıt, 745 g/L; dizel: 14.5, 832 g/L (dizelde yaklaşık, fakir çalışır)
        return if (diesel) maf * 3600 / (14.5 * 832) else maf * 3600 / (14.7 * 745)
    }

    private fun readStatus(t: Transport, has01: Boolean) {
        if (!has01) return
        val s = mode01(t, 0x01, 4) ?: return
        val diesel = s[1] and 0x08 != 0
        val list = mutableListOf<Monitor>()
        val common = listOf("Tekleme" to 0, "Yakıt sistemi" to 1, "Bileşenler" to 2)
        for ((name, bit) in common) if (s[1] and (1 shl bit) != 0) list += Monitor(name, s[1] and (1 shl (bit + 4)) == 0)
        val extra = if (diesel) listOf("NMHC katalizör" to 0, "NOx/SCR" to 1, "Turbo basıncı" to 3, "Egzoz sensörü" to 5, "Partikül filtresi" to 6, "EGR/VVT" to 7)
        else listOf("Katalizör" to 0, "Isıtmalı katalizör" to 1, "EVAP" to 2, "İkincil hava" to 3, "O₂ sensörü" to 5, "O₂ ısıtıcı" to 6, "EGR/VVT" to 7)
        for ((name, bit) in extra) if (s[2] and (1 shl bit) != 0) list += Monitor(name, s[3] and (1 shl bit) == 0)
        set { it.copy(mil = s[0] and 0x80 != 0, dtcCount = s[0] and 0x7F, diesel = diesel, monitors = list) }
    }

    private fun scanCodes(t: Transport, can: Boolean) {
        set { it.copy(scanning = true) }
        val stored = Elm.troubleCodes(cmd(t, "03", 8000), can, 3)
        val pending = Elm.troubleCodes(cmd(t, "07", 8000), can, 7)
        val permanent = Elm.troubleCodes(cmd(t, "0A", 8000), can, 0x0A)
        set { it.copy(stored = stored, pending = pending, permanent = permanent, scanning = false, scanAt = System.currentTimeMillis()) }
    }

    // =====================================================================  Uzman (UDS) işlemleri

    /** Seçili modüle 2 sn'de bir TesterPresent: genişletilmiş oturum kapanmasın. */
    @Volatile var keepAlive = false

    private fun log(line: String) = set { it.copy(proLog = (it.proLog + line).takeLast(300)) }
    fun clearLog() = set { it.copy(proLog = emptyList()) }

    private fun task(busy: String, block: (ProSession) -> Unit): Boolean {
        val s = _state.value
        if (!s.connected) return false
        if (s.proBusy != null) return false
        set { it.copy(proBusy = busy) }
        tasks.add(block)
        return true
    }

    fun select(m: Module?) = set { it.copy(selected = m?.key) }

    private fun replaceModule(m: Module) = set { s -> s.copy(modules = s.modules.map { if (it.key == m.key) m else it }) }

    fun scanModules() {
        if (!_state.value.can && !_state.value.kline) { log("! Modül taraması CAN ya da K-line (ISO 14230) hattı ister; bu araçta yalnızca OBD verisi okunabilir."); return }
        cancelScan = false
        task("Modüller taranıyor…") { p ->
            set { it.copy(moduleScan = 0f, modules = emptyList(), selected = null) }
            val s0 = _state.value
            log(when { s0.kline -> "> Modül taraması K-line (TesterPresent 3E 01)"; s0.heavy -> "> Modül taraması 29 bit UDS (TesterPresent 3E 00, servis adresi F1/F9)"; else -> "> Modül taraması (TesterPresent 3E 00)" })
            val found = p.scan({ f, list -> set { it.copy(moduleScan = f, modules = list) } }, { cancelScan })
            log("< ${found.size} modül bulundu")
            set { it.copy(moduleScan = null) }
            // Her modülün adını ve arızalarını hemen oku
            for (m in found) {
                if (cancelScan) break
                val ident = p.identify(m)
                val name = ident["Sistem adı"] ?: m.name
                val (dtcs, why) = p.readDtcs(m)
                replaceModule(m.copy(name = name, ident = ident, dtcs = dtcs, note = if (dtcs == null) why else null))
            }
        }
    }

    fun cancelModuleScan() { cancelScan = true }

    fun refreshModule(m: Module) = task("${m.name} okunuyor…") { p ->
        val ident = p.identify(m)
        val (dtcs, why) = p.readDtcs(m)
        replaceModule(m.copy(name = ident["Sistem adı"] ?: m.name, ident = ident, dtcs = dtcs, note = if (dtcs == null) why else null))
        log("< ${m.name}: ${dtcs?.size ?: "?"} arıza kodu ($why)")
    }

    fun clearModule(m: Module) = task("${m.name} arızaları siliniyor…") { p ->
        log("> ${m.txText()} 14 FF FF FF")
        val r = p.clearDtcs(m)
        log("< $r")
        val (dtcs, why) = p.readDtcs(m)
        replaceModule(m.copy(dtcs = dtcs, note = if (dtcs == null) why else null))
    }

    /** Bir test dizisini sırayla gönderir; olumsuz yanıtta durur. */
    fun runSteps(m: Module, title: String, steps: List<String>) = task("$title çalışıyor…") { p ->
        p.select(m)
        log("== $title → ${m.name} (${m.txText()})")
        val keep = m.key in _state.value.unlocked
        for (step in steps) {
            val hex = step.replace(" ", "")
            if (Uds.parseHex(hex) == null) { log("! Geçersiz komut: $step"); break }
            if (keep && hex.length == 4 && hex.startsWith("10")) { log("~ $hex atlandı: güvenlik kilidi açık, oturum korunuyor"); continue }
            log("> " + Uds.hex(Uds.parseHex(hex)!!))
            val replies = p.request(hex, 10000).filter { it.from == m.rx }
            if (replies.isEmpty()) { log("< Yanıt yok"); break }
            replies.forEach { log("< ${it.hex()}  — ${Uds.explain(it)}") }
            if (replies.last().negative && replies.last().nrc != 0x78) break
        }
    }

    /** Konsol: "AT…" doğrudan adaptöre, hex ise seçili modüle (yoksa ham) gider. */
    fun console(line: String) = task("Komut gönderiliyor…") { p ->
        val m = _state.value.selectedModule
        log("> $line")
        if (line.uppercase(Locale.ROOT).startsWith("AT") || m == null) {
            p.raw(line).split(Regex("[\r\n]+")).filter { it.isNotBlank() }.forEach { log("< $it") }
        } else {
            if (Uds.parseHex(line) == null) { log("! Hex bekleniyor (ör. 22 F1 90)"); return@task }
            p.select(m)
            val r = p.request(line)
            if (r.isEmpty()) log("< Yanıt yok")
            r.forEach { log("< [${m.copy(rx = it.from).rxText()}] ${it.hex()}  — ${Uds.explain(it)}") }
        }
    }

    @Volatile private var cancelDiscover = false

    /** Seçili modülde desteklenen aktüatör / rutin / veri kimliklerini bulur (hiçbirini çalıştırmaz). */
    fun discover(m: Module, kinds: Set<FoundKind>, range: IntRange) {
        cancelDiscover = false
        task("${m.name}: test keşfi…") { p ->
            set { it.copy(discover = 0f) }
            log(if (m.kline) "> Test keşfi ${m.name} 00–FF (${kinds.joinToString(" ") { it.code(true) }})"
                else String.format(Locale.ROOT, "> Test keşfi %s %04X–%04X (%s)", m.name, range.first, range.last, kinds.joinToString(" ") { it.code }))
            val (items, note, session) = p.discover(m, kinds, range, { f, list ->
                set { s -> s.copy(discover = f, modules = s.modules.map { if (it.key == m.key) it.copy(found = list) else it }) }
            }, { cancelDiscover })
            set { s -> s.copy(discover = null, modules = s.modules.map {
                if (it.key == m.key) it.copy(found = items, foundNote = note.ifEmpty { null }, session = session) else it }) }
            log("< ${items.size} kimlik bulundu" + if (note.isNotEmpty()) " — " + note.replace("\n", " · ") else "")
        }
    }

    fun cancelDiscover() { cancelDiscover = true }

    /** Elle adres girerek modül ekle (tarama bulamadıysa). */
    fun addModule(tx: Long, rx: Long) = set { s ->
        val m = if (s.kline) Module(tx, tx, false, Uds.guessName(tx, false, kline = true), kline = true)
            else Module(tx, rx, s.ext, Uds.guessName(tx, s.ext, heavy = s.heavy))
        s.copy(modules = s.modules.filter { it.key != m.key } + m, selected = m.key)
    }

    // =====================================================================  J1939 (kamyon, otobüs, iş makinesi, traktör)

    @Volatile private var jClear = false
    @Volatile private var jScan = false
    fun j1939Clear() { jClear = true; set { it.copy(scanning = true, clearResult = null) } }
    fun j1939Scan() { jScan = true; set { it.copy(scanning = true) } }

    private fun jRequest(t: Transport, pgn: Int, timeout: Int = 3000) = J1939.decode(cmd(t, J1939.requestCmd(pgn), timeout))

    private fun CoroutineScope.heavySession(t: Transport, elm: String, protocol: Int) {
        set { it.copy(message = "J1939 hattı aranıyor (250 kbps)…", heavy = true, can = true, ext = true) }
        for (c in listOf("ATH1", "ATS1", "ATCAF1")) cmd(t, c, 2000)
        // J1939: A = 250 kbps (standart), elle seçildiyse B kanalı (500 kbps) için kullanıcı protokolü
        val sp = cmd(t, if (protocol == 11) "ATSPB" else "ATSPA", 2000)
        if (sp.contains("?")) throw IOException("Bu adaptör J1939'u desteklemiyor (ATSPA). Gerçek ELM327 v1.4+ ya da J1939 destekli bir adaptör gerekir.")
        var probe = jRequest(t, 0xF004, 4000)
        if (probe.isEmpty()) probe = jRequest(t, 0xFEEE, 4000)
        if (probe.isEmpty()) throw IOException(
            "J1939 hattından yanıt gelmedi. Kontak açık mı? Kamyon/iş makinesi 24 V ise adaptörün 24 V desteklediğinden " +
                "ve 9 pinli Deutsch → OBD dönüştürücü kablo kullandığından emin ol.")
        set { it.copy(protocol = if (protocol == 11) "SAE J1939 (500 kbps)" else "SAE J1939 (250 kbps)", message = "Arızalar okunuyor…") }
        readJDtcs(t)
        readJInfo(t)
        dtcBase = dtcNow(_state.value)
        set { it.copy(conn = Conn.CONNECTED, message = "") }

        val values = HashMap<String, Double>()
        val misses = HashMap<Int, Int>()
        val sources = HashSet<Int>()
        val slow = J1939.PGNS.filter { it !in J1939.FAST }
        var slowIndex = 0; var lastDtc = System.currentTimeMillis(); var lastTick = System.currentTimeMillis()
        var cycles = 0; var hzAt = System.currentTimeMillis()

        fun read(pgn: Int) {
            if ((misses[pgn] ?: 0) >= 3) return
            val r = jRequest(t, pgn)
            val data = r[pgn]?.firstOrNull()
            if (data == null) { misses[pgn] = (misses[pgn] ?: 0) + 1; return }
            misses[pgn] = 0
            r.values.flatten().forEach { sources += it.first }
            for (p in J1939.PARAMS) if (p.pgn == pgn) {
                val v = p.calc(data.second)
                if (v == null) values.remove(p.key) else values[p.key] = v
            }
        }

        var pro: ProSession? = null
        var lastTp = 0L
        while (isActive) {
            // ---- uzman işlemleri: J1939 okuması durur, adaptör geçici olarak 29 bit UDS'e geçer ----
            if (proActive || tasks.isNotEmpty() || pro != null) {
                val p = pro ?: ProSession(Bus.CAN29, if (protocol == 11) 500 else 250) { c, ms -> cmd(t, c, ms) }.also { it.enter(); pro = it }
                while (true) {
                    val task = tasks.poll() ?: break
                    try { task(p) } catch (e: IOException) { throw e } catch (e: Exception) {
                        log("! Hata: ${e.message}")
                    } finally { set { it.copy(proBusy = null, proWarnings = p.warnings) } }
                }
                val m = _state.value.selectedModule
                if (proActive && m != null && keepAlive && System.currentTimeMillis() - lastTp > 2000) {
                    lastTp = System.currentTimeMillis()
                    p.testerPresent()
                }
                if (!proActive && tasks.isEmpty()) { p.exit(); pro = null; lastTick = System.currentTimeMillis(); set { it.copy(unlocked = emptySet(), seed = null) } }
                else { Thread.sleep(40); continue }
            }
            runJobs(t)
            if (jClear) {
                jClear = false
                // DM11: etkin kodları sil, DM3: geçmiş kodları sil
                cmd(t, J1939.requestCmd(0xFED3), 4000); cmd(t, J1939.requestCmd(0xFECC), 4000)
                Thread.sleep(800)
                readJDtcs(t)
                set { it.copy(clearResult = "Silme isteği gönderildi (DM11 + DM3). Liste yenilendi; kod hâlâ duruyorsa arıza sürüyor demektir.") }
            }
            val now = System.currentTimeMillis()
            if (jScan || now - lastDtc > 15_000) { jScan = false; lastDtc = now; readJDtcs(t) }

            val perf = perfRun
            if (perf != null) {
                read(0xFEF1)
                values[J1939.SPEED]?.let { v -> perf.feed(System.currentTimeMillis(), v); set { it.copy(perf = perf.state) } }
            } else {
                J1939.FAST.forEach { read(it) }
                if (slow.isNotEmpty()) read(slow[slowIndex++ % slow.size])
            }

            cycles++
            val hz = if (now - hzAt > 2000) { val h = cycles * 1000.0 / (now - hzAt); cycles = 0; hzAt = now; h } else null
            val dt = ((now - lastTick) / 1000.0).coerceAtMost(5.0); lastTick = now
            // Ortak gösterge için OBD PID karşılıkları
            val mapped = HashMap<Int, Double>()
            values[J1939.RPM]?.let { mapped[Pids.RPM] = it }
            values[J1939.SPEED]?.let { mapped[Pids.SPEED] = it }
            values[J1939.COOLANT]?.let { mapped[Pids.COOLANT] = it }
            values[J1939.LOAD]?.let { mapped[Pids.LOAD] = it }
            values[J1939.PEDAL]?.let { mapped[Pids.THROTTLE] = it }
            values[J1939.FUEL_LEVEL]?.let { mapped[Pids.FUEL_LEVEL] = it }
            values[J1939.OIL_T]?.let { mapped[Pids.OIL] = it }
            values[J1939.BOOST]?.let { mapped[Pids.MAP] = it }
            val snapshotJ = HashMap(values)
            update(mapped, emptySet(), hz, dt, values[J1939.FUEL_RATE]) {
                it.copy(jValues = snapshotJ, voltage = values[J1939.VOLT] ?: it.voltage, jSources = HashSet(sources), diesel = true)
            }
            Thread.sleep(10)
        }
    }

    private fun readJDtcs(t: Transport) {
        set { it.copy(scanning = true) }
        val active = mutableListOf<J1939Dtc>(); val previous = mutableListOf<J1939Dtc>()
        var lamps: J1939Lamps? = null
        jRequest(t, 0xFECA, 5000)[0xFECA]?.forEach { (sa, d) ->
            val (l, list) = J1939.dtcs(d, sa); active += list
            lamps = lamps?.let { J1939Lamps(it.mil || l.mil, it.red || l.red, it.amber || l.amber, it.protect || l.protect) } ?: l
        }
        jRequest(t, 0xFECB, 5000)[0xFECB]?.forEach { (sa, d) -> previous += J1939.dtcs(d, sa).second }
        set { it.copy(jActive = active, jPrevious = previous, jLamps = lamps, mil = lamps?.mil ?: false,
            dtcCount = active.size, scanning = false, scanAt = System.currentTimeMillis()) }
    }

    // =====================================================================  Tanı: Mod 02 / 06 / 09

    private fun readInfo09(t: Transport, can: Boolean) {
        val sup = Mode09.supported(cmd(t, "0900", 4000))
        if (sup.isEmpty()) return
        val cal = if (4 in sup) Mode09.calIds(Elm.mode09(cmd(t, "0904", 6000), 4, can)) else emptyList()
        val cvn = if (6 in sup) Mode09.cvns(Elm.mode09(cmd(t, "0906", 6000), 6, can)) else emptyList()
        val name = if (0x0A in sup) Elm.mode09(cmd(t, "090A", 6000), 0x0A, can)?.let { Mode09.ascii(it.drop(0)) }?.ifEmpty { null } else null
        set { it.copy(info = VehicleInfo(cal, cvn, name)) }
    }

    /** Arıza kaydedildiği andaki motor değerleri (Mod 02, kare 00). */
    fun readFreeze() = job("Dondurulmuş kare okunuyor…") { t ->
        val dtc = Elm.freezeDtc(cmd(t, "020200", 4000))
        val values = HashMap<Int, Double>()
        if (dtc != null) {
            val want = listOf(0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x2F, 0x33, 0x42, 0x46, 0x5C)
            for (pid in want.filter { it in _state.value.supported }) {
                val p = Pids.BY_ID[pid] ?: continue
                Elm.mode02(cmd(t, String.format(Locale.ROOT, "02%02X00", pid), 3000), pid, p.width)?.let { values[pid] = p.calc(it) }
            }
        }
        set { it.copy(freeze = FreezeFrame(dtc, values, System.currentTimeMillis())) }
    }

    /** Mod 06: katalizör, oksijen sensörü, tekleme, EVAP… testlerinin son sonuçları (yalnızca CAN). */
    fun readMode06() = job("Test sonuçları okunuyor (Mod 06)…") { t ->
        if (!_state.value.can) {
            set { it.copy(tests06 = emptyList(), tests06Note = "Mod 06 yalnızca CAN hatlı (2008 sonrası çoğu) araçlarda okunur.") }
            return@job
        }
        val mids = mutableListOf<Int>()
        var page = 0
        while (page <= 0xE0) {
            val list = Mode06.supported(cmd(t, String.format(Locale.ROOT, "06%02X", page), 4000), page)
            mids += list.filter { it % 0x20 != 0 }
            if ((page + 0x20) !in list) break
            page += 0x20
        }
        val out = mutableListOf<MonitorTest>()
        for (mid in mids) out += Mode06.parse(cmd(t, String.format(Locale.ROOT, "06%02X", mid), 5000)).filter { it.mid == mid }
        set { it.copy(tests06 = out, tests06Note = if (mids.isEmpty()) "Araç Mod 06 test sonuçlarını vermiyor." else null) }
    }

    /** Standart servis isteği (ör. Mod 08 EVAP testi). */
    fun runStandard(fn: ServiceFn) = job("${fn.title} çalışıyor…") { t ->
        val req = fn.standard ?: return@job
        val r = cmd(t, req, 8000)
        val clean = r.uppercase(Locale.ROOT).replace(Regex("\\s"), "")
        val head = String.format(Locale.ROOT, "%02X", req.take(2).toInt(16) + 0x40)
        val text = when {
            clean.contains(head + req.substring(2, 4)) -> "Araç kabul etti: test başladı. Sonucu birkaç dakika sonra Mod 06 (Arızalar → Test sonuçları) ve hazırlık testlerinden izle."
            clean.contains("7F" + req.take(2) + "22") -> "Araç şu an kabul etmiyor (koşullar uygun değil): yakıt seviyesi, sıcaklık ve motor durumunu kontrol et."
            clean.contains("7F" + req.take(2)) || clean.contains("NODATA") -> "Bu araç bu standart testi desteklemiyor."
            else -> "Beklenmeyen yanıt: ${r.trim()}"
        }
        set { it.copy(serviceResult = text) }
    }

    // =====================================================================  Akü ve şarj testi

    /** 0: dinlenme, 1: marş anı (12 sn hızlı örnekleme), 2: rölanti şarjı, 3: yük altında şarj. */
    fun batteryStep(phase: Int) = job(listOf("Dinlenme voltajı ölçülüyor…", "Marşa bas! Voltaj izleniyor…", "Şarj voltajı ölçülüyor…", "Yük altında ölçülüyor…")[phase]) { t ->
        set { it.copy(battery = it.battery.copy(phase = phase, note = null)) }
        fun avg(n: Int): Double? {
            val l = (1..n).mapNotNull { Elm.voltage(cmd(t, "ATRV", 2000)).also { Thread.sleep(150) } }
            return if (l.isEmpty()) null else l.average()
        }
        when (phase) {
            0 -> { val v = avg(6); set { it.copy(battery = it.battery.copy(phase = null, rest = v)) } }
            1 -> {
                val start = System.currentTimeMillis()
                val samples = mutableListOf<Pair<Long, Double>>()
                while (System.currentTimeMillis() - start < 12_000) {
                    Elm.voltage(cmd(t, "ATRV", 1500))?.let { v ->
                        samples += (System.currentTimeMillis() - start) to v
                        if (samples.size % 5 == 0) set { it.copy(battery = it.battery.copy(crank = samples.toList())) }
                    }
                }
                val min = samples.minOfOrNull { it.second }
                val first = samples.firstOrNull()?.second
                val note = if (min != null && first != null && first - min < 0.8)
                    "Belirgin düşüş görülmedi: marşa 12 saniye içinde basılmadı ya da adaptör yavaş örnekliyor." else null
                set { it.copy(battery = it.battery.copy(phase = null, crank = samples, crankMin = min, note = note)) }
            }
            else -> {
                val v = avg(6)
                set { it.copy(battery = if (phase == 2) it.battery.copy(phase = null, charge = v) else it.battery.copy(phase = null, loaded = v)) }
            }
        }
    }

    fun resetBattery() = set { it.copy(battery = BatteryTest()) }

    // =====================================================================  Performans

    @Volatile private var perfRun: PerfRun? = null

    /** mass: araç + sürücü kg (güç tahmini için, isteğe bağlı). */
    fun perfStart(mass: Double?) { val r = PerfRun(mass); perfRun = r; set { it.copy(perf = r.state) } }
    fun perfStop() { perfRun = null; set { it.copy(perf = null) } }

    // =====================================================================  Güvenlik erişimi (27)

    private fun reply(p: ProSession, m: Module, hex: String): UdsMessage? {
        log("> " + Uds.hex(Uds.parseHex(hex)!!))
        val r = p.request(hex, 6000).filter { it.from == m.rx }
        r.forEach { log("< ${it.hex()}  — ${Uds.explain(it)}") }
        return r.lastOrNull { !(it.negative && it.nrc == 0x78) }
    }

    private fun openSession(p: ProSession, m: Module) {
        if (m.key in _state.value.unlocked) return
        val sess = if (m.kline) m.session?.let { String.format(Locale.ROOT, "10%02X", it) } ?: "1086" else "1003"
        reply(p, m, sess)
    }

    /** Tohum ister; algo MANUAL değilse anahtarı hesaplayıp hemen gönderir. */
    fun unlock(m: Module, level: Int, algo: KeyAlgo, param: List<Int>) = task("Güvenlik erişimi…") { p ->
        p.select(m)
        set { it.copy(secResult = null, seed = null) }
        log(String.format(Locale.ROOT, "== Güvenlik erişimi seviye %02X → %s", level, m.name))
        openSession(p, m)
        val r = reply(p, m, String.format(Locale.ROOT, "27%02X", level))
        when {
            r == null -> set { it.copy(secResult = "Modül yanıt vermedi.") }
            r.negative -> set { it.copy(secResult = SeedKey.nrcText(r.nrc ?: 0)) }
            r.bytes.getOrNull(0) == 0x67 -> {
                val seed = r.bytes.drop(2)
                keepAlive = true
                if (seed.isEmpty() || seed.all { it == 0 }) {
                    set { it.copy(unlocked = it.unlocked + m.key, secResult = "Kilit zaten açık (tohum 00).") }
                } else {
                    val key = SeedKey.key(seed, algo, param)
                    if (key == null) set { it.copy(seed = m.key to seed, secResult = "Tohum: ${Uds.hex(seed)} — anahtarı gir ve gönder.") }
                    else sendKeyNow(p, m, level, key)
                }
            }
            else -> set { it.copy(secResult = "Beklenmeyen yanıt: ${r.hex()}") }
        }
    }

    fun sendKey(m: Module, level: Int, key: List<Int>) = task("Anahtar gönderiliyor…") { p -> p.select(m); sendKeyNow(p, m, level, key) }

    private fun sendKeyNow(p: ProSession, m: Module, level: Int, key: List<Int>) {
        val r = reply(p, m, String.format(Locale.ROOT, "27%02X", level + 1) + key.joinToString("") { String.format(Locale.ROOT, "%02X", it) })
        when {
            r == null -> set { it.copy(secResult = "Modül yanıt vermedi.") }
            r.negative -> set { it.copy(secResult = SeedKey.nrcText(r.nrc ?: 0), seed = null) }
            r.bytes.getOrNull(0) == 0x67 -> set { it.copy(unlocked = it.unlocked + m.key, seed = null,
                secResult = "Kilit açıldı. Bu sekmede kaldıkça oturum açık tutulur; testler artık oturumu yeniden açmadan çalışır.") }
            else -> set { it.copy(secResult = "Beklenmeyen yanıt: ${r.hex()}") }
        }
    }

    // =====================================================================  J1939 kimlik ve test (DM7/DM30)

    private fun readJInfo(t: Transport) {
        fun text(pgn: Int) = jRequest(t, pgn, 3000)[pgn]?.firstOrNull()?.second?.let { Mode09.ascii(it.map { b -> if (b == '*'.code) ' '.code else b }) }
        val vin = jRequest(t, 0xFEEC, 3000)[0xFEEC]?.firstOrNull()?.second?.let { Mode09.ascii(it).substringBefore('*').trim() }?.takeIf { it.length >= 11 }
        val comp = text(0xFEEB)?.replace(Regex("\\s+"), " ")?.ifEmpty { null }
        val soft = jRequest(t, 0xFEDA, 3000)[0xFEDA]?.firstOrNull()?.second?.let { Mode09.ascii(it.drop(1)).replace("*", " ").trim() }?.ifEmpty { null }
        set { it.copy(vin = vin ?: it.vin, info = it.info.copy(component = comp, software = soft)) }
    }

    /**
     * DM7 ile bir SPN'nin test sonuçlarını ister (DM30). Çok paketli yanıt gerektiğinden
     * gerçek ELM327'de gelmeyebilir; OBDLink gibi STN çipli adaptörlerde daha güvenilirdir.
     */
    fun j1939Test(spn: Int, sa: Int) = job("SPN $spn test sonuçları isteniyor…") { t ->
        set { it.copy(dm30 = null, dm30Note = null) }
        cmd(t, "ATCP18", 2000)
        cmd(t, String.format(Locale.ROOT, "ATSHE3%02XF9", sa), 2000)
        val r = cmd(t, Dm30.dm7(spn), 5000)
        cmd(t, "ATSHEAFFF9", 2000)
        val data = J1939.decode(r)[0xA400]?.firstOrNull { it.first == sa }?.second
        val list = data?.let { Dm30.parse(it) }.orEmpty()
        set { it.copy(dm30 = list, dm30Note = when {
            data == null -> "Yanıt gelmedi. Bu beyin DM7/DM30 desteklemiyor olabilir ya da adaptör çok paketli yanıtı alamadı (OBDLink önerilir)."
            list.isEmpty() -> "Beyin bu SPN için test sonucu bildirmedi."
            else -> null
        }) }
    }

    // ---- CSV kaydı ----

    val LOG_PIDS = listOf(Pids.RPM, Pids.SPEED, Pids.THROTTLE, Pids.LOAD, Pids.COOLANT, Pids.INTAKE, Pids.MAP, Pids.MAF, Pids.TIMING, Pids.FUEL_LEVEL)

    fun logDir() = File(appContext.filesDir, "logs").apply { mkdirs() }

    fun startLog() {
        if (log != null) return
        val f = File(logDir(), "obd-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()) + ".csv")
        val w = FileWriter(f)
        w.write("zaman," + LOG_PIDS.joinToString(",") { Pids.BY_ID[it]!!.name.replace(",", "") + " (" + Pids.BY_ID[it]!!.unit + ")" } + ",Akü (V),Tüketim (L/sa)\n")
        log = w
        set { it.copy(logging = true, logFile = f, logRows = 0) }
    }

    fun stopLog() {
        try { log?.close() } catch (_: IOException) {}
        log = null
        set { it.copy(logging = false) }
    }

    private fun writeLog(s: ObdState) {
        val w = log ?: return
        val now = System.currentTimeMillis()
        if (now - lastLogAt < 1000) return
        lastLogAt = now
        val row = StringBuilder(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date(now)))
        for (p in LOG_PIDS) row.append(',').append(s.values[p]?.let { String.format(Locale.ROOT, "%.2f", it) } ?: "")
        row.append(',').append(s.voltage?.toString() ?: "")
        row.append(',').append(s.fuelRate?.let { String.format(Locale.ROOT, "%.2f", it) } ?: "")
        try { w.write(row.append('\n').toString()); w.flush() } catch (_: IOException) { stopLog() }
        set { it.copy(logRows = it.logRows + 1) }
    }
}
