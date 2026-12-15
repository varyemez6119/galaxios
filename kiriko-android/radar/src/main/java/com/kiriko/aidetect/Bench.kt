package com.kiriko.aidetect

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log

/** Gelistirici testi: adb shell am start -n com.kiriko.aidetect/.MainActivity --ez bench true */
object Bench {
    /** adb shell am start ... --ez platetest true */
    fun plateTest() {
        val cases = listOf("34 ABC 123", "34ABC123", "06 Z 1234", "O6 AB 12O", "TR 35 KL 4521", "34 A8C 123", "ASUS TUF", "07 BS 05", "81 QX 123", "1234", "54AIL", "54ARS", "54AIL801", "54 ARS 491", "B AB 1234")
        for (c in cases) Log.i("AIPlate", "parse '%s' -> %s".format(c, PlateReader.parse(c)))
        // ML Kit ile sentetik plaka resmi oku
        val b = Bitmap.createBitmap(520, 120, Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(b)
        cv.drawColor(Color.WHITE)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 82f; typeface = android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD)
        }
        p.color = Color.rgb(20, 70, 160); cv.drawRect(0f, 0f, 50f, 120f, p)
        p.color = Color.BLACK; cv.drawText("16 KR 2026", 70f, 90f, p)
        val ocr = com.google.mlkit.vision.text.TextRecognition.getClient(com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS)
        val t0 = System.nanoTime()
        val res = com.google.android.gms.tasks.Tasks.await(ocr.process(com.google.mlkit.vision.common.InputImage.fromBitmap(b, 0)))
        Log.i("AIPlate", "ocr '%s' -> %s in %.0f ms".format(res.text.replace("\n", " | "), PlateReader.parse(res.text), (System.nanoTime() - t0) / 1e6))
        // Iki satirli motosiklet plakasi: "54 AIL" / "801"
        val m = Bitmap.createBitmap(300, 230, Bitmap.Config.ARGB_8888)
        val mc = android.graphics.Canvas(m)
        mc.drawColor(Color.WHITE)
        p.textSize = 78f; p.color = Color.BLACK
        mc.drawText("54 AIL", 30f, 95f, p); mc.drawText("801", 80f, 200f, p)
        val r2 = com.google.android.gms.tasks.Tasks.await(ocr.process(com.google.mlkit.vision.common.InputImage.fromBitmap(m, 0)))
        val lines = r2.textBlocks.flatMap { it.lines }.map { it.text to it.boundingBox }
        val best = PlateReader.candidates(lines).mapNotNull { PlateReader.parse(it) }
            .maxByOrNull { (if (it.second) 100 else 0) + it.first.length }
        Log.i("AIPlate", "moto ocr '%s' -> %s".format(r2.text.replace("\n", " | "), best))
        Log.i("AIPlate", "DONE")
    }

    fun run(ctx: Context, backend: String? = null) {
        val backends = backend?.let { listOf(Backend.valueOf(it)) } ?: listOf(Backend.XNNPACK)
        val bmp = Bitmap.createBitmap(480, 640, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
        val models = ctx.assets.list("")!!.filter { it.endsWith(".onnx") }
        for (m in models) for (sz in listOf(320, 416)) for (b in backends) {
            try {
                val tl = System.nanoTime()
                Detector(ctx, m, b, sz).use { d ->
                    val load = (System.nanoTime() - tl) / 1e6
                    repeat(5) { d.detect(bmp, 0.4f) }
                    var pre = 0f; var inf = 0f; var post = 0f
                    val n = 30
                    repeat(n) { d.detect(bmp, 0.4f); pre += d.lastPreMs; inf += d.lastInferMs; post += d.lastPostMs }
                    Log.i("AIBench", "%s@%d %s load=%.0fms pre=%.1f infer=%.1f post=%.1f".format(m, sz, b, load, pre / n, inf / n, post / n))
                }
            } catch (e: Throwable) {
                Log.i("AIBench", "$m $b FAILED: ${e.message}")
            }
        }
        Log.i("AIBench", "DONE")
    }
}
