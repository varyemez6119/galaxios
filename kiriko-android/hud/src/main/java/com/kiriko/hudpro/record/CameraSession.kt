package com.kiriko.hudpro.record

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.PorterDuff
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.view.Display
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.effects.OverlayEffect
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.kiriko.hudpro.hud.HudLayout
import com.kiriko.hudpro.hud.HudRenderer
import com.kiriko.hudpro.hud.HudSensors
import com.kiriko.hudpro.hud.TelemetryRecorder
import com.kiriko.hudpro.ui.cameraFovDeg
import com.kiriko.hudpro.ui.granted
import com.kiriko.hudpro.ui.saveBitmapToGallery
import com.kiriko.hudpro.ui.timestampName
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Uygulama boyunca yaşayan kamera oturumu. Kamera, ekrana değil bu nesnenin kendi yaşam döngüsüne bağlıdır:
 * kamera ekranı açıkken veya kayıt sürerken açık kalır. Böylece ekran kapansa ya da uygulamadan çıkılsa bile
 * (RecordingService ön planda tuttuğu sürece) video kaydı kesilmez.
 *
 * HUD, OverlayEffect ile her karenin üstüne çizilir; önizleme ve video HUD'u içerir. Fotoğraf tam çözünürlükte
 * ImageCapture ile çekilip HUD üstüne çizilir.
 */
