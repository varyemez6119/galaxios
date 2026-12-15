package com.kiriko.hudpro.ui

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.kiriko.hudpro.hud.HudData
import com.kiriko.hudpro.hud.HudLayout
import com.kiriko.hudpro.hud.HudRenderer
import com.kiriko.hudpro.hud.HudSensors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun hudData(): State<HudData> = HudSensors.state.collectAsState()

private var cachedFov: Float? = null

/** Arka kameranın uzun kenar görüş açısı (derece); gerçek ufuk çizgisi için. */
fun cameraFovDeg(context: Context): Float =
    cachedFov ?: Math.toDegrees(backCameraLongSideFov(context).toDouble()).toFloat().also { cachedFov = it }

/** Yerleşimi canlı verilerle çizen Compose yüzeyi. */
@Composable
fun HudCanvas(
    layout: HudLayout,
    data: HudData,
    modifier: Modifier = Modifier,
    selectedId: String? = null,
    widgets: List<com.kiriko.hudpro.hud.HudWidget>? = null
) {
    val context = LocalContext.current
    val renderer = remember { HudRenderer().apply { fovLongDeg = cameraFovDeg(context) } }
    Canvas(modifier) {
        drawIntoCanvas {
            renderer.drawLayout(it.nativeCanvas, size.width, size.height, layout, data, selectedId, widgets)
        }
    }
}

/**
 * Canlı verileri kendi içinde okuyan HUD yüzeyi. Sensör verisi saniyede ~50 kez değişir; veriyi yalnızca bu
 * bileşen okursa ekranın geri kalanı (butonlar dahil) her seferinde yeniden oluşturulmaz.
 */
@Composable
fun LiveHudCanvas(layout: HudLayout, modifier: Modifier = Modifier) {
    val data by hudData()
    HudCanvas(layout, data, modifier)
}

/**
 * Yeniden oluşturmalarda sıfırlanmayan dokunma algılayıcı. Butonun durumu değişirken (kayıt başladı/bitti)
 * gelen dokunuşların kaybolmaması için clickable yerine kullanılır.
 */
fun Modifier.stableTap(onTap: State<() -> Unit>): Modifier = pointerInput(Unit) {
    detectTapGestures { onTap.value() }
}

fun Context.granted(permission: String) =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/** Ekrana ilk girişte eksik izinleri bir kez ister; konum izni gelirse sensörleri günceller. */
@Composable
fun RequestPermissionsOnce(permissions: List<String>, onResult: () -> Unit = {}) {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        HudSensors.refreshLocation()
        onResult()
    }
    LaunchedEffect(Unit) {
        val missing = permissions.filterNot { context.granted(it) }
        if (missing.isNotEmpty()) launcher.launch(missing.toTypedArray())
    }
}

val locationPermissions = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

fun timestampName(prefix: String): String =
    prefix + "_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

/** Fotoğrafı Galeri > Pictures/KirikoHUD içine JPEG olarak kaydeder. */
fun saveBitmapToGallery(context: Context, bitmap: Bitmap): Boolean {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, timestampName("KirikoHUD") + ".jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        if (Build.VERSION.SDK_INT >= 29) {
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/KirikoHUD")
        }
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
    return runCatching {
        resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) } == true
    }.getOrDefault(false).also { ok -> if (!ok) resolver.delete(uri, null, null) }
}
