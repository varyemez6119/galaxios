package com.kiriko.obd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

private val tr = Locale.forLanguageTag("tr")

/** Kiriko Panel'in koyu temasıyla aynı renkler. */
object K {
    val bg = Color(0xFF050505)
    val card = Color(0xFF121214)
    val stat = Color(0xFF1C1C1E)
    val border = Color(0xFF222222)
    val text = Color.White
    val muted = Color(0xFF8A8A8E)
    val orange = Color(0xFFFF5F1F)
    val blue = Color(0xFF00D1FF)
    val green = Color(0xFF34C759)
    val red = Color(0xFFFF3B30)
    val yellow = Color(0xFFFFCC00)
}


private val scheme = darkColorScheme(
    primary = K.orange,
    onPrimary = Color.White,
    secondary = K.blue,
    background = K.bg,
    onBackground = K.text,
    surface = K.card,
    onSurface = K.text,
    surfaceVariant = K.stat,
    onSurfaceVariant = K.muted,
    outline = K.border,
    error = K.red,
)

@Composable
fun KirikoTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = scheme, content = content)

/** Kiriko kartı: koyu zemin, ince kenarlık, yuvarlak köşe. */
@Composable
fun KCard(
    modifier: Modifier = Modifier,
    tint: Color? = null,
    radius: Dp = 16.dp,
    padding: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(radius)
    Column(
        modifier
            .fillMaxWidth()
            .background(K.card, shape)
            .then(if (tint != null) Modifier.background(tint.copy(alpha = .08f), shape) else Modifier)
            .border(1.dp, tint?.copy(alpha = .35f) ?: K.border, shape)
            .padding(padding),
        content = content,
    )
}

/** Küçük, büyük harfli, aralıklı etiket (Kiriko'daki "HDOP", "HIZ" yazıları gibi). */
@Composable
fun KLabel(text: String, color: Color = K.muted, modifier: Modifier = Modifier) = Text(
    text.uppercase(tr),
    modifier = modifier,
    color = color,
    fontSize = 9.sp,
    fontWeight = FontWeight.Bold,
    letterSpacing = 2.sp,
)

/** Kalın, eş aralıklı değer. */
@Composable
fun KValue(text: String, color: Color = K.text, size: TextUnit = 20.sp, mono: Boolean = true) = Text(
    text,
    color = color,
    fontSize = size,
    fontWeight = FontWeight.Black,
    fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
    // Rakamlar tek satır; "Kayıtlı değil" gibi açıklamalar iki satıra inebilir
    maxLines = if (mono) 1 else 2,
    lineHeight = if (mono) size * 1.15f else size * 1.05f,
)

/** Etiket + değer kutusu. */
@Composable
fun KBox(title: String, value: String, color: Color, modifier: Modifier = Modifier, size: TextUnit = 18.sp, mono: Boolean = true) =
    KCard(modifier, padding = 10.dp) {
        KLabel(title, modifier = Modifier.padding(bottom = 4.dp))
        KValue(value, color, size, mono)
    }

/** Yuvarlak, renkli çerçeveli rozet (Kiriko'daki "UYDU BİLGİSİ" gibi). */
@Composable
fun KPill(text: String, color: Color, content: @Composable BoxScope.() -> Unit = {}) = Box(
    Modifier
        .background(color.copy(alpha = .1f), RoundedCornerShape(50))
        .border(1.dp, color.copy(alpha = .3f), RoundedCornerShape(50))
        .padding(horizontal = 12.dp, vertical = 5.dp)
) {
    Text(text.uppercase(tr), color = color, fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
    content()
}
