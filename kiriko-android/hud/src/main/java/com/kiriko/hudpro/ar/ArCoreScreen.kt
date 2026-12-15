package com.kiriko.hudpro.ar

import android.Manifest
import android.app.Activity
import android.content.Context
import android.graphics.Matrix
import android.hardware.display.DisplayManager
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.view.Display
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.ar.core.Anchor
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.kiriko.hudpro.hud.HudLayout
import com.kiriko.hudpro.hud.HudRenderer
import com.kiriko.hudpro.hud.WidgetType
import com.kiriko.hudpro.hud.newId
import com.kiriko.hudpro.ui.KeepScreenOn
import com.kiriko.hudpro.ui.RequestPermissionsOnce
import com.kiriko.hudpro.ui.granted
import com.kiriko.hudpro.ui.hudData
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** ARCore cihazda kullanılabilir mi (yüklü ve destekleniyor). */
fun arCoreSupported(context: Context): Boolean = runCatching {
    ArCoreApk.getInstance().checkAvailability(context).isSupported
}.getOrDefault(false)

private class PlacedPanel(val id: String, val type: WidgetType, val anchor: Anchor, val widthMeters: Float)

private class ArFrameState(val view: FloatArray, val projection: FloatArray, val tracking: Boolean, val planes: Int)

/**
 * 6DOF AR: ARCore telefonun hem dönüşünü hem konumunu izler. Paneller uzaydaki bir noktaya sabitlenir;
 * yaklaşınca büyür, etrafında dolaşınca yandan görünür. Yüzeye (masa, duvar, zemin) dokunulursa oraya oturur.
 * ARCore çapaları oturuma özeldir: ekrandan çıkınca paneller kaybolur.
 */
