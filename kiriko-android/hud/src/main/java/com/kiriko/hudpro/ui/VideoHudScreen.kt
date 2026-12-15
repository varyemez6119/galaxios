package com.kiriko.hudpro.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.PorterDuff
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.CanvasOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.kiriko.hudpro.hud.GoProGps
import com.kiriko.hudpro.hud.HudLayout
import com.kiriko.hudpro.hud.HudRenderer
import com.kiriko.hudpro.hud.Rides
import com.kiriko.hudpro.hud.TelemetryTrack
import com.kiriko.hudpro.hud.TrackPoint
import com.kiriko.hudpro.hud.VideoSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/** Seçilen video parçası (meta veriden). offsetMs: birleşik videodaki başlangıcı. */
private data class VideoInfo(val uri: Uri, val name: String, val startMs: Long?, val durationMs: Long, val offsetMs: Long = 0L)

/** Bir veya daha fazla ardışık parçadan (GoPro bölümleri) oluşan video. */
private class VideoSet(val parts: List<VideoInfo>) {
    val durationMs = parts.sumOf { it.durationMs }
    val name = if (parts.size == 1) parts[0].name else "${parts[0].name} + ${parts.size - 1} parça"
    /** Meta veriye göre videonun başlangıcı (ilk parçanın; saat dilimi hatalı olabilir). */
    val startMs = parts[0].startMs
    fun partAt(ms: Long) = parts.lastOrNull { ms >= it.offsetMs } ?: parts[0]
}

/** GoPro adlandırması: GH011234 / GX021234 -> (dosya no, bölüm no). */
private val GOPRO = Regex("^G[HXL](\\d{2})(\\d{4})", RegexOption.IGNORE_CASE)

private fun orderParts(list: List<VideoInfo>): List<VideoInfo> {
    val sorted = list.sortedWith(compareBy<VideoInfo>(
        { GOPRO.find(it.name)?.groupValues?.get(2) ?: "" },
        { GOPRO.find(it.name)?.groupValues?.get(1) ?: "" },
        { it.startMs ?: Long.MAX_VALUE },
        { it.name }
    ))
    var off = 0L
    return sorted.map { it.copy(offsetMs = off).also { _ -> off += it.durationMs } }
}

/** Kamera saatinin gerçeğe göre farkı: "3 sa 00 dk 00.0 sn ileri" / "geri" / "doğru". */
private fun clockNote(camMinusTrue: Long): String =
    if (kotlin.math.abs(camMinusTrue) < 1000) "doğru" else fmtOffset(camMinusTrue).drop(1) + if (camMinusTrue > 0) " ileri" else " geri"

private fun fmtOffset(ms: Long): String {
    val sign = if (ms < 0) "−" else "+"
    val a = kotlin.math.abs(ms)
    val h = a / 3_600_000; val m = a / 60_000 % 60; val sec = a % 60_000 / 1000f
    return when {
        h > 0 -> "%s%d sa %02d dk %04.1f sn".format(Locale.US, sign, h, m, sec)
        m > 0 -> "%s%d dk %04.1f sn".format(Locale.US, sign, m, sec)
        else -> "%s%.1f sn".format(Locale.US, sign, sec)
    }
}

