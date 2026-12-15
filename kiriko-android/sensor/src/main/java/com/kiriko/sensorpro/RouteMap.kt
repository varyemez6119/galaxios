package com.kiriko.sensorpro

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow

/** Sürüş rotası: hıza göre renkli çizgi, isteğe bağlı OpenStreetMap altlığı. */
@Composable
internal fun RouteMap(ride: Ride, live: Boolean) {
    val context = LocalContext.current
    val tiles = remember { MapTiles.get(context) }
    // Kayıt sürerken rotayı 10 sn'de bir yeniden oku.
    val refresh = if (live) ride.ended / 10_000L else 0L
    val points by produceState(emptyList<RoutePoint>(), ride.file, refresh) {
        value = withContext(Dispatchers.IO) { readRoute(ride.file, MAX_DRAW_POINTS) }
    }
    var showTiles by rememberSaveable { mutableStateOf(true) }
    val topSpeed = remember(points) { points.maxOfOrNull { if (it.speedKmh.isFinite()) it.speedKmh else 0f } ?: 0f }

    Column(Modifier.fillMaxWidth().neonFrame().padding(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("ROTA", color = WHITE, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f))
            Text("Harita altlığı", color = WHITE, fontSize = 12.sp)
            Spacer(Modifier.width(6.dp))
            Switch(checked = showTiles, onCheckedChange = { showTiles = it })
        }
        if (points.size < 2) {
            Text(if (live) "GPS konumu bekleniyor…" else "Bu kayıtta konum verisi yok.",
                color = Color.LightGray, fontSize = 13.sp, modifier = Modifier.padding(vertical = 12.dp))
            return@Column
        }
        BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(1f).clipToBounds()) {
            val density = LocalDensity.current.density
            val w = constraints.maxWidth.toFloat()
            val h = constraints.maxHeight.toFloat()
            // Karoları yüksek yoğunluklu ekranda okunur boyutta göster.
            val tilePx = 256f * (density / 1.75f).coerceAtLeast(1f)
            val zoom = remember(points, w, h) { fitZoom(points, w, h, tilePx) }
            val world = tilePx * (1 shl zoom)
            val centerX = remember(points) {
                (points.minOf { mercatorX(it.longitude) } + points.maxOf { mercatorX(it.longitude) }) / 2
            }
            val centerY = remember(points) {
                (points.minOf { mercatorY(it.latitude) } + points.maxOf { mercatorY(it.latitude) }) / 2
            }
            val originX = centerX * world - w / 2   // ekranın sol üstünün dünya koordinatı (px)
            val originY = centerY * world - h / 2
            val count = 1 shl zoom
            val needed = remember(zoom, originX, originY, w, h) {
                val x0 = floor(originX / tilePx).toInt()
                val x1 = floor((originX + w) / tilePx).toInt()
                val y0 = floor(originY / tilePx).toInt().coerceAtLeast(0)
                val y1 = floor((originY + h) / tilePx).toInt().coerceAtMost(count - 1)
                buildList { for (x in x0..x1) for (y in y0..y1) add(x to y) }
            }
            val images = remember(zoom) { mutableStateMapOf<Pair<Int, Int>, ImageBitmap>() }
            if (showTiles) LaunchedEffect(needed) {
                needed.forEach { (x, y) ->
                    if (images[x to y] == null) launch {
                        tiles.load(zoom, Math.floorMod(x, count), y)?.let { images[x to y] = it }
                    }
                }
            }
            val screen = remember(points, zoom, originX, originY) {
                points.map { Offset((mercatorX(it.longitude) * world - originX).toFloat(),
                    (mercatorY(it.latitude) * world - originY).toFloat()) }
            }
            Canvas(Modifier.fillMaxSize()) {
                drawRect(Color(0xFF061218))
                if (showTiles) {
                    val size = ceil(tilePx).toInt()
                    for ((x, y) in needed) {
                        val image = images[x to y] ?: continue
                        drawImage(image, IntOffset.Zero, IntSize(image.width, image.height),
                            IntOffset((x * tilePx - originX).toInt(), (y * tilePx - originY).toInt()),
                            IntSize(size + 1, size + 1))
                    }
                    // Altlığı koyu temaya uydur; rota öne çıksın.
                    drawRect(Color(0xFF02090B).copy(alpha = .42f))
                } else drawGrid()
                // Rota: önce koyu gölge, sonra hız renkli çizgi
                val width = 4.dp.toPx()
                for (i in 1 until screen.size) {
                    if (points[i].time - points[i - 1].time > 10_000L) continue
                    drawLine(Color.Black.copy(alpha = .55f), screen[i - 1], screen[i], width + 3.dp.toPx(),
                        StrokeCap.Round)
                }
                for (i in 1 until screen.size) {
                    if (points[i].time - points[i - 1].time > 10_000L) continue
                    drawLine(Color(speedColor(points[i].speedKmh, topSpeed)), screen[i - 1], screen[i],
                        width, StrokeCap.Round)
                }
                marker(screen.first(), GREEN, "B")
                marker(screen.last(), if (live) ORANGE else Color(0xFFFF2E3A), if (live) "●" else "S")
                northArrow()
                scaleBar(world, centerY, showTiles)
            }
        }
        // Renk göstergesi
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("0", color = WHITE, fontSize = 11.sp)
            Box(Modifier.weight(1f).height(8.dp).padding(horizontal = 6.dp)
                .background(Brush.horizontalGradient(listOf(0f, .25f, .5f, .75f, 1f).map {
                    Color(speedColor(it * 100f, 100f)) })))
            Text(if (topSpeed > 0f) "%.0f km/h".format(topSpeed) else "—", color = WHITE, fontSize = 11.sp)
        }
        Text("B: başlangıç · S: bitiş" + (if (showTiles) " · Harita © OpenStreetMap katkıda bulunanlar" else ""),
            color = Color.LightGray, fontSize = 10.sp, lineHeight = 12.sp)
    }
}

