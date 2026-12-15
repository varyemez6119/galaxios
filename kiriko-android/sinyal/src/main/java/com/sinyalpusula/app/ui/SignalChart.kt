package com.sinyalpusula.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sinyalpusula.app.SignalSample
import kotlin.math.roundToInt

private const val TOP_DBM = -60f
private const val BOTTOM_DBM = -125f
private const val WINDOW_MS = 5 * 60_000f

/**
 * Bağlı hücrenin son 5 dakikalık sinyal gücü. Arka plan bantları: yeşil (iyi, -95 üstü),
 * turuncu (orta), kırmızı (zayıf, -105 altı). Turuncu dikey kesikli çizgi = kule/anten değişimi.
 */
@Composable
fun SignalChart(history: List<SignalSample>, modifier: Modifier = Modifier, chartHeight: Dp = 72.dp) {
    KCard(modifier, padding = 10.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            KLabel("Geçmiş · 5 dk")
            Spacer(Modifier.weight(1f))
            if (history.isNotEmpty()) {
                val values = history.map { it.dbm }
                Stat("MİN", values.min(), barsColor(bars(values.min())))
                Spacer(Modifier.width(10.dp))
                Stat("ORT", values.average().roundToInt(), K.text)
                Spacer(Modifier.width(10.dp))
                Stat("MAKS", values.max(), barsColor(bars(values.max())))
            }
        }
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(chartHeight)
                .padding(top = 6.dp)
        ) {
            fun y(dbm: Float) = ((TOP_DBM - dbm.coerceIn(BOTTOM_DBM, TOP_DBM)) / (TOP_DBM - BOTTOM_DBM)) * size.height

            // Kalite bantları
            val bands = listOf(TOP_DBM to -95f to K.green, -95f to -105f to K.orange, -105f to BOTTOM_DBM to K.red)
            bands.forEach { (range, color) ->
                val top = y(range.first)
                drawRect(color.copy(alpha = .07f), Offset(0f, top), Size(size.width, y(range.second) - top))
            }
            listOf(-80f, -95f, -105f).forEach { level ->
                drawLine(K.border, Offset(0f, y(level)), Offset(size.width, y(level)), 1.dp.toPx())
            }

            if (history.isEmpty()) return@Canvas
            val end = history.last().timeMs
            fun x(t: Long) = size.width * (1f - (end - t) / WINDOW_MS)

            // Kule/anten değişimleri
            history.zipWithNext().forEach { (a, b) ->
                if (a.cellKey != b.cellKey) {
                    drawLine(
                        K.orange.copy(alpha = .8f), Offset(x(b.timeMs), 0f), Offset(x(b.timeMs), size.height),
                        1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
                    )
                }
            }

            val path = Path()
            history.forEachIndexed { i, s ->
                val p = Offset(x(s.timeMs), y(s.dbm.toFloat()))
                if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            }
            drawPath(path, K.blue, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            val last = history.last()
            drawCircle(barsColor(bars(last.dbm)), 4.dp.toPx(), Offset(x(last.timeMs), y(last.dbm.toFloat())))
        }
    }
}

@Composable
private fun Stat(label: String, value: Int, color: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = K.muted, fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Spacer(Modifier.width(4.dp))
        Text("$value", color = color, fontSize = 12.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace)
    }
}

/** CellRecord.bars() ile aynı eşikler. */
private fun bars(dbm: Int): Int = when {
    dbm >= -85 -> 4
    dbm >= -95 -> 3
    dbm >= -105 -> 2
    dbm >= -115 -> 1
    else -> 0
}
