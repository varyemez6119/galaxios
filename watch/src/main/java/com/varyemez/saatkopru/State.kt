package com.varyemez.saatkopru

import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

object Uuids {
    // Apple Notification Center Service (iPhone bildirimleri)
    val ANCS: UUID = UUID.fromString("7905F431-B5CE-4E99-A40F-4B1E122D00D0")
    val ANCS_NOTIFICATION_SOURCE: UUID = UUID.fromString("9FBF120D-6301-42D9-8C58-25E699A21DBD")
    val ANCS_CONTROL_POINT: UUID = UUID.fromString("69D1D8F3-45E1-49A8-9821-9BBDFDAAD9D9")
    val ANCS_DATA_SOURCE: UUID = UUID.fromString("22EAC6E9-24D6-4BB5-BE44-B36ACE7C7BFB")

    // Apple Media Service (müzik kontrolü)
    val AMS: UUID = UUID.fromString("89D3502B-0F36-433A-8EF4-C502AD55F8DC")
    val AMS_REMOTE_COMMAND: UUID = UUID.fromString("9B3C81D8-57B1-4A8A-B8DF-0E56F7CA51C2")
    val AMS_ENTITY_UPDATE: UUID = UUID.fromString("2F7CABCE-808D-411F-9A0C-BB92BA96C102")

    // SaatKöprü'nün kendi servisi: iPhone uygulaması bununla konuşur
    val BRIDGE: UUID = UUID.fromString("5A7C0001-8E2B-4C1D-9F3A-6B5D2E1F0A01")
    val TO_PHONE: UUID = UUID.fromString("5A7C0002-8E2B-4C1D-9F3A-6B5D2E1F0A01")
    val TO_WATCH: UUID = UUID.fromString("5A7C0003-8E2B-4C1D-9F3A-6B5D2E1F0A01")

    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
}

enum class LinkState { KAPALI, ESLESME_BEKLENIYOR, BAGLANIYOR, BAGLI }

data class PhoneNotification(
    val uid: Int,
    val category: Int,
    val appId: String,
    val appName: String,
    val title: String,
    val message: String,
    val time: Long,
    val positive: String?,
    val negative: String?,
)

data class Media(
    val title: String = "",
    val artist: String = "",
    val playing: Boolean = false,
    val available: Boolean = false,
)

data class Weather(
    val city: String,
    val temp: Double,
    val code: Int,
    val high: Double,
    val low: Double,
    val hourly: List<Triple<Int, Double, Int>>,
    val time: Long,
)

data class Navigation(
    val active: Boolean,
    val instruction: String,
    val distance: Int,
    val destination: String,
    val remaining: Int,
    val eta: String,
)

/** Uygulamanın tüm ekranlarının okuduğu ortak durum. */
object AppState {
    val link = MutableStateFlow(LinkState.KAPALI)
    val phoneName = MutableStateFlow<String?>(null)
    val companionConnected = MutableStateFlow(false)
    val notifications = MutableStateFlow<List<PhoneNotification>>(emptyList())
    val media = MutableStateFlow(Media())
    val weather = MutableStateFlow<Weather?>(null)
    val navigation = MutableStateFlow<Navigation?>(null)
    val phoneBattery = MutableStateFlow<Pair<Int, Boolean>?>(null)
    val heartRate = MutableStateFlow<Int?>(null)
    val stepsToday = MutableStateFlow(0)

    /** Servisin içindeki bağlantı; ekranlar komutları bunun üzerinden gönderir. */
    @Volatile var phone: PhoneLink? = null
}

object WeatherText {
    fun of(code: Int): String = when (code) {
        0 -> "Açık"
        1 -> "Az bulutlu"
        2 -> "Parçalı bulutlu"
        3 -> "Kapalı"
        45, 48 -> "Sisli"
        51, 53, 55, 56, 57 -> "Çisenti"
        61, 63, 65, 66, 67 -> "Yağmurlu"
        71, 73, 75, 77 -> "Karlı"
        80, 81, 82 -> "Sağanak"
        85, 86 -> "Kar sağanağı"
        95, 96, 99 -> "Fırtına"
        else -> "—"
    }

    fun icon(code: Int): String = when (code) {
        0 -> "☀"
        1, 2 -> "⛅"
        3 -> "☁"
        45, 48 -> "🌫"
        in 51..67, in 80..82 -> "🌧"
        in 71..77, 85, 86 -> "❄"
        in 95..99 -> "⛈"
        else -> "•"
    }
}
