package com.kiriko.sensorpro

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * OpenStreetMap harita karoları: bellek → disk önbelleği → ağ. OSM karo kullanım kuralları
 * gereği uygulamayı tanıtan bir User-Agent gönderilir ve en fazla 2 eşzamanlı bağlantı açılır.
 * Karolar 30 gün diskte tutulur; internet yoksa önbellekteki karolar kullanılır.
 */
internal class MapTiles private constructor(context: Context) {
    private val folder = File(context.cacheDir, "osm_tiles")
    private val memory = LruCache<String, ImageBitmap>(48)
    private val network = Semaphore(2)

    suspend fun load(zoom: Int, x: Int, y: Int): ImageBitmap? {
        val key = "$zoom/$x/$y"
        memory.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            val file = File(folder, "$key.png")
            val fresh = file.exists() && System.currentTimeMillis() - file.lastModified() < MAX_AGE_MS
            val bytes = (if (fresh) runCatching { file.readBytes() }.getOrNull() else null)
                ?: download(zoom, x, y)?.also { data ->
                    runCatching { file.parentFile?.mkdirs(); file.writeBytes(data) }
                }
                ?: runCatching { file.takeIf { it.exists() }?.readBytes() }.getOrNull() // eski karo, çevrimdışı
            bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()
                ?.also { memory.put(key, it) }
        }
    }

    private suspend fun download(zoom: Int, x: Int, y: Int): ByteArray? = network.withPermit {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL("https://tile.openstreetmap.org/$zoom/$x/$y.png").openConnection()
                as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("User-Agent", USER_AGENT)
            }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) null
            else connection.inputStream.use { it.readBytes() }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        private const val USER_AGENT = "KirikoSensorPro/1.9 (Android ride telemetry app)"
        private const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000
        @Volatile private var instance: MapTiles? = null

        fun get(context: Context): MapTiles = instance ?: synchronized(this) {
            instance ?: MapTiles(context.applicationContext).also { instance = it }
        }
    }
}
