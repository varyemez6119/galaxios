package com.varyemez.saatkopru

import android.app.PendingIntent
import android.content.Intent
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import org.json.JSONObject
import kotlin.math.roundToInt

/** Kadrana eklenebilen hava durumu kutucuğu: "12° ⛅". */
class WeatherComplication : SuspendingComplicationDataSourceService() {

    override fun getPreviewData(type: ComplicationType): ComplicationData? = build(type, "12°", "⛅", "İstanbul · Parçalı bulutlu")

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        val s = getSharedPreferences("weather", MODE_PRIVATE).getString("last", null)
            ?: return build(request.complicationType, "--°", "", "Hava durumu yok")
        val j = JSONObject(s)
        val code = j.optInt("code")
        val temp = "${j.optDouble("temp").roundToInt()}°"
        return build(request.complicationType, temp, WeatherText.icon(code), "${j.optString("city")} · ${WeatherText.of(code)}")
    }

    private fun build(type: ComplicationType, temp: String, icon: String, long: String): ComplicationData? {
        val tap = PendingIntent.getActivity(
            this, 7, Intent(this, MainActivity::class.java).putExtra("ekran", "hava"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(
                PlainComplicationText.Builder(temp).build(),
                PlainComplicationText.Builder("Hava $temp").build(),
            ).setTitle(PlainComplicationText.Builder(icon).build()).setTapAction(tap).build()
            ComplicationType.LONG_TEXT -> LongTextComplicationData.Builder(
                PlainComplicationText.Builder("$icon $temp  $long").build(),
                PlainComplicationText.Builder("Hava $temp").build(),
            ).setTapAction(tap).build()
            else -> null
        }
    }
}
