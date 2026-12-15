package com.sinyalpusula.app.data

import android.util.Log
import com.sinyalpusula.app.model.CellRecord
import com.sinyalpusula.app.model.TowerLocation
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Bir kule sorgusunun sonucu. */
sealed class Lookup {
    data class Found(val tower: TowerLocation) : Lookup()
    /** Sorgu tekrar edilmeden önce beklenecek süre ve ekranda gösterilecek açıklama. */
    data class Failed(val message: String, val retryAfterMs: Long) : Lookup()
}

/** getInArea'dan gelen bir hücre. */
data class AreaCell(
    val lat: Double,
    val lon: Double,
    val radio: String,
    val cellId: Long,
    val lac: Int,
    val range: Int,
    val samples: Int,
    val mcc: Int = 0,
    val mnc: Int = 0,
) {
    /** LTE'de hücre kimliği = eNB × 256 + anten (sektör) numarası; aynı eNB aynı kule demektir. */
    val enb: Long? get() = if (radio == "LTE") cellId / 256 else null
}

/**
 * OpenCelliD cell/get API'sinden kule koordinatı çeker.
 * Anahtar my.opencellid.org'dan ücretsiz alınır; günde 1.000 sorgu hakkı vardır.
 */
class OpenCelliDClient(private val apiKey: String) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    val hasKey: Boolean get() = apiKey.isNotBlank()

    /** Senkron çağrı — IO dispatcher'dan çağrılmalı. */
    fun lookup(cell: CellRecord): Lookup {
        val mcc = cell.mcc
        val mnc = cell.mnc
        val lac = cell.lacTac
        val cid = cell.cid
        if (!hasKey || mcc == null || mnc == null || lac == null || cid == null) {
            return Lookup.Failed("Kimlik eksik", HOUR)
        }
        val radio = when (cell.tech) {
            "LTE" -> "LTE"
            "5G NR" -> "NR"
            "WCDMA" -> "UMTS"
            "GSM" -> "GSM"
            else -> null
        }
        val url = "https://opencellid.org/cell/get" +
            "?key=$apiKey&mcc=$mcc&mnc=${mnc.toIntOrNull() ?: mnc}" +
            "&lac=$lac&cellid=$cid" + (radio?.let { "&radio=$it" } ?: "") + "&format=json"

        return try {
            http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                // Anahtar loga yazılmaz; sadece hücre ve cevap
                Log.i(TAG, "$mcc-$mnc-$lac-$cid HTTP ${resp.code}: ${body.take(200)}")
                parse(resp.code, body)
            }
        } catch (e: Exception) {
            Log.w(TAG, "İstek başarısız: ${e.javaClass.simpleName}")
            Lookup.Failed("İnternet yok", 2 * MINUTE)
        }
    }

    /**
     * Bir alan içindeki kayıtlı hücreleri getirir (en fazla 50). Bağlı hücre veritabanında yoksa
     * aynı kulenin başka bir anteni ya da çevredeki kuleler buradan bulunur.
     * Hata olursa null döner.
     */
    fun cellsInArea(
        latMin: Double, lonMin: Double, latMax: Double, lonMax: Double,
        mcc: String, mnc: String?,
    ): List<AreaCell>? {
        if (!hasKey) return null
        val bbox = String.format(java.util.Locale.US, "%.5f,%.5f,%.5f,%.5f", latMin, lonMin, latMax, lonMax)
        val url = "https://opencellid.org/cell/getInArea?key=$apiKey&BBOX=$bbox" +
            "&mcc=$mcc" + (mnc?.let { "&mnc=${it.toIntOrNull() ?: it}" } ?: "") + "&limit=50&format=json"
        return try {
            http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                Log.i(TAG, "alan $bbox HTTP ${resp.code}: ${body.take(160)}")
                val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
                val arr = json.optJSONArray("cells") ?: return if (json.has("count")) emptyList() else null
                (0 until arr.length()).mapNotNull { i ->
                    val c = arr.optJSONObject(i) ?: return@mapNotNull null
                    val lat = c.optDouble("lat", Double.NaN)
                    val lon = c.optDouble("lon", Double.NaN)
                    if (lat.isNaN() || lon.isNaN()) return@mapNotNull null
                    AreaCell(lat, lon, c.optString("radio"), c.optLong("cellid"), c.optInt("lac"),
                        c.optInt("range"), c.optInt("samples"), c.optInt("mcc"), c.optInt("mnc"))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Alan isteği başarısız: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun parse(code: Int, body: String): Lookup {
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return Lookup.Failed("Sunucu hatası", 10 * MINUTE)
        val lat = json.optDouble("lat", Double.NaN)
        val lon = json.optDouble("lon", Double.NaN)
        if (json.optString("status") == "ok" && !lat.isNaN() && !lon.isNaN() && !(lat == 0.0 && lon == 0.0)) {
            return Lookup.Found(TowerLocation(lat, lon, json.optInt("range", 0)))
        }
        val error = (json.optString("error") + " " + json.optString("message")).lowercase()
        return when {
            code == 401 || code == 403 || "key" in error || "token" in error ->
                Lookup.Failed("Anahtar geçersiz", HOUR)
            code == 429 || "limit" in error || "credit" in error || "exceeded" in error ->
                Lookup.Failed("Günlük sınır doldu", 6 * HOUR)
            code == 404 || "not found" in error || "no matches" in error ->
                Lookup.Failed("Kayıtlı değil", 6 * HOUR)
            else -> Lookup.Failed("Bulunamadı", HOUR)
        }
    }

    private companion object {
        const val TAG = "OpenCelliD"
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}
