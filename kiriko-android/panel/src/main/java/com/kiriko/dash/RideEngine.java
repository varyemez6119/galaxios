package com.kiriko.dash;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Surface;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Phone sensors, GPS and ride recording in native code, so the lean angle can use the
 * gyroscope + GPS fusion and a ride keeps recording with the screen off (see RideService).
 * Runs while the dashboard is visible or a ride is being recorded.
 */
@SuppressLint("MissingPermission")
final class RideEngine implements SensorEventListener, LocationListener {
    private static RideEngine instance;

    static synchronized RideEngine get(Context context) {
        if (instance == null) instance = new RideEngine(context.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final SensorManager sensors;
    private final LocationManager locations;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LeanEstimator estimator = new LeanEstimator();
    private Consumer<JSONObject> listener;
    private boolean ui, car, watch, riding, running, locating;
    private int rotation = Surface.ROTATION_0;

    // latest readings
    private final double[] gyro = new double[3];
    private final double[] accel = {0, LeanEstimator.G, 0};
    private final double[] accelAvg = {0, LeanEstimator.G, 0};
    private long accelAt;
    private double lean, gForce = 1, gyroRate, pressure = Double.NaN, compass = Double.NaN;
    private double stillSince = -1;
    private boolean calibrated;
    private Location fix;
    private final float[] rotationMatrix = new float[9], remapped = new float[9], angles = new float[3];

    // ride
    private long rideStart;
    private final List<JSONObject> samples = new ArrayList<>();
    private double distance, maxSpeed, maxLeanLeft, maxLeanRight, maxG;
    private double secondLeanMin, secondLeanMax, secondG;
    private double[] lastPoint;

    private final Runnable publish = new Runnable() {
        @Override public void run() {
            if (!running) return;
            Consumer<JSONObject> target = listener;
            boolean outside = car || watch || riding;   // car screen, watch or a ride being recorded
            JSONObject data = (target != null && ui) || outside ? snapshot() : null;
            if (outside) CarBus.phone = data;
            if (target != null && ui) target.accept(data);
            main.postDelayed(this, 50);
        }
    };
    private final Runnable sampler = new Runnable() {
        @Override public void run() {
            if (!riding) return;
            recordSample();
            main.postDelayed(this, 1000);
        }
    };

    private RideEngine(Context context) {
        this.context = context;
        sensors = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        locations = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        prefs = context.getSharedPreferences("kiriko_lean_v2", Context.MODE_PRIVATE);
        double[] up = read("up"), right = read("right");
        if (up != null && right != null) { estimator.calibrate(up, right); calibrated = true; }
        else estimator.calibrate(screenUp(), screenRight());
        loadHorizon();
    }

    void setListener(Consumer<JSONObject> target) { listener = target; }

    /**
     * Until the rider calibrates, assume the phone stands upright on the handlebar with
     * the screen facing them. Guessing from the first still moment instead would make a
     * bike parked on its side stand read as upright.
     */
    void setRotation(int value) {
        rotation = value;
        if (!calibrated) estimator.calibrate(screenUp(), screenRight());
    }

    private double[] screenUp() {
        switch (rotation) {
            case Surface.ROTATION_90: return new double[]{1, 0, 0};
            case Surface.ROTATION_180: return new double[]{0, -1, 0};
            case Surface.ROTATION_270: return new double[]{-1, 0, 0};
            default: return new double[]{0, 1, 0};
        }
    }
    boolean isRiding() { return riding; }
    long rideStart() { return rideStart; }

    void setUiActive(boolean active) { ui = active; refresh(); }

    /** The Android Auto dashboard is on the car screen (works with the phone app closed). */
    void setCarActive(boolean active) { car = active; refresh(); }

    /** The Kiriko Panel watch app is open on the Galaxy Watch. */
    void setWatchActive(boolean active) { watch = active; refresh(); }

    /** Lean zero from the car screen: only while the bike stands still. */
    boolean calibrateIfStill() {
        double speed = speedMs();
        if (Double.isFinite(speed) && speed * 3.6 > 3) return false;
        calibrate();
        return true;
    }

    private void refresh() {
        boolean want = ui || car || watch || riding;
        if (want && !running) {
            running = true;
            register(Sensor.TYPE_ACCELEROMETER, SensorManager.SENSOR_DELAY_GAME);
            register(Sensor.TYPE_GYROSCOPE, SensorManager.SENSOR_DELAY_GAME);
            register(Sensor.TYPE_PRESSURE, SensorManager.SENSOR_DELAY_UI);
            register(Sensor.TYPE_ROTATION_VECTOR, SensorManager.SENSOR_DELAY_UI);
            main.post(publish);
        } else if (!want && running) {
            running = false;
            if (sensors != null) sensors.unregisterListener(this);
            main.removeCallbacks(publish);
        }
        updateLocation();
    }

    /**
     * GPS alone needs a cold satellite search (minutes indoors). Alongside it we ask the
     * fused provider (GPS + Wi-Fi + cell, assisted) at high accuracy, or the network provider
     * on older Android, and start from the last known position, so a fix appears in seconds.
     * Once real GPS fixes arrive they win (speed and heading come from them).
     */
    void updateLocation() {
        boolean want = (ui || car || watch || riding) && locations != null
                && context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (want && !locating) {
            java.util.List<String> providers = locations.getAllProviders();
            try {
                if (providers.contains(LocationManager.GPS_PROVIDER)) {
                    locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper());
                    locating = true;
                }
                if (android.os.Build.VERSION.SDK_INT >= 31 && providers.contains(LocationManager.FUSED_PROVIDER)) {
                    android.location.LocationRequest request = new android.location.LocationRequest.Builder(1000L)
                            .setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY)
                            .setMinUpdateIntervalMillis(500L).build();
                    locations.requestLocationUpdates(LocationManager.FUSED_PROVIDER, request, context.getMainExecutor(), this);
                    locating = true;
                } else if (providers.contains(LocationManager.NETWORK_PROVIDER)
                        && locations.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    locations.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2000L, 0f, this, Looper.getMainLooper());
                    locating = true;
                }
                seedLastKnown(providers);
            } catch (SecurityException | IllegalArgumentException ignored) {}
        } else if (!want && locating) {
            locations.removeUpdates(this);
            locating = false;
            fix = null;
        }
    }

    /** Show the last known position right away (if it is under two minutes old). */
    private void seedLastKnown(java.util.List<String> providers) {
        Location best = null;
        for (String provider : providers) {
            try {
                Location last = locations.getLastKnownLocation(provider);
                if (last != null && (best == null || last.getElapsedRealtimeNanos() > best.getElapsedRealtimeNanos())) best = last;
            } catch (SecurityException | IllegalArgumentException ignored) {}
        }
        if (best != null && fix == null
                && SystemClock.elapsedRealtimeNanos() - best.getElapsedRealtimeNanos() < 120_000_000_000L) {
            Location seed = new Location(best);
            seed.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());   // shown until a live fix replaces it
            seed.removeSpeed();
            seed.removeBearing();
            fix = seed;
            seedFix = seed;
        }
    }

    private void register(int type, int rate) {
        Sensor sensor = sensors == null ? null : sensors.getDefaultSensor(type);
        if (sensor != null) sensors.registerListener(this, sensor, rate);
    }

    // ---------------------------------------------------------------- calibration
    private double[] screenRight() {
        switch (rotation) {
            case Surface.ROTATION_90: return new double[]{0, -1, 0};
            case Surface.ROTATION_180: return new double[]{-1, 0, 0};
            case Surface.ROTATION_270: return new double[]{0, 1, 0};
            default: return new double[]{1, 0, 0};
        }
    }

    /** Bike upright and still: remember which way is up and right for this mount. */
    void calibrate() {
        estimator.calibrate(accelAvg.clone(), screenRight());
        save("up", estimator.up());
        save("right", estimator.right());
        calibrated = true;
        stillSince = -1;
        maxLeanLeft = maxLeanRight = 0;
        resetHorizon();   // lean dial and artificial horizon always share the same zero
    }

    /** Back to defaults: forget both zero positions; the next still moment becomes zero again. */
    void resetCalibration() {
        prefs.edit().clear().apply();
        context.getSharedPreferences("kiriko_horizon_v2", Context.MODE_PRIVATE).edit().clear().apply();
        horizonReference = null;
        horizonFirst = true;
        calibrated = false;
        stillSince = -1;
        estimator.calibrate(screenUp(), screenRight());
    }

    private void save(String key, double[] v) {
        prefs.edit().putString(key, v[0] + "," + v[1] + "," + v[2]).apply();
    }

    private double[] read(String key) {
        String value = prefs.getString(key, null);
        if (value == null) return null;
        String[] parts = value.split(",");
        if (parts.length != 3) return null;
        try {
            return new double[]{Double.parseDouble(parts[0]), Double.parseDouble(parts[1]), Double.parseDouble(parts[2])};
        } catch (NumberFormatException ex) { return null; }
    }

    // ---------------------------------------------------------------- sensors
    @Override public void onSensorChanged(SensorEvent event) {
        switch (event.sensor.getType()) {
            case Sensor.TYPE_GYROSCOPE:
                for (int i = 0; i < 3; i++) gyro[i] = event.values[i];
                gyroRate = Math.sqrt(LeanEstimator.dot(gyro, gyro));
                break;
            case Sensor.TYPE_ACCELEROMETER: onAccel(event); break;
            case Sensor.TYPE_PRESSURE: pressure = event.values[0]; break;
            case Sensor.TYPE_ROTATION_VECTOR: onRotation(event.values); break;
            default: break;
        }
    }

    private void onAccel(SensorEvent event) {
        for (int i = 0; i < 3; i++) {
            accel[i] = event.values[i];
            accelAvg[i] += (accel[i] - accelAvg[i]) * 0.05;
        }
        long now = event.timestamp;
        double dt = accelAt == 0 ? 0.02 : (now - accelAt) / 1e9;
        accelAt = now;
        double speed = speedMs();
        // No zero position yet (first use, or after "Varsayılan Ayarlara Dön"): the first
        // second the phone is held still becomes zero, so the default offset is 0°.
        if (!calibrated) {
            double norm = Math.sqrt(LeanEstimator.dot(accel, accel));
            boolean still = gyroRate < 0.05 && Math.abs(norm - LeanEstimator.G) < 0.5
                    && (!Double.isFinite(speed) || speed < 1);
            double t = now / 1e9;
            if (!still) stillSince = -1;
            else if (stillSince < 0) stillSince = t;
            else if (t - stillSince > 1.0 && horizonReady) calibrate();
        }
        lean = estimator.update(gyro, accel, speed, dt);
        double g = Math.sqrt(LeanEstimator.dot(accel, accel)) / LeanEstimator.G;
        gForce += (g - gForce) * 0.2;
        if (riding) {
            secondLeanMin = Math.min(secondLeanMin, lean);
            secondLeanMax = Math.max(secondLeanMax, lean);
            secondG = Math.max(secondG, gForce);
            if (speed * 3.6 > 5) {
                maxLeanLeft = Math.min(maxLeanLeft, lean);
                maxLeanRight = Math.max(maxLeanRight, lean);
            }
            maxG = Math.max(maxG, gForce);
        }
    }

    private void onRotation(float[] values) {
        SensorManager.getRotationMatrixFromVector(rotationMatrix, values);
        updateHorizon();
        // Phone stands upright on the handlebar: look along the screen normal.
        int x = SensorManager.AXIS_X, z = SensorManager.AXIS_Z;
        if (rotation == Surface.ROTATION_90) { x = SensorManager.AXIS_Z; z = SensorManager.AXIS_MINUS_X; }
        else if (rotation == Surface.ROTATION_270) { x = SensorManager.AXIS_MINUS_Z; z = SensorManager.AXIS_X; }
        if (!SensorManager.remapCoordinateSystem(rotationMatrix, x, z, remapped)) return;
        SensorManager.getOrientation(remapped, angles);
        double heading = Math.toDegrees(angles[0]);
        compass = (heading + 360) % 360;
    }

    // ---------------------------------------------------------------- artificial horizon
    // Same computation and smoothing as KIRIKO SENSOR PRO (see Horizon).
    private final float[] rawAngles = new float[3];
    private float[] horizonReference;
    private float horizonRoll, horizonPitch;
    private boolean horizonFirst = true, horizonReady;

    private void loadHorizon() {
        SharedPreferences store = context.getSharedPreferences("kiriko_horizon_v2", Context.MODE_PRIVATE);
        if (!store.getBoolean("mount_saved", false)) return;
        float[] matrix = new float[9];
        for (int i = 0; i < 9; i++) matrix[i] = store.getFloat("matrix_" + i, i % 4 == 0 ? 1f : 0f);
        horizonReference = matrix;
    }

    private void updateHorizon() {
        SensorManager.getOrientation(rotationMatrix, rawAngles);
        float rawRoll, rawPitch;
        if (horizonReference != null) {
            float[] tilt = Horizon.mountedTilt(horizonReference, rotationMatrix);
            rawRoll = tilt[0];
            rawPitch = tilt[1];
        } else {
            rawPitch = (float) Math.toDegrees(rawAngles[1]);
            rawRoll = (float) Math.toDegrees(rawAngles[2]);
        }
        float alpha = 0.18f;
        if (horizonFirst) {
            horizonRoll = rawRoll;
            horizonPitch = rawPitch;
            horizonFirst = false;
        } else {
            horizonRoll += alpha * Horizon.wrap(rawRoll - horizonRoll);
            horizonPitch += alpha * (rawPitch - horizonPitch);
        }
        horizonRoll = Horizon.wrap(horizonRoll);
        horizonReady = true;
    }

    /** "Yapay ufku sıfırla": the current attitude becomes level and is remembered. */
    void resetHorizon() {
        if (!horizonReady) return;
        horizonReference = rotationMatrix.clone();
        horizonFirst = true;
        horizonRoll = horizonPitch = 0;
        SharedPreferences.Editor editor = context.getSharedPreferences("kiriko_horizon_v2", Context.MODE_PRIVATE).edit()
                .putBoolean("mount_saved", true);
        for (int i = 0; i < 9; i++) editor.putFloat("matrix_" + i, horizonReference[i]);
        editor.apply();
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    // ---------------------------------------------------------------- location
    @Override public void onLocationChanged(Location location) {
        // Several providers report: a live GPS fix always wins; another source only takes
        // over when GPS has been silent for 3 s or it is more accurate.
        Location current = fix;
        boolean gps = LocationManager.GPS_PROVIDER.equals(location.getProvider());
        boolean currentGps = current != null && LocationManager.GPS_PROVIDER.equals(current.getProvider());
        long age = current == null ? Long.MAX_VALUE : SystemClock.elapsedRealtimeNanos() - current.getElapsedRealtimeNanos();
        boolean better = current == null || gps || !currentGps || age > 3_000_000_000L
                || (location.hasAccuracy() && current.hasAccuracy() && location.getAccuracy() < current.getAccuracy());
        if (!better) return;
        fix = location;
        if (riding) trackDistance(location);
    }
    @Override public void onProviderEnabled(String provider) {}
    @Override public void onProviderDisabled(String provider) { fix = null; }
    @Override public void onStatusChanged(String provider, int status, Bundle extras) {}

    private Location seedFix;   // last known position, kept until the first live fix

    private Location currentFix() {
        Location current = fix;
        if (current != null && current == seedFix) return current;
        if (current != null && SystemClock.elapsedRealtimeNanos() - current.getElapsedRealtimeNanos() > 5_000_000_000L) return null;
        return current;
    }

    private double speedMs() {
        Location current = currentFix();
        return current != null && current.hasSpeed() ? current.getSpeed() : Double.NaN;
    }

    private void trackDistance(Location location) {
        if (location.hasAccuracy() && location.getAccuracy() > 50) return;
        double[] point = {location.getLatitude(), location.getLongitude()};
        if (lastPoint != null && location.hasSpeed() && location.getSpeed() * 3.6 >= 2) {
            float[] result = new float[1];
            Location.distanceBetween(lastPoint[0], lastPoint[1], point[0], point[1], result);
            if (result[0] < 150) distance += result[0] / 1000.0;
        }
        lastPoint = point;
        if (location.hasSpeed()) maxSpeed = Math.max(maxSpeed, location.getSpeed() * 3.6);
    }

    // ---------------------------------------------------------------- snapshot
    private JSONObject snapshot() {
        JSONObject data = new JSONObject();
        try {
            Location current = currentFix();
            data.put("lean", round(lean, 1)).put("gForce", round(gForce, 2)).put("gyro", round(gyroRate, 2))
                    .put("accel", round(gForce * LeanEstimator.G, 2))
                    .put("ax", round(accel[0], 2)).put("ay", round(accel[1], 2)).put("az", round(accel[2], 2))
                    .put("calibrated", calibrated).put("riding", riding)
                    .put("pressure", Double.isFinite(pressure) ? round(pressure, 1) : JSONObject.NULL)
                    .put("baroAltitude", Double.isFinite(pressure)
                            ? round(SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, (float) pressure), 1) : JSONObject.NULL)
                    .put("compass", Double.isFinite(compass) ? Math.round(compass) : JSONObject.NULL)
                    .put("horizonReady", horizonReady)
                    .put("horizonRoll", horizonReady ? round(horizonRoll, 1) : JSONObject.NULL)
                    .put("horizonPitch", horizonReady ? round(horizonPitch, 1) : JSONObject.NULL);
            if (current != null) {
                data.put("lat", current.getLatitude()).put("lng", current.getLongitude())
                        .put("speed", current.hasSpeed() ? round(current.getSpeed() * 3.6, 1) : 0)
                        .put("accuracy", current.hasAccuracy() ? round(current.getAccuracy(), 1) : JSONObject.NULL)
                        .put("alt", current.hasAltitude() ? round(current.getAltitude(), 1) : JSONObject.NULL)
                        .put("bearing", current.hasBearing() ? Math.round(current.getBearing()) : JSONObject.NULL);
            } else {
                data.put("lat", JSONObject.NULL).put("lng", JSONObject.NULL).put("speed", 0)
                        .put("accuracy", JSONObject.NULL).put("alt", JSONObject.NULL).put("bearing", JSONObject.NULL);
            }
            if (riding) data.put("rideStart", rideStart).put("rideDistance", round(distance, 3));
            data.put("maxLeanLeft", round(maxLeanLeft, 1)).put("maxLeanRight", round(maxLeanRight, 1));
        } catch (JSONException ignored) {}
        return data;
    }

    private static double round(double value, int digits) {
        double f = Math.pow(10, digits);
        return Math.round(value * f) / f;
    }

    // ---------------------------------------------------------------- ride recording
    void startRide() {
        if (riding) return;
        riding = true;
        rideStart = System.currentTimeMillis();
        samples.clear();
        distance = maxSpeed = maxLeanLeft = maxLeanRight = 0;
        maxG = 1;
        lastPoint = null;
        resetSecond();
        refresh();
        main.removeCallbacks(sampler);
        main.postDelayed(sampler, 1000);
    }

    private void resetSecond() { secondLeanMin = secondLeanMax = lean; secondG = gForce; }

    private void recordSample() {
        Location current = currentFix();
        try {
            // Keep the lean extreme of the past second so short peaks are not lost.
            double peak = Math.abs(secondLeanMin) > Math.abs(secondLeanMax) ? secondLeanMin : secondLeanMax;
            JSONObject sample = new JSONObject().put("t", System.currentTimeMillis())
                    .put("s", current != null && current.hasSpeed() ? Math.round(current.getSpeed() * 3.6) : 0)
                    .put("l", round(peak, 1)).put("g", round(secondG, 2))
                    .put("lat", current != null ? current.getLatitude() : JSONObject.NULL)
                    .put("lng", current != null ? current.getLongitude() : JSONObject.NULL);
            if (current != null && current.hasAltitude()) sample.put("alt", round(current.getAltitude(), 1));
            samples.add(sample);
        } catch (JSONException ignored) {}
        resetSecond();
        if (samples.size() % 30 == 0) persist();
    }

    private File rideFile() { return new File(context.getFilesDir(), "ride-in-progress.json"); }

    private JSONObject rideJson() throws JSONException {
        return new JSONObject().put("startTime", rideStart).put("endTime", System.currentTimeMillis())
                .put("distance", round(distance, 3)).put("maxSpeed", round(maxSpeed, 1))
                .put("maxLeanLeft", round(maxLeanLeft, 1)).put("maxLeanRight", round(maxLeanRight, 1))
                .put("maxGForce", round(maxG, 2)).put("samples", new JSONArray(samples));
    }

    /** Crash safety: the ride so far is written to disk every 30 s. */
    private void persist() {
        try { Storage.write(rideFile(), rideJson().toString()); }
        catch (JSONException | IOException ignored) {}
    }

    String stopRide() {
        if (!riding) return "null";
        riding = false;
        main.removeCallbacks(sampler);
        String result;
        try { result = rideJson().toString(); } catch (JSONException ex) { result = "null"; }
        samples.clear();
        //noinspection ResultOfMethodCallIgnored
        rideFile().delete();
        refresh();
        return result;
    }

    /** A ride that was interrupted (app killed) and never stopped. */
    String recoverRide() {
        File file = rideFile();
        if (riding || !file.exists()) return "null";
        try {
            String text = Storage.read(file);
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            return text;
        } catch (IOException ex) { return "null"; }
    }

    static final class Storage {
        static void write(File file, String text) throws IOException {
            File temp = new File(file.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            if (!temp.renameTo(file)) throw new IOException("rename failed");
        }

        static String read(File file) throws IOException {
            try (java.io.FileInputStream in = new java.io.FileInputStream(file);
                 java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                byte[] buffer = new byte[65536];
                for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
                return out.toString("UTF-8");
            }
        }
    }
}
