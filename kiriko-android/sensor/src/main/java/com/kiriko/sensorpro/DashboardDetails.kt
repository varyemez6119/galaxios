package com.kiriko.sensorpro

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun BarometerPage(telemetry: Telemetry) {
    val data = telemetry.sensors
    PageTitle("BAROMETRE / ALTİMETRE")
    // Barometre ve altimetre yan yana.
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        GaugeCard("BAROMETRE", Modifier.weight(1f)) {
            PressureGauge(data.pressure, Modifier.fillMaxWidth().aspectRatio(1f))
        }
        GaugeCard("ALTİMETRE", Modifier.weight(1f)) {
            AltimeterDial(telemetry.altitude, telemetry.verticalSpeed,
                seaLevelPressure(data.pressure, telemetry.altitude.takeIf {
                    telemetry.altitudeSource == "RAKIM (BAROMETRE)" } ?: Float.NaN),
                Modifier.fillMaxWidth().aspectRatio(1f))
        }
    }
    if (!data.hasPressure) Text("Bu telefonda barometre sensörü yok.", color = ORANGE)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoBox(telemetry.altitudeSource, telemetry.altitude.display("%.1f m"), ORANGE, Modifier.weight(1f), detail = telemetry.altitudeStatus)
        InfoBox("YÜKSEKLİK FARKI", telemetry.relativeAltitude.display("%+.1f m"), CYAN, Modifier.weight(1f))
    }
    Row(Modifier.fillMaxWidth().neonFrame().padding(horizontal = 12.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text("↕  Dikey Hız", color = CYAN, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(telemetry.verticalSpeed.display("%+.1f m/s"), color = ORANGE,
            fontSize = 23.sp, fontWeight = FontWeight.Black)
    }
    Trend("BASINÇ (hPa)", telemetry.samples, ORANGE, "%.1f hPa") { it.pressure }
    Trend("RAKIM (m)", telemetry.samples, CYAN, "%.1f m") { it.altitude }
    HudButton("Yükseklik farkını sıfırla", Modifier.fillMaxWidth(), enabled = telemetry.altitude.isFinite()) {
        telemetry.zeroAltitude()
    }
}

@Composable
private fun GaugeCard(title: String, modifier: Modifier, content: @Composable () -> Unit) {
    Column(modifier.neonFrame().padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = WHITE, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        content()
    }
}