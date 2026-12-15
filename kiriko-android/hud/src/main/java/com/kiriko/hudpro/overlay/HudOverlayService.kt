package com.kiriko.hudpro.overlay

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.kiriko.hudpro.MainActivity
import com.kiriko.hudpro.R
import com.kiriko.hudpro.hud.ActiveLayout
import com.kiriko.hudpro.hud.HudLayout
import com.kiriko.hudpro.hud.HudRenderer
import com.kiriko.hudpro.hud.HudSensors
import com.kiriko.hudpro.hud.HudStore
import com.kiriko.hudpro.hud.OVERLAY_ASPECT
import com.kiriko.hudpro.hud.Settings as HudSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Diğer uygulamaların üstünde çalışan HUD penceresi. */
class HudOverlayService : LifecycleService() {
    companion object {
        val running = MutableStateFlow(false)
        val locked = MutableStateFlow(false)
        private const val ACTION_STOP = "stop"
        private const val ACTION_TOGGLE_LOCK = "lock"
        private const val ACTION_TOGGLE_MODE = "mode"
        private const val CHANNEL = "hud_overlay"
        private const val NOTIFICATION_ID = 7

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, HudOverlayService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, HudOverlayService::class.java).setAction(ACTION_STOP))
        }

        fun toggleLock(context: Context) {
            context.startService(Intent(context, HudOverlayService::class.java).setAction(ACTION_TOGGLE_LOCK))
        }
    }

    private lateinit var windowManager: WindowManager
    private lateinit var store: HudStore
    private var view: OverlayView? = null
    private lateinit var params: WindowManager.LayoutParams
    /** true: tam ekran (dokunulmaz, dokunuşlar alta geçer), false: taşınabilir sade pencere. */
    private var fullScreen = false

    override fun onCreate() {
        super.onCreate()
        store = HudStore(this)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        startInForeground()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        HudSensors.acquire(this)
        HudSettings.load(this)
        fullScreen = HudSettings.flow.value.overlayFullScreen
        addWindow()
        running.value = true
        lifecycleScope.launch { HudSensors.state.collect { view?.postInvalidateOnAnimation() } }
        lifecycleScope.launch { ActiveLayout.flow.collect { view?.postInvalidateOnAnimation() } }
        lifecycleScope.launch {
            HudSettings.flow.collect { settings ->
                view?.keepScreenOn = settings.overlayKeepScreenOn
                // Uygulamadan mod değiştirilirse pencereyi yeni modda yeniden kur.
                if (settings.overlayFullScreen != fullScreen) {
                    fullScreen = settings.overlayFullScreen
                    rebuildWindow()
                }
            }
        }
    }

    private fun rebuildWindow() {
        view?.let { runCatching { windowManager.removeView(it) } }
        view = null
        locked.value = false
        addWindow()
        updateNotification()
    }

    /** Telefon dönünce pencereyi yeni ekran oranına göre boyutlandırır ve ekranın içinde tutar. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (fullScreen) return
        val overlay = view ?: return
        applyScale(store.overlayScale)
        val (sw, sh) = screenSize()
        params.x = params.x.coerceIn(-params.width / 2, sw - params.width / 2)
        params.y = params.y.coerceIn(0, (sh - params.height / 2).coerceAtLeast(0))
        windowManager.updateViewLayout(overlay, params)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> stopSelf()
            ACTION_TOGGLE_LOCK -> setLocked(!locked.value)
            ACTION_TOGGLE_MODE -> HudSettings.update(this) { it.copy(overlayFullScreen = !it.overlayFullScreen) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        view?.let { runCatching { windowManager.removeView(it) } }
        view = null
        if (running.value) HudSensors.release()
        running.value = false
        locked.value = false
        super.onDestroy()
    }

    private fun currentLayout(): HudLayout = ActiveLayout.flow.value ?: store.activeLayout()

    private fun screenSize(): Pair<Int, Int> {
        val metrics = resources.displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun applyScale(scale: Float) {
        // Sade overlay tasarımı sabit en/boy oranında; boyut ekranın kısa kenarına göre.
        val (sw, sh) = screenSize()
        params.width = (minOf(sw, sh) * scale * 1.6f).roundToInt()
        params.height = (params.width / OVERLAY_ASPECT).roundToInt()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addWindow() {
        if (fullScreen) {
            // Tam ekran: tüm ekranı kaplayan, dokunulmaz HUD. Android 12+ dokunuşları alta geçirmek için opaklık <= 0.8 ister.
            params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                alpha = .8f
            }
            val overlay = OverlayView(this)
            view = overlay
            windowManager.addView(overlay, params)
            return
        }
        params = WindowManager.LayoutParams(
            0, 0,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = store.overlayX
            y = store.overlayY
        }
        applyScale(store.overlayScale)
        val overlay = OverlayView(this)
        view = overlay
        windowManager.addView(overlay, params)
    }

    private fun setLocked(value: Boolean) {
        if (fullScreen) return
        val overlay = view ?: return
        locked.value = value
        params.flags = if (value) params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        else params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        // Android 12+: dokunuşların alttaki uygulamaya geçebilmesi için pencere opaklığı en fazla 0.8 olmalı.
        params.alpha = if (value) .8f else 1f
        windowManager.updateViewLayout(overlay, params)
        overlay.invalidate()
        updateNotification()
    }

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Ekran üstü HUD", NotificationManager.IMPORTANCE_LOW))
        }
        val type = if (Build.VERSION.SDK_INT >= 29) {
            val location = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            if (location) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            else if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        } else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, HudOverlayService::class.java).setAction(ACTION_STOP), flags)
        val lock = PendingIntent.getService(this, 2,
            Intent(this, HudOverlayService::class.java).setAction(ACTION_TOGGLE_LOCK), flags)
        val mode = PendingIntent.getService(this, 3,
            Intent(this, HudOverlayService::class.java).setAction(ACTION_TOGGLE_MODE), flags)
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (fullScreen) "Kiriko HUD tam ekran" else "Kiriko HUD ekran üstünde")
            .setContentText(when {
                fullScreen -> "Dokunuşlar alttaki uygulamaya geçer"
                locked.value -> "Kilitli: dokunuşlar alttaki uygulamaya geçer"
                else -> "Sürükle: taşı · İki parmak: boyut · Çift dokun: kilitle"
            })
            .setContentIntent(open)
            .setOngoing(true)
        if (!fullScreen) builder.addAction(0, if (locked.value) "Kilidi aç" else "Kilitle", lock)
        return builder
            .addAction(0, if (fullScreen) "Pencereye geç" else "Tam ekran", mode)
            .addAction(0, "Kapat", stop)
            .build()
    }

    @SuppressLint("ViewConstructor")
    private inner class OverlayView(context: Context) : View(context) {
        private val renderer = HudRenderer()
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = 0x668ADFFF
        }
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var scaling = false

        private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                scaling = true
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val scale = (store.overlayScale * detector.scaleFactor).coerceIn(.2f, .62f)
                store.overlayScale = scale
                applyScale(scale)
                windowManager.updateViewLayout(this@OverlayView, params)
                return true
            }
        })

        private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                setLocked(true)
                return true
            }
        })

        override fun onDraw(canvas: Canvas) {
            val layout = currentLayout()
            if (fullScreen) {
                // Tam ekran: temanın normal (dikey/yatay) tasarımı, kamera ekranındakiyle aynı.
                renderer.drawLayout(canvas, width.toFloat(), height.toFloat(), layout, HudSensors.state.value)
                return
            }
            renderer.drawLayout(canvas, width.toFloat(), height.toFloat(), layout, HudSensors.state.value,
                widgets = layout.overlayWidgetsOrDefault())
            if (!locked.value) canvas.drawRect(1.5f, 1.5f, width - 1.5f, height - 1.5f, border)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            scaleDetector.onTouchEvent(event)
            gestures.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    scaling = false
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                }
                MotionEvent.ACTION_MOVE -> if (!scaling && event.pointerCount == 1) {
                    params.x = startX + (event.rawX - downX).roundToInt()
                    params.y = startY + (event.rawY - downY).roundToInt()
                    windowManager.updateViewLayout(this, params)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    store.overlayX = params.x
                    store.overlayY = params.y
                }
            }
            return true
        }
    }
}
