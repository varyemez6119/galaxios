package com.sinyalpusula.app.data

import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Kapsama ölçümlerini OpenCelliD'ye gönderir (measure/uploadCsv).
 * Gönderilen veri: hücre kimliği, konum, sinyal, zaman ve GPS doğruluğu. OpenCelliD bunları
 * CC BY-SA lisansıyla herkese açık yayınlar. Yalnızca kullanıcı Ayarlar'dan isteyince çalışır.
 */
object OpenCelliDUpload {

    private const val URL = "https://opencellid.org/measure/uploadCsv"
    /** Dosya başına satır; 2 MB sınırının çok altında kalır. */
    private const val CHUNK = 5_000

    sealed class Result {
        data class Ok(val sent: Int, val lastTimeMs: Long) : Result()
        data class Failed(val message: String, val sent: Int, val lastTimeMs: Long) : Result()
    }

    /** Gönderilebilecek ölçüm mü: tam hücre kimliği ve bilinen teknoloji olmalı. */
    fun uploadable(s: CoverageSample): Boolean = act(s.tech) != null && parseKey(s.cellKey) != null

    /** OpenCelliD CSV'si. Başlık satırı alan adlarını verir; zaman UTC milisaniye. */
    fun buildCsv(samples: List<CoverageSample>): String = buildString {
        append("mcc,mnc,lac,cellid,lon,lat,signal,measured_at,rating,act,tac,pci,psc\n")
        for (s in samples) {
            val k = parseKey(s.cellKey) ?: continue
            val a = act(s.tech) ?: continue
            val lteOrNr = a == "LTE" || a == "NR"
            append(listOf(
                k.mcc, k.mnc, k.lac, k.cid,
                "%.6f".format(java.util.Locale.US, s.lon), "%.6f".format(java.util.Locale.US, s.lat),
                s.dbm, s.timeMs, "%.0f".format(java.util.Locale.US, s.accuracyM), a,
                if (lteOrNr) k.lac else "",
                if (lteOrNr) s.pci ?: "" else "",
                if (a == "UMTS") s.pci ?: "" else "",
            ).joinToString(","))
            append('\n')
        }
    }

    /**
     * [after] zamanından sonraki ölçümleri parça parça gönderir. Senkron, IO'dan çağrılmalı.
     * Yarıda kesilirse o ana kadar gönderilenlerin son zamanı döner, kalanlar sonra gönderilir.
     */
    fun upload(apiKey: String, all: List<CoverageSample>, after: Long): Result {
        val todo = all.filter { it.timeMs > after && uploadable(it) }.sortedBy { it.timeMs }
        if (todo.isEmpty()) return Result.Ok(0, after)
        val http = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS)
            .build()
        var sent = 0
        var last = after
        for (part in todo.chunked(CHUNK)) {
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("key", apiKey)
                .addFormDataPart("datafile", "measurements.csv", buildCsv(part).toRequestBody("text/plain".toMediaType()))
                .build()
            val reply = runCatching {
                http.newCall(Request.Builder().url(URL).post(body).build()).execute().use { r ->
                    r.code to (r.body?.string().orEmpty().trim())
                }
            }.getOrElse {
                Log.w("OpenCelliD", "upload: ${it.javaClass.simpleName}")
                return Result.Failed("Bağlantı kurulamadı", sent, last)
            }
            val (code, text) = reply
            Log.i("OpenCelliD", "upload ${part.size} -> $code ${text.take(80)}")
            if (code != 200 || !text.startsWith("0,OK")) {
                val why = when {
                    code == 401 || text.contains("token", true) || text.contains("API key", true) -> "Anahtar kabul edilmedi"
                    text.isEmpty() -> "Sunucu yanıtı boş (HTTP $code)"
                    else -> "Sunucu: ${text.take(60)}"
                }
                return Result.Failed(why, sent, last)
            }
            sent += part.size
            last = part.last().timeMs
        }
        return Result.Ok(sent, last)
    }

    private fun act(tech: String) = when (tech) {
        "LTE" -> "LTE"
        "5G NR" -> "NR"
        "WCDMA" -> "UMTS"
        "GSM" -> "GSM"
        else -> null
    }

    private data class Key(val mcc: Int, val mnc: Int, val lac: Int, val cid: Long)

    /** "MCC-MNC-LAC/TAC-CI" → parçalar. */
    private fun parseKey(key: String?): Key? {
        val p = key?.split('-') ?: return null
        if (p.size != 4) return null
        return Key(p[0].toIntOrNull() ?: return null, p[1].toIntOrNull() ?: return null,
            p[2].toIntOrNull() ?: return null, p[3].toLongOrNull() ?: return null)
    }
}
