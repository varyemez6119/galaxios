package com.kiriko.aidetect

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.Surface
import android.view.View
import androidx.camera.view.PreviewView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Kamera + kutular + istatistik panelini tek bir kareye cizer (foto ve video icin ortak). */
class Composer(private val preview: PreviewView, private val overlay: View, private val stats: View) {
    private val bg = Color.parseColor("#070D1C")

    /** width'e gore cikti boyutu; yukseklikler 16'nin katina yuvarlanir (video kodlayici icin). */
    fun sizeFor(width: Int): Pair<Int, Int> {
        val camH = r16(width * preview.height / preview.width.coerceAtLeast(1))
        val stH = r16(width * stats.height / stats.width.coerceAtLeast(1))
        return width to camH + stH
    }

    fun draw(canvas: Canvas, width: Int, frame: Bitmap?) {
        canvas.drawColor(bg)
        val s = width.toFloat() / preview.width
        val camH = r16(width * preview.height / preview.width.coerceAtLeast(1))
        canvas.save()
        canvas.scale(s, s)
        if (frame != null) canvas.drawBitmap(frame, 0f, 0f, null)
        overlay.draw(canvas)
        canvas.restore()

        val ss = width.toFloat() / stats.width
        canvas.save()
        canvas.translate(0f, camH.toFloat())
        canvas.scale(ss, ss)
        stats.draw(canvas)
        canvas.restore()
    }

    fun snapshot(width: Int): Bitmap {
        val (w, h) = sizeFor(width)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val frame = preview.bitmap
        draw(Canvas(out), width, frame)
        frame?.recycle()
        return out
    }

    private fun r16(v: Int) = ((v + 15) / 16) * 16
}

object Gallery {
    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    fun savePhoto(ctx: Context, bmp: Bitmap): String {
        val name = "KirikoRadar_${stamp()}.jpg"
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/KirikoRadar")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)!!
            ctx.contentResolver.openOutputStream(uri)!!.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        } else {
            val f = File(ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES), name)
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        }
        return "Pictures/KirikoRadar/$name"
    }

    class VideoTarget(val pfd: ParcelFileDescriptor?, val file: File?, val uri: Uri?, val label: String)

    fun newVideo(ctx: Context): VideoTarget {
        val name = "KirikoRadar_${stamp()}.mp4"
        return if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/KirikoRadar")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)!!
            VideoTarget(ctx.contentResolver.openFileDescriptor(uri, "rw"), null, uri, "Movies/KirikoRadar/$name")
        } else {
            val f = File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES), name)
            VideoTarget(null, f, null, f.absolutePath)
        }
    }

    fun finishVideo(ctx: Context, t: VideoTarget, keep: Boolean) {
        t.pfd?.close()
        val uri = t.uri ?: run { if (!keep) t.file?.delete(); return }
        if (keep) {
            ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        } else {
            ctx.contentResolver.delete(uri, null, null)
        }
    }
}

/** Composer ciktisini MediaRecorder yuzeyine yazarak MP4 kaydeder. */
class DashboardRecorder(private val ctx: Context, private val composer: Composer, private val width: Int = 720) {
    private var recorder: MediaRecorder? = null
    private var surface: Surface? = null
    private var target: Gallery.VideoTarget? = null
    private var frames = 0
    var startedAt = 0L; private set
    val isRecording get() = recorder != null

    fun start() {
        val (w, h) = composer.sizeFor(width)
        val t = Gallery.newVideo(ctx)
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            if (t.pfd != null) r.setOutputFile(t.pfd.fileDescriptor) else r.setOutputFile(t.file!!.absolutePath)
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            r.setVideoSize(w, h)
            r.setVideoFrameRate(30)
            r.setVideoEncodingBitRate(8_000_000)
            r.prepare()
            r.start()
        } catch (e: Exception) {
            r.release()
            Gallery.finishVideo(ctx, t, false)
            throw e
        }
        recorder = r; surface = r.surface; target = t; frames = 0
        startedAt = System.currentTimeMillis()
    }

    /** Her yeni tespit sonucunda UI thread'den cagrilir. */
    fun writeFrame() {
        val s = surface ?: return
        val canvas = try { s.lockHardwareCanvas() } catch (_: Exception) { return }
        try {
            composer.draw(canvas, width, currentFrame)
            frames++
        } finally {
            s.unlockCanvasAndPost(canvas)
        }
    }

    /** Son kamera karesi (PreviewView.getBitmap) - MainActivity gunceller. */
    var currentFrame: Bitmap? = null

    /** @return galeri yolu veya null (bos kayit) */
    fun stop(): String? {
        val r = recorder ?: return null
        val t = target!!
        var ok = frames > 0
        try { r.stop() } catch (_: Exception) { ok = false }
        r.release()
        surface?.release()
        recorder = null; surface = null; target = null
        Gallery.finishVideo(ctx, t, ok)
        return if (ok) t.label else null
    }
}