/**
 * Başka bir kamerayla (aksiyon kamerası, telefonun kendi kamerası) çekilmiş videoya, aynı anda kaydedilmiş sürüş
 * verisinden HUD basar. Veri: uygulamanın sürüş kaydı, herhangi bir GPX dosyası ya da GoPro'nun kendi GPS'i.
 * Zaman, videodaki hareket ile hız eğrisi karşılaştırılarak otomatik hizalanır; elle ince ayar yapılabilir.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun VideoHudScreen(layout: HudLayout, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var video by remember { mutableStateOf<VideoSet?>(null) }
    var track by remember { mutableStateOf<TelemetryTrack?>(null) }
    var gopro by remember { mutableStateOf<GoProGps.Result?>(null) }
    var goproScan by remember { mutableStateOf(false) }
    var usingGopro by remember { mutableStateOf(false) }
    // veri zamanı = syncStart + videoMs + fineMs
    var syncStart by remember { mutableLongStateOf(0L) }
    var fineMs by remember { mutableLongStateOf(0L) }
    var syncNote by remember { mutableStateOf<String?>(null) }
    var syncing by remember { mutableStateOf<Float?>(null) }
    var syncJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var previewAtSec by remember { mutableFloatStateOf(0f) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var rideMenu by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Int?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var transformer by remember { mutableStateOf<Transformer?>(null) }
    val rides = remember { Rides.list(context) }

    // Dosya seçici: gerçek dosya adlarını verir (GoPro GH01/GH02 sıralaması için gerekli; galeri seçicisi adları gizler)
    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val set = VideoSet(orderParts(uris.map { readVideoInfo(context, it) }))
            video = set
            previewAtSec = set.durationMs / 2000f
            gopro = null; usingGopro = false; syncNote = null
            goproScan = true
            scope.launch {
                gopro = withContext(Dispatchers.IO) { readGoPro(context, set) }
                goproScan = false
            }
        }
    }
    val pickGpx = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            track = runCatching { TelemetryTrack.fromGpx(context, uri, displayName(context, uri) ?: "GPX") }
                .getOrNull()?.takeIf { it.points.isNotEmpty() }
            usingGopro = false
            status = if (track == null) "GPX okunamadı veya içinde zamanlı nokta yok." else null
        }
    }

    /** Videonun t anı (ms) -> verideki gerçek zaman. */
    fun dataTimeFor(videoMs: Long): Long = syncStart + videoMs + fineMs

    // İlk tahmin: GoPro GPS'i varsa birebir; yoksa meta veri zamanı (gerekirse tam saat kaydırılarak); o da yoksa veri başlangıcı.
    LaunchedEffect(video, track, usingGopro) {
        val v = video ?: return@LaunchedEffect
        val t = track ?: return@LaunchedEffect
        fineMs = 0L
        val g = gopro
        if (usingGopro && g != null) {
            syncStart = g.videoStartUtcMs
            syncNote = "GoPro uydu saatiyle birebir hizalandı."
            return@LaunchedEffect
        }
        val guess = v.startMs
        syncStart = if (guess == null) t.startMs else {
            // video verinin dışında kalıyorsa saat dilimi farkı olabilir: tam saat kaydırarak en iyi örtüşeni seç
            (-14..14).map { guess + it * 3_600_000L }.maxByOrNull { s ->
                minOf(s + v.durationMs, t.endMs) - maxOf(s, t.startMs) - kotlin.math.abs(s - guess) / 1000
            }!!.let { best -> if (minOf(best + v.durationMs, t.endMs) - maxOf(best, t.startMs) > 0) best else t.startMs }
        }
        syncNote = when {
            guess == null -> "Videoda zaman bilgisi yok; veri başlangıcına hizalandı. Otomatik hizalamayı kullan."
            syncStart != guess && syncStart != t.startMs -> "Kamera saati " + clockNote(guess - syncStart) + " görünüyor (saat dilimi?). Otomatik hizalamayla doğrula."
            syncStart == t.startMs && guess != t.startMs -> "Video zamanı veriyle örtüşmüyor; veri başlangıcına hizalandı. Otomatik hizalamayı kullan."
            else -> "Video meta zamanına göre hizalandı. Otomatik hizalamayla saniye hassasiyetine getir."
        }
    }

    // Önizleme karesi: seçili anda videodan kare alınıp HUD çizilir.
    LaunchedEffect(video, track, syncStart, fineMs, previewAtSec, layout) {
        val v = video ?: return@LaunchedEffect
        val t = track
        val atMs = (previewAtSec * 1000).toLong()
        val part = v.partAt(atMs)
        preview = withContext(Dispatchers.IO) {
            runCatching {
                val retriever = MediaMetadataRetriever()
                retriever.setDataSource(context, part.uri)
                val frame = retriever.getFrameAtTime((atMs - part.offsetMs) * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                retriever.release()
                frame?.let {
                    val scale = 1280f / maxOf(it.width, it.height)
                    val small = Bitmap.createScaledBitmap(it, (it.width * scale).toInt(), (it.height * scale).toInt(), true)
                        .copy(Bitmap.Config.ARGB_8888, true)
                    if (t != null) HudRenderer().drawLayout(Canvas(small), small.width.toFloat(), small.height.toFloat(),
                        layout, t.at(dataTimeFor(atMs)))
                    small
                }
            }.getOrNull()
        }
    }

    // Dışa aktarma ilerlemesi
    LaunchedEffect(transformer) {
        val active = transformer ?: return@LaunchedEffect
        val holder = ProgressHolder()
        while (transformer === active) {
            if (active.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) progress = holder.progress
            delay(500)
        }
    }

    fun autoSync() {
        val v = video ?: return
        val t = track ?: return
        syncing = 0f
        syncNote = null
        syncJob = scope.launch {
            val job = coroutineContext[kotlinx.coroutines.Job]
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val parts = v.parts.map { VideoSync.Part(it.uri, it.offsetMs, it.durationMs) }
                    val motion = VideoSync.motion(context, parts, { p -> scope.launch { syncing = p * 0.9f } }) { job?.isActive != true }
                    VideoSync.align(motion, t, v.durationMs, v.startMs)
                }
            }
            syncing = null
            syncJob = null
            val r = result.getOrNull()
            if (r == null) {
                syncNote = "Otomatik hizalama yapılamadı" + (result.exceptionOrNull()?.message?.let { ": $it" } ?: ": video ile veri yeterince örtüşmüyor ya da veri çok kısa.") +
                    " Kaydırma düğmeleriyle elle hizala."
                return@launch
            }
            val prev = syncStart + fineMs
            syncStart = r.startMs; fineMs = 0L
            val conf = when (r.confidence) {
                VideoSync.Confidence.HIGH -> "yüksek güven"
                VideoSync.Confidence.MEDIUM -> "orta güven — önizlemeyle kontrol et"
                VideoSync.Confidence.LOW -> "düşük güven — önizlemeyle mutlaka kontrol et, gerekirse elle düzelt"
            }
            val vsMeta = v.startMs?.let { " · kamera saati " + clockNote(it - r.startMs) } ?: ""
            syncNote = "Hizalandı ($conf, uyum %.2f). Önceki konuma göre ${fmtOffset(r.startMs - prev)}$vsMeta.".format(Locale.US, r.score)
        }
    }

    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TextButton(onClick = { transformer?.cancel(); syncJob?.cancel(); onBack() }) { Text("← Menü") }
        Text("Videoya HUD Ekle", style = MaterialTheme.typography.headlineMedium)
        Text("Aksiyon kamerası veya başka bir kamerayla çektiğin videoya, aynı sürüşün verisinden HUD basar. " +
            "Veri olarak bu uygulamanın sürüş kaydını, herhangi bir GPX dosyasını ya da GoPro'nun kendi GPS'ini kullanabilirsin.",
            style = MaterialTheme.typography.bodySmall)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("1. Video", style = MaterialTheme.typography.titleMedium)
                Text(video?.let { v ->
                    "${v.name}  ·  ${fmtDuration(v.durationMs)}" + if (v.startMs == null) "  ·  zaman bilgisi yok" else ""
                } ?: "Seçilmedi")
                video?.takeIf { it.parts.size > 1 }?.let { v ->
                    Text("Parçalar sırayla birleştirildi: " + v.parts.joinToString(" → ") { it.name },
                        style = MaterialTheme.typography.bodySmall)
                }
                Button(onClick = {
                    pickVideo.launch(arrayOf("video/*"))
                }) { Text("Video seç") }
                Text("Kayıt parçalara bölündüyse (GoPro GH01…, GH02…) hepsini birlikte seç.", style = MaterialTheme.typography.bodySmall)
                if (goproScan) Text("GoPro GPS verisi aranıyor…", style = MaterialTheme.typography.bodySmall)
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("2. Sürüş verisi", style = MaterialTheme.typography.titleMedium)
                Text(track?.let { "${it.name}  ·  ${it.points.size} nokta  ·  ${fmtDuration(it.endMs - it.startMs)}" } ?: "Seçilmedi")
                gopro?.let { g ->
                    Button(onClick = {
                        track = TelemetryTrack("GoPro GPS", g.points)
                        usingGopro = true
                    }) { Text(if (usingGopro) "✓ GoPro GPS kullanılıyor" else "📡 Videonun kendi GPS'ini kullan (${g.points.size} nokta)") }
                    if (!usingGopro) Text("Bu videoda GoPro GPS'i var: ayrı kayıt ya da hizalama gerekmez.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box {
                        OutlinedButton(onClick = { rideMenu = true }) { Text("Sürüş kaydından") }
                        DropdownMenu(rideMenu, onDismissRequest = { rideMenu = false }) {
                            if (rides.isEmpty()) DropdownMenuItem(text = { Text("Kayıt yok") }, onClick = { rideMenu = false })
                            val format = SimpleDateFormat("d MMM HH:mm", Locale.forLanguageTag("tr"))
                            rides.forEach { ride ->
                                DropdownMenuItem(
                                    text = { Text("${format.format(ride.startedAt)}  ·  ${ride.durationSec / 60} dk") },
                                    onClick = { rideMenu = false; usingGopro = false; track = TelemetryTrack.fromRide(ride) }
                                )
                            }
                        }
                    }
                    OutlinedButton(onClick = { pickGpx.launch(arrayOf("*/*")) }) { Text("GPX dosyası") }
                }
            }
        }

        val v = video
        val t = track
        if (v != null && t != null) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("3. Zaman hizalama", style = MaterialTheme.typography.titleMedium)
                    if (!usingGopro) {
                        val busy = syncing != null
                        Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { autoSync() }) {
                            Text(if (busy) "Hareket inceleniyor… %${((syncing ?: 0f) * 100).roundToInt()}" else "⚡ Otomatik hizala")
                        }
                        if (busy) {
                            LinearProgressIndicator(progress = { syncing ?: 0f }, Modifier.fillMaxWidth())
                            OutlinedButton(onClick = { syncJob?.cancel(); syncJob = null; syncing = null }) { Text("İptal") }
                        } else Text("Videodaki hareketi hız verisiyle karşılaştırır. En iyi sonuç için videoda birkaç duruş-kalkış olsun.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    syncNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                    Text("Video başı = " + SimpleDateFormat("d MMM HH:mm:ss", Locale.forLanguageTag("tr")).format(java.util.Date(dataTimeFor(0))) +
                        "  ·  ince ayar ${fmtOffset(fineMs)}", style = MaterialTheme.typography.labelMedium)
                    Text("İnce ayar: hız göstergesi videodaki harekete uyana kadar kaydır.", style = MaterialTheme.typography.bodySmall)
                    Slider(fineMs / 1000f, { fineMs = (it * 10).roundToInt() * 100L }, valueRange = -60f..60f)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(-10_000L to "−10", -1_000L to "−1", -100L to "−0,1", 100L to "+0,1", 1_000L to "+1", 10_000L to "+10").forEach { (step, label) ->
                            OutlinedButton(onClick = { fineMs += step }, contentPadding = PaddingValues(horizontal = 6.dp),
                                modifier = Modifier.weight(1f)) { Text(label, maxLines = 1) }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { syncStart -= 3_600_000L }) { Text("−1 saat") }
                        OutlinedButton(onClick = { syncStart += 3_600_000L }) { Text("+1 saat") }
                        if (fineMs != 0L) TextButton(onClick = { fineMs = 0L }) { Text("Sıfırla") }
                    }
                    Text("Önizleme anı: ${fmtDuration((previewAtSec * 1000).toLong())}", style = MaterialTheme.typography.labelMedium)
                    Slider(previewAtSec, { previewAtSec = it }, valueRange = 0f..(v.durationMs / 1000f).coerceAtLeast(1f))
                    preview?.let {
                        Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().aspectRatio(it.width.toFloat() / it.height),
                            contentScale = ContentScale.Fit)
                    }
                }
            }
            val busy = transformer != null
            Button(enabled = !busy && syncing == null, modifier = Modifier.fillMaxWidth(), onClick = {
                status = null
                progress = 0
                transformer = exportWithHud(context, v, t, layout, syncStart + fineMs) { message ->
                    transformer = null
                    progress = null
                    status = message
                }
            }) { Text(if (busy) "Dışa aktarılıyor… %${progress ?: 0}" else "HUD'lu videoyu oluştur") }
            if (busy) {
                LinearProgressIndicator(progress = { (progress ?: 0) / 100f }, Modifier.fillMaxWidth())
                OutlinedButton(onClick = { transformer?.cancel(); transformer = null; progress = null; status = "İptal edildi." }) {
                    Text("İptal")
                }
            }
        }
        status?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
    }
}

