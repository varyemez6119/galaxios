package com.kiriko.dash;

import android.content.Context;
import android.os.SystemClock;
import org.json.JSONObject;

/**
 * Latest readings for the Android Auto dashboard. The phone sensors come from
 * {@link RideEngine}, OBD from {@link ElmConnection} (through MainActivity), and the
 * redline from the web settings ("Araç Devir Sınırı"). Everything runs on the main thread.
 */
final class CarBus {
    private CarBus() {}

    static volatile JSONObject phone;
    private static volatile JSONObject obd;
    private static volatile long obdAt;
    static volatile boolean carActive;

    static void obd(JSONObject data) {
        obd = data;
        obdAt = SystemClock.elapsedRealtime();
    }

    /** OBD data only counts while the adapter is connected and has answered in the last 5 s. */
    static JSONObject obd() {
        JSONObject data = obd;
        if (data == null || !"connected".equals(data.optString("state"))) return null;
        return SystemClock.elapsedRealtime() - obdAt > 5000 ? null : data;
    }

    static String obdState() {
        JSONObject data = obd;
        return data == null ? "" : data.optString("state");
    }

    static void setRedline(Context context, int rpm) {
        if (rpm < 3000 || rpm > 20000) return;
        context.getSharedPreferences("kiriko_car", Context.MODE_PRIVATE).edit().putInt("redline", rpm).apply();
    }

    static int redline(Context context) {
        return context.getSharedPreferences("kiriko_car", Context.MODE_PRIVATE).getInt("redline", 10000);
    }

    /** Same scale as rpmScale() in dash-support.js, so phone and car dials agree. */
    static int rpmScale(int redline) {
        int red = Math.max(3000, Math.min(20000, redline));
        int end = Math.max(4000, (int) Math.ceil(red / 1000.0) * 1000 + (red >= 9000 ? 2000 : 1000));
        return end > 16000 ? (int) Math.ceil(end / 2000.0) * 2000 : end;
    }

    /** Eight-point Turkish compass label: K, KD, D, GD, G, GB, B, KB. */
    static String compassLabel(double degrees) {
        String[] names = {"K", "KD", "D", "GD", "G", "GB", "B", "KB"};
        int index = (int) Math.round(((degrees % 360) + 360) % 360 / 45.0) % 8;
        return names[index];
    }
}
