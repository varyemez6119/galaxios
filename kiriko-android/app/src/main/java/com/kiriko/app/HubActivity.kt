package com.kiriko.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Bg = Color(0xFF050505)
private val Card = Color(0xFF121214)
private val Border = Color(0xFF222222)
private val Muted = Color(0xFF8A8A8E)
private val Orange = Color(0xFFFF5F1F)
private val Blue = Color(0xFF28BDFF)

private data class Module(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val color: Color,
    val activity: String,
)

private val modules = listOf(
    Module("Kiriko Panel", "Motosiklet paneli: hız, yatış, sürüş kaydı, uydu", Icons.Filled.Dashboard, Color(0xFFBF5AF2), "com.kiriko.dash.MainActivity"),
    Module("Kiriko OBD", "OBD-II göstergeler, arıza kodları, Android Auto", Icons.Filled.Speed, Orange, "com.kiriko.obd.MainActivity"),
    Module("HUD Pro", "Canlı kamera üstünde akıllı HUD ve AR", Icons.Filled.ViewInAr, Blue, "com.kiriko.hudpro.MainActivity"),
    Module("Sensör Pro", "Ufuk, pusula, GPS, barometre, grafik ve kayıt", Icons.Filled.Sensors, Color(0xFF34C759), "com.kiriko.sensorpro.MainActivity"),
    Module("AI Radar", "Araç / insan tespiti, sayım, plaka okuma", Icons.Filled.Radar, Color(0xFFFF2D55), "com.kiriko.aidetect.MainActivity"),
    Module("Sinyal Pusulası", "En yakın kule, sinyal gücü ve kule haritası", Icons.Filled.CellTower, Color(0xFFFFCC00), "com.sinyalpusula.app.kiriko.KirikoSignalActivity"),
)

/** Kiriko ana ekranı: 5 uygulama tek yerde (iPhone sürümündeki sekmelerin Android karşılığı). */
class HubActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Hub { open(it) } }
    }

    private fun open(m: Module) {
        startActivity(Intent().setClassName(this, m.activity))
    }
}

@Composable
private fun Hub(onOpen: (Module) -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF0B1220), Bg)))
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                painterResource(R.drawable.ic_kiriko_bg), null,
                Modifier.size(64.dp).clip(RoundedCornerShape(16.dp))
            )
            Spacer(Modifier.width(14.dp))
            Column {
                Text("KIRIKO", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Black, letterSpacing = 4.sp)
                Text("Araç ve sensör araçları", color = Muted, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        modules.forEach { m -> ModuleCard(m) { onOpen(m) } }
        Spacer(Modifier.height(8.dp))
        Text(
            "İpucu: Kiriko simgesine basılı tutarak Panel, OBD, HUD ve Radar'ı doğrudan açabilirsin.",
            color = Muted, fontSize = 12.sp
        )
    }
}

@Composable
private fun ModuleCard(m: Module, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Card)
            .border(1.dp, Border, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(m.color.copy(alpha = 0.16f))
                .border(1.dp, m.color.copy(alpha = 0.5f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(m.icon, null, tint = m.color, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(m.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(m.subtitle, color = Muted, fontSize = 13.sp)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Muted)
    }
}