@Composable
fun ArCoreScreen(layout: HudLayout, onBack: () -> Unit, onCompassMode: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    KeepScreenOn()
    var cameraGranted by remember { mutableStateOf(context.granted(Manifest.permission.CAMERA)) }
    RequestPermissionsOnce(listOf(Manifest.permission.CAMERA)) { cameraGranted = context.granted(Manifest.permission.CAMERA) }
    val data by hudData()
    var session by remember { mutableStateOf<Session?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val panels = remember { mutableStateListOf<PlacedPanel>() }
    var frameState by remember { mutableStateOf<ArFrameState?>(null) }
    var placing by remember { mutableStateOf<WidgetType?>(null) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var addMenu by remember { mutableStateOf(false) }
    val taps = remember { ConcurrentLinkedQueue<Offset>() }
    val renderer = remember { HudRenderer() }
    val hits = remember { mutableListOf<Pair<String, Offset>>() }
    val main = remember { Handler(Looper.getMainLooper()) }

    // Oturumu kur (kamera izni ve ARCore varsa).
    LaunchedEffect(cameraGranted) {
        if (!cameraGranted || session != null) return@LaunchedEffect
        try {
            val activity = context as? Activity
            if (activity != null &&
                ArCoreApk.getInstance().requestInstall(activity, true) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                return@LaunchedEffect
            }
            session = Session(context).apply {
                configure(Config(this).apply {
                    focusMode = Config.FocusMode.AUTO
                    planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                    updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                    lightEstimationMode = Config.LightEstimationMode.DISABLED
                })
            }
        } catch (e: Exception) {
            error = "ARCore başlatılamadı: ${e.javaClass.simpleName}"
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val activeSession = session
        if (activeSession != null) {
            val glView = remember(activeSession) {
                GLSurfaceView(context).apply {
                    preserveEGLContextOnPause = true
                    setEGLContextClientVersion(2)
                    setEGLConfigChooser(8, 8, 8, 8, 16, 0)
                    setRenderer(ArCoreRenderer(activeSession, { displayRotation(context) }) { frame, view, projection, tracking ->
                        // GL iş paracığı: bekleyen dokunuşları bu karede yerleştir.
                        val type = placing
                        while (true) {
                            val tap = taps.poll() ?: break
                            if (type == null || !tracking) continue
                            val anchor = placeAnchor(activeSession, frame, tap, width, height)
                            val panel = PlacedPanel(newId(), type, anchor, .55f)
                            main.post {
                                panels += panel
                                selectedId = panel.id
                                placing = null
                            }
                        }
                        val planes = activeSession.getAllTrackables(Plane::class.java)
                            .count { it.trackingState == TrackingState.TRACKING && it.subsumedBy == null }
                        frameState = ArFrameState(view, projection, tracking, planes)
                    })
                    renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                }
            }
            DisposableEffect(activeSession, owner) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_RESUME -> {
                            runCatching { activeSession.resume() }.onFailure { error = "Kamera açılamadı." }
                            glView.onResume()
                        }
                        Lifecycle.Event.ON_PAUSE -> {
                            glView.onPause()
                            activeSession.pause()
                        }
                        else -> Unit
                    }
                }
                if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    runCatching { activeSession.resume() }.onFailure { error = "Kamera açılamadı." }
                    glView.onResume()
                }
                owner.lifecycle.addObserver(observer)
                onDispose {
                    owner.lifecycle.removeObserver(observer)
                    glView.onPause()
                    activeSession.pause()
                    activeSession.close()
                }
            }
            AndroidView({ glView }, Modifier.fillMaxSize())
        }

        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { tap ->
                    if (placing != null) {
                        taps += tap
                    } else {
                        selectedId = hits.minByOrNull { (_, c) -> hypot(c.x - tap.x, c.y - tap.y) }
                            ?.takeIf { (_, c) -> hypot(c.x - tap.x, c.y - tap.y) < size.width * .2f }?.first
                    }
                }
            }
        ) {
            hits.clear()
            val state = frameState ?: return@Canvas
            if (!state.tracking) return@Canvas
            val mvp = FloatArray(16)
            android.opengl.Matrix.multiplyMM(mvp, 0, state.projection, 0, state.view, 0)
            val w = size.width
            val h = size.height
            fun project(p: FloatArray): Offset? {
                val v = floatArrayOf(p[0], p[1], p[2], 1f)
                val clip = FloatArray(4)
                android.opengl.Matrix.multiplyMV(clip, 0, mvp, 0, v, 0)
                if (clip[3] <= 0.01f) return null
                return Offset((clip[0] / clip[3] + 1f) / 2f * w, (1f - clip[1] / clip[3]) / 2f * h)
            }
            for (panel in panels) {
                if (panel.anchor.trackingState != TrackingState.TRACKING) continue
                val pose = panel.anchor.pose
                val halfW = panel.widthMeters / 2
                val halfH = halfW * panel.type.height / panel.type.width
                val tl = project(pose.transformPoint(floatArrayOf(-halfW, halfH, 0f))) ?: continue
                val tr = project(pose.transformPoint(floatArrayOf(halfW, halfH, 0f))) ?: continue
                val br = project(pose.transformPoint(floatArrayOf(halfW, -halfH, 0f))) ?: continue
                val bl = project(pose.transformPoint(floatArrayOf(-halfW, -halfH, 0f))) ?: continue
                val pw = 600f
                val ph = pw * panel.type.height / panel.type.width
                val matrix = Matrix()
                if (!matrix.setPolyToPoly(
                        floatArrayOf(-pw / 2, -ph / 2, pw / 2, -ph / 2, pw / 2, ph / 2, -pw / 2, ph / 2), 0,
                        floatArrayOf(tl.x, tl.y, tr.x, tr.y, br.x, br.y, bl.x, bl.y), 0, 4
                    )) continue
                hits += panel.id to Offset((tl.x + br.x) / 2, (tl.y + br.y) / 2)
                drawIntoCanvas { c ->
                    val canvas = c.nativeCanvas
                    canvas.save()
                    canvas.concat(matrix)
                    renderer.drawGlassPanel(canvas, pw * 1.08f, ph * 1.12f, layout.theme, layout.opacity,
                        panel.id == selectedId, data.night)
                    renderer.drawWidget(canvas, panel.type, pw, ph, layout.theme, layout.opacity, data)
                    canvas.restore()
                }
            }
        }

        Column(
            Modifier.align(Alignment.TopStart).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(shape = MaterialTheme.shapes.large, color = Color(0xCC0B1019)) {
                    TextButton(onClick = onBack) { Text("← Menü") }
                }
                Surface(shape = MaterialTheme.shapes.large, color = Color(0xCC0B1019)) {
                    TextButton(onClick = onCompassMode) { Text("Pusula modu") }
                }
            }
            val state = frameState
            val info = when {
                error != null -> error!!
                session == null -> "ARCore hazırlanıyor…"
                state == null || !state.tracking -> "Telefonu yavaşça sağa sola gezdir; ortam taranıyor."
                placing != null -> "Yerleştirmek için dokun: yüzey varsa oraya, yoksa 1 m öne."
                else -> "6DOF · ${state.planes} yüzey · ${panels.size} panel"
            }
            Surface(shape = RoundedCornerShape(10.dp), color = Color(0xCC0B1019)) {
                Text(info, Modifier.padding(10.dp), color = Color.White)
            }
            if (error != null) Button(onClick = onCompassMode) { Text("Pusula moduna geç") }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing)
                .background(Color(0xAA05080D)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val selected = panels.firstOrNull { it.id == selectedId }
            Text(
                selected?.let { "Seçili: ${it.type.title}" }
                    ?: "Panel ekle, sonra yerleştirmek istediğin yere dokun. Panele dokunarak seç.",
                color = Color.White, style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box {
                    Button(enabled = session != null, onClick = { addMenu = true }) {
                        Text(if (placing != null) "Dokun → ${placing!!.title}" else "+ Panel")
                    }
                    DropdownMenu(addMenu, onDismissRequest = { addMenu = false }) {
                        WidgetType.entries.filter { it != WidgetType.WORLD_HORIZON }.forEach { type ->
                            DropdownMenuItem(text = { Text(type.title) }, onClick = { addMenu = false; placing = type })
                        }
                    }
                }
                OutlinedButton(enabled = selected != null, onClick = {
                    selected?.anchor?.detach()
                    panels.removeAll { it.id == selectedId }
                    selectedId = null
                }) { Text("Sil") }
                OutlinedButton(enabled = panels.isNotEmpty(), onClick = {
                    panels.forEach { it.anchor.detach() }
                    panels.clear()
                    selectedId = null
                }) { Text("Tümü") }
            }
        }
    }
}