@SuppressLint("StaticFieldLeak") // Yalnızca uygulama context'i tutulur.
object CameraSession : LifecycleOwner {
    private val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.CREATED }
    override val lifecycle: Lifecycle get() = registry

    val layout = AtomicReference<HudLayout>()
    var ready by mutableStateOf(false)
    var recording by mutableStateOf(false)
    var capturing by mutableStateOf(false)
    var effectActive by mutableStateOf(true)
    var message by mutableStateOf<String?>(null)
    var recordingStartedAt by mutableStateOf(0L)

    private var app: Context? = null
    private var provider: ProcessCameraProvider? = null
    private var previewView: PreviewView? = null
    private var preview: Preview? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var imageCapture: ImageCapture? = null
    private var activeRecording: Recording? = null
    private var telemetry: TelemetryRecorder? = null
    private var effect: OverlayEffect? = null
    private var boundRotation = -1
    private var bound = false
    private val thread = HandlerThread("hud-overlay").apply { start() }
    private val photoExecutor = Executors.newSingleThreadExecutor()
    private var renderer = HudRenderer()

    fun isRecording() = activeRecording != null || recording

    /** Kamera ekranı görünür olduğunda önizlemeyi bağlar; kamera kapalıysa açar. */
    fun attach(context: Context, view: PreviewView) {
        val appContext = context.applicationContext
        if (app == null) renderer = HudRenderer().apply { fovLongDeg = cameraFovDeg(appContext) }
        app = appContext
        previewView = view
        registry.currentState = Lifecycle.State.RESUMED
        val existing = provider
        if (existing == null) {
            val future = ProcessCameraProvider.getInstance(appContext)
            future.addListener({
                val cameraProvider = runCatching { future.get() }.getOrNull()
                if (cameraProvider == null) {
                    message = "Kamera başlatılamadı."
                    return@addListener
                }
                provider = cameraProvider
                if (previewView != null || isRecording()) bindUseCases(cameraProvider)
            }, ContextCompat.getMainExecutor(appContext))
        } else if (!bound) {
            bindUseCases(existing)
        } else {
            preview?.surfaceProvider = view.surfaceProvider
            updateRotation()
        }
    }

    /** Ekran gizlenince: kayıt yoksa kamerayı kapatır; kayıt varsa yalnızca önizlemeyi ayırır. */
    fun detach(view: PreviewView) {
        if (previewView !== view) return
        previewView = null
        preview?.surfaceProvider = null
        if (!isRecording()) close()
    }

    private fun close() {
        runCatching { provider?.unbindAll() }
        effect?.close()
        effect = null
        bound = false
        ready = false
        registry.currentState = Lifecycle.State.CREATED
    }

    private fun displayRotation(): Int {
        val context = app ?: return Surface.ROTATION_0
        return (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
    }

    private fun bindUseCases(cameraProvider: ProcessCameraProvider) {
        val rotation = displayRotation()
        boundRotation = rotation
        val selector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).build()
        val previewUseCase = Preview.Builder().setResolutionSelector(selector).setTargetRotation(rotation).build()
        previewUseCase.surfaceProvider = previewView?.surfaceProvider
        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
            .build()
        val video = VideoCapture.Builder(recorder).setTargetRotation(rotation).build()
        val photo = ImageCapture.Builder().setResolutionSelector(selector).setTargetRotation(rotation)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
        preview = previewUseCase
        videoCapture = video

        fun newEffect() = OverlayEffect(
            CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE, 0, Handler(thread.looper)
        ) { error -> message = "HUD efekti hatası: ${error.message}" }.apply {
            setOnDrawListener { frame ->
                val current = layout.get()
                val canvas = frame.overlayCanvas
                canvas.drawColor(AndroidColor.TRANSPARENT, PorterDuff.Mode.CLEAR)
                if (current != null) drawUpright(canvas, frame.cropRect, frame.rotationDegrees, current)
                true
            }
        }

        // Sırayla dene: tam çözünürlük foto + efekt, sadece efekt, efektsiz.
        val attempts: List<Pair<List<UseCase>, Boolean>> = listOf(
            listOf(previewUseCase, video, photo) to true,
            listOf(previewUseCase, video) to true,
            listOf(previewUseCase, video, photo) to false,
            listOf(previewUseCase, video) to false
        )
        effect?.close()
        effect = null
        for ((useCases, withEffect) in attempts) {
            val overlay = if (withEffect) newEffect() else null
            try {
                cameraProvider.unbindAll()
                val group = UseCaseGroup.Builder().apply {
                    useCases.forEach { addUseCase(it) }
                    overlay?.let { addEffect(it) }
                }.build()
                cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, group)
                effect = overlay
                effectActive = withEffect
                imageCapture = if (photo in useCases) photo else null
                if (!withEffect) message = "Bu cihazda HUD videoya gömülemiyor; yalnızca ekranda gösterilecek."
                bound = true
                ready = true
                return
            } catch (_: Exception) {
                overlay?.close()
            }
        }
        message = "Kamera açılamadı."
    }

    /**
     * HUD efektinin tamponu bağlanma anındaki yöne göre sabitlenir; bu yüzden telefon dönünce (kayıt yokken)
     * kamera yeni yönle yeniden bağlanır. Kayıt sürerken video başladığı yönde devam eder.
     */
    fun updateRotation() {
        if (isRecording() || previewView == null) return
        val cameraProvider = provider ?: return
        if (displayRotation() == boundRotation) return
        bindUseCases(cameraProvider)
    }

    /** Tampon sensör yönünde olabilir; HUD'u kare dikleştirildiğinde düz görünecek şekilde döndürerek çizer. */
    private fun drawUpright(canvas: Canvas, crop: Rect, rotation: Int, current: HudLayout) {
        val w = crop.width().toFloat()
        val h = crop.height().toFloat()
        val sideways = rotation % 180 != 0
        val uprightW = if (sideways) h else w
        val uprightH = if (sideways) w else h
        canvas.save()
        canvas.translate(crop.exactCenterX(), crop.exactCenterY())
        canvas.rotate(-rotation.toFloat())
        canvas.translate(-uprightW / 2, -uprightH / 2)
        renderer.drawLayout(canvas, uprightW, uprightH, current, HudSensors.state.value)
        canvas.restore()
    }

    @SuppressLint("MissingPermission")
    fun startRecording() {
        val context = app ?: return
        val video = videoCapture ?: return
        if (activeRecording != null) return
        val name = timestampName("KirikoHUD")
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$name.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/KirikoHUD")
            }
        }
        val options = MediaStoreOutputOptions.Builder(context.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values).build()
        var pending = video.output.prepareRecording(context, options)
        if (context.granted(Manifest.permission.RECORD_AUDIO)) pending = pending.withAudioEnabled()
        val recorder = TelemetryRecorder(context, name)
        // Servis, kayıt başlamadan ön plana geçmeli ki kamera/mikrofon arka planda da açık kalabilsin.
        RecordingService.startVideo(context)
        activeRecording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    recording = true
                    recordingStartedAt = System.currentTimeMillis()
                    telemetry = recorder.also { it.start() }
                    RecordingService.startVideo(context)
                }
                is VideoRecordEvent.Finalize -> {
                    recording = false
                    activeRecording = null
                    val ride = telemetry?.stop()
                    telemetry = null
                    message = if (event.hasError() && event.error != VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE)
                        "Video kaydedilemedi (hata ${event.error})."
                    else "Video kaydedildi: Movies/KirikoHUD" + if (ride != null) "\nSürüş verisi: Sürüş Kayıtları" else ""
                    RecordingService.videoFinished(context)
                    if (previewView == null) close() else updateRotation()
                }
            }
        }
    }

    fun stopRecording() {
        activeRecording?.stop()
        activeRecording = null
    }

    fun takePhoto() {
        val capture = imageCapture
        if (capture == null) {
            previewPhoto()
            return
        }
        val context = app ?: return
        capturing = true
        val snapshot = HudSensors.state.value
        val current = layout.get()
        val fov = renderer.fovLongDeg
        capture.targetRotation = displayRotation()
        capture.takePicture(photoExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val ok = runCatching {
                    val bitmap = upright(image)
                    if (current != null) {
                        HudRenderer().apply { fovLongDeg = fov }.drawLayout(
                            Canvas(bitmap), bitmap.width.toFloat(), bitmap.height.toFloat(), current, snapshot
                        )
                    }
                    saveBitmapToGallery(context, bitmap)
                }.getOrDefault(false)
                image.close()
                ContextCompat.getMainExecutor(context).execute {
                    capturing = false
                    message = if (ok) "Fotoğraf kaydedildi (tam çözünürlük): Pictures/KirikoHUD" else "Fotoğraf kaydedilemedi."
                }
            }

            override fun onError(exception: ImageCaptureException) {
                ContextCompat.getMainExecutor(context).execute {
                    capturing = false
                    previewPhoto()
                }
            }
        })
    }

    private fun upright(image: ImageProxy): Bitmap {
        val raw = image.toBitmap()
        val degrees = image.imageInfo.rotationDegrees
        if (degrees == 0) return raw.copy(Bitmap.Config.ARGB_8888, true)
        val matrix = android.graphics.Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true).copy(Bitmap.Config.ARGB_8888, true)
    }

    /** Yedek yol: HUD'lu önizleme karesini kaydeder. */
    private fun previewPhoto() {
        val context = app ?: return
        val view = previewView ?: return
        val full = view.bitmap
        if (full == null) {
            message = "Fotoğraf alınamadı."
            return
        }
        val bitmap = cropToContent(full)
        if (!effectActive) {
            layout.get()?.let {
                HudRenderer().drawLayout(Canvas(bitmap), bitmap.width.toFloat(), bitmap.height.toFloat(), it, HudSensors.state.value)
            }
        }
        val ok = saveBitmapToGallery(context, bitmap)
        message = if (ok) "Fotoğraf kaydedildi: Pictures/KirikoHUD" else "Fotoğraf kaydedilemedi."
    }

    /** FIT_CENTER önizlemenin kenarlarındaki siyah bantları atar; yalnızca kamera karesi kalır. */
    private fun cropToContent(full: Bitmap): Bitmap {
        val info = preview?.resolutionInfo ?: return full
        val sideways = info.rotationDegrees % 180 != 0
        val contentW = if (sideways) info.resolution.height else info.resolution.width
        val contentH = if (sideways) info.resolution.width else info.resolution.height
        if (contentW <= 0 || contentH <= 0) return full
        val scale = minOf(full.width.toFloat() / contentW, full.height.toFloat() / contentH)
        val w = (contentW * scale).toInt().coerceIn(1, full.width)
        val h = (contentH * scale).toInt().coerceIn(1, full.height)
        return Bitmap.createBitmap(full, (full.width - w) / 2, (full.height - h) / 2, w, h).copy(Bitmap.Config.ARGB_8888, true)
    }
}