private const val MAX_DRAW_POINTS = 3_000

private fun DrawScope.drawGrid() {
    val step = 40.dp.toPx()
    var x = 0f
    while (x < size.width) { drawLine(CYAN.copy(alpha = .08f), Offset(x, 0f), Offset(x, size.height)); x += step }
    var y = 0f
    while (y < size.height) { drawLine(CYAN.copy(alpha = .08f), Offset(0f, y), Offset(size.width, y)); y += step }
}

private fun DrawScope.marker(p: Offset, color: Color, letter: String) {
    drawCircle(Color.Black.copy(alpha = .5f), 11.dp.toPx(), p)
    drawCircle(color, 9.dp.toPx(), p)
    drawCircle(WHITE, 9.dp.toPx(), p, style = Stroke(1.5.dp.toPx()))
    mapText(letter, p, Color.Black, 11.dp.toPx())
}

private fun DrawScope.northArrow() {
    val c = Offset(size.width - 22.dp.toPx(), 26.dp.toPx())
    drawCircle(Color.Black.copy(alpha = .55f), 16.dp.toPx(), c)
    val arrow = Path().apply {
        moveTo(c.x, c.y - 11.dp.toPx())
        lineTo(c.x + 6.dp.toPx(), c.y + 5.dp.toPx())
        lineTo(c.x, c.y + 1.dp.toPx())
        lineTo(c.x - 6.dp.toPx(), c.y + 5.dp.toPx())
        close()
    }
    drawPath(arrow, ORANGE)
    mapText("K", c + Offset(0f, 11.dp.toPx()), WHITE, 9.dp.toPx())
}

/** Ölçek çubuğu: harita merkezindeki enlemde 1 px'in kaç metre olduğuna göre yuvarlak bir uzunluk. */
private fun DrawScope.scaleBar(world: Float, centerY: Double, darkBox: Boolean) {
    val latitude = Math.toDegrees(kotlin.math.atan(kotlin.math.sinh(PI * (1 - 2 * centerY))))
    val metersPerPx = cos(Math.toRadians(latitude)) * 40_075_016.686 / world
    val target = metersPerPx * size.width * .28
    val magnitude = 10.0.pow(floor(kotlin.math.log10(target)))
    val nice = listOf(1.0, 2.0, 5.0, 10.0).map { it * magnitude }.last { it <= target }
    val length = (nice / metersPerPx).toFloat()
    val left = 12.dp.toPx()
    val bottom = size.height - 14.dp.toPx()
    if (darkBox) drawRect(Color.Black.copy(alpha = .5f), Offset(left - 6.dp.toPx(), bottom - 22.dp.toPx()),
        androidx.compose.ui.geometry.Size(length + 12.dp.toPx(), 30.dp.toPx()))
    drawLine(WHITE, Offset(left, bottom), Offset(left + length, bottom), 2.dp.toPx())
    drawLine(WHITE, Offset(left, bottom - 5.dp.toPx()), Offset(left, bottom), 2.dp.toPx())
    drawLine(WHITE, Offset(left + length, bottom - 5.dp.toPx()), Offset(left + length, bottom), 2.dp.toPx())
    val label = if (nice >= 1000) "%.0f km".format(nice / 1000) else "%.0f m".format(nice)
    mapText(label, Offset(left + length / 2, bottom - 12.dp.toPx()), WHITE, 11.dp.toPx())
}

private fun DrawScope.mapText(text: String, point: Offset, color: Color, sizePx: Float) {
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color.toArgb()
        textSize = sizePx
        textAlign = android.graphics.Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    drawContext.canvas.nativeCanvas.drawText(text, point.x,
        point.y - (paint.ascent() + paint.descent()) / 2f, paint)
}
