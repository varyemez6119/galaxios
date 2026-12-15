package com.kiriko.hudpro.nav

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.tan

/**
 * Mini harita zemini için koyu harita karoları (Esri "Dark Gray Canvas"). Bellekte ve diskte önbelleğe alınır;
 * bir kez görülen bölge internetsiz de çizilir. Çizim iş parçacıkları get() ile alır, yoksa arka planda indirir.
 */
@SuppressLint("StaticFieldLeak")
object MapTiles {
    const val ATTRIBUTION = "© Esri"
    private const val URL_TEMPLATE =
        "https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Dark_Gray_Base/MapServer/tile/%d/%d/%d"
    private val memory = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val loading = ConcurrentHashMap.newKeySet<String>()
    private val failed = ConcurrentHashMap<String, Long>()
    private val pool = Executors.newFixedThreadPool(3)
    private var dir: File? = null

    fun init(context: Context) {
        if (dir == null) dir = File(context.cacheDir, "tiles").apply { mkdirs() }
    }

    fun get(z: Int, x: Int, y: Int): Bitmap? {
        val max = 1 shl z
        val wx = Math.floorMod(x, max)
        if (y < 0 || y >= max) return null
        val key = "$z/$wx/$y"
        memory.get(key)?.let { return it }
        val cache = dir ?: return null
        val file = File(cache, "${z}_${wx}_$y.png")
        if (loading.add(key)) {
            pool.execute {
                try {
                    var bmp = if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
                    if (bmp == null && System.currentTimeMillis() - (failed[key] ?: 0L) > 30_000) {
                        val c = (URL(URL_TEMPLATE.format(z, y, wx)).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 8000
                            readTimeout = 8000
                            setRequestProperty("User-Agent", "KirikoHUDPro/2.1 (Android)")
                        }
                        try {
                            if (c.responseCode == 200) {
                                val bytes = c.inputStream.use { it.readBytes() }
                                file.writeBytes(bytes)
                                bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            } else failed[key] = System.currentTimeMillis()
                        } finally {
                            c.disconnect()
                        }
                    }
                    bmp?.let { memory.put(key, it) }
                } catch (_: Exception) {
                    failed[key] = System.currentTimeMillis()
                } finally {
                    loading.remove(key)
                }
            }
        }
        return null
    }

    /** Web Mercator dünya pikseli (256 px karolar) — zoom z'de. */
    fun worldX(lon: Double, z: Int) = (lon + 180.0) / 360.0 * 256.0 * (1 shl z)

    fun worldY(lat: Double, z: Int): Double {
        val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * 256.0 * (1 shl z)
    }

    /** z zoomunda bir pikselin metre karşılığı. */
    fun metersPerPixel(lat: Double, z: Int) = 156_543.03392 * cos(Math.toRadians(lat)) / (1 shl z)
}
