package com.kiriko.hudpro.hud

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.StatFs
import android.os.SystemClock
import java.io.File
import kotlin.math.abs

/** Telefonun anlık performans verileri (görev yöneticisi gibi). Geçmiş dizileri 0..1 aralığında, en yenisi sonda. */
class SysInfo(
    val cpuLoad: Float,
    val coreLoads: FloatArray,
    /** Çekirdeklerin en yüksek anlık frekansı (MHz) ve en yüksek olası frekansı. */
    val cpuMhz: Int,
    val cpuMaxMhz: Int,
    /** true: yük çekirdeklerin boşta kalma süresinden ölçüldü; false: frekanstan tahmin edildi. */
    val cpuMeasured: Boolean,
    val cpuTemp: Float?,
    val gpuLoad: Float?,
    val gpuMhz: Int?,
    val gpuTemp: Float?,
    val ramUsed: Long,
    val ramTotal: Long,
    val storageUsed: Long,
    val storageTotal: Long,
    val netDown: Long,
    val netUp: Long,
    val batteryTemp: Float?,
    /** Pilden çekilen (+) ya da şarjla giren (-) güç, watt. */
    val batteryWatts: Float?,
    val uptimeMs: Long,
    val cpuHist: FloatArray,
    val gpuHist: FloatArray,
    val ramHist: FloatArray,
    val netDownHist: FloatArray,
    val netUpHist: FloatArray,
    /** Ağ grafiklerinin ölçeği (son 60 sn'nin en yükseği, bayt/sn). */
    val netScale: Long
) {
    val ramFraction: Float get() = if (ramTotal > 0) ramUsed.toFloat() / ramTotal else 0f
    val storageFraction: Float get() = if (storageTotal > 0) storageUsed.toFloat() / storageTotal else 0f
}

/**
 * İşlemci, grafik işlemci, bellek, depolama, ağ ve pil verilerini saniyede bir okur. Android uygulamaların
 * /proc/stat ve disk G/Ç sayaçlarını okumasını engeller; bu yüzden CPU yükü çekirdeklerin boşta kalma (cpuidle)
 * sürelerinden hesaplanır, okunamazsa frekanstan tahmin edilir. Disk okuma/yazma hızı Android'de okunamaz.
 */
object SystemStats {
    private const val HISTORY = 60
    private const val PERIOD_MS = 1000L

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var app: Context? = null
    private var publish: ((SysInfo) -> Unit)? = null

    private val cores = (0 until Runtime.getRuntime().availableProcessors().coerceAtLeast(1)).toList()
    private var lastIdle = LongArray(cores.size) { -1 }
    private var lastWall = 0L
    private var lastRx = -1L
    private var lastTx = -1L
    private var cpuZones: List<File>? = null
    private var gpuZones: List<File>? = null
    private val maxFreq = IntArray(cores.size)

    private val cpuHist = FloatArray(HISTORY)
    private val gpuHist = FloatArray(HISTORY)
    private val ramHist = FloatArray(HISTORY)
    private val downHist = LongArray(HISTORY)
    private val upHist = LongArray(HISTORY)

    private val tick = object : Runnable {
        override fun run() {
            runCatching { sample() }?.getOrNull()?.let { info -> publish?.invoke(info) }
            handler?.postDelayed(this, PERIOD_MS)
        }
    }

    fun start(context: Context, onSample: (SysInfo) -> Unit) {
        if (thread != null) return
        app = context.applicationContext
        publish = onSample
        val t = HandlerThread("hud-sysstats").apply { start() }
        thread = t
        handler = Handler(t.looper).also { it.post(tick) }
    }

    fun stop() {
        handler?.removeCallbacksAndMessages(null)
        thread?.quitSafely()
        thread = null
        handler = null
        publish = null
    }

    private fun readText(path: String): String? = runCatching { File(path).readText().trim() }.getOrNull()
    private fun readLong(path: String): Long? = readText(path)?.substringBefore(' ')?.toLongOrNull()

    private fun push(hist: FloatArray, value: Float) {
        System.arraycopy(hist, 1, hist, 0, hist.size - 1)
        hist[hist.size - 1] = value
    }

    private fun push(hist: LongArray, value: Long) {
        System.arraycopy(hist, 1, hist, 0, hist.size - 1)
        hist[hist.size - 1] = value
    }

