package com.kiriko.sensorpro

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal val tabs = listOf("Gösterge", "GPS", "Barometre", "Grafik", "Kayıtlar", "0–100")
@Composable
internal fun ReferenceNavigation(page: Int, changePage: (Int) -> Unit,
    openSettings: () -> Unit, openPages: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 55.dp)
        .background(Brush.verticalGradient(listOf(Color(0xFF102127), BG)))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            NavigationAction("Montaj ayarları", false, openSettings)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { BrandHeader() }
            NavigationAction("Ekran seç", true, openPages)
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 3.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        tabs.forEachIndexed { index, label ->
            val selected = page == index
            val accent = if (selected) ORANGE else CYAN
            Column(
                Modifier.weight(1f).heightIn(min = 51.dp)
                    .neonFrame(accent, emphasized = selected)
                    .selectable(selected = selected, role = Role.Tab) { changePage(index) }
                    .padding(vertical = 5.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                TabIcon(index, accent)
                Text(label, color = if (selected) Color(0xFFFFE6BD) else WHITE,
                    // 6 sekme dar ekrana sığsın: biraz küçük ve sıkı yazı.
                    fontSize = 10.sp, lineHeight = 12.sp, letterSpacing = (-0.3).sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun NavigationAction(label: String, search: Boolean, action: () -> Unit) {
    Box(Modifier.size(44.dp).clickable(role = Role.Button, onClick = action)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(21.dp)) {
            val width = 1.6.dp.toPx()
            if (search) {
                val lens = Offset(size.width * .43f, size.height * .43f)
                drawCircle(WHITE, size.width * .29f, lens, style = Stroke(width))
                drawLine(WHITE, Offset(size.width * .65f, size.height * .65f),
                    Offset(size.width * .91f, size.height * .91f), width, StrokeCap.Round)
            } else {
                for (y in listOf(.27f, .50f, .73f)) {
                    drawLine(WHITE, Offset(size.width * .13f, size.height * y),
                        Offset(size.width * .87f, size.height * y), width, StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
private fun BrandHeader() {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.width(142.dp).height(22.dp)) {
            val x = size.width / 2f
            val y = size.height
            for (side in listOf(-1f, 1f)) {
                val wing = Path().apply {
                    moveTo(x + side * x, y * .36f)
                    lineTo(x + side * x * .28f, y * .36f)
                    lineTo(x + side * x * .10f, y * .80f)
                    lineTo(x + side * x * .40f, y * .53f)
                    close()
                }
                drawPath(wing, Brush.horizontalGradient(listOf(ORANGE, WHITE, ORANGE)))
                drawLine(ORANGE, Offset(x + side * x * .26f, y * .70f),
                    Offset(x + side * x * .62f, y * .70f), 1.dp.toPx())
            }
            val mark = Path().apply {
                moveTo(x + 12.dp.toPx(), 0f)
                lineTo(x - 2.dp.toPx(), y)
                lineTo(x - 11.dp.toPx(), y * .55f)
                lineTo(x + 2.dp.toPx(), y * .54f)
                close()
            }
            drawPath(mark, ORANGE)
        }
        Text(buildAnnotatedString {
            append("KIRIKO SENSOR ")
            withStyle(SpanStyle(color = ORANGE)) { append("PRO") }
        }, color = WHITE, fontSize = 20.sp, lineHeight = 22.sp, maxLines = 1,
            fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic)
    }
}

@Composable
private fun TabIcon(index: Int, accent: Color) {
    Canvas(Modifier.size(23.dp, 22.dp).padding(2.dp)) {
        val stroke = 1.6.dp.toPx()
        fun position(x: Float, y: Float) = Offset(size.width * x, size.height * y)
        fun segment(x1: Float, y1: Float, x2: Float, y2: Float) {
            drawLine(accent, position(x1, y1), position(x2, y2), stroke,
                androidx.compose.ui.graphics.StrokeCap.Round)
        }
        val outline = androidx.compose.ui.graphics.drawscope.Stroke(stroke)
        when (index) {
            0 -> {
                drawArc(accent, 180f, 180f, false, position(.05f, .15f),
                    androidx.compose.ui.geometry.Size(size.width * .90f, size.height * 1.10f), style = outline)
                segment(.05f, .70f, .95f, .70f)
                segment(.48f, .65f, .71f, .33f)
            }
            1 -> {
                drawCircle(accent, size.height * .30f, position(.50f, .36f), style = outline)
                drawCircle(accent, stroke, position(.50f, .36f))
                segment(.26f, .54f, .50f, .96f)
                segment(.74f, .54f, .50f, .96f)
            }
            2 -> {
                drawCircle(accent, size.height * .37f, position(.50f, .56f), style = outline)
                segment(.50f, .11f, .50f, .00f)
                segment(.50f, .56f, .66f, .34f)
            }
            3 -> for (i in 1..4) segment(i * .20f, .89f, i * .20f, .94f - i * .19f)
            4 -> {
                val path = Path().apply {
                    moveTo(size.width * .20f, size.height * .06f)
                    lineTo(size.width * .65f, size.height * .06f)
                    lineTo(size.width * .82f, size.height * .27f)
                    lineTo(size.width * .82f, size.height * .94f)
                    lineTo(size.width * .20f, size.height * .94f)
                    close()
                }
                drawPath(path, accent, style = outline)
                for (y in listOf(.42f, .60f, .78f)) segment(.36f, y, .66f, y)
            }
            5 -> {
                // Kronometre
                drawCircle(accent, size.height * .38f, position(.50f, .58f), style = outline)
                segment(.40f, .04f, .60f, .04f)
                segment(.50f, .04f, .50f, .20f)
                segment(.50f, .58f, .68f, .40f)
                segment(.84f, .22f, .92f, .14f)
            }
        }
    }
}

internal fun Modifier.neonFrame(accent: Color = CYAN, emphasized: Boolean = false): Modifier = drawWithCache {
    val inset = 1.dp.toPx()
    val cut = minOf(10.dp.toPx(), size.width / 4f, size.height / 4f)
    val width = size.width - inset
    val height = size.height - inset
    val frame = Path().apply {
        moveTo(cut, inset)
        lineTo(width - cut, inset)
        lineTo(width, cut)
        lineTo(width, height - cut)
        lineTo(width - cut, height)
        lineTo(cut, height)
        lineTo(inset, height - cut)
        lineTo(inset, cut)
        close()
    }
    val floor = if (emphasized) Brush.verticalGradient(listOf(Color(0xFF613509),
        Color(0xFF211405), Color(0xFF3E2006))) else
        Brush.verticalGradient(listOf(Color(0xFF0C2029), Color(0xFF030D12), Color(0xFF081B23)))
    val rail = Brush.linearGradient(listOf(accent.copy(alpha = .65f),
        if (emphasized) Color(0xFFFFD18F) else Color(0xFFC8FFFF), accent.copy(alpha = .86f), accent.copy(alpha = .40f)))
    val shine = Brush.horizontalGradient(0f to Color.Transparent, .39f to Color.Transparent,
        .5f to Color.White.copy(alpha = .75f), .61f to Color.Transparent, 1f to Color.Transparent)
    onDrawBehind {
        drawPath(frame, floor)
        drawPath(frame, accent.copy(alpha = .08f), style = Stroke(6.dp.toPx()))
        drawPath(frame, accent.copy(alpha = .20f), style = Stroke(3.dp.toPx()))
        drawPath(frame, rail, style = Stroke(1.dp.toPx()))
        drawLine(shine, Offset(cut, inset), Offset(width - cut, inset), 1.dp.toPx())
    }
}
