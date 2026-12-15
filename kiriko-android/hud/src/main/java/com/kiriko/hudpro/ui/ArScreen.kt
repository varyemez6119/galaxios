package com.kiriko.hudpro.ui

import android.Manifest
import android.content.Context
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kiriko.hudpro.hud.ArPanel
import com.kiriko.hudpro.hud.HudLayout
import com.kiriko.hudpro.hud.HudRenderer
import com.kiriko.hudpro.hud.HudStore
import com.kiriko.hudpro.hud.Waypoint
import com.kiriko.hudpro.hud.WidgetType
import com.kiriko.hudpro.hud.newId
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * Paneller dünyada bir yöne (pusula yönü + yükseklik açısı) sabitlenir ve telefonun yönelimine göre
 * perspektifle çizilir. Konum takibi (yürüyerek yaklaşma) yoktur; dönme takibi telefonun kendi sensörleriyle yapılır.
 */
@Composable
fun ArScreen(layout: HudLayout, store: HudStore, onBack: () -> Unit, onSixDof: (() -> Unit)? = null) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var cameraGranted by remember { mutableStateOf(context.granted(Manifest.permission.CAMERA)) }
    RequestPermissionsOnce(listOf(Manifest.permission.CAMERA) + locationPermissions) {
        cameraGranted = context.granted(Manifest.permission.CAMERA)
    }
    KeepScreenOn()
    val data by hudData()
    var panels by remember { mutableStateOf(store.arPanels()) }
    var waypoints by remember { mutableStateOf(store.waypoints()) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var addMenu by remember { mutableStateOf(false) }
    var pointMenu by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    val fovLong = remember { backCameraLongSideFov(context) }
    val sensorAspect = remember { backCameraAspect(context) }
    val renderer = remember { HudRenderer() }
    val hits = remember { mutableListOf<Pair<String, Offset>>() }
    val selected = panels.firstOrNull { it.id == selectedId }

    fun save(list: List<ArPanel>) {
        panels = list
        store.saveArPanels(list)
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (cameraGranted) {
            AndroidView(factory = { ctx ->
                PreviewView(ctx).apply {
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                    val future = ProcessCameraProvider.getInstance(ctx)
                    future.addListener({
                        val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
                        val preview = Preview.Builder().setResolutionSelector(
                            ResolutionSelector.Builder()
                                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()
                        ).build()
                        preview.surfaceProvider = surfaceProvider
                        runCatching {
                            provider.unbindAll()
                            provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview)
                        }
                    }, ContextCompat.getMainExecutor(ctx))
                }
            }, modifier = Modifier.fillMaxSize(), onRelease = {
                runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() }
            })
        }

        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { tap ->
                    selectedId = hits.minByOrNull { (_, c) -> hypot(c.x - tap.x, c.y - tap.y) }
                        ?.takeIf { (_, c) -> hypot(c.x - tap.x, c.y - tap.y) < size.width * .18f }?.first
                }
            }
        ) {
            hits.clear()
            val r = data.rotation ?: return@Canvas
            val w = size.width
            val h = size.height
            val viewShort = minOf(w, h)
            val viewLong = maxOf(w, h)
            // FILL_CENTER: sensör kareleri ekranı kaplayacak kadar ölçeklenir.
            val scale = max(viewShort / sensorAspect, viewLong)
            val focal = scale / (2f * tan(fovLong / 2f))
            val cx = w / 2
            val cy = h / 2

            fun project(e: Float, n: Float, u: Float): Offset? {
                val dx = r[0] * e + r[3] * n + r[6] * u
                val dy = r[1] * e + r[4] * n + r[7] * u
                val dz = r[2] * e + r[5] * n + r[8] * u
                if (-dz < .08f) return null
                return Offset(cx + focal * dx / -dz, cy - focal * dy / -dz)
            }

            /** Dünyada (yaw, pitch) yönüne, sizeDeg genişliğinde düz bir panel yerleştirip perspektifle çizer. */
            fun anchored(
                yawDeg: Float, pitchDeg: Float, sizeDeg: Float, aspect: Float,
                content: (android.graphics.Canvas, Float, Float) -> Unit
            ): Offset? {
                val yaw = Math.toRadians(yawDeg.toDouble())
                val pitch = Math.toRadians(pitchDeg.toDouble())
                val dir = floatArrayOf(
                    (sin(yaw) * cos(pitch)).toFloat(), (cos(yaw) * cos(pitch)).toFloat(), sin(pitch).toFloat()
                )
                val right = floatArrayOf(cos(yaw).toFloat(), (-sin(yaw)).toFloat(), 0f)
                val up = floatArrayOf((-sin(pitch) * sin(yaw)).toFloat(), (-sin(pitch) * cos(yaw)).toFloat(), cos(pitch).toFloat())
                val halfW = tan(Math.toRadians(sizeDeg / 2.0)).toFloat()
                val halfH = halfW * aspect
                fun corner(sx: Float, sy: Float) = project(
                    dir[0] + right[0] * halfW * sx + up[0] * halfH * sy,
                    dir[1] + right[1] * halfW * sx + up[1] * halfH * sy,
                    dir[2] + right[2] * halfW * sx + up[2] * halfH * sy
                )
                val tl = corner(-1f, 1f) ?: return null
                val tr = corner(1f, 1f) ?: return null
                val br = corner(1f, -1f) ?: return null
                val bl = corner(-1f, -1f) ?: return null
                val pw = 600f
                val ph = pw * aspect
                val matrix = Matrix()
                if (!matrix.setPolyToPoly(
                        floatArrayOf(-pw / 2, -ph / 2, pw / 2, -ph / 2, pw / 2, ph / 2, -pw / 2, ph / 2), 0,
                        floatArrayOf(tl.x, tl.y, tr.x, tr.y, br.x, br.y, bl.x, bl.y), 0, 4
                    )) return null
                drawIntoCanvas { c ->
                    val canvas = c.nativeCanvas
                    canvas.save()
                    canvas.concat(matrix)
                    content(canvas, pw, ph)
                    canvas.restore()
                }
                return Offset((tl.x + br.x) / 2, (tl.y + br.y) / 2)
            }

            for (panel in panels) {
                val center = anchored(panel.yaw, panel.pitch, panel.sizeDeg, panel.type.height / panel.type.width) { canvas, pw, ph ->
                    renderer.drawGlassPanel(canvas, pw * 1.08f, ph * 1.12f, layout.theme, layout.opacity,
                        panel.id == selectedId, data.night)
                    renderer.drawWidget(canvas, panel.type, pw, ph, layout.theme, layout.opacity, data)
                } ?: continue
                hits += panel.id to center
            }

            // GPS ile işaretlenen yerler: gerçek yönünde, ufkun biraz üstünde, mesafesiyle.
            val lat = data.latitude
            val lon = data.longitude
            if (lat != null && lon != null) {
                val result = FloatArray(2)
                for (point in waypoints) {
                    android.location.Location.distanceBetween(lat, lon, point.latitude, point.longitude, result)
                    anchored((result[1] + 360f) % 360f, 4f, 16f, .28f) { canvas, pw, ph ->
                        renderer.drawWaypoint(canvas, pw, ph, layout.theme, layout.opacity, data.night, point.name, result[0])
                    }
                }
            }
            // Yeni panelin yerleşeceği nişan
            val tint = Color(layout.theme.primary)
            val reticle = minOf(w, h) * .05f
            val shadow = Color(0x99000000)
            drawCircle(shadow, reticle, Offset(cx, cy), style = Stroke(9f))
            drawCircle(tint, reticle, Offset(cx, cy), style = Stroke(5f))
            for ((dx, dy) in listOf(1f to 0f, -1f to 0f, 0f to 1f, 0f to -1f)) {
                drawLine(shadow, Offset(cx + dx * reticle * 1.3f, cy + dy * reticle * 1.3f),
                    Offset(cx + dx * reticle * 2f, cy + dy * reticle * 2f), 9f)
                drawLine(tint, Offset(cx + dx * reticle * 1.3f, cy + dy * reticle * 1.3f),
                    Offset(cx + dx * reticle * 2f, cy + dy * reticle * 2f), 5f)
            }
            drawCircle(tint, 5f, Offset(cx, cy))
        }

        Column(
            Modifier.align(Alignment.TopStart).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = MaterialTheme.shapes.large, color = Color(0xCC0B1019)) {
                    TextButton(onClick = onBack) { Text("← Menü") }
                }
                if (onSixDof != null) {
                    Spacer(Modifier.width(8.dp))
                    Surface(shape = MaterialTheme.shapes.large, color = Color(0xCC0B1019)) {
                        TextButton(onClick = onSixDof) { Text("6DOF mod") }
                    }
                }
                Spacer(Modifier.weight(1f))
                Surface(shape = RoundedCornerShape(10.dp), color = Color(0xCC0B1019)) {
                    Text(
                        data.heading?.let { "Yön ${it.roundToInt()}°  ·  ${panels.size} panel" } ?: "Pusula kalibre değil",
                        Modifier.padding(horizontal = 10.dp, vertical = 6.dp), color = Color.White
                    )
                }
            }
            if (data.heading == null) {
                Surface(shape = RoundedCornerShape(10.dp), color = Color(0xCC402000)) {
                    Text("Telefonu havada birkaç kez 8 çizerek döndür; paneller pusulaya göre sabitlenir.",
                        Modifier.padding(10.dp), color = Color.White)
                }
            }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing)
                .background(Color(0xAA05080D)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (selected != null) {
                Text("Seçili panel: ${selected.type.title} · boyut ${selected.sizeDeg.roundToInt()}°", color = Color.White)
                Slider(selected.sizeDeg, { size ->
                    save(panels.map { if (it.id == selected.id) it.copy(sizeDeg = size) else it })
                }, valueRange = 8f..70f)
            } else {
                Text("Nişanı bir yere çevir ve panel ekle. Panele dokunarak seç.", color = Color.White,
                    style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box {
                    Button(enabled = data.rotation != null, onClick = { addMenu = true }) { Text("+ Panel buraya") }
                    DropdownMenu(addMenu, onDismissRequest = { addMenu = false }) {
                        WidgetType.entries.forEach { type ->
                            DropdownMenuItem(text = { Text(type.title) }, onClick = {
                                addMenu = false
                                val r = data.rotation ?: return@DropdownMenuItem
                                val east = -r[2]
                                val north = -r[5]
                                val upward = (-r[8]).coerceIn(-1f, 1f)
                                val panel = ArPanel(
                                    newId(), type,
                                    yaw = Math.toDegrees(atan2(east.toDouble(), north.toDouble())).toFloat(),
                                    pitch = Math.toDegrees(asin(upward.toDouble())).toFloat()
                                )
                                save(panels + panel)
                                selectedId = panel.id
                            })
                        }
                    }
                }
                OutlinedButton(enabled = selected != null, onClick = {
                    save(panels.filterNot { it.id == selectedId })
                    selectedId = null
                }) { Text("Sil") }
                OutlinedButton(enabled = panels.isNotEmpty(), onClick = { save(emptyList()); selectedId = null }) {
                    Text("Tümü")
                }
                Box {
                    OutlinedButton(onClick = { pointMenu = true }) { Text("📍") }
                    DropdownMenu(pointMenu, onDismissRequest = { pointMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(if (data.latitude != null) "Bulunduğum yeri işaretle" else "GPS bekleniyor…") },
                            enabled = data.latitude != null,
                            onClick = { pointMenu = false; naming = true }
                        )
                        waypoints.forEach { point ->
                            DropdownMenuItem(
                                text = { Text(point.name) },
                                onClick = {},
                                trailingIcon = {
                                    TextButton(onClick = {
                                        waypoints = waypoints.filterNot { it.id == point.id }
                                        store.saveWaypoints(waypoints)
                                    }) { Text("Sil") }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (naming) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text("Bu yeri işaretle") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Uzaklaşınca bu nokta kamerada gerçek yönünde ve mesafesiyle görünür.")
                    OutlinedTextField(name, { name = it.take(24) }, label = { Text("Ad (Ev, Otopark…)") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && data.latitude != null, onClick = {
                    val lat = data.latitude ?: return@TextButton
                    val lon = data.longitude ?: return@TextButton
                    waypoints = waypoints + Waypoint(newId(), name.trim(), lat, lon)
                    store.saveWaypoints(waypoints)
                    naming = false
                }) { Text("Kaydet") }
            },
            dismissButton = { TextButton(onClick = { naming = false }) { Text("Vazgeç") } }
        )
    }
}

private fun backCameraId(manager: CameraManager): String? = runCatching {
    manager.cameraIdList.firstOrNull {
        manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
    }
}.getOrNull()

/** Arka kameranın sensör uzun kenarı boyunca görüş açısı (radyan). Okunamazsa ~66°. */
internal fun backCameraLongSideFov(context: Context): Float {
    val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    val id = backCameraId(manager) ?: return Math.toRadians(66.0).toFloat()
    return runCatching {
        val chars = manager.getCameraCharacteristics(id)
        val physical = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)!!
        val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)!!.first()
        (2 * atan(maxOf(physical.width, physical.height) / (2 * focal)))
    }.getOrDefault(Math.toRadians(66.0).toFloat())
}

/** Sensörün kısa/uzun kenar oranı (çoğu telefonda 0.75). */
private fun backCameraAspect(context: Context): Float {
    val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    val id = backCameraId(manager) ?: return .75f
    return runCatching {
        val array = manager.getCameraCharacteristics(id).get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)!!
        minOf(array.width(), array.height()).toFloat() / maxOf(array.width(), array.height())
    }.getOrDefault(.75f)
}
