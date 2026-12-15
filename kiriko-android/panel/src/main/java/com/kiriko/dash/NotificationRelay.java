package com.kiriko.dash;

import android.app.Notification;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Forwards incoming message and call notifications to the dashboard while it is open.
 * Nothing is stored or sent off the device.
 */
public final class NotificationRelay extends NotificationListenerService {
    private static volatile Consumer<JSONObject> sink;
    private String lastKey;
    private long lastAt;

    static void attach(Consumer<JSONObject> target) { sink = target; }
    static void detach(Consumer<JSONObject> target) { if (sink == target) sink = null; }

    @Override public void onNotificationPosted(StatusBarNotification posted) {
        Consumer<JSONObject> target = sink;
        if (target == null || posted == null || getPackageName().equals(posted.getPackageName())) return;
        Notification notification = posted.getNotification();
        if (notification == null || (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        String category = notification.category;
        boolean call = Notification.CATEGORY_CALL.equals(category);
        boolean message = Notification.CATEGORY_MESSAGE.equals(category)
                || "android.app.Notification$MessagingStyle".equals(notification.extras.getString(Notification.EXTRA_TEMPLATE));
        if (!call && !message) return;
        if (posted.isOngoing() && !call) return;
        Bundle extras = notification.extras;
        String title = text(extras.getCharSequence(Notification.EXTRA_TITLE));
        String body = text(extras.getCharSequence(Notification.EXTRA_TEXT));
        if (title.isEmpty() && body.isEmpty()) return;
        // Calls refresh their notification every second; messages may be re-posted on update.
        String key = posted.getKey() + "|" + title + "|" + body;
        long now = System.currentTimeMillis();
        if (key.equals(lastKey) && now - lastAt < (call ? 30_000 : 8_000)) return;
        lastKey = key;
        lastAt = now;
        String app = appName(posted.getPackageName(), extras);
        try {
            target.accept(new JSONObject().put("type", call ? "call" : "msg")
                    .put("sender", app.isEmpty() || title.contains(app) ? title : title + " (" + app + ")")
                    .put("content", call && body.isEmpty() ? "Gelen Çağrı..." : body));
        } catch (JSONException ignored) {}
    }

    @SuppressWarnings("deprecation")
    private String appName(String pkg, Bundle extras) {
        PackageManager pm = getPackageManager();
        try {
            // The posting app's info travels with the notification, so this works even
            // without package visibility on Android 11+.
            Object info = extras.get("android.appInfo");
            if (info instanceof ApplicationInfo) return String.valueOf(pm.getApplicationLabel((ApplicationInfo) info));
            return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (PackageManager.NameNotFoundException | RuntimeException ex) { return ""; }
    }

    private static String text(CharSequence value) { return value == null ? "" : value.toString().trim(); }
}
