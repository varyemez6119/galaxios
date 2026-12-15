package com.kiriko.sensorpro

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** Ölçülen basınç ve bilinen rakımdan deniz seviyesi basıncı (QNH, hPa). */
internal fun seaLevelPressure(pressure: Float, altitude: Float): Float {
    if (!pressure.isFinite() || !altitude.isFinite() || altitude >= 44_000f) return Float.NaN
    return (pressure / (1.0 - altitude / 44_330.0).pow(5.255)).toFloat()
}

/** İbre açıları (derece, saat yönü, 0 = tepe): uzun ibre 1000 m'de, kısa ibre 10 000 m'de bir tur. */
internal fun altimeterNeedles(altitude: Float): Pair<Float, Float> {
    val hundreds = ((altitude % 1000f) + 1000f) % 1000f / 1000f * 360f
    val thousands = ((altitude % 10_000f) + 10_000f) % 10_000f / 10_000f * 360f
    return hundreds to thousands
}

/** Uçak tipi analog altimetre. */
@Composable
internal fun AltimeterDial(altitude: Float, verticalSpeed: Float, qnh: Float, modifier: Modifier) {
    Canvas(modifier) {
        val radius = size.minDimension / 2f - 4.dp.toPx()
        val c = center
        fun point(degrees: Float, distance: Float): Offset {
            val a = Math.toRadians(degrees.toDouble())
            return c + Offset(sin(a).toFloat() * distance, -cos(a).toFloat() * distance)
        }
        val unit = radius / 100f
        // Gövde ve çerçeve
        drawCircle(Color(0xFF020A10), radius)
        val ring = Brush.sweepGradient(listOf(CYAN, ORANGE, CYAN, ORANGE, CYAN), c)
        drawCircle(ring, radius, style = Stroke(9f * unit), alpha = .18f)
        drawCircle(ring, radius, style = Stroke(2f * unit))
        // 50 bölme: her biri 20 m; 10 ana bölme her biri 100 m
        for (i in 0 until 50) {
            val major = i % 5 == 0
            val angle = i * 7.2f
            drawLine(if (major) WHITE else WHITE.copy(alpha = .6f),
                point(angle, radius - 5f * unit), point(angle, radius - (if (major) 17f else 10f) * unit),
                strokeWidth = (if (major) 2.4f else 1.2f) * unit)
        }
        for (digit in 0..9) {
            dialLabel(digit.toString(), point(digit * 36f, radius - 29f * unit),
                if (digit == 0) ORANGE else WHITE, 15f * unit)
        }
        dialLabel("ALT", c + Offset(0f, -radius * .50f), CYAN, 9f * unit)
        dialLabel("×100 m", c + Offset(0f, -radius * .37f), CYAN.copy(alpha = .8f), 7.5f * unit)
        // QNH penceresi
        val window = Size(48f * unit, 15f * unit)
        val windowTop = c + Offset(-window.width / 2f, radius * .13f)
        drawRect(Color(0xFF0C2029), windowTop, window)
        drawRect(CYAN.copy(alpha = .6f), windowTop, window, style = Stroke(1f * unit))
        dialLabel(if (qnh.isFinite()) "QNH %.0f".format(qnh) else "QNH —",
            windowTop + Offset(window.width / 2f, window.height / 2f), WHITE, 8.5f * unit)
        // Sayısal okuma
        // Alt yarıdaki "5" rakamına (≈0,71 r) değmeyecek şekilde yerleştirildi.
        dialLabel(altitude.display("%.0f m"), c + Offset(0f, radius * .43f), ORANGE, 14f * unit)
        dialLabel(verticalSpeed.display("%+.1f m/s"), c + Offset(0f, radius * .575f), CYAN, 8.5f * unit)
        if (altitude.isFinite()) {
            val (long, short) = altimeterNeedles(altitude)
            needle(c, short, radius * .52f, 7f * unit, WHITE)
            needle(c, long, radius * .80f, 4f * unit, ORANGE)
        }
        drawCircle(WHITE, 5f * unit, c)
        drawCircle(Color(0xFF020A10), 2f * unit, c)
    }
}

private fun DrawScope.needle(c: Offset, degrees: Float, length: Float, width: Float, color: Color) {
    rotate(degrees, pivot = c) {
        val path = Path().apply {
            moveTo(c.x, c.y - length)
            lineTo(c.x + width / 2f, c.y - length + width * 2.2f)
            lineTo(c.x + width / 2f, c.y + length * .12f)
            lineTo(c.x - width / 2f, c.y + length * .12f)
            lineTo(c.x - width / 2f, c.y - length + width * 2.2f)
            close()
        }
        drawPath(path, color)
        drawLine(Color.Black.copy(alpha = .35f), Offset(c.x, c.y - length + width * 2.4f),
            Offset(c.x, c.y), strokeWidth = 1f, cap = StrokeCap.Round)
    }
}

private fun DrawScope.dialLabel(text: String, point: Offset, color: Color, sizePx: Float) {
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color.toArgb()
        textSize = sizePx
        textAlign = android.graphics.Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    drawContext.canvas.nativeCanvas.drawText(text, point.x,
        point.y - (paint.ascent() + paint.descent()) / 2f, paint)
}
