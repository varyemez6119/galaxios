package com.kiriko.aidetect

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Ortak koyu tema yardimcilari (programatik arayuz). */
object Ui {
    const val BG = 0xFF070D1C.toInt()
    const val CARD = 0xFF0E1830.toInt()
    const val BORDER = 0xFF1F7BE0.toInt()

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun card(ctx: Context, border: Int = 0x661F7BE0) = GradientDrawable().apply {
        setColor(CARD); cornerRadius = dp(ctx, 14).toFloat(); setStroke(dp(ctx, 1), border)
    }

    fun text(ctx: Context, s: CharSequence, size: Float = 14f, color: Int = Style.TEXT, bold: Boolean = false) = TextView(ctx).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    fun button(ctx: Context, s: String, primary: Boolean = false, onClick: () -> Unit) = TextView(ctx).apply {
        text = s; textSize = 15f; gravity = Gravity.CENTER
        setTextColor(if (primary) Color.BLACK else Style.TEXT)
        typeface = Typeface.DEFAULT_BOLD
        val p = dp(ctx, 12); setPadding(p, p, p, p)
        background = GradientDrawable().apply {
            setColor(if (primary) Style.ACCENT else 0xFF16264A.toInt()); cornerRadius = dp(ctx, 12).toFloat()
        }
        setOnClickListener { onClick() }
    }

    fun vbox(ctx: Context, pad: Int = 14) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        val p = dp(ctx, pad); setPadding(p, p, p, p)
    }

    fun lp(ctx: Context, top: Int = 10, w: Int = ViewGroup.LayoutParams.MATCH_PARENT) =
        LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(ctx, top) }

    /** Durum/gezinme cubuklarinin altina girmesin. */
    fun insets(root: View) {
        root.setOnApplyWindowInsetsListener { v, ins ->
            val b = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(ins)
                .getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(b.left, b.top, b.right, b.bottom); ins
        }
    }

    fun header(a: Activity, title: String, vararg actions: Pair<String, () -> Unit>): LinearLayout {
        val h = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val p = dp(a, 10); setPadding(p, p, p, p)
        }
        h.addView(headerBtn(a, "‹") { a.finish() })
        h.addView(text(a, title, 17f, Style.ACCENT, true).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(a, 10), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        for ((label, fn) in actions) h.addView(headerBtn(a, label, fn))
        return h
    }

    private fun headerBtn(ctx: Context, s: String, fn: () -> Unit) = TextView(ctx).apply {
        text = s; textSize = 19f; gravity = Gravity.CENTER; setTextColor(Style.TEXT)
        background = ctx.getDrawable(R.drawable.btn_bg)
        layoutParams = LinearLayout.LayoutParams(dp(ctx, 42), dp(ctx, 40)).apply { marginStart = dp(ctx, 6) }
        setOnClickListener { fn() }
    }

    fun dialog(ctx: Context) = AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)
}

