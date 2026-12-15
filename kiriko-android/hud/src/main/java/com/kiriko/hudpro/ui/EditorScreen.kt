package com.kiriko.hudpro.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.kiriko.hudpro.hud.CAR_ASPECT
import com.kiriko.hudpro.hud.HudLayout
import com.kiriko.hudpro.hud.HudStore
import com.kiriko.hudpro.hud.HudTheme
import com.kiriko.hudpro.hud.HudWidget
import com.kiriko.hudpro.hud.OVERLAY_ASPECT
import com.kiriko.hudpro.hud.WidgetType
import com.kiriko.hudpro.hud.baseHeight
import com.kiriko.hudpro.hud.baseWidth
import com.kiriko.hudpro.hud.looks
import com.kiriko.hudpro.hud.newId
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Düzenlenen tasarım: telefonun tam ekranı, ekran üstü pencere ya da Android Auto (araç) ekranı. */
private enum class EditMode { FULL, OVERLAY, CAR }

/**
 * Göstergeleri seçme, taşıma, döndürme, boyutlandırma. Dikey ve yatay tasarımlar ayrıdır: telefon hangi
 * yöndeyse o yönün tasarımı düzenlenir. Ekran üstü pencere ve araç ekranının da kendi tasarımı vardır.
 */
@Composable
fun EditorScreen(layout: HudLayout, store: HudStore, onChange: (HudLayout) -> Unit, onBack: () -> Unit) {
    val data by hudData()
    var selectedId by remember { mutableStateOf<String?>(null) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var saved by remember { mutableStateOf(store.savedLayouts()) }
    var showSave by remember { mutableStateOf(false) }
    var addMenu by remember { mutableStateOf(false) }
    var loadMenu by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(layout)
    val configuration = LocalConfiguration.current
    val landscape = configuration.screenWidthDp > configuration.screenHeightDp
    var mode by remember { mutableStateOf(EditMode.FULL) }
    val screenAspect = when (mode) {
        EditMode.OVERLAY -> OVERLAY_ASPECT
        EditMode.CAR -> CAR_ASPECT
        EditMode.FULL -> configuration.screenWidthDp.toFloat() / configuration.screenHeightDp.coerceAtLeast(1)
    }

    fun currentWidgets(l: HudLayout) = when (mode) {
        EditMode.OVERLAY -> l.overlayWidgetsOrDefault()
        EditMode.CAR -> l.carWidgetsOrDefault()
        EditMode.FULL -> l.widgetsFor(landscape)
    }
    val widgets = currentWidgets(layout)
    val selected = widgets.firstOrNull { it.id == selectedId }
    LaunchedEffect(landscape, mode) { selectedId = null }

    fun setWidgets(list: List<HudWidget>) = onChange(when (mode) {
        EditMode.OVERLAY -> current.copy(overlayWidgets = list)
        EditMode.CAR -> current.copy(carWidgets = list)
        EditMode.FULL -> current.withWidgets(landscape, list)
    })
    fun update(widget: HudWidget) =
        setWidgets(currentWidgets(current).map { if (it.id == widget.id) widget else it })

    val canvasArea: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier.padding(8.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .aspectRatio(screenAspect, matchHeightConstraintsFirst = true)
                    .background(Brush.verticalGradient(listOf(Color(0xFF1A2A3D), Color(0xFF0B1019), Color(0xFF16202C))))
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(landscape, mode) {
                        detectTapGestures { tap -> selectedId = hitTest(currentWidgets(current), canvasSize, tap) }
                    }
                    .pointerInput(landscape, mode) {
                        detectTransformGestures { _, pan, zoom, rotation ->
                            val id = selectedId ?: return@detectTransformGestures
                            val widget = currentWidgets(current).firstOrNull { it.id == id }
                                ?: return@detectTransformGestures
                            if (canvasSize.width == 0) return@detectTransformGestures
                            update(widget.copy(
                                x = (widget.x + pan.x / canvasSize.width).coerceIn(0f, 1f),
                                y = (widget.y + pan.y / canvasSize.height).coerceIn(0f, 1f),
                                scale = (widget.scale * zoom).coerceIn(.3f, 3f),
                                rotation = normalize(widget.rotation + rotation)
                            ))
                        }
                    }
            ) {
                HudCanvas(layout, data, Modifier.fillMaxSize(), selectedId, widgets = if (mode != EditMode.FULL) widgets else null)
                if (widgets.isEmpty()) {
                    Text("Boş tasarım. Gösterge ekle.", Modifier.align(Alignment.Center), color = Color.White)
                }
            }
        }
    }

    val controls: @Composable (Modifier) -> Unit = { modifier ->
        Column(
            modifier.verticalScroll(rememberScrollState()).padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(mode == EditMode.FULL, { mode = EditMode.FULL }, label = { Text(if (landscape) "Tam ekran (yatay)" else "Tam ekran (dikey)") })
                FilterChip(mode == EditMode.OVERLAY, { mode = EditMode.OVERLAY }, label = { Text("Ekran üstü") })
                FilterChip(mode == EditMode.CAR, { mode = EditMode.CAR }, label = { Text("Araç ekranı") })
            }
            Text(
                when (mode) {
                    EditMode.OVERLAY -> "Ekran üstü pencerenin sade tasarımı"
                    EditMode.CAR -> "Android Auto (MotoPlay) ekranının tasarımı · değişiklik araç ekranına birkaç saniyede gelir"
                    EditMode.FULL -> (if (landscape) "YATAY" else "DİKEY") + " tasarım · diğerini düzenlemek için telefonu çevir"
                },
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary
            )
            Text(
                if (selected == null) "Göstergeye dokunarak seç. Seçiliyken sürükle, iki parmakla büyüt ve döndür."
                else "Seçili: ${selected.type.title}",
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box {
                    Button(onClick = { addMenu = true }) { Text("+ Gösterge") }
                    DropdownMenu(addMenu, onDismissRequest = { addMenu = false }) {
                        WidgetType.entries.forEach { type ->
                            DropdownMenuItem(text = { Text(type.title) }, onClick = {
                                addMenu = false
                                val widget = HudWidget(newId(), type, .5f, .5f, look = type.looks().first())
                                setWidgets(currentWidgets(current) + widget)
                                selectedId = widget.id
                            })
                        }
                    }
                }
                OutlinedButton(enabled = selected != null, onClick = {
                    setWidgets(currentWidgets(current).filterNot { it.id == selectedId })
                    selectedId = null
                }) { Text("Sil") }
                OutlinedButton(enabled = selected != null, onClick = {
                    selected?.let { update(it.copy(scale = 1f, rotation = 0f)) }
                }) { Text("Sıfırla") }
            }
            if (selected != null && selected.type.looks().size > 1) {
                Text("Görünüm", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    selected.type.looks().forEach { look ->
                        FilterChip(selected.look == look, { update(selected.copy(look = look)) }, label = { Text(look.title) })
                    }
                    // Seçili görünümü bu düzende onu destekleyen tüm göstergelere uygular.
                    AssistChip({
                        setWidgets(currentWidgets(current).map { if (selected.look in it.type.looks()) it.copy(look = selected.look) else it })
                    }, label = { Text("Hepsine uygula") })
                }
            }
            if (selected != null) {
                Text("Boyut ×${"%.2f".format(selected.scale)}", style = MaterialTheme.typography.labelMedium)
                Slider(selected.scale, { update(selected.copy(scale = it)) }, valueRange = .3f..3f)
                Text("Döndürme ${selected.rotation.roundToInt()}°", style = MaterialTheme.typography.labelMedium)
                Slider(selected.rotation, { update(selected.copy(rotation = snap(it))) }, valueRange = -180f..180f)
            }
            Text("Tema · her temanın kendi tasarımı vardır, birinde yaptığın değişiklik diğerlerini etkilemez",
                style = MaterialTheme.typography.labelMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HudTheme.entries.forEach { theme ->
                    FilterChip(theme == layout.theme, { selectedId = null; onChange(store.layoutFor(theme)) }, label = { Text(theme.title) })
                }
            }
            Text("Şeffaflık %${((1f - layout.opacity) * 100).roundToInt()}", style = MaterialTheme.typography.labelMedium)
            Slider(1f - layout.opacity, { onChange(current.copy(opacity = 1f - it)) })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box {
                    OutlinedButton(onClick = { saved = store.savedLayouts(); loadMenu = true }) { Text("Kayıtlı tasarımlar") }
                    DropdownMenu(loadMenu, onDismissRequest = { loadMenu = false }) {
                        if (saved.isEmpty()) DropdownMenuItem(text = { Text("Henüz kayıt yok") }, onClick = { loadMenu = false })
                        saved.forEach { item ->
                            DropdownMenuItem(
                                text = { Text("${item.name}  (${item.widgets.size})") },
                                onClick = { loadMenu = false; selectedId = null; onChange(item) },
                                trailingIcon = {
                                    TextButton(onClick = { store.deleteNamed(item.name); saved = store.savedLayouts() }) { Text("Sil") }
                                }
                            )
                        }
                    }
                }
                OutlinedButton(onClick = {
                    selectedId = null
                    onChange(store.resetTheme(current.theme))
                }) { Text("Bu temayı sıfırla") }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    Column(Modifier.fillMaxSize().background(Color(0xFF070A10)).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Menü") }
            Spacer(Modifier.weight(1f))
            Text("HUD Tasarım Editörü", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { showSave = true }) { Text("Kaydet") }
        }
        if (landscape) {
            Row(Modifier.fillMaxSize()) {
                canvasArea(Modifier.weight(1f).fillMaxHeight())
                controls(Modifier.width(320.dp).fillMaxHeight())
            }
        } else {
            canvasArea(Modifier.weight(1f).fillMaxWidth())
            controls(Modifier.fillMaxWidth().heightIn(max = 330.dp))
        }
    }

    if (showSave) {
        var name by remember { mutableStateOf(layout.name.takeUnless { it == "Varsayılan" } ?: "") }
        AlertDialog(
            onDismissRequest = { showSave = false },
            title = { Text("Tasarımı kaydet") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Dikey, yatay, ekran üstü ve araç ekranı tasarımı birlikte kaydedilir.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(name, { name = it.take(30) }, label = { Text("Ad") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val named = current.copy(name = name.trim())
                    store.saveNamed(named)
                    onChange(named)
                    saved = store.savedLayouts()
                    showSave = false
                }) { Text("Kaydet") }
            },
            dismissButton = { TextButton(onClick = { showSave = false }) { Text("Vazgeç") } }
        )
    }
}

