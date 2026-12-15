package com.kiriko.hudpro.car

import android.content.Intent
import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.model.Action
import androidx.car.app.validation.HostValidator
import com.kiriko.hudpro.R
import com.kiriko.hudpro.hud.ActiveLayout
import com.kiriko.hudpro.hud.HudLayout
import com.kiriko.hudpro.hud.HudRenderer
import com.kiriko.hudpro.hud.HudSensors
import com.kiriko.hudpro.hud.HudStore
import com.kiriko.hudpro.hud.HudTheme

/** Android Auto entry. Side-loaded, so any host may bind (the screen only shows the rider's own readings). */
class CarDashService : CarAppService() {
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    override fun onCreateSession(sessionInfo: SessionInfo): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = HudCarScreen(carContext)
    }
}

/**
 * The HUD on the car screen: the active theme's own "Araç ekranı" design (edited on the phone in
 * HUD Tasarım Editörü › Araç ekranı), drawn with the same renderer as the camera and overlay HUD.
 * The palette button switches the active theme (the phone follows).
 */
internal class HudCarScreen(context: CarContext) : SurfaceDashScreen(context, listOf("HUD")) {
    private val renderer = HudRenderer()
    private val store = HudStore(context)
    private var stored = store.activeLayout()
    private var loadedAt = 0L
    private var acquired = false

    override fun onActive(active: Boolean) {
        if (active && !acquired) { HudSensors.acquire(carContext); acquired = true }
        else if (!active && acquired) { HudSensors.release(); acquired = false }
        loadedAt = 0L
    }

    /** Live layout while the phone app runs (editor changes show at once), else the saved one. */
    private fun layout(): HudLayout {
        ActiveLayout.flow.value?.let { return it }
        val now = SystemClock.elapsedRealtime()
        if (now - loadedAt > 2000) { stored = store.activeLayout(); loadedAt = now }
        return stored
    }

    override fun extraActions(): List<Action> = listOf(
        iconAction(R.drawable.ic_car_theme) {
            val all = HudTheme.entries
            val next = store.layoutFor(all[(all.indexOf(layout().theme) + 1) % all.size])
            store.saveActive(next)
            ActiveLayout.flow.value = next
            stored = next
            toast("Tema: ${next.theme.title}")
            draw()
        },
        iconAction(R.drawable.ic_car_level) {
            val speed = HudSensors.state.value.speedKmh ?: 0f
            if (speed > 3f) toast("Ufku sıfırlamak için motor dik ve dururken basın.")
            else { HudSensors.calibrate(carContext); toast("Ufuk sıfırlandı.") }
        },
        iconAction(R.drawable.ic_car_reset) { HudSensors.resetMax(); toast("En yüksek değerler sıfırlandı.") },
    )

    override fun render(canvas: Canvas, area: RectF, page: Int) {
        val layout = layout()
        canvas.save()
        canvas.translate(area.left, area.top)
        canvas.clipRect(0f, 0f, area.width(), area.height())
        renderer.drawLayout(canvas, area.width(), area.height(), layout, HudSensors.state.value,
            widgets = layout.carWidgetsOrDefault())
        canvas.restore()
    }
}
