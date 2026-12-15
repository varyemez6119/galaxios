package com.kiriko.dash;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.webkit.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final String HOST = "localhost";
    private WebView web;
    private ElmConnection elm;
    private GnssMonitor gnss;
    private RideEngine ride;
    private SatelliteLink satellite;
    private boolean satBle;
    private VoiceInput voice;
    private String exportMime = "application/json";
    private static final Object TRIPS_LOCK = new Object();
    private GeolocationPermissions.Callback location;
    private String locationOrigin;
    private final java.util.function.Consumer<JSONObject> notifications = this::relayNotification;
    private String export;
    private boolean ble;
    private android.speech.tts.TextToSpeech tts;
    private boolean ttsReady;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        PanelWatch.ensure(this);   // Galaxy Watch link
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            WebView.setWebContentsDebuggingEnabled(true);
        web = new WebView(this);
        web.setBackgroundColor(0xff050505);
        getWindow().setStatusBarColor(0xff050505);
        getWindow().setNavigationBarColor(0xff050505);
        // WebView ignores its own padding when drawing, so on edge-to-edge Android (15+)
        // the page slid under the status and navigation bars. Inset a container instead.
        android.widget.FrameLayout root = new android.widget.FrameLayout(this);
        root.setBackgroundColor(0xff050505);
        root.addView(web, new android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets area = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(area.left, area.top, area.right, area.bottom);
            } else view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setGeolocationEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.addJavascriptInterface(new LocalActions(), "KirikoNative");
        // The embedded Google map (third-party iframe) keeps its consent/session cookie.
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                // The dashboard itself never leaves https://localhost; the embedded Google map
                // (an iframe) may navigate within Google Maps.
                if (request.isForMainFrame()) return !local(request.getUrl());
                return !(local(request.getUrl()) || googleMaps(request.getUrl()));
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (!local(uri)) {
                    if (request.isForMainFrame()) return missing();
                    return null;
                }
                String path = uri.getPath();
                if (path == null || path.equals("/")) path = "/index.html";
                if (path.contains("..") || path.indexOf('\\') >= 0) return missing();
                String mime = path.endsWith(".html") ? "text/html" : path.endsWith(".js")
                        ? "text/javascript" : path.endsWith(".css") ? "text/css"
                        : path.endsWith(".png") ? "image/png" : path.endsWith(".svg") ? "image/svg+xml"
                        : "application/json";
                try {
                    return new WebResourceResponse(mime, "UTF-8", getAssets().open("web" + path));
                } catch (IOException ignored) { return missing(); }
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                // WebView reports the origin with a trailing slash ("https://localhost/").
                if (origin == null || !local(Uri.parse(origin))) { cb.invoke(origin, false, false); return; }
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    cb.invoke(origin, true, false);
                } else {
                    if (location != null) location.invoke(locationOrigin, false, false);
                    location = cb;
                    locationOrigin = origin;
                    requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION}, 10);
                }
            }
        });
        elm = new ElmConnection(this, this::emit);
        gnss = new GnssMonitor(this, data -> dispatch("kiriko-gnss", data));
        ride = RideEngine.get(this);
        ride.setListener(data -> dispatch("kiriko-phone", data));
        NotificationRelay.attach(notifications);
        satellite = SatelliteLink.get(this);
        satellite.setListener(data -> dispatch("kiriko-sat", data));
        voice = new VoiceInput(this, data -> dispatch("kiriko-voice", data));
        setContentView(root);
        web.loadUrl("https://localhost/");
    }

    private boolean local(Uri uri) {
        return "https".equals(uri.getScheme()) && HOST.equals(uri.getHost())
                && (uri.getPort() == -1 || uri.getPort() == 443);
    }

    private static boolean googleMaps(Uri uri) {
        String host = uri.getHost();
        return "https".equals(uri.getScheme()) && host != null
                && (host.equals("maps.google.com") || host.equals("www.google.com") || host.endsWith(".google.com")
                    || host.endsWith(".gstatic.com") || host.endsWith(".googleapis.com")
                    // Yandex map widget
                    || host.equals("yandex.com.tr") || host.endsWith(".yandex.com.tr") || host.equals("yandex.ru")
                    || host.endsWith(".yandex.ru") || host.equals("yandex.com") || host.endsWith(".yandex.com")
                    || host.endsWith(".yastatic.net") || host.equals("yastatic.net"));
    }

    private WebResourceResponse missing() {
        return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", null,
                new ByteArrayInputStream(new byte[0]));
    }

    private final class LocalActions {
        @JavascriptInterface public void connectObd(String mode) {
            runOnUiThread(() -> {
                if ("pick".equals(mode)) {
                    new AlertDialog.Builder(MainActivity.this).setTitle("ELM327 bağlantı türü")
                            .setItems(new String[] {"Klasik Bluetooth (eşleştirilmiş)", "BLE (yakındaki cihazlar)", "Wi-Fi (ELM327 Wi-Fi)"},
                                    (dialog, index) -> { if (index == 2) askWifiAddress(); else selectAdapter(index == 1); }).show();
                } else if ("wifi".equals(mode)) askWifiAddress();
                else selectAdapter("ble".equals(mode));
            });
        }
        @JavascriptInterface public void setRedline(int rpm) { CarBus.setRedline(MainActivity.this, rpm); }
        @JavascriptInterface public void disconnectObd() { runOnUiThread(() -> elm.disconnect()); }
        @JavascriptInterface public boolean scanDtc() { return elm.requestScan(); }
        @JavascriptInterface public boolean clearDtc() { return elm.requestClear(); }
        @JavascriptInterface public void gnss(boolean active) { runOnUiThread(() -> gnss.setActive(active)); }
        @JavascriptInterface public void requestLocation() {
            runOnUiThread(() -> requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, 13));
        }
        @JavascriptInterface public void openLocationSettings() {
            runOnUiThread(() -> {
                try { startActivity(new Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)); }
                catch (android.content.ActivityNotFoundException ex) { toast("Konum ayarı bulunamadı."); }
            });
        }
        @JavascriptInterface public boolean notificationAccess() {
            String enabled = android.provider.Settings.Secure.getString(getContentResolver(),
                    "enabled_notification_listeners");
            return enabled != null && enabled.contains(getPackageName() + "/");
        }
        @JavascriptInterface public void openNotificationAccess() {
            runOnUiThread(() -> {
                try { startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")); }
                catch (android.content.ActivityNotFoundException ex) { toast("Bildirim erişimi ayarı bulunamadı."); }
            });
        }
        @JavascriptInterface public void keepAwake(boolean enabled) {
            runOnUiThread(() -> {
                if (enabled) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }
        // --- spoken turn-by-turn instructions (Turkish system voice) ---------------------
        @JavascriptInterface public void speak(String text) {
            if (text == null || text.trim().isEmpty()) return;
            String say = text.trim();
            runOnUiThread(() -> {
                if (tts == null) {
                    tts = new android.speech.tts.TextToSpeech(MainActivity.this, status -> {
                        if (status != android.speech.tts.TextToSpeech.SUCCESS) return;
                        int lang = tts.setLanguage(new java.util.Locale("tr", "TR"));
                        ttsReady = lang != android.speech.tts.TextToSpeech.LANG_MISSING_DATA
                                && lang != android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED;
                        if (ttsReady) speakNow(say);
                    });
                } else if (ttsReady) speakNow(say);
            });
        }
        // --- voice commands (Turkish speech recognition, on-device when available) ---
        @JavascriptInterface public void listen() {
            runOnUiThread(() -> {
                if (tts != null) tts.stop();
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 16);
                    return;
                }
                voice.start();
            });
        }
        @JavascriptInterface public void stopListening() { runOnUiThread(() -> voice.stop()); }
        @JavascriptInterface public String voiceOffline() { return onMain(() -> voice.offlineState(), "unknown"); }
        @JavascriptInterface public void stopSpeaking() { runOnUiThread(() -> { if (tts != null) tts.stop(); }); }
        @JavascriptInterface public void saveHistory(String data) { saveFile("kiriko_history.json", "application/json", data); }
        @JavascriptInterface public void saveFile(String name, String mime, String data) {
            if (data == null || data.length() > 48_000_000) {
                runOnUiThread(() -> toast("Kayıt dışa aktarma sınırını aşıyor."));
                return;
            }
            runOnUiThread(() -> {
                if (export != null) return;
                export = data;
                exportMime = mime;
                Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType(mime)
                        .putExtra(Intent.EXTRA_TITLE, name);
                try { startActivityForResult(picker, 12); }
                catch (android.content.ActivityNotFoundException ex) { export = null; toast("Dosya seçici bulunamadı."); }
            });
        }

        // --- phone sensors, lean calibration and ride recording (RideEngine) ----------
        @JavascriptInterface public boolean nativeSensors() { return true; }
        @JavascriptInterface public void calibrateLean() { runOnUiThread(() -> ride.calibrate()); }
        @JavascriptInterface public void resetLean() { runOnUiThread(() -> ride.resetCalibration()); }
        @JavascriptInterface public void resetHorizon() { runOnUiThread(() -> ride.resetHorizon()); }

        // --- navigation in the Google Maps app (turn-by-turn, voice, traffic; no API key) ---
        @JavascriptInterface public void navigate(String destination) {
            if (destination == null || destination.trim().isEmpty()) return;
            String target = destination.trim();
            runOnUiThread(() -> openMaps(Uri.parse("google.navigation:q=" + Uri.encode(target) + "&mode=d"),
                    Uri.parse("https://www.google.com/maps/dir/?api=1&travelmode=driving&destination=" + Uri.encode(target))));
        }
        @JavascriptInterface public void openMap(String query) {
            String q = query == null ? "" : query.trim();
            runOnUiThread(() -> openMaps(Uri.parse("geo:0,0?q=" + Uri.encode(q)),
                    Uri.parse("https://www.google.com/maps/search/?api=1&query=" + Uri.encode(q))));
        }
        @JavascriptInterface public boolean hasGoogleMaps() {
            try { getPackageManager().getPackageInfo("com.google.android.apps.maps", 0); return true; }
            catch (PackageManager.NameNotFoundException ex) { return false; }
        }
        @JavascriptInterface public String rideState() {
            return onMain(() -> new JSONObject().put("riding", ride.isRiding()).put("start", ride.rideStart()).toString(), "{}");
        }
        @JavascriptInterface public void startRide() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 14);
                }
                ride.startRide();
                Intent service = new Intent(MainActivity.this, RideService.class);
                try {
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(service);
                    else startService(service);
                } catch (RuntimeException ex) {
                    toast("Arka plan kaydı başlatılamadı; ekran açık kaldıkça kayıt sürer.");
                }
            });
        }
        @JavascriptInterface public String stopRide() {
            String result = onMain(ride::stopRide, "null");
            runOnUiThread(() -> {
                Intent service = new Intent(MainActivity.this, RideService.class);
                // Android Auto still needs location: keep the service, only refresh its notification.
                if (CarBus.carActive && Build.VERSION.SDK_INT >= 26) {
                    try { startForegroundService(service); return; } catch (RuntimeException ignored) {}
                }
                stopService(service);
            });
            return result;
        }
        @JavascriptInterface public String recoverRide() { return onMain(ride::recoverRide, "null"); }

        // --- satellite messaging (RockBLOCK 9603 over USB-OTG or the ESP32 BLE bridge) ---
        @JavascriptInterface public String satState() { return satellite.state(); }
        @JavascriptInterface public void satConnect(String mode) {
            runOnUiThread(() -> {
                satBle = !"usb".equals(mode);
                // GPS for the position in every message; Bluetooth (or location on old Android) for the bridge
                java.util.List<String> missing = new java.util.ArrayList<>();
                java.util.List<String> wanted = new java.util.ArrayList<>(java.util.Arrays.asList(
                        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION));
                if (satBle && Build.VERSION.SDK_INT >= 31) {
                    wanted.add(Manifest.permission.BLUETOOTH_CONNECT);
                    wanted.add(Manifest.permission.BLUETOOTH_SCAN);
                }
                for (String p : wanted) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
                if (missing.isEmpty()) satConnectNow();
                else requestPermissions(missing.toArray(new String[0]), 15);
            });
        }
        @JavascriptInterface public void satDisconnect() { satellite.disconnect(); }
        @JavascriptInterface public void satSend(String kind, String text) {
            String k = kind == null ? "custom" : kind;
            if (!k.matches("ok|help|breakdown|track|custom")) return;
            satellite.send(k, text == null ? "" : text.length() > 300 ? text.substring(0, 300) : text);
        }
        @JavascriptInterface public void satSos(boolean on) {
            runOnUiThread(() -> {
                if (on && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 14);
                satellite.setSos(on);
            });
        }
        @JavascriptInterface public void satTrack(int minutes) { satellite.setTracking(minutes); }
        @JavascriptInterface public void satCheck() { satellite.checkMailbox(); }
        @JavascriptInterface public void satSettings(String json) { if (json != null) satellite.saveSettings(json); }
        @JavascriptInterface public void satClearHistory() { satellite.clearHistory(); }
        @JavascriptInterface public void satCancel(String id) {
            try { satellite.cancelQueued(Long.parseLong(id)); } catch (NumberFormatException | NullPointerException ignored) {}
        }
        @JavascriptInterface public void dialEmergency() {
            runOnUiThread(() -> {
                try { startActivity(new Intent(Intent.ACTION_DIAL, Uri.parse("tel:112"))); }
                catch (android.content.ActivityNotFoundException ex) { toast("Telefon uygulaması bulunamadı."); }
            });
        }

        // --- ride history in a file instead of WebView storage (no ~5 MB limit) --------
        @JavascriptInterface public String loadTrips() {
            synchronized (TRIPS_LOCK) {
                File file = new File(getFilesDir(), "trips.json");
                try { return file.exists() ? RideEngine.Storage.read(file) : ""; }
                catch (IOException ex) { return ""; }
            }
        }
        @JavascriptInterface public boolean storeTrips(String json) {
            if (json == null) return false;
            synchronized (TRIPS_LOCK) {
                try { RideEngine.Storage.write(new File(getFilesDir(), "trips.json"), json); return true; }
                catch (IOException ex) { return false; }
            }
        }
    }

    private void satConnectNow() {
        if (satBle) satellite.connectBle(); else satellite.connectUsb();
    }

    /** Google Maps app if installed, otherwise any app (browser) that can open the web link. */
    private void openMaps(Uri app, Uri web) {
        Intent maps = new Intent(Intent.ACTION_VIEW, app).setPackage("com.google.android.apps.maps");
        try { startActivity(maps); return; }
        catch (android.content.ActivityNotFoundException ignored) {}
        try { startActivity(new Intent(Intent.ACTION_VIEW, web)); }
        catch (android.content.ActivityNotFoundException ex) { toast("Harita uygulaması bulunamadı."); }
    }

    private interface MainCall<T> { T call() throws Exception; }

    /** Runs on the UI thread (where RideEngine lives) and waits for the answer. */
    private <T> T onMain(MainCall<T> call, T fallback) {
        java.util.concurrent.FutureTask<T> task = new java.util.concurrent.FutureTask<>(call::call);
        runOnUiThread(task);
        try { return task.get(5, java.util.concurrent.TimeUnit.SECONDS); }
        catch (Exception ex) { return fallback; }
    }

    /** Wi-Fi ELM327: confirm the adapter's address (remembered), then connect over the Wi-Fi network. */
    private void askWifiAddress() {
        android.content.SharedPreferences prefs = getSharedPreferences("kiriko_obd", MODE_PRIVATE);
        android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setText(prefs.getString("wifi_address", "192.168.0.10:35000"));
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        android.widget.FrameLayout box = new android.widget.FrameLayout(this);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(input);
        new AlertDialog.Builder(this).setTitle("ELM327 Wi-Fi")
                .setMessage("Önce telefonu adaptörün Wi-Fi ağına bağla (ör. WiFi_OBDII, V-LINK). "
                        + "Adres çoğu adaptörde 192.168.0.10:35000, bazılarında 192.168.1.10:35000.")
                .setView(box)
                .setPositiveButton("Bağlan", (dialog, which) -> {
                    String text = input.getText().toString().trim();
                    String host = text;
                    int port = 35000;
                    int colon = text.lastIndexOf(':');
                    if (colon > 0) {
                        host = text.substring(0, colon).trim();
                        try { port = Integer.parseInt(text.substring(colon + 1).trim()); }
                        catch (NumberFormatException ex) { port = -1; }
                    }
                    if (host.isEmpty() || port <= 0 || port > 65535) { elm.status("idle", "Geçersiz adres. Örnek: 192.168.0.10:35000"); return; }
                    prefs.edit().putString("wifi_address", host + ":" + port).apply();
                    elm.connectWifi(host, port);
                })
                .setNeutralButton("Wi-Fi ayarları", (dialog, which) -> {
                    try { startActivity(new Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)); }
                    catch (android.content.ActivityNotFoundException ignored) {}
                })
                .setNegativeButton("İptal", null).show();
    }

    private void selectAdapter(boolean lowEnergy) {
        ble = lowEnergy;
        if (Build.VERSION.SDK_INT >= 31 && (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED || (ble && checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                != PackageManager.PERMISSION_GRANTED))) {
            requestPermissions(ble ? new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN}
                    : new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 11);
            return;
        }
        if (ble && Build.VERSION.SDK_INT < 31 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, 11);
            return;
        }
        elm.choose(ble);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] result) {
        super.onRequestPermissionsResult(code, permissions, result);
        if (code == 10 && location != null) {
            location.invoke(locationOrigin,
                    checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED, false);
            location = null;
        }
        if (code == 10 || code == 13) ride.updateLocation();
        if (code == 16) {
            if (result.length > 0 && result[0] == PackageManager.PERMISSION_GRANTED) voice.start();
            else toast("Sesli komut için mikrofon izni gerekli.");
        }
        if (code == 15) {
            ride.updateLocation();
            boolean bluetooth = Build.VERSION.SDK_INT < 31 || (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    == PackageManager.PERMISSION_GRANTED && checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                    == PackageManager.PERMISSION_GRANTED);
            boolean located = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
            if (satBle && !(bluetooth && (located || Build.VERSION.SDK_INT >= 31))) toast("Uydu köprüsü için Bluetooth izni gerekli.");
            else satConnectNow();
        }
        if (code == 11) {
            for (int permission : result) {
                if (permission != PackageManager.PERMISSION_GRANTED) {
                    elm.status("idle", "Bluetooth izni verilmedi.");
                    return;
                }
            }
            if (result.length > 0) elm.choose(ble);
        }
    }

    @Override public void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != 12) return;
        String payload = export;
        export = null;
        if (result != RESULT_OK || data == null || data.getData() == null || payload == null) return;
        Uri uri = data.getData();
        new Thread(() -> {
            try (OutputStream stream = getContentResolver().openOutputStream(uri, "w")) {
                if (stream == null) throw new IOException();
                stream.write(payload.getBytes(StandardCharsets.UTF_8));
                runOnUiThread(() -> toast(exportMime.contains("gpx") ? "GPX dosyası kaydedildi." : "Sürüş kaydı dışa aktarıldı."));
            } catch (IOException | SecurityException ex) {
                runOnUiThread(() -> toast("Sürüş kaydı yazılamadı."));
            }
        }, "kiriko-export").start();
    }

    private void toast(String text) { android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show(); }
    private void emit(JSONObject data) {
        runOnUiThread(() -> {
            CarBus.obd(data);
            if (!isDestroyed()) web.evaluateJavascript("window.dispatchEvent(new CustomEvent('kiriko-obd',{detail:"
                    + data + "}))", null);
        });
    }

    private void relayNotification(JSONObject data) { dispatch("kiriko-notification", data); }

    private void dispatch(String event, JSONObject data) {
        runOnUiThread(() -> {
            if (!isDestroyed()) web.evaluateJavascript("window.dispatchEvent(new CustomEvent('" + event + "',{detail:"
                    + data + "}))", null);
        });
    }

    @SuppressWarnings("deprecation")
    private int displayRotation() { return getWindowManager().getDefaultDisplay().getRotation(); }

    @Override protected void onPause() { super.onPause(); gnss.pause(); ride.setUiActive(false); }
    @Override protected void onResume() {
        super.onResume();
        gnss.resume();
        ride.setRotation(displayRotation());
        ride.setUiActive(true);
    }
    @Override public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        ride.setRotation(displayRotation());
    }

    private void speakNow(String text) {
        android.os.Bundle params = new android.os.Bundle();
        params.putInt(android.speech.tts.TextToSpeech.Engine.KEY_PARAM_STREAM, android.media.AudioManager.STREAM_MUSIC);
        tts.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, params, "kiriko-nav");
    }

    @Override protected void onDestroy() {
        if (tts != null) { tts.shutdown(); tts = null; }
        gnss.setActive(false);
        ride.setUiActive(false);
        ride.setListener(null);
        satellite.setListener(null);
        voice.release();
        NotificationRelay.detach(notifications);
        elm.disconnect();
        web.removeJavascriptInterface("KirikoNative");
        web.destroy();
        super.onDestroy();
    }
}
