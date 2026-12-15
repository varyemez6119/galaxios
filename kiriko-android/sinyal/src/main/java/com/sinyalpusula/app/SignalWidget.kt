package com.sinyalpusula.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.sinyalpusula.app.model.CellRecord
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Ana ekran widget'ı: bağlı hücrenin sinyali, bandı ve kuleye uzaklık.
 * Uygulama açıkken ya da kapsama kaydı sürerken güncellenir; son güncelleme saati altta yazar.
 * Dokununca uygulama açılır.
 */
class SignalWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context, manager, ids)
    }

    companion object {
        private const val PREFS = "widget"
        private var lastPush = 0L
        private var lastText = ""

        /** Yeni ölçümü saklar ve widget varsa günceller (en sık 5 saniyede bir, değiştiyse). */
        fun push(context: Context, serving: CellRecord?, towerDistanceM: Float?, estimated: Boolean) {
            val dbm = serving?.dbm?.takeIf { it != 0 }
            val info = serving?.let { s -> listOfNotNull(s.tech, s.band?.label).joinToString(" · ") }.orEmpty()
            val tower = towerDistanceM?.let { d ->
                (if (estimated) "Kule ≈" else "Kule ") + if (d >= 1000) "%.1f km".format(Locale.US, d / 1000) else "${d.roundToInt()} m"
            }.orEmpty()
            val key = "$dbm|$info|$tower"
            val now = System.currentTimeMillis()
            if (key == lastText && now - lastPush < 60_000) return
            if (now - lastPush < 5_000) return
            lastPush = now; lastText = key
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("dbm", dbm ?: 0).putString("info", info).putString("tower", tower).putLong("t", now)
                .apply()
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, SignalWidget::class.java))
            if (ids.isNotEmpty()) render(context, manager, ids)
        }

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val dbm = p.getInt("dbm", 0)
            val t = p.getLong("t", 0L)
            val views = RemoteViews(context.packageName, R.layout.widget_signal)
            views.setTextViewText(R.id.w_dbm, if (dbm == 0) "—" else "$dbm")
            views.setTextColor(R.id.w_dbm, color(dbm))
            views.setTextViewText(R.id.w_quality, quality(dbm))
            views.setTextColor(R.id.w_quality, color(dbm))
            views.setTextViewText(R.id.w_info, p.getString("info", "").orEmpty().ifEmpty { "Uygulamayı aç" })
            val tower = p.getString("tower", "").orEmpty()
            val time = if (t == 0L) "" else SimpleDateFormat("HH:mm", Locale("tr")).format(Date(t))
            views.setTextViewText(R.id.w_foot, listOf(tower, time).filter { it.isNotEmpty() }.joinToString(" · "))
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.w_root, open)
            manager.updateAppWidget(ids, views)
        }

        private fun color(dbm: Int): Int = when {
            dbm == 0 -> 0xFF8A8A8E.toInt()
            dbm >= -95 -> 0xFF34C759.toInt()
            dbm >= -105 -> 0xFFFF5F1F.toInt()
            else -> 0xFFFF3B30.toInt()
        }

        private fun quality(dbm: Int): String = when {
            dbm == 0 -> "SİNYAL YOK"
            dbm >= -85 -> "MÜKEMMEL"
            dbm >= -95 -> "İYİ"
            dbm >= -105 -> "ORTA"
            dbm >= -115 -> "ZAYIF"
            else -> "ÇOK ZAYIF"
        }
    }
}