    private fun sample(): SysInfo {
        val context = app!!
        val now = SystemClock.elapsedRealtimeNanos() / 1000 // µs

        // --- CPU: boşta kalma süreleri (µs) -> çekirdek başına yük.
        val loads = FloatArray(cores.size)
        var measured = lastWall != 0L
        var freqMax = 0
        var possibleMax = 0
        var onlineCount = 0
        var freqRatioSum = 0f
        for ((i, c) in cores.withIndex()) {
            val base = "/sys/devices/system/cpu/cpu$c"
            val online = readText("$base/online")?.let { it == "1" } ?: true
            val cur = readLong("$base/cpufreq/scaling_cur_freq")?.div(1000)?.toInt() ?: 0
            if (maxFreq[i] == 0) maxFreq[i] = readLong("$base/cpufreq/cpuinfo_max_freq")?.div(1000)?.toInt() ?: 0
            possibleMax = maxOf(possibleMax, maxFreq[i])
            if (!online) {
                loads[i] = 0f
                lastIdle[i] = -1
                continue
            }
            onlineCount++
            freqMax = maxOf(freqMax, cur)
            if (maxFreq[i] > 0) freqRatioSum += cur.toFloat() / maxFreq[i]
            val dir = File("$base/cpuidle")
            val states = dir.listFiles { f -> f.name.startsWith("state") }
            var idle = -1L
            if (states != null && states.isNotEmpty()) {
                idle = 0
                for (s in states) {
                    val t = readLong("${s.path}/time")
                    if (t == null) { idle = -1; break }
                    idle += t
                }
            }
            if (idle < 0) {
                measured = false
            } else if (lastIdle[i] >= 0 && lastWall != 0L) {
                val wall = (now - lastWall).coerceAtLeast(1)
                loads[i] = (1f - (idle - lastIdle[i]).toFloat() / wall).coerceIn(0f, 1f)
            } else {
                measured = false
            }
            lastIdle[i] = idle
        }
        lastWall = now
        val cpuLoad = if (measured && onlineCount > 0) loads.sum() / cores.size
        else if (onlineCount > 0) (freqRatioSum / onlineCount).coerceIn(0f, 1f) else 0f
        push(cpuHist, cpuLoad)

        // --- Sıcaklıklar: termal bölgeleri bir kez sınıflandır.
        if (cpuZones == null) {
            val zones = File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") }.orEmpty()
            val typed = zones.mapNotNull { z -> readText("${z.path}/type")?.lowercase()?.let { it to z } }
            cpuZones = typed.filter { it.first.startsWith("cpu") }.map { File(it.second, "temp") }
            gpuZones = typed.filter { it.first.startsWith("gpu") }.map { File(it.second, "temp") }
        }
        fun maxTemp(files: List<File>?): Float? = files.orEmpty()
            .mapNotNull { runCatching { it.readText().trim().toFloat() }.getOrNull() }
            .filter { it > 0 }
            .maxOrNull()?.let { if (it > 1000) it / 1000f else it }
        val cpuTemp = maxTemp(cpuZones)
        val gpuTemp = maxTemp(gpuZones)

        // --- GPU (Qualcomm Adreno / Mali).
        val gpuLoad = (readText("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage")
            ?: readText("/sys/kernel/gpu/gpu_busy"))
            ?.filter { it.isDigit() }?.toIntOrNull()?.let { it / 100f }
        val gpuMhz = readLong("/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq")?.let { (it / 1_000_000).toInt() }
            ?: readLong("/sys/kernel/gpu/gpu_clock")?.toInt()
        push(gpuHist, gpuLoad ?: 0f)

        // --- Bellek.
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val ramUsed = mem.totalMem - mem.availMem
        push(ramHist, if (mem.totalMem > 0) ramUsed.toFloat() / mem.totalMem else 0f)

        // --- Depolama.
        val stat = StatFs(Environment.getDataDirectory().path)
        val storageTotal = stat.totalBytes
        val storageUsed = storageTotal - stat.availableBytes

        // --- Ağ hızı (tüm arayüzler).
        val rx = TrafficStats.getTotalRxBytes()
        val tx = TrafficStats.getTotalTxBytes()
        val down = if (lastRx >= 0 && rx >= lastRx) (rx - lastRx) * 1000 / PERIOD_MS else 0L
        val up = if (lastTx >= 0 && tx >= lastTx) (tx - lastTx) * 1000 / PERIOD_MS else 0L
        lastRx = rx
        lastTx = tx
        push(downHist, down)
        push(upHist, up)
        val netScale = maxOf(downHist.max(), upHist.max(), 64 * 1024L)

        // --- Pil sıcaklığı ve güç.
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val batteryTemp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }?.let { it / 10f }
        val voltageMv = battery?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val current = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val watts = if (current != Long.MIN_VALUE && current != 0L && voltageMv > 0) {
            // Çoğu cihaz µA, bazıları mA bildirir.
            val amps = if (abs(current) < 20_000) current / 1000f else current / 1_000_000f
            // Android'de negatif akım = deşarj; biz çekilen gücü pozitif gösteriyoruz.
            -amps * voltageMv / 1000f
        } else null

        return SysInfo(
            cpuLoad = cpuLoad,
            coreLoads = if (measured) loads else FloatArray(cores.size) { i ->
                if (maxFreq[i] > 0) (readLong("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_cur_freq")
                    ?.div(1000)?.toFloat() ?: 0f) / maxFreq[i] else 0f
            },
            cpuMhz = freqMax,
            cpuMaxMhz = possibleMax,
            cpuMeasured = measured,
            cpuTemp = cpuTemp,
            gpuLoad = gpuLoad,
            gpuMhz = gpuMhz,
            gpuTemp = gpuTemp,
            ramUsed = ramUsed,
            ramTotal = mem.totalMem,
            storageUsed = storageUsed,
            storageTotal = storageTotal,
            netDown = down,
            netUp = up,
            batteryTemp = batteryTemp,
            batteryWatts = watts,
            uptimeMs = SystemClock.elapsedRealtime(),
            cpuHist = cpuHist.copyOf(),
            gpuHist = gpuHist.copyOf(),
            ramHist = ramHist.copyOf(),
            netDownHist = FloatArray(HISTORY) { downHist[it].toFloat() / netScale },
            netUpHist = FloatArray(HISTORY) { upHist[it].toFloat() / netScale },
            netScale = netScale
        )
    }

    fun bytes(value: Long): String {
        val gb = value / 1_073_741_824f
        return if (gb >= 100) "%.0f GB".format(gb) else if (gb >= 1) "%.1f GB".format(gb)
        else "%.0f MB".format(value / 1_048_576f)
    }

    fun rate(bytesPerSec: Long): String = when {
        bytesPerSec >= 1_048_576 -> "%.1f MB/s".format(bytesPerSec / 1_048_576f)
        bytesPerSec >= 1024 -> "%.0f KB/s".format(bytesPerSec / 1024f)
        else -> "$bytesPerSec B/s"
    }
}
