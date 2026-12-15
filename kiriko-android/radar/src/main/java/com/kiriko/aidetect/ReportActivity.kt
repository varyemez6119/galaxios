package com.kiriko.aidetect

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import java.io.File

/** Bir video analizinin raporu: ozet, nesne sayilari, plaka listesi (kesit + zaman). */
class ReportActivity : Activity() {
    private lateinit var body: LinearLayout
    private lateinit var id: String
    private var lastKey = ""
    private var showAll = true
    private val listener: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Classes.load(this)
        L.tr = getSharedPreferences("settings", MODE_PRIVATE).getString("lang", "tr") == "tr"
        id = intent.getStringExtra("id") ?: run { finish(); return }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG) }
        Ui.insets(root)
        root.addView(Ui.header(this, L.t("RAPOR", "REPORT"), "⇪" to { share() }, "🗑" to { delete() }))
        val scroll = ScrollView(this)
        body = Ui.vbox(this, 12)
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        ScanBus.listen(listener)
        lastKey = ""
        render()
    }

    override fun onPause() {
        ScanBus.unlisten(listener)
        super.onPause()
    }

    private fun result(): ScanResult? = ScanBus.current?.takeIf { it.id == id } ?: ScanStore.load(this, id)

    private fun render() {
        val r = result() ?: run { finish(); return }
        val live = ScanBus.current?.id == id
        val key = "${r.status}|${r.plates.size}|${r.counts}|${r.doneMs / 5000}|$showAll"
        if (key == lastKey) return
        lastKey = key
        body.removeAllViews()

        // --- ozet ---
        val sum = Ui.vbox(this).apply { background = Ui.card(this@ReportActivity) }
        sum.addView(Ui.text(this, r.name, 16f, bold = true))
        val lines = ArrayList<String>()
        lines += L.t("Süre: ", "Length: ") + ScanStore.fmtTime(r.durationMs) +
            if (r.width > 0) " · ${r.width}×${r.height}" else ""
        lines += L.t("Kalite: ", "Quality: ") + (if (L.tr) r.quality.tr else r.quality.en) +
            " · " + L.t("${r.frames} kare incelendi", "${r.frames} frames checked")
        lines += L.t("Analiz süresi: ", "Analysis time: ") + ScanStore.fmtTime(r.workMs)
        when {
            live -> lines += L.t("⏳ Sürüyor: ", "⏳ Running: ") + ScanStore.fmtTime(r.doneMs) + " / " + ScanStore.fmtTime(r.durationMs)
            r.status == ScanResult.STATUS_CANCELLED -> lines += L.t("Yarıda kesildi: ", "Stopped at ") + ScanStore.fmtTime(r.doneMs)
            r.status == ScanResult.STATUS_ERROR -> lines += L.t("Hata: ", "Error: ") + (r.error ?: "?")
            r.status == ScanResult.STATUS_RUNNING -> lines += L.t("Tamamlanmadı (uygulama kapandı)", "Incomplete (app was closed)")
        }
        sum.addView(Ui.text(this, lines.joinToString("\n"), 13f, Style.MUTED), Ui.lp(this, 6))
        body.addView(sum)

        // --- nesne sayilari ---
        val counts = r.counts.entries.sortedByDescending { it.value }
        if (counts.isNotEmpty()) {
            val c = Ui.vbox(this).apply { background = Ui.card(this@ReportActivity) }
            c.addView(Ui.text(this, L.t("Görülen nesneler (yaklaşık)", "Objects seen (approx.)"), 15f, bold = true))
            for ((name, n) in counts) {
                val idx = Classes.indexOf(name)
                val label = if (idx >= 0) L.rowName(idx) else name
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(Ui.text(this, Style.iconFor(name) + "  " + label, 14f),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(Ui.text(this, n.toString(), 15f, Style.colorFor(name), true))
                c.addView(row, Ui.lp(this, 6))
            }
            body.addView(c, Ui.lp(this, 10))
        }

        // --- plakalar ---
        val watched = r.plates.count { it.watched }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(Ui.text(this, L.t("Plakalar (${r.plates.size})", "Plates (${r.plates.size})"), 15f, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (watched > 0) {
            head.addView(Ui.text(this, if (showAll) L.t("Sadece aranan", "Watched only") else L.t("Tümü", "All"), 13f, Style.ACCENT, true).apply {
                setPadding(Ui.dp(this@ReportActivity, 8), Ui.dp(this@ReportActivity, 6), 0, Ui.dp(this@ReportActivity, 6))
                setOnClickListener { showAll = !showAll; render() }
            })
        }
        body.addView(head, Ui.lp(this, 16))
        if (r.plates.isEmpty()) {
            body.addView(Ui.text(this, if (live) L.t("Henüz plaka okunmadı…", "No plates read yet…") else L.t(
                "Plaka okunamadı. Plakalar küçük veya bulanıksa 'Detaylı' kaliteyi dene.",
                "No plates read. If plates are small or blurry, try 'Detailed' quality."), 13f, Style.MUTED), Ui.lp(this, 6))
        }
        for (p in r.plates.filter { showAll || it.watched }) body.addView(plateRow(r, p), Ui.lp(this, 8))
        if (r.plates.isNotEmpty()) {
            body.addView(Ui.text(this, L.t("Bir plakaya dokun: video o andan oynar.", "Tap a plate to play the video from that moment."), 12f, Style.MUTED).apply {
                gravity = Gravity.CENTER
            }, Ui.lp(this, 12))
        }
    }

    private fun plateRow(r: ScanResult, p: ScanPlate): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val pd = Ui.dp(this@ReportActivity, 10); setPadding(pd, pd, pd, pd)
            background = Ui.card(this@ReportActivity, if (p.watched) Style.RED else 0x661F7BE0)
            setOnClickListener { play(r, p.firstMs) }
        }
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { setColor(0xFF16264A.toInt()); cornerRadius = Ui.dp(this@ReportActivity, 8).toFloat() }
            clipToOutline = true
            p.thumb?.let { t -> BitmapFactory.decodeFile(File(r.dir(this@ReportActivity), t).path)?.let { setImageBitmap(it) } }
        }
        row.addView(img, LinearLayout.LayoutParams(Ui.dp(this, 96), Ui.dp(this, 72)))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(this@ReportActivity, 12), 0, 0, 0) }
        // TR plakasi gibi: mavi serit + beyaz zemin
        val plate = TextView(this).apply {
            text = p.text; textSize = 17f; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.BLACK)
            val pd = Ui.dp(this@ReportActivity, 4)
            setPadding(pd * 3, pd, pd * 2, pd)
            background = android.graphics.drawable.LayerDrawable(arrayOf(
                GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = pd.toFloat(); setStroke(1, Color.BLACK) },
                GradientDrawable().apply { setColor(0xFF1446A0.toInt()); cornerRadii = floatArrayOf(pd.toFloat(), pd.toFloat(), 0f, 0f, 0f, 0f, pd.toFloat(), pd.toFloat()) },
            )).apply { setLayerWidth(1, pd * 2) }
        }
        col.addView(plate, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val idx = Classes.indexOf(p.vehicle)
        val veh = if (idx >= 0) L.cap(L.name(idx)) else p.vehicle
        val time = ScanStore.fmtTime(p.firstMs) + if (p.lastMs - p.firstMs >= 1000) "–" + ScanStore.fmtTime(p.lastMs) else ""
        col.addView(Ui.text(this, "${Style.iconFor(p.vehicle)} $veh · ⏱ $time", 13f), Ui.lp(this, 4))
        val extra = L.t("${p.reads} okuma", "${p.reads} reads") + (if (!p.turkish) L.t(" · yabancı/özel", " · foreign/other") else "") +
            if (p.watched) L.t(" · 🚨 ARANAN", " · 🚨 WATCHED") else ""
        col.addView(Ui.text(this, extra, 12f, if (p.watched) Style.RED else Style.MUTED, p.watched), Ui.lp(this, 2))
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    /** Videoyu uygulama icinde, plakanin goruldugu andan biraz once oynatir. */
    private fun play(r: ScanResult, ms: Long) {
        val d = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val v = VideoView(this)
        frame.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        val label = Ui.text(this, "⏱ " + ScanStore.fmtTime(ms), 14f, Color.WHITE, true).apply {
            setBackgroundColor(0x99000000.toInt()); setPadding(20, 10, 20, 10)
        }
        frame.addView(label, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            topMargin = Ui.dp(this@ReportActivity, 40); marginStart = Ui.dp(this@ReportActivity, 12)
        })
        d.setContentView(frame)
        val mc = MediaController(this)
        mc.setAnchorView(v)
        v.setMediaController(mc)
        v.setOnPreparedListener { mp ->
            mp.seekTo((ms - 1500).coerceAtLeast(0).toInt())
            v.start()
            mc.show(3000)
        }
        v.setOnErrorListener { _, _, _ ->
            Toast.makeText(this, L.t("Video açılamadı (taşınmış veya silinmiş olabilir).", "Can't open the video (moved or deleted?)."), Toast.LENGTH_LONG).show()
            d.dismiss(); true
        }
        try { v.setVideoURI(Uri.parse(r.uri)) } catch (_: Exception) { d.dismiss(); return }
        d.setOnDismissListener { v.stopPlayback() }
        d.show()
    }

    private fun share() {
        val r = result() ?: return
        if (r.plates.isEmpty()) {
            Toast.makeText(this, L.t("Paylaşılacak plaka yok", "No plates to share"), Toast.LENGTH_SHORT).show(); return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Kiriko AI Radar - " + r.name)
            putExtra(Intent.EXTRA_TEXT, ScanStore.csv(r, L.tr))
        }
        startActivity(Intent.createChooser(send, L.t("Paylaş", "Share")))
    }

    private fun delete() {
        if (ScanBus.current?.id == id) {
            Toast.makeText(this, L.t("Önce analizi durdur", "Stop the analysis first"), Toast.LENGTH_SHORT).show(); return
        }
        Ui.dialog(this).setTitle(L.t("Analiz silinsin mi?", "Delete analysis?"))
            .setMessage(L.t("Rapor ve plaka kesitleri silinir. Video dosyasına dokunulmaz.", "The report and plate crops are deleted. The video file is not touched."))
            .setPositiveButton(L.t("Sil", "Delete")) { _, _ -> ScanStore.delete(this, id); finish() }
            .setNegativeButton(L.t("Vazgeç", "Cancel"), null).show()
    }

}
