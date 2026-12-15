package com.kiriko.hudpro.hud

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File

/**
 * Tüm uygulama verisini tek bir JSON dosyasına yedekler ve geri yükler: tasarımlar, kayıtlı tasarımlar, ayarlar,
 * AR panelleri, yer işaretleri, overlay konumu ve sürüş kayıtları. Debug -> release geçişi veya telefon
 * değişikliği verisiz yapılabilsin diye.
 */
object Backup {
    private const val PREFS = "hud_settings"
    private const val FORMAT = 1

    data class Result(val ok: Boolean, val message: String)

    fun export(context: Context, uri: Uri): Result = runCatching {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
        val prefJson = JSONObject()
        for ((key, value) in prefs) {
            val entry = when (value) {
                is String -> JSONObject().put("t", "s").put("v", value)
                is Int -> JSONObject().put("t", "i").put("v", value)
                is Long -> JSONObject().put("t", "l").put("v", value)
                is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
                is Boolean -> JSONObject().put("t", "b").put("v", value)
                else -> null
            }
            if (entry != null) prefJson.put(key, entry)
        }
        val rides = JSONObject()
        Rides.dir(context).listFiles { f -> f.extension == "csv" }.orEmpty().forEach { rides.put(it.name, it.readText()) }
        val root = JSONObject()
            .put("app", "Kiriko HUD Pro")
            .put("format", FORMAT)
            .put("createdAt", System.currentTimeMillis())
            .put("prefs", prefJson)
            .put("rides", rides)
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(root.toString().toByteArray()) }
            ?: error("Dosya açılamadı")
        Result(true, "Yedek alındı: ${prefs.size} ayar, ${rides.length()} sürüş kaydı.")
    }.getOrElse { Result(false, "Yedek alınamadı: ${it.message}") }

    /** Geri yükleme mevcut ayarların üzerine yazar; sürüş kayıtları aynı adlıysa değiştirilir, diğerleri korunur. */
    fun restore(context: Context, uri: Uri): Result = runCatching {
        val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: error("Dosya okunamadı")
        val root = JSONObject(text)
        require(root.optString("app") == "Kiriko HUD Pro") { "Bu dosya Kiriko HUD yedeği değil" }
        val prefJson = root.getJSONObject("prefs")
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear()
        for (key in prefJson.keys()) {
            val entry = prefJson.getJSONObject(key)
            when (entry.optString("t")) {
                "s" -> editor.putString(key, entry.getString("v"))
                "i" -> editor.putInt(key, entry.getInt("v"))
                "l" -> editor.putLong(key, entry.getLong("v"))
                "f" -> editor.putFloat(key, entry.getDouble("v").toFloat())
                "b" -> editor.putBoolean(key, entry.getBoolean("v"))
            }
        }
        editor.commit()
        val rides = root.optJSONObject("rides") ?: JSONObject()
        val dir = Rides.dir(context)
        var count = 0
        for (name in rides.keys()) {
            // Yalnızca düz dosya adı kabul edilir; klasör dışına yazmayı engelle.
            if (name.contains('/') || name.contains('\\') || !name.endsWith(".csv")) continue
            File(dir, name).writeText(rides.getString(name))
            count++
        }
        Settings.reload(context)
        Result(true, "Geri yüklendi: ${prefJson.length()} ayar, $count sürüş kaydı.")
    }.getOrElse { Result(false, "Geri yüklenemedi: ${it.message}") }
}
