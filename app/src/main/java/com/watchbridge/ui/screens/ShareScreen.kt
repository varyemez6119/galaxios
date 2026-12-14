package com.watchbridge.ui.screens

import android.Manifest
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.watchbridge.R
import com.watchbridge.phone.PhoneLink
import com.watchbridge.phone.Sharing
import com.watchbridge.ui.components.CapsuleButton
import com.watchbridge.ui.components.Footnote
import com.watchbridge.ui.components.NavigationRow
import com.watchbridge.ui.components.SectionHeader
import com.watchbridge.ui.components.WatchList
import com.watchbridge.ui.theme.SystemColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sends the watch's clipboard, screenshots and recordings to the iPhone, through its Galaxios
 * app. What comes from the iPhone arrives by itself: text on the clipboard, photos in Gallery.
 */
@Composable
fun ShareScreen() {
    val context = LocalContext.current
    val connected by PhoneLink.connected.collectAsState()
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var files by remember { mutableStateOf<List<WatchFile>>(emptyList()) }
    var allowed by remember { mutableStateOf(canReadMedia(context)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        allowed = canReadMedia(context)
    }

    LaunchedEffect(allowed) {
        if (allowed) files = withContext(Dispatchers.IO) { recentFiles(context) }
    }

    WatchList("Paylaş", SystemColors.Indigo) {
        if (!connected) item { Footnote("Paylaşmak için iPhone'da Galaxios'u aç.", SystemColors.Orange) }
        item {
            CapsuleButton("Panoyu Gönder", icon = R.drawable.ic_phone, enabled = connected) {
                val text = context.getSystemService(ClipboardManager::class.java).primaryClip
                    ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                status = when {
                    text.isNullOrBlank() -> "Saatte kopyalanmış bir şey yok."
                    PhoneLink.sendText(text) -> "iPhone'un panosunda."
                    else -> "iPhone uygulaması bağlı değil."
                }
            }
        }
        status?.let { item { Footnote(it) } }

        item { SectionHeader("Bu Saatte") }
        if (!allowed) item {
            CapsuleButton("Ekran Görüntülerini ve Kayıtları Göster", color = null) {
                permission.launch(arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_AUDIO))
            }
        } else if (files.isEmpty()) {
            item { Footnote("Henüz ekran görüntüsü ya da kayıt yok.") }
        }
        files.forEach { file ->
            item {
                NavigationRow(
                    file.name, if (file.isImage) R.drawable.ic_camera else R.drawable.ic_music_note,
                    if (file.isImage) SystemColors.Blue else SystemColors.Red,
                    detail = "%.1f MB · iPhone'a gönder".format(file.size / 1_048_576f)
                ) {
                    if (!connected) {
                        status = "iPhone uygulaması bağlı değil."
                        return@NavigationRow
                    }
                    if (file.size > Sharing.LARGEST_FILE) {
                        status = "${file.name} Bluetooth için çok büyük (en fazla 16 MB)."
                        return@NavigationRow
                    }
                    status = "${file.name} gönderiliyor…"
                    scope.launch {
                        val bytes = withContext(Dispatchers.IO) {
                            runCatching { context.contentResolver.openInputStream(file.uri)?.use { it.readBytes() } }.getOrNull()
                        }
                        status = when {
                            bytes == null -> "${file.name} açılamadı."
                            PhoneLink.sendFile(file.name, file.type, bytes) ->
                                if (file.isImage) "Gönderildi. iPhone'da Fotoğraflar'da." else "Gönderildi. iPhone'da Dosyalar'da."
                            else -> "Gönderim durdu. iPhone'un yanında tekrar dene."
                        }
                    }
                }
            }
        }
        item { Footnote("iPhone'dan Galaxios'taki Saatle Paylaş'ı ya da Saate Gönder kestirmelerini kullan.") }
    }
}

private class WatchFile(val uri: Uri, val name: String, val type: String, val size: Long) {
    val isImage get() = type.startsWith("image/")
}

private fun canReadMedia(context: Context) = listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_AUDIO)
    .all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

/** The newest screenshots and recordings, together. */
private fun recentFiles(context: Context): List<WatchFile> {
    fun query(collection: Uri): List<Pair<Long, WatchFile>> = runCatching {
        context.contentResolver.query(
            collection,
            arrayOf(
                MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED
            ),
            null, null, "${MediaStore.MediaColumns.DATE_ADDED} DESC"
        )?.use { c ->
            buildList {
                while (c.moveToNext() && size < MAX_FILES) {
                    val uri = ContentUris.withAppendedId(collection, c.getLong(0))
                    add(c.getLong(4) to WatchFile(uri, c.getString(1) ?: "Dosya", c.getString(2) ?: "", c.getLong(3)))
                }
            }
        }.orEmpty()
    }.getOrDefault(emptyList())
    return (query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI) + query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI))
        .sortedByDescending { it.first }.take(MAX_FILES).map { it.second }
}

private const val MAX_FILES = 15