private fun fmtDuration(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Tüm parçalardaki GoPro GPS'ini birleştirir; videonun 0. anının UTC karşılığını ilk bulunan parçadan çıkarır. */
private fun readGoPro(context: Context, set: VideoSet): GoProGps.Result? {
    val points = ArrayList<TrackPoint>()
    var start: Long? = null
    for (p in set.parts) {
        val r = GoProGps.read(context, p.uri) ?: continue
        points += r.points
        if (start == null) start = r.videoStartUtcMs - p.offsetMs
    }
    if (points.size < 2 || start == null) return null
    points.sortBy { it.timeMs }
    return GoProGps.Result(points, start)
}

private fun displayName(context: Context, uri: Uri): String? =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }

private fun readVideoInfo(context: Context, uri: Uri): VideoInfo {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        val date = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
        // Örn. 20261205T150025.000Z; 1904/1970 gibi boş tarihler yok sayılır.
        val start = date?.let {
            runCatching {
                SimpleDateFormat("yyyyMMdd'T'HHmmss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(it)?.time
            }.getOrNull()
        }?.takeIf { it > 1_000_000_000_000L }
        VideoInfo(uri, displayName(context, uri) ?: "video", start, duration)
    } finally {
        retriever.release()
    }
}

/**
 * Media3 Transformer ile videoyu (parçaları sırayla birleştirerek) yeniden kodlar; her kareye o anın verisiyle HUD çizer.
 * Sonuç Movies/KirikoHUD içine kaydedilir.
 */
