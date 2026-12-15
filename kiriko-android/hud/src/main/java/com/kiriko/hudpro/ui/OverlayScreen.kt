package com.kiriko.hudpro.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.kiriko.hudpro.overlay.HudOverlayService
import com.kiriko.hudpro.hud.HudLayout
import com.kiriko.hudpro.hud.HudWidget
import com.kiriko.hudpro.hud.WidgetType
import com.kiriko.hudpro.hud.newId
import com.kiriko.hudpro.hud.Settings as HudSettings

@Composable
fun OverlayScreen(layout: HudLayout, onLayoutChange: (HudLayout) -> Unit, onBack: () -> Unit, onEdit: () -> Unit) {
    val context = LocalContext.current
    var canDraw by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    val running by HudOverlayService.running.collectAsState()
    val locked by HudOverlayService.locked.collectAsState()
    val settings by HudSettings.flow.collectAsState()
    val fullScreen = settings.overlayFullScreen
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { canDraw = Settings.canDrawOverlays(context) }
    RequestPermissionsOnce(
        locationPermissions + if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
    )

    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        TextButton(onClick = onBack) { Text("← Menü") }
        Text("Ekran Üstü HUD", style = MaterialTheme.typography.headlineMedium)
        Text(
            "HUD, başka bir uygulamayı (harita, video, oyun…) kullanırken üstte kalır. " +
                "Seçili temanın tasarımı gösterilir ve değişiklikler anında yansır."
        )
        Text("Görünüm", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!fullScreen, { HudSettings.update(context) { it.copy(overlayFullScreen = false) } },
                label = { Text("Pencere") })
            FilterChip(fullScreen, { HudSettings.update(context) { it.copy(overlayFullScreen = true) } },
                label = { Text("Tam ekran") })
        }
        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (fullScreen) {
                    Text("Tam ekran", style = MaterialTheme.typography.titleMedium)
                    Text("• Temanın tam ekran (dikey/yatay) tasarımı tüm ekranı kaplar, kamera ekranındaki gibi")
                    Text("• Dokunuşlar her zaman alttaki uygulamaya geçer; HUD biraz şeffaf görünür (Android kuralı)")
                    Text("• Pencereye geçmek veya kapatmak için bildirimdeki düğmeleri kullan")
                } else {
                    Text("Pencere", style = MaterialTheme.typography.titleMedium)
                    Text("• Editördeki \"Ekran üstü\" sade tasarımı küçük bir pencerede gösterilir")
                    Text("• Tek parmakla sürükle: taşı · İki parmakla sıkıştır: boyutlandır")
                    Text("• Çift dokun: kilitle (dokunuşlar alttaki uygulamaya geçer)")
                    Text("• Kilidi açmak veya kapatmak için bildirimdeki düğmeleri kullan")
                }
                if (running) Text("Çalışırken değiştirebilirsin; HUD hemen yeni görünüme geçer.",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!canDraw) {
            Text("Bu mod için \"Diğer uygulamaların üzerinde göster\" izni gerekiyor.", color = MaterialTheme.colorScheme.error)
            Button(onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                )
            }, modifier = Modifier.fillMaxWidth()) { Text("İzin ayarını aç") }
        } else if (running) {
            Text(if (locked && !fullScreen) "Durum: çalışıyor · kilitli" else "Durum: çalışıyor",
                color = MaterialTheme.colorScheme.primary)
            if (!fullScreen) {
                Button(onClick = { HudOverlayService.toggleLock(context) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (locked) "Kilidi aç" else "Kilitle")
                }
            }
            OutlinedButton(onClick = { HudOverlayService.stop(context) }, modifier = Modifier.fillMaxWidth()) {
                Text("Ekran üstü HUD'u kapat")
            }
        } else {
            Button(onClick = { HudOverlayService.start(context) }, modifier = Modifier.fillMaxWidth()) {
                Text("Ekran üstü HUD'u başlat")
            }
        }
        Text("Telefon performansı", style = MaterialTheme.typography.titleMedium)
        Text("İşlemci, grafik işlemci, bellek, depolama, ağ hızı ve sıcaklık; görev yöneticisindeki gibi canlı grafiklerle. " +
            "Tek tek göstergeler (CPU, GPU, RAM, Depolama, Ağ, Isı) editörden de eklenebilir.",
            style = MaterialTheme.typography.bodySmall)
        if (fullScreen) {
            val has = layout.widgets.any { it.type == WidgetType.PERF }
            OutlinedButton(onClick = {
                onLayoutChange(
                    if (has) layout.copy(
                        widgets = layout.widgets.filterNot { it.type == WidgetType.PERF },
                        landscapeWidgets = layout.landscapeWidgets.filterNot { it.type == WidgetType.PERF }
                    ) else layout.copy(
                        widgets = layout.widgets + HudWidget(newId(), WidgetType.PERF, .5f, .62f, 1.2f),
                        landscapeWidgets = layout.widgetsFor(true) + HudWidget(newId(), WidgetType.PERF, .78f, .55f, .9f)
                    )
                )
            }, modifier = Modifier.fillMaxWidth()) {
                Text(if (has) "Performans panelini bu temadan kaldır" else "Performans panelini bu temaya ekle")
            }
        } else {
            val perfOnly = layout.overlayWidgets.size == 1 && layout.overlayWidgets[0].type == WidgetType.PERF
            OutlinedButton(onClick = {
                onLayoutChange(
                    layout.copy(overlayWidgets = if (perfOnly) emptyList()
                    else listOf(HudWidget(newId(), WidgetType.PERF, .5f, .5f, 1.45f)))
                )
            }, modifier = Modifier.fillMaxWidth()) {
                Text(if (perfOnly) "Pencerede HUD göstergelerine dön" else "Pencerede performans paneli göster")
            }
        }
        OutlinedButton(onClick = onEdit, modifier = Modifier.fillMaxWidth()) { Text("Tasarımı düzenle") }
    }
}
