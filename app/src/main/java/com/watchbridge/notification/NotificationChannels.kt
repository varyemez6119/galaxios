package com.watchbridge.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.watchbridge.ancs.AncsConstants

/**
 * Creates and manages Wear OS notification channels mapped to ANCS categories.
 * Each ANCS category gets its own channel so users can control importance/vibration per type.
 *
 * All bridged channels use IMPORTANCE_HIGH so notifications pop up as heads-up
 * on the watch face instead of silently going to the shade.
 *
 * A channel's vibration can't be changed after it's created, so the "Vibration" setting
 * switches between two families of channels: the normal ones and "_quiet" twins without
 * vibration. Only the active family exists at a time. Call channels always vibrate,
 * since a watch has no ringer.
 */
object NotificationChannels {

    const val CHANNEL_INCOMING_CALL = "ancs_incoming_call_v3"
    const val CHANNEL_MISSED_CALL = "ancs_missed_call_v3"
    const val CHANNEL_VOICEMAIL = "ancs_voicemail_v3"
    const val CHANNEL_SOCIAL = "ancs_social_v3"
    const val CHANNEL_SCHEDULE = "ancs_schedule_v3"
    const val CHANNEL_EMAIL = "ancs_email_v3"
    const val CHANNEL_NEWS = "ancs_news_v3"
    const val CHANNEL_HEALTH = "ancs_health_v3"
    const val CHANNEL_BUSINESS = "ancs_business_v3"
    const val CHANNEL_LOCATION = "ancs_location_v3"
    const val CHANNEL_ENTERTAINMENT = "ancs_entertainment_v3"
    const val CHANNEL_OTHER = "ancs_other_v3"
    const val CHANNEL_ACTIVE_CALL = "ancs_active_call_v3"

    private const val QUIET_SUFFIX = "_quiet"

    // Old channel IDs to clean up (v1 and v2)
    private val OLD_CHANNEL_IDS = listOf(
        "ancs_incoming_call", "ancs_missed_call", "ancs_voicemail",
        "ancs_social", "ancs_schedule", "ancs_email", "ancs_news",
        "ancs_health", "ancs_business", "ancs_location",
        "ancs_entertainment", "ancs_other", "ancs_active_call",
        "ancs_incoming_call_v2", "ancs_missed_call_v2", "ancs_voicemail_v2",
        "ancs_social_v2", "ancs_schedule_v2", "ancs_email_v2", "ancs_news_v2",
        "ancs_health_v2", "ancs_business_v2", "ancs_location_v2",
        "ancs_entertainment_v2", "ancs_other_v2", "ancs_active_call_v2"
    )

    private val VIBRATION_PATTERN = longArrayOf(0, 200, 100, 200)

    private class ChannelSpec(val id: String, val name: String, val description: String)

    private val CALL_CHANNELS = listOf(
        ChannelSpec(CHANNEL_INCOMING_CALL, "Gelen Aramalar", "Telefona gelen arama uyarıları"),
        ChannelSpec(CHANNEL_ACTIVE_CALL, "Aktif Aramalar", "Aktif arama kontrolleri")
    )

    /** Channels that follow the "Vibration" setting. */
    private val ALERT_CHANNELS = listOf(
        ChannelSpec(CHANNEL_MISSED_CALL, "Cevapsız Aramalar", "Cevapsız arama uyarıları"),
        ChannelSpec(CHANNEL_VOICEMAIL, "Sesli Mesaj", "Sesli mesaj bildirimleri"),
        ChannelSpec(CHANNEL_SOCIAL, "Sosyal", "Mesaj ve sosyal medya bildirimleri"),
        ChannelSpec(CHANNEL_SCHEDULE, "Takvim", "Takvim ve anımsatıcı bildirimleri"),
        ChannelSpec(CHANNEL_EMAIL, "E-posta", "E-posta bildirimleri"),
        ChannelSpec(CHANNEL_NEWS, "Haberler", "Haber bildirimleri"),
        ChannelSpec(CHANNEL_HEALTH, "Sağlık ve Fitness", "Sağlık ve fitness bildirimleri"),
        ChannelSpec(CHANNEL_BUSINESS, "İş ve Finans", "İş ve finans bildirimleri"),
        ChannelSpec(CHANNEL_LOCATION, "Konum", "Konuma dayalı bildirimler"),
        ChannelSpec(CHANNEL_ENTERTAINMENT, "Eğlence", "Eğlence bildirimleri"),
        ChannelSpec(CHANNEL_OTHER, "Diğer", "Diğer telefon bildirimleri")
    )

    fun createAll(context: Context, vibrate: Boolean) {
        val nm = context.getSystemService(NotificationManager::class.java)

        // Delete old channels so new settings take effect
        OLD_CHANNEL_IDS.forEach { nm.deleteNotificationChannel(it) }

        // Only keep the active family, so system settings don't list every category twice
        ALERT_CHANNELS.forEach { nm.deleteNotificationChannel(alertChannelId(it.id, !vibrate)) }

        val channels = CALL_CHANNELS.map { buildChannel(it.id, it, vibrate = true) } +
            ALERT_CHANNELS.map { buildChannel(alertChannelId(it.id, vibrate), it, vibrate) }

        nm.createNotificationChannels(channels)
    }

    private fun buildChannel(id: String, spec: ChannelSpec, vibrate: Boolean) =
        NotificationChannel(id, spec.name, NotificationManager.IMPORTANCE_HIGH).apply {
            description = spec.description
            enableVibration(vibrate)
            vibrationPattern = if (vibrate) VIBRATION_PATTERN else null
        }

    private fun alertChannelId(baseId: String, vibrate: Boolean): String =
        if (vibrate) baseId else baseId + QUIET_SUFFIX

    fun channelForCategory(categoryId: Byte, vibrate: Boolean): String = when (categoryId) {
        AncsConstants.CATEGORY_INCOMING_CALL -> CHANNEL_INCOMING_CALL
        AncsConstants.CATEGORY_ACTIVE_CALL -> CHANNEL_ACTIVE_CALL
        else -> alertChannelId(alertBaseChannel(categoryId), vibrate)
    }

    private fun alertBaseChannel(categoryId: Byte): String = when (categoryId) {
        AncsConstants.CATEGORY_MISSED_CALL -> CHANNEL_MISSED_CALL
        AncsConstants.CATEGORY_VOICEMAIL -> CHANNEL_VOICEMAIL
        AncsConstants.CATEGORY_SOCIAL -> CHANNEL_SOCIAL
        AncsConstants.CATEGORY_SCHEDULE -> CHANNEL_SCHEDULE
        AncsConstants.CATEGORY_EMAIL -> CHANNEL_EMAIL
        AncsConstants.CATEGORY_NEWS -> CHANNEL_NEWS
        AncsConstants.CATEGORY_HEALTH_AND_FITNESS -> CHANNEL_HEALTH
        AncsConstants.CATEGORY_BUSINESS_AND_FINANCE -> CHANNEL_BUSINESS
        AncsConstants.CATEGORY_LOCATION -> CHANNEL_LOCATION
        AncsConstants.CATEGORY_ENTERTAINMENT -> CHANNEL_ENTERTAINMENT
        else -> CHANNEL_OTHER
    }
}