@androidx.annotation.OptIn(UnstableApi::class)
private fun exportWithHud(
    context: Context,
    video: VideoSet,
    track: TelemetryTrack,
    layout: HudLayout,
    startMs: Long,
    onDone: (String) -> Unit
): Transformer {
    val renderer = HudRenderer()
    val items = video.parts.map { part ->
        val overlay = object : CanvasOverlay(true) {
            override fun onDraw(canvas: Canvas, presentationTimeUs: Long) {
                canvas.drawColor(AndroidColor.TRANSPARENT, PorterDuff.Mode.CLEAR)
                // Dizideki zaman damgası parçaya göre de, birleşik videoya göre de gelebilir.
                val ptsMs = presentationTimeUs / 1000
                val local = if (part.offsetMs > 0 && ptsMs >= part.offsetMs) ptsMs - part.offsetMs else ptsMs
                val data = track.at(startMs + part.offsetMs + local)
                renderer.drawLayout(canvas, canvas.width.toFloat(), canvas.height.toFloat(), layout, data)
            }
        }
        EditedMediaItem.Builder(MediaItem.fromUri(part.uri))
            .setEffects(Effects(emptyList(), listOf(OverlayEffect(listOf(overlay)))))
            .build()
    }
    val output = File(context.cacheDir, "hud_export_${System.currentTimeMillis()}.mp4")
    val main = Handler(Looper.getMainLooper())
    val transformer = Transformer.Builder(context)
        .addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                Thread {
                    val ok = copyToGallery(context, output)
                    output.delete()
                    main.post { onDone(if (ok) "Kaydedildi: Movies/KirikoHUD" else "Video oluşturuldu ama galeriye kopyalanamadı.") }
                }.start()
            }

            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                output.delete()
                onDone("Dışa aktarma hatası: ${exportException.errorCodeName}")
            }
        })
        .build()
    if (items.size == 1) transformer.start(items[0], output.absolutePath)
    else transformer.start(Composition.Builder(EditedMediaItemSequence.Builder(items).build()).build(), output.absolutePath)
    return transformer
}

private fun copyToGallery(context: Context, file: File): Boolean {
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, timestampName("KirikoHUD_edit") + ".mp4")
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/KirikoHUD")
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return false
    return runCatching {
        resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } != null
    }.getOrDefault(false).also { ok -> if (!ok) resolver.delete(uri, null, null) }
}
