package com.varyemez.saatkopru

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import org.json.JSONArray
import org.json.JSONObject

/** Arka planda sürekli çalışır: iPhone bağlantısı, bildirimler, sağlık ölçümü. */
class BridgeService : Service(), PhoneLink.Listener {

    companion object {
        private const val CH_SERVICE = "servis"
        private const val CH_NOTIFY = "bildirim"
        private const val CH_CALL = "arama"
        private const val CH_NAV = "yol"
        private const val ID_SERVICE = 1
        private const val ID_NAV = 2
        private const val HEALTH_EVERY = 10 * 60 * 1000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, BridgeService::class.java))
        }
    }

    private lateinit var link: PhoneLink
    private lateinit var health: Health
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var nm: NotificationManager
    private var lastNavInstruction = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_SERVICE, "Bağlantı", NotificationManager.IMPORTANCE_MIN))
        nm.createNotificationChannel(NotificationChannel(CH_NOTIFY, "iPhone bildirimleri", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_CALL, "Aramalar", NotificationManager.IMPORTANCE_HIGH).apply {
            vibrationPattern = longArrayOf(0, 600, 400, 600, 400, 600, 400, 600)
            enableVibration(true)
        })
        nm.createNotificationChannel(NotificationChannel(CH_NAV, "Yol tarifi", NotificationManager.IMPORTANCE_LOW))

        startInForeground()

        restoreWeather()
        health = Health(this).also { it.start() }
        link = PhoneLink(this).also { it.listener = this; it.start() }
        AppState.phone = link
        handler.postDelayed(healthLoop, 20_000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        link.stop()
        health.stop()
        AppState.phone = null
        super.onDestroy()
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun startInForeground() {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(this, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_bridge)
            .setContentTitle("SaatKöprü")
            .setContentText("iPhone bağlantısı açık")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (granted(Manifest.permission.BODY_SENSORS)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
        runCatching { startForeground(ID_SERVICE, n, type) }
            .onFailure { startForeground(ID_SERVICE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) }
    }

    // ---------------------------------------------------------------- sağlık

    private val healthLoop = object : Runnable {
        override fun run() {
            val wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "saatkopru:nabiz")
            wake.acquire(60_000)
            health.measureHeartRate {
                if (wake.isHeld) wake.release()
                sendHealth()
            }
            handler.postDelayed(this, HEALTH_EVERY)
        }
    }

    private var healthInFlight: Pair<Int, Int>? = null

    private fun sendHealth() {
        if (!link.companionReady || healthInFlight != null) return
        val data = health.pending() ?: return
        healthInFlight = data.getJSONArray("hr").length() to data.getJSONArray("steps").length()
        link.send(data)
        // Onay gelmezse bir sonraki turda yeniden dene
        handler.postDelayed({ healthInFlight = null }, 60_000)
    }

    // ---------------------------------------------------------------- PhoneLink.Listener

    override fun onCompanionSubscribed() {
        link.send(JSONObject().put("t", "hello").put("steps", AppState.stepsToday.value))
        healthInFlight = null
        handler.postDelayed({ sendHealth() }, 1000)
    }

    override fun onMessage(json: JSONObject) {
        when (json.optString("t")) {
            "ack" -> {
                val sent = healthInFlight
                healthInFlight = null
                if (sent != null) health.acknowledge(sent.first, sent.second)
                handler.postDelayed({ sendHealth() }, 500)
            }
            "weather" -> {
                getSharedPreferences("weather", MODE_PRIVATE).edit().putString("last", json.toString()).apply()
                AppState.weather.value = parseWeather(json)
                ComplicationDataSourceUpdateRequester
                    .create(this, ComponentName(this, WeatherComplication::class.java))
                    .requestUpdateAll()
            }
            "battery" -> AppState.phoneBattery.value = json.optInt("level") to json.optBoolean("charging")
            "nav" -> onNavigation(json)
        }
    }

    private fun restoreWeather() {
        val s = getSharedPreferences("weather", MODE_PRIVATE).getString("last", null) ?: return
        runCatching { AppState.weather.value = parseWeather(JSONObject(s)) }
    }

    private fun parseWeather(j: JSONObject): Weather {
        val hourly = j.optJSONArray("hourly") ?: JSONArray()
        return Weather(
            city = j.optString("city"),
            temp = j.optDouble("temp"),
            code = j.optInt("code"),
            high = j.optDouble("hi"),
            low = j.optDouble("lo"),
            hourly = (0 until hourly.length()).map {
                val h = hourly.getJSONArray(it)
                Triple(h.getInt(0), h.getDouble(1), h.getInt(2))
            },
            time = System.currentTimeMillis(),
        )
    }

    private fun onNavigation(j: JSONObject) {
        if (!j.optBoolean("active")) {
            AppState.navigation.value = null
            nm.cancel(ID_NAV)
            lastNavInstruction = ""
            return
        }
        val nav = Navigation(
            active = true,
            instruction = j.optString("instr"),
            distance = j.optInt("dist"),
            destination = j.optString("dest"),
            remaining = j.optInt("remain"),
            eta = j.optString("eta"),
        )
        AppState.navigation.value = nav
        if (nav.instruction != lastNavInstruction) {
            lastNavInstruction = nav.instruction
            vibrate(longArrayOf(0, 250, 150, 250))
        }
        val open = PendingIntent.getActivity(
            this, 3, Intent(this, MainActivity::class.java).putExtra("ekran", "yol"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(this, CH_NAV)
            .setSmallIcon(R.drawable.ic_bridge)
            .setContentTitle("${nav.distance} m · ${nav.instruction}")
            .setContentText(nav.destination)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        nm.notify(ID_NAV, n)
    }

    override fun onNotification(n: PhoneNotification, alert: Boolean) {
        if (!granted(Manifest.permission.POST_NOTIFICATIONS)) return
        val isCall = n.category == 1
        if (!isCall && !alert) return
        val builder = NotificationCompat.Builder(this, if (isCall) CH_CALL else CH_NOTIFY)
            .setSmallIcon(R.drawable.ic_bridge)
            .setContentTitle(if (isCall) "📞 ${n.title}" else n.title.ifBlank { n.appName })
            .setContentText(if (isCall) "Gelen arama" else n.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(n.message))
            .setSubText(n.appName)
            .setWhen(n.time)
            .setAutoCancel(!isCall)
            .setOngoing(isCall)
            .setCategory(if (isCall) Notification.CATEGORY_CALL else Notification.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        n.positive?.let { builder.addAction(0, it, actionIntent(n.uid, 0)) }
        n.negative?.let { builder.addAction(0, it, actionIntent(n.uid, 1)) }
        nm.notify(n.uid, builder.build())
    }

    override fun onNotificationRemoved(uid: Int) = nm.cancel(uid)

    private fun actionIntent(uid: Int, action: Int): PendingIntent {
        val i = Intent(this, ActionReceiver::class.java).putExtra("uid", uid).putExtra("action", action)
        return PendingIntent.getBroadcast(this, uid * 2 + action, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun vibrate(pattern: LongArray) {
        getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(pattern, -1))
    }
}

/** Bildirimdeki Cevapla / Reddet düğmeleri. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uid = intent.getIntExtra("uid", 0)
        AppState.phone?.performAction(uid, intent.getIntExtra("action", 1))
        context.getSystemService(NotificationManager::class.java).cancel(uid)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching { BridgeService.start(context) }
    }
}
