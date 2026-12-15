package com.kiriko.hudpro.overlay

import android.service.notification.NotificationListenerService
import com.kiriko.hudpro.hud.HudSensors

/**
 * Yalnızca çalan müzik bilgisini (MediaSession) okuyabilmek için gereken bildirim erişimi.
 * Bildirim içerikleri okunmaz ve saklanmaz.
 */
class HudNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        HudSensors.refreshMedia()
    }
}
