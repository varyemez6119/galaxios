package com.kiriko.hudpro.ui

import android.Manifest
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kiriko.hudpro.hud.HudLayout
import com.kiriko.hudpro.hud.HudSensors
import com.kiriko.hudpro.record.CameraSession
import kotlinx.coroutines.delay

/** Ekran açıkken telefonun kendiliğinden kararmasını engeller. */
@Composable
fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

/**
 * Kamera HUD ekranı. Kamera CameraSession'a aittir: bu ekrandan çıkınca ya da ekran kapanınca kayıt yoksa kamera
 * kapanır; kayıt sürüyorsa arka planda devam eder ve geri dönünce önizleme yeniden bağlanır.
 */
@Composable
fun CameraHudScreen(layout: HudLayout, onBack: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    KeepScreenOn()
    var cameraGranted by remember { mutableStateOf(context.granted(Manifest.permission.CAMERA)) }
    RequestPermissionsOnce(listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO) + locationPermissions) {
        cameraGranted = context.granted(Manifest.permission.CAMERA)
    }
    SideEffect { CameraSession.layout.set(layout) }
    val onRecord = rememberUpdatedState({
        if (!CameraSession.ready) Unit
        else if (CameraSession.isRecording()) CameraSession.stopRecording() else CameraSession.startRecording()
    })
    val onPhoto = rememberUpdatedState({
        if (CameraSession.ready && !CameraSession.capturing) CameraSession.takePhoto()
    })
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    val orientation = LocalConfiguration.current.orientation
    LaunchedEffect(orientation) { CameraSession.updateRotation() }

    // Uygulama görünürken önizlemeyi bağla, gizlenince ayır.
    DisposableEffect(owner, previewView) {
        val view = previewView ?: return@DisposableEffect onDispose { }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> CameraSession.attach(context, view)
                Lifecycle.Event.ON_STOP -> CameraSession.detach(view)
                else -> Unit
            }
        }
        if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) CameraSession.attach(context, view)
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            CameraSession.detach(view)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (cameraGranted) {
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FIT_CENTER
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    }.also { previewView = it }
                },
                modifier = Modifier.fillMaxSize()
            )
            // Efekt desteklenmeyen cihazlarda HUD yalnızca ekranda gösterilir.
            if (!CameraSession.effectActive) LiveHudCanvas(layout, Modifier.fillMaxSize())
        } else {
            Text(
                "Canlı kamera için kamera izni gerekiyor. Android ayarlarından izin verip geri dön.",
                Modifier.align(Alignment.Center).padding(24.dp), color = Color.White
            )
        }

        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(shape = MaterialTheme.shapes.large, color = Color(0xCC0B1019)) {
                TextButton(onClick = onBack) { Text("← Menü") }
            }
            Surface(shape = MaterialTheme.shapes.large, color = Color(0xCC0B1019)) {
                TextButton(onClick = {
                    HudSensors.calibrate(context)
                    CameraSession.message = "Ufuk sıfırlandı: şu anki duruş düz kabul edildi."
                }) { Text("Ufku sıfırla") }
            }
            Spacer(Modifier.weight(1f))
            if (CameraSession.recording) RecordingBadge(CameraSession.recordingStartedAt)
        }

        CameraSession.message?.let { message ->
            LaunchedEffect(message) { delay(3500); CameraSession.message = null }
            Surface(
                Modifier.align(Alignment.Center).padding(24.dp),
                color = Color(0xE00B1019), shape = RoundedCornerShape(14.dp)
            ) { Text(message, Modifier.padding(14.dp), color = Color.White) }
        }

        if (cameraGranted) {
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (CameraSession.recording) {
                    Text("Ekranı kapatabilir veya uygulamadan çıkabilirsin; kayıt sürer.",
                        color = Color.White, style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.background(Color(0x99000000), RoundedCornerShape(6.dp)).padding(6.dp))
                    Spacer(Modifier.height(8.dp))
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RoundButton(if (CameraSession.capturing) "..." else "FOTO", onPhoto)
                    Box(
                        Modifier.size(78.dp).clip(CircleShape).border(4.dp, Color.White, CircleShape)
                            .stableTap(onRecord),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            Modifier.size(if (CameraSession.recording) 30.dp else 58.dp)
                                .clip(if (CameraSession.recording) RoundedCornerShape(6.dp) else CircleShape)
                                .background(Color(0xFFFF3040))
                        )
                    }
                    Spacer(Modifier.size(64.dp))
                }
            }
        }
    }
}

@Composable
private fun RecordingBadge(startedAt: Long) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(500); now = System.currentTimeMillis() } }
    val seconds = ((now - startedAt) / 1000).coerceAtLeast(0).toInt()
    Surface(color = Color(0xCCFF3040), shape = RoundedCornerShape(8.dp)) {
        Text("● REC  %02d:%02d".format(seconds / 60, seconds % 60), Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            color = Color.White)
    }
}

@Composable
private fun RoundButton(label: String, onTap: State<() -> Unit>) {
    Box(
        Modifier.size(64.dp).clip(CircleShape).background(Color(0xCC0B1019))
            .border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
            .stableTap(onTap),
        contentAlignment = Alignment.Center
    ) { Text(label, color = Color.White, style = MaterialTheme.typography.labelMedium) }
}
