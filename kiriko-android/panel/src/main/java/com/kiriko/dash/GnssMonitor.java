package com.kiriko.dash;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Satellite sky view and raw GPS fix for the GPS page, active only while that page is open. */
@SuppressLint("MissingPermission")
final class GnssMonitor implements LocationListener {
    private final Activity activity;
    private final Consumer<JSONObject> emit;
    private final LocationManager manager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean wanted, listening, registered;
    private Location fix;
    private JSONArray satellites = new JSONArray();
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!wanted) return;
            refresh();
            send();
            main.postDelayed(this, 1000);
        }
    };
    private final GnssStatus.Callback status = new GnssStatus.Callback() {
        @Override public void onStopped() { satellites = new JSONArray(); }
        @Override public void onSatelliteStatusChanged(GnssStatus value) {
            JSONArray list = new JSONArray();
            try {
                for (int i = 0; i < value.getSatelliteCount(); i++) {
                    list.put(new JSONObject().put("id", value.getSvid(i))
                            .put("system", system(value.getConstellationType(i)))
                            .put("az", value.getAzimuthDegrees(i)).put("el", value.getElevationDegrees(i))
                            .put("cn0", value.getCn0DbHz(i)).put("used", value.usedInFix(i)));
                }
            } catch (JSONException ignored) {}
            satellites = list;
        }
    };

    GnssMonitor(Activity activity, Consumer<JSONObject> emit) {
        this.activity = activity;
        this.emit = emit;
        manager = (LocationManager) activity.getSystemService(Activity.LOCATION_SERVICE);
    }

    void setActive(boolean active) {
        if (wanted == active) return;
        wanted = active;
        main.removeCallbacks(tick);
        if (active) main.post(tick);
        else stop();
    }

    void pause() { if (wanted) { main.removeCallbacks(tick); stop(); } }
    void resume() { if (wanted) { main.removeCallbacks(tick); main.post(tick); } }

    private boolean supported() {
        return manager != null && manager.getAllProviders().contains(LocationManager.GPS_PROVIDER);
    }

    private boolean permitted() {
        return activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean enabled() {
        return supported() && manager.isProviderEnabled(LocationManager.GPS_PROVIDER);
    }

    private void refresh() {
        if (!supported() || !permitted()) { stop(); return; }
        if (listening) return;
        try {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper());
            listening = true;
            registered = manager.registerGnssStatusCallback(status, main);
        } catch (SecurityException | IllegalArgumentException ex) { stop(); }
    }

    private void stop() {
        if (manager != null) {
            if (listening) manager.removeUpdates(this);
            if (registered) manager.unregisterGnssStatusCallback(status);
        }
        listening = registered = false;
        fix = null;
        satellites = new JSONArray();
    }

    private void send() {
        Location current = fix;
        if (current != null && SystemClock.elapsedRealtimeNanos() - current.getElapsedRealtimeNanos() > 5_000_000_000L) {
            fix = current = null;
        }
        try {
            JSONObject data = new JSONObject().put("supported", supported()).put("permitted", permitted())
                    .put("enabled", enabled()).put("satellites", satellites);
            if (current != null) {
                JSONObject f = new JSONObject().put("lat", current.getLatitude()).put("lng", current.getLongitude())
                        .put("time", current.getTime());
                if (current.hasAccuracy()) f.put("accuracy", current.getAccuracy());
                if (current.hasSpeed()) f.put("speed", current.getSpeed() * 3.6);
                if (current.hasBearing()) f.put("bearing", current.getBearing());
                if (current.hasAltitude()) f.put("altitude", current.getAltitude());
                if (Build.VERSION.SDK_INT >= 34 && current.hasMslAltitude()) f.put("mslAltitude", current.getMslAltitudeMeters());
                data.put("fix", f);
            } else data.put("fix", JSONObject.NULL);
            emit.accept(data);
        } catch (JSONException ignored) {}
    }

    private static String system(int type) {
        switch (type) {
            case GnssStatus.CONSTELLATION_GPS: return "GPS";
            case GnssStatus.CONSTELLATION_GLONASS: return "GLONASS";
            case GnssStatus.CONSTELLATION_GALILEO: return "Galileo";
            case GnssStatus.CONSTELLATION_BEIDOU: return "BeiDou";
            case GnssStatus.CONSTELLATION_QZSS: return "QZSS";
            case GnssStatus.CONSTELLATION_SBAS: return "SBAS";
            default: return "Diğer";
        }
    }

    @Override public void onLocationChanged(Location location) { if (listening) fix = location; }
    @Override public void onProviderEnabled(String provider) {}
    @Override public void onProviderDisabled(String provider) { fix = null; satellites = new JSONArray(); }
    @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
}