private fun normalize(angle: Float): Float {
    var a = angle % 360f
    if (a > 180f) a -= 360f
    if (a < -180f) a += 360f
    return a
}

/** Kaydırıcıda 0, ±90, ±180 yakınında hafif yapışma. */
private fun snap(angle: Float): Float {
    for (target in listOf(-180f, -90f, 0f, 90f, 180f)) if (abs(angle - target) < 3f) return target
    return angle
}

/** Dokunulan noktadaki en üstteki göstergeyi bulur (döndürülmüş dikdörtgene göre). */
private fun hitTest(widgets: List<HudWidget>, size: IntSize, tap: Offset): String? {
    if (size.width == 0) return null
    val unit = min(size.width, size.height).toFloat()
    // Tam ekran "gerçek ufuk" yalnızca boş yere (merkeze yakın) dokununca seçilir; yoksa her dokunuş onu seçerdi.
    return widgets.filter { it.type != WidgetType.WORLD_HORIZON }.lastOrNull { widget ->
        val dx = tap.x - widget.x * size.width
        val dy = tap.y - widget.y * size.height
        val a = Math.toRadians(-widget.rotation.toDouble())
        val lx = (dx * cos(a) - dy * sin(a)).toFloat()
        val ly = (dx * sin(a) + dy * cos(a)).toFloat()
        val halfW = widget.baseWidth() * widget.scale * unit / 2 + 12
        val halfH = widget.baseHeight() * widget.scale * unit / 2 + 12
        abs(lx) <= halfW && abs(ly) <= halfH
    }?.id ?: widgets.minByOrNull {
        hypot(tap.x - it.x * size.width, tap.y - it.y * size.height)
    }?.takeIf { hypot(tap.x - it.x * size.width, tap.y - it.y * size.height) < unit * .08f }?.id
}