private fun displayRotation(context: Context): Int =
    (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0

/**
 * Dokunulan noktada yüzey (düzlem veya özellik noktası) varsa çapayı oraya, yoksa kameranın 1 m önüne koyar.
 * Panel her zaman dik durur ve kameraya döner.
 */
private fun placeAnchor(session: Session, frame: com.google.ar.core.Frame, tap: Offset, width: Int, height: Int): Anchor {
    val cameraPose = frame.camera.pose
    val hit = frame.hitTest(tap.x, tap.y).firstOrNull {
        val t = it.trackable
        (t is Plane && t.isPoseInPolygon(it.hitPose)) || t is Point
    }
    val position = hit?.hitPose?.translation ?: cameraPose.transformPoint(floatArrayOf(0f, 0f, -1f))
    // Yerçekimine göre dik, yalnızca Y ekseninde kameraya dönük.
    val dx = cameraPose.tx() - position[0]
    val dz = cameraPose.tz() - position[2]
    val yaw = atan2(dx, dz)
    val rotation = floatArrayOf(0f, sin(yaw / 2), 0f, cos(yaw / 2))
    // Yatay yüzeydeyse panelin alt kenarı yüzeye otursun.
    val lift = if (hit != null && (hit.trackable as? Plane)?.type != Plane.Type.VERTICAL) .2f else 0f
    return session.createAnchor(Pose(floatArrayOf(position[0], position[1] + lift, position[2]), rotation))
}
