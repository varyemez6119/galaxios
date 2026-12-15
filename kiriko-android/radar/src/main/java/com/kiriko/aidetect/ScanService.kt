package com.kiriko.aidetect

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.util.concurrent.LinkedBlockingQueue

/** Servis <-> ekran arasi durum (ana thread'de dinlenir). */
object ScanBus {
    @Volatile var current: ScanResult? = null
    @Volatile var queued: Int = 0
    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    fun post() = main.post { listeners.toList().forEach { it() } }
}

/**
 * Video analizini on planda (ekran kapaliyken de) calistirir. Kuyruktaki videolari sirayla isler.
 */
class ScanService : Service() {
    private data class Job(val uri: Uri, val name: String, val quality: ScanQuality)

    private val queue = LinkedBlockingQueue<Job>()
    private var worker: Thread? = null
    @Volatile private var scanner: VideoScanner? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Classes.load(this)
        L.tr = getSharedPreferences("settings", MODE_PRIVATE).getString("lang", "tr") == "tr"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, L.t("Video analizi", "Video analysis"), NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            queue.clear(); ScanBus.queued = 0
            scanner?.cancelled = true
            if (worker?.isAlive != true) stopSelf()
            return START_NOT_STICKY
        }
        startFg(progressNote(L.t("Hazırlanıyor…", "Preparing…"), -1))
        val quality = runCatching { ScanQuality.valueOf(intent?.getStringExtra(EXTRA_QUALITY) ?: "") }.getOrDefault(ScanQuality.NORMAL)
        val uris = ArrayList<Uri>()
        intent?.data?.let { uris += it }
        intent?.clipData?.let { cd -> for (i in 0 until cd.itemCount) cd.getItemAt(i).uri?.let { if (it !in uris) uris += it } }
        intent?.getStringArrayListExtra(EXTRA_FILES)?.forEach { uris += Uri.parse(it) }
        for (u in uris) queue += Job(u, displayName(u), quality)
        ScanBus.queued = queue.size
        ScanBus.post()
        if (worker?.isAlive != true) {
            worker = Thread({ loop() }, "kiriko-scan").apply { priority = Thread.NORM_PRIORITY; start() }
        }
        return START_NOT_STICKY
    }

    private fun startFg(n: Notification) {
        if (Build.VERSION.SDK_INT >= 35) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        else if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTE_ID, n)
    }

    private fun loop() {
        wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kiriko:scan").apply { acquire(6 * 3600_000L) }
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        var done = 0
        var hits = 0
        var plates = 0
        try {
            while (true) {
                val job = queue.poll() ?: break
                ScanBus.queued = queue.size
                val res = ScanResult(
                    id = System.currentTimeMillis().toString(36), name = job.name, uri = job.uri.toString(),
                    created = System.currentTimeMillis(), quality = job.quality,
                )
                ScanBus.current = res
                ScanStore.save(this, res)
                ScanBus.post()
                val enabled = prefs.getString("classes2", null)?.split(',')?.mapNotNull { it.toIntOrNull() }?.toSet()
                    ?: (0 until Classes.size).toSet()
                val sc = VideoScanner(
                    this, res, enabled, prefs.getFloat("conf2", 0.30f).coerceAtMost(0.35f),
                    prefs.getStringSet("watchlist", emptySet())!!.toSet(), prefs.getBoolean("plates", true),
                )
                scanner = sc
                var lastSave = 0L
                sc.onProgress = { r ->
                    val pct = if (r.durationMs > 0) (r.doneMs * 100 / r.durationMs).toInt() else -1
                    notify(progressNote("${r.name} · ${r.plates.size} " + L.t("plaka", "plates") + queueNote(), pct))
                    val now = System.currentTimeMillis()
                    if (now - lastSave > 5000) { lastSave = now; ScanStore.save(this, r) }
                    ScanBus.post()
                }
                try {
                    sc.run()
                } catch (e: Throwable) {
                    Log.e(TAG, "scan", e)
                    res.status = ScanResult.STATUS_ERROR
                    res.error = e.message ?: e.javaClass.simpleName
                }
                scanner = null
                ScanStore.save(this, res)
                done++
                plates += res.plates.size
                hits += res.plates.count { it.watched }
                ScanBus.current = null
                ScanBus.post()
                Log.i(TAG, "scan ${res.name} ${res.status} frames=${res.frames} work=${res.workMs} plates=${res.plates.size} counts=${res.counts}")
            }
        } finally {
            wake?.let { if (it.isHeld) it.release() }
            ScanBus.current = null; ScanBus.queued = 0; ScanBus.post()
            finishNote(done, plates, hits)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun queueNote() = if (queue.isEmpty()) "" else L.t(" · sırada ${queue.size}", " · ${queue.size} queued")

    private fun openIntent() = PendingIntent.getActivity(
        this, 1, Intent(this, ScanActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE
    )

    private fun progressNote(text: String, pct: Int): Notification {
        val cancel = PendingIntent.getService(this, 2, Intent(this, ScanService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle(L.t("Video analiz ediliyor", "Analyzing video") + if (pct >= 0) " · %$pct".let { if (L.tr) it else " · $pct%" } else "")
            .setContentText(text)
            .setOnlyAlertOnce(true).setOngoing(true)
            .setProgress(100, pct.coerceAtLeast(0), pct < 0)
            .setContentIntent(openIntent())
            .addAction(0, L.t("Durdur", "Stop"), cancel)
            .build()
    }

    private fun notify(n: Notification) {
        try { NotificationManagerCompat.from(this).notify(NOTE_ID, n) } catch (_: SecurityException) {}
    }

    private fun finishNote(done: Int, plates: Int, hits: Int) {
        if (done == 0) return
        if (hits > 0) {
            Alarm(this).apply {
                fire(L.t("🚨 Videoda aranan plaka var", "🚨 Watched plate found in video"),
                    L.t("$hits aranan plaka · toplam $plates plaka", "$hits watched · $plates plates total"))
                close()
            }
            return
        }
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle(L.t("Video analizi bitti", "Video analysis finished"))
            .setContentText(L.t("$done video · $plates plaka", "$done video(s) · $plates plates"))
            .setContentIntent(openIntent()).setAutoCancel(true)
            .build()
        try { NotificationManagerCompat.from(this).notify(NOTE_ID + 1, n) } catch (_: SecurityException) {}
    }

    private fun displayName(u: Uri): String = if (u.scheme == "file") u.lastPathSegment ?: "video" else try {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: u.lastPathSegment ?: "video"
    } catch (_: Exception) { u.lastPathSegment ?: "video" }

    override fun onDestroy() {
        scanner?.cancelled = true
        super.onDestroy()
    }

    companion object {
        private const val TAG = "KirikoScan"
        const val CHANNEL = "kiriko_scan"
        const val NOTE_ID = 7100
        const val ACTION_CANCEL = "com.kiriko.aidetect.SCAN_CANCEL"
        const val EXTRA_QUALITY = "quality"
        const val EXTRA_FILES = "files"

        fun start(ctx: Context, uris: List<Uri>, q: ScanQuality) {
            if (uris.isEmpty()) return
            val i = Intent(ctx, ScanService::class.java).putExtra(EXTRA_QUALITY, q.name)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // file:// adresleri (gelistirici testi) intent verisi olarak gonderilemez
            val (files, content) = uris.partition { it.scheme == "file" }
            if (files.isNotEmpty()) i.putStringArrayListExtra(EXTRA_FILES, ArrayList(files.map { it.toString() }))
            if (content.isNotEmpty()) {
                i.data = content[0]
                if (content.size > 1) {
                    val cd = android.content.ClipData.newRawUri("video", content[0])
                    for (u in content.drop(1)) cd.addItem(android.content.ClipData.Item(u))
                    i.clipData = cd
                }
            }
            ctx.startForegroundService(i)
        }

        fun cancel(ctx: Context) {
            ctx.startService(Intent(ctx, ScanService::class.java).setAction(ACTION_CANCEL))
        }
    }
}