/** Video analizi ana ekrani: video secimi, ilerleme, gecmis analizler. */
class ScanActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var progressCard: LinearLayout
    private lateinit var progressTitle: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var progressInfo: TextView
    private val qualityViews = ArrayList<TextView>()
    private var quality = ScanQuality.NORMAL
    private var lastListKey = ""
    private val listener: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Classes.load(this)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        L.tr = prefs.getString("lang", "tr") == "tr"
        quality = runCatching { ScanQuality.valueOf(prefs.getString("scanQuality", "")!!) }.getOrDefault(ScanQuality.NORMAL)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG) }
        Ui.insets(root)
        root.addView(Ui.header(this, L.t("VİDEO ANALİZİ", "VIDEO ANALYSIS")))
        val scroll = ScrollView(this)
        val body = Ui.vbox(this, 12)
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        // --- yeni analiz karti ---
        val card = Ui.vbox(this).apply { background = Ui.card(this@ScanActivity) }
        card.addView(Ui.text(this, L.t("Yeni analiz", "New analysis"), 16f, bold = true))
        card.addView(Ui.text(this, L.t(
            "Aksiyon kamerası veya telefon videosunu seç. Araçlar sayılır, plakalar okunur, aranan plakalar işaretlenir. Analiz arka planda sürer; ekranı kapatabilirsin. Birden fazla video seçebilirsin.",
            "Pick an action-cam or phone video. Vehicles are counted, plates are read and watched plates flagged. It runs in the background, so you can turn the screen off. You can pick several videos."
        ), 13f, Style.MUTED), Ui.lp(this, 6))
        card.addView(Ui.text(this, L.t("Kalite", "Quality"), 13f, Style.MUTED, true), Ui.lp(this, 12))
        val qRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (q in ScanQuality.entries) {
            val v = Ui.text(this, "", 13f).apply {
                gravity = Gravity.CENTER
                val p = Ui.dp(this@ScanActivity, 8); setPadding(p, p, p, p)
                setOnClickListener {
                    quality = q; prefs.edit().putString("scanQuality", q.name).apply(); paintQuality()
                }
                tag = q
            }
            qualityViews += v
            qRow.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = Ui.dp(this@ScanActivity, if (q == ScanQuality.DETAILED) 0 else 6)
            })
        }
        card.addView(qRow, Ui.lp(this, 6))
        paintQuality()
        card.addView(Ui.button(this, L.t("🎞  Video seç", "🎞  Pick video"), primary = true) { pick() }, Ui.lp(this, 14))
        body.addView(card)

        // --- ilerleme karti ---
        progressCard = Ui.vbox(this).apply { background = Ui.card(this@ScanActivity, Style.ACCENT); visibility = View.GONE }
        progressTitle = Ui.text(this, "", 15f, bold = true).apply { maxLines = 2 }
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        progressInfo = Ui.text(this, "", 13f, Style.MUTED)
        progressCard.addView(progressTitle)
        progressCard.addView(progressBar, Ui.lp(this, 8))
        progressCard.addView(progressInfo, Ui.lp(this, 6))
        progressCard.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(Ui.button(this@ScanActivity, L.t("Canlı rapor", "Live report")) {
                ScanBus.current?.let { openReport(it.id) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = Ui.dp(this@ScanActivity, 6) })
            addView(Ui.button(this@ScanActivity, L.t("Durdur", "Stop")) { ScanService.cancel(this@ScanActivity) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }, Ui.lp(this, 10))
        body.addView(progressCard, Ui.lp(this, 12))

        body.addView(Ui.text(this, L.t("Geçmiş analizler", "Past analyses"), 13f, Style.MUTED, true), Ui.lp(this, 18))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(list, Ui.lp(this, 4))

        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    /** Galeriden "Paylas -> Kiriko AI Radar" ile gelen videolar. */
    private fun handleShare(i: Intent?) {
        val uris = ArrayList<Uri>()
        when (i?.action) {
            Intent.ACTION_SEND -> stream(i)?.let { uris += it }
            Intent.ACTION_SEND_MULTIPLE -> streams(i)?.let { uris += it }
        }
        // gelistirici testi: adb push video /sdcard/Android/data/com.kiriko.aidetect/files/
        //   am start -n com.kiriko.aidetect/.ScanActivity --es scanfile video.mp4 [--es scanq FAST]
        i?.getStringExtra("scanfile")?.let { f ->
            uris += Uri.fromFile(java.io.File(getExternalFilesDir(null), f))
            i.getStringExtra("scanq")?.let { q -> runCatching { quality = ScanQuality.valueOf(q) } }
            i.removeExtra("scanfile")
        }
        if (uris.isEmpty()) return
        askNotifications()
        try {
            ScanService.start(this, uris, quality)
        } catch (e: SecurityException) {
            Toast.makeText(this, L.t("Videoya erişim izni yok. Uygulama içinden 'Video seç' ile dene.", "No access to the video. Try 'Pick video' in the app."), Toast.LENGTH_LONG).show()
            i?.action = null
            return
        }
        Toast.makeText(this, L.t("${uris.size} video analize alındı", "${uris.size} video(s) queued"), Toast.LENGTH_SHORT).show()
        i?.action = null
    }

    @Suppress("DEPRECATION")
    private fun stream(i: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun streams(i: Intent): List<Uri>? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)

    private fun paintQuality() {
        for (v in qualityViews) {
            val q = v.tag as ScanQuality
            val on = q == quality
            v.text = (if (L.tr) q.tr else q.en) + "\n" + L.t("${q.fps} kare/sn", "${q.fps} fps")
            v.setTextColor(if (on) Color.BLACK else Style.TEXT)
            v.background = GradientDrawable().apply {
                setColor(if (on) Style.ACCENT else 0xFF16264A.toInt()); cornerRadius = Ui.dp(this@ScanActivity, 10).toFloat()
            }
        }
    }

    private fun pick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(i, REQ_PICK)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK && resultCode == RESULT_OK && data != null) {
            val uris = ArrayList<Uri>()
            data.data?.let { uris += it }
            data.clipData?.let { cd -> for (k in 0 until cd.itemCount) cd.getItemAt(k).uri?.let { if (it !in uris) uris += it } }
            // raporda videoyu sonradan acabilmek icin kalici izin
            for (u in uris) runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            askNotifications()
            try { ScanService.start(this, uris, quality) } catch (e: SecurityException) {
                Toast.makeText(this, L.t("Videoya erişim izni yok", "No access to the video"), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 5)
        }
    }

    override fun onResume() {
        super.onResume()
        ScanBus.listen(listener)
        lastListKey = ""
        refresh()
    }

    override fun onPause() {
        ScanBus.unlisten(listener)
        super.onPause()
    }

    private fun refresh() {
        val cur = ScanBus.current
        if (cur == null) {
            progressCard.visibility = if (ScanBus.queued > 0) View.VISIBLE else View.GONE
            progressTitle.text = L.t("Hazırlanıyor…", "Preparing…")
            progressBar.isIndeterminate = true
            progressInfo.text = ""
        } else {
            progressCard.visibility = View.VISIBLE
            progressTitle.text = cur.name
            val frac = if (cur.durationMs > 0) cur.doneMs.toDouble() / cur.durationMs else 0.0
            progressBar.isIndeterminate = cur.durationMs <= 0 || cur.frames == 0
            progressBar.progress = (frac * 1000).toInt()
            val eta = if (frac > 0.02) ((cur.workMs / frac) * (1 - frac) / 1000).toLong() else -1
            val parts = ArrayList<String>()
            parts += "%d%%".format(Locale.US, (frac * 100).toInt()) + " · " + ScanStore.fmtTime(cur.doneMs) + " / " + ScanStore.fmtTime(cur.durationMs)
            parts += L.t("${cur.plates.size} plaka", "${cur.plates.size} plates") + " · " +
                L.t("${cur.counts.values.sum()} nesne", "${cur.counts.values.sum()} objects")
            if (eta >= 0) parts += L.t("Kalan ≈ ", "Remaining ≈ ") + ScanStore.fmtTime(eta * 1000)
            if (cur.plates.any { it.watched }) parts += L.t("🚨 Aranan plaka bulundu", "🚨 Watched plate found")
            if (ScanBus.queued > 0) parts += L.t("Sırada ${ScanBus.queued} video", "${ScanBus.queued} more queued")
            progressInfo.text = parts.joinToString("\n")
        }
        // gecmis listesi (sadece degisince yeniden ciz)
        val items = ScanStore.list(this).filter { it.id != cur?.id }
        val key = items.joinToString { it.id + it.status + it.plates.size }
        if (key == lastListKey) return
        lastListKey = key
        list.removeAllViews()
        if (items.isEmpty()) {
            list.addView(Ui.text(this, L.t("Henüz analiz yok.", "No analyses yet."), 14f, Style.MUTED), Ui.lp(this, 8))
        }
        val df = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.US)
        for (r in items) {
            val row = Ui.vbox(this, 12).apply {
                background = Ui.card(this@ScanActivity, if (r.plates.any { it.watched }) Style.RED else 0x661F7BE0)
                setOnClickListener { openReport(r.id) }
                setOnLongClickListener { confirmDelete(r); true }
            }
            row.addView(Ui.text(this, r.name, 15f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
            val status = when (r.status) {
                ScanResult.STATUS_DONE -> ""
                ScanResult.STATUS_CANCELLED -> L.t(" · yarıda kesildi", " · stopped")
                ScanResult.STATUS_ERROR -> L.t(" · hata", " · error")
                else -> L.t(" · tamamlanmadı", " · incomplete")
            }
            row.addView(Ui.text(this,
                df.format(Date(r.created)) + " · " + ScanStore.fmtTime(r.durationMs) + status, 12f, Style.MUTED), Ui.lp(this, 2))
            val watched = r.plates.count { it.watched }
            row.addView(Ui.text(this,
                L.t("${r.plates.size} plaka", "${r.plates.size} plates") + " · " +
                    L.t("${r.counts.values.sum()} nesne", "${r.counts.values.sum()} objects") +
                    if (watched > 0) L.t(" · 🚨 $watched aranan", " · 🚨 $watched watched") else "",
                13f, if (watched > 0) Style.RED else Style.TEXT), Ui.lp(this, 4))
            list.addView(row, Ui.lp(this, 8))
        }
    }

    private fun confirmDelete(r: ScanResult) {
        Ui.dialog(this).setTitle(L.t("Analiz silinsin mi?", "Delete analysis?"))
            .setMessage(r.name + "\n\n" + L.t("Rapor ve plaka kesitleri silinir. Video dosyasına dokunulmaz.", "The report and plate crops are deleted. The video file is not touched."))
            .setPositiveButton(L.t("Sil", "Delete")) { _, _ -> ScanStore.delete(this, r.id); lastListKey = ""; refresh() }
            .setNegativeButton(L.t("Vazgeç", "Cancel"), null).show()
    }

    private fun openReport(id: String) = startActivity(Intent(this, ReportActivity::class.java).putExtra("id", id))

    companion object { private const val REQ_PICK = 41 }
}
