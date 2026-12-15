package com.kiriko.sensorpro.car

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

/**
 * Android Auto dashboard: a navigation template whose map surface the app paints itself
 * (only navigation-category apps may draw their own picture on the car screen).
 * A tap anywhere moves to the next page, which is easy with gloves; the host hides the
 * button strip after a few seconds.
 */
abstract class SurfaceDashScreen(context: CarContext, private val fixedPages: List<String> = emptyList()) :
    Screen(context), SurfaceCallback, DefaultLifecycleObserver {

    private val main = Handler(Looper.getMainLooper())
    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var visible: Rect? = null
    private var drawing = false
    protected var page = 0
        private set
    protected fun setPage(value: Int) { page = value }
    /** Names of the pages, in order; the page button shows the next one. */
    protected open fun pageNames(): List<String> = fixedPages
    protected open val frameMs = 66L

    private val frame = object : Runnable {
        override fun run() {
            if (!drawing) return
            draw()
            main.postDelayed(this, frameMs)
        }
    }

    init { lifecycle.addObserver(this) }

    /** The dashboard became visible on the car screen (true) or left it (false). */
    protected abstract fun onActive(active: Boolean)
    protected abstract fun render(canvas: Canvas, area: RectF, page: Int)
    /** Up to three extra buttons; the car only allows one titled button, so give these icons. */
    protected open fun extraActions(): List<Action> = emptyList()

    override fun onCreate(owner: LifecycleOwner) {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        onActive(true)
        drawing = true
        main.removeCallbacks(frame)
        main.post(frame)
    }

    override fun onStop(owner: LifecycleOwner) {
        drawing = false
        main.removeCallbacks(frame)
        onActive(false)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
        surface = null
    }

    override fun onGetTemplate(): Template {
        val strip = ActionStrip.Builder()
        val pageNames = pageNames()
        if (page >= pageNames.size) page = 0
        if (pageNames.size > 1) {
            strip.addAction(Action.Builder().setTitle(pageNames[(page + 1) % pageNames.size])
                .setOnClickListener { nextPage() }.build())
        }
        extraActions().take(3).forEach { strip.addAction(it) }
        return NavigationTemplate.Builder()
            .setActionStrip(strip.build())
            .setBackgroundColor(CarColor.createCustom(DashPaint.BACKGROUND, DashPaint.BACKGROUND))
            .build()
    }

    protected fun nextPage() {
        page = (page + 1) % pageNames().size.coerceAtLeast(1)
        invalidate()
        draw()
    }

    override fun onClick(x: Float, y: Float) {
        if (pageNames().size > 1) nextPage() else invalidate()
    }

    protected fun icon(res: Int): CarIcon = CarIcon.Builder(IconCompat.createWithResource(carContext, res)).build()

    protected fun iconAction(res: Int, onClick: () -> Unit): Action =
        Action.Builder().setIcon(icon(res)).setOnClickListener { onClick() }.build()

    protected fun toast(text: String) = CarToast.makeText(carContext, text, CarToast.LENGTH_LONG).show()

    override fun onSurfaceAvailable(container: SurfaceContainer) {
        surface = container.surface
        width = container.width
        height = container.height
        draw()
    }

    override fun onVisibleAreaChanged(area: Rect) { visible = Rect(area); draw() }

    override fun onStableAreaChanged(area: Rect) { if (visible == null) visible = Rect(area) }

    override fun onSurfaceDestroyed(container: SurfaceContainer) { surface = null }

    fun draw() {
        val target = surface ?: return
        if (!target.isValid || width <= 0 || height <= 0) return
        var canvas: Canvas? = null
        try {
            canvas = if (Build.VERSION.SDK_INT >= 26) target.lockHardwareCanvas() else target.lockCanvas(null)
            canvas.drawColor(DashPaint.BACKGROUND)
            val v = visible?.takeUnless { it.isEmpty } ?: Rect(0, 0, width, height)
            render(canvas, RectF(v), page)
        } catch (_: RuntimeException) {
            // the surface went away between the check and the lock
        } finally {
            if (canvas != null) try { target.unlockCanvasAndPost(canvas) } catch (_: RuntimeException) {}
        }
    }
}
