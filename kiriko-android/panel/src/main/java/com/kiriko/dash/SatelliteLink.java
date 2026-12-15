package com.kiriko.dash;

import android.Manifest;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.SystemClock;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Satellite messaging through a RockBLOCK 9603 (Iridium SBD) on USB-OTG or the Kiriko
 * ESP32 Bluetooth bridge. Keeps an outbox that is retried until the satellite accepts each
 * message, an SOS mode that resends the position every few minutes, optional position
 * tracking and the inbox. All modem I/O runs on one worker thread.
 */
@SuppressWarnings("MissingPermission")
final class SatelliteLink implements LocationListener {
    private static final String USB_PERMISSION = "com.kiriko.dash.USB_PERMISSION";
    private static final String BRIDGE_NAME = "KirikoUydu";
    private static final long SOS_REPEAT = 10 * 60_000L;
    private static final int HISTORY = 40;
    private static SatelliteLink instance;

    static synchronized SatelliteLink get(Context context) {
        if (instance == null) instance = new SatelliteLink(context.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final Handler work, main = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private volatile Consumer<JSONObject> listener;
    private volatile String snapshot = "{}";
    private volatile IridiumModem modem;
    private volatile int generation;

    // worker-thread state
    private String link = "idle", message = "", busy = "", transport = "";
    private int signal = -1;
    private long signalAt, retryAt, reconnectAt, nextSos, nextTrack;
    private int failures;
    private boolean mailbox, ticking;
    private volatile boolean sos;
    private long sosSince;
    private volatile int trackMinutes;
    private String serviceShown;   // main thread: notification text last pushed to the service
    private JSONArray outbox, inbox;
    private JSONObject settings;

    private volatile Location fix;
    private boolean locating;
    private volatile boolean internet;
    private ScanCallback scan;
    private BluetoothLeScanner scanner;

    private SatelliteLink(Context context) {
        this.context = context;
        HandlerThread thread = new HandlerThread("kiriko-sat");
        thread.start();
        work = new Handler(thread.getLooper());
        prefs = context.getSharedPreferences("kiriko_sat", Context.MODE_PRIVATE);
        outbox = array(prefs.getString("outbox", "[]"));
        inbox = array(prefs.getString("inbox", "[]"));
        try { settings = new JSONObject(prefs.getString("settings", "{}")); } catch (JSONException ex) { settings = new JSONObject(); }
        sos = prefs.getBoolean("sos", false);
        sosSince = prefs.getLong("sosSince", 0);
        trackMinutes = prefs.getInt("track", 0);
        transport = prefs.getString("transport", "");
        // a message caught mid-send when the app died goes back to the queue
        for (int i = 0; i < outbox.length(); i++) {
            JSONObject item = outbox.optJSONObject(i);
            if (item != null && "sending".equals(item.optString("state"))) put(item, "state", "queued");
        }
        watchNetwork();
        work.post(() -> { if (active()) reconnectAt = now(); refresh(); });
    }

    void setListener(Consumer<JSONObject> target) {
        listener = target;
        work.post(this::emit);
    }

    String state() { return snapshot; }

    // ------------------------------------------------------------------ commands ---

    void connectUsb() {
        work.post(() -> {
            UsbManager usb = (UsbManager) context.getSystemService(Context.USB_SERVICE);
            UsbDevice device = null;
            String unsupported = null;
            if (usb != null) for (UsbDevice d : usb.getDeviceList().values()) {
                if (UsbSerialPort.supported(d)) { device = d; break; }
                if (UsbSerialPort.kind(d) != null) unsupported = UsbSerialPort.kind(d);
            }
            if (device == null) {
                fail(unsupported != null ? "Bu USB çevirici (" + unsupported + ") desteklenmiyor. FTDI veya CP210x kablo kullan."
                        : "USB'de uydu modemi bulunamadı. RockBLOCK'u OTG adaptörüyle tak.");
                return;
            }
            if (!usb.hasPermission(device)) { askUsbPermission(usb, device); return; }
            UsbDevice chosen = device;
            open("usb", () -> new UsbSerialPort(usb, chosen));
        });
    }

    private void askUsbPermission(UsbManager usb, UsbDevice device) {
        link = "connecting"; message = "USB izni bekleniyor…"; emit();
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent intent) {
                try { context.unregisterReceiver(this); } catch (IllegalArgumentException ignored) {}
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                if (granted) open("usb", () -> new UsbSerialPort(usb, device));
                else work.post(() -> fail("USB izni verilmedi."));
            }
        };
        IntentFilter filter = new IntentFilter(USB_PERMISSION);
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else context.registerReceiver(receiver, filter);
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        PendingIntent pending = PendingIntent.getBroadcast(context, 0,
                new Intent(USB_PERMISSION).setPackage(context.getPackageName()), flags);
        usb.requestPermission(device, pending);
    }

    /** Scans for the Kiriko bridge (Nordic UART service or name "KirikoUydu") and connects to the nearest. */
    void connectBle() {
        main.post(() -> {
            BluetoothManager manager = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            if (adapter == null || !adapter.isEnabled()) { work.post(() -> fail("Telefonun Bluetooth ayarını aç.")); return; }
            String saved = prefs.getString("bleAddress", "");
            stopScan();
            try {
                scanner = adapter.getBluetoothLeScanner();
                if (scanner == null) { work.post(() -> fail("Bluetooth taraması başlatılamadı.")); return; }
                List<ScanFilter> filters = new ArrayList<>();
                filters.add(new ScanFilter.Builder().setServiceUuid(new ParcelUuid(BleSerialPort.SERVICE)).build());
                filters.add(new ScanFilter.Builder().setDeviceName(BRIDGE_NAME).build());
                final BluetoothDevice[] best = {null};
                final int[] strength = {Integer.MIN_VALUE};
                ScanCallback callback = new ScanCallback() {
                    @Override public void onScanResult(int type, ScanResult result) {
                        if (scan != this) return;
                        int rssi = result.getRssi() + (result.getDevice().getAddress().equals(saved) ? 20 : 0);
                        if (rssi > strength[0]) { strength[0] = rssi; best[0] = result.getDevice(); }
                    }
                    @Override public void onScanFailed(int error) {
                        if (scan != this) return;
                        stopScan();
                        work.post(() -> fail("Bluetooth taraması başarısız (" + error + ")."));
                    }
                };
                scan = callback;
                work.post(() -> { link = "connecting"; message = "Uydu köprüsü aranıyor…"; emit(); });
                scanner.startScan(filters, new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback);
                main.postDelayed(() -> {
                    if (scan != callback) return;
                    stopScan();
                    BluetoothDevice device = best[0];
                    if (device == null) { work.post(() -> fail("Kiriko uydu köprüsü bulunamadı. Köprünün beslemesini kontrol et.")); return; }
                    prefs.edit().putString("bleAddress", device.getAddress()).apply();
                    open("ble", () -> new BleSerialPort(context, device));
                }, 5000);
            } catch (RuntimeException ex) {
                stopScan();
                work.post(() -> fail("Bluetooth erişimi yok. İzinleri kontrol et."));
            }
        });
    }

    private void stopScan() {
        ScanCallback previous = scan;
        scan = null;
        if (scanner != null && previous != null) try { scanner.stopScan(previous); } catch (RuntimeException ignored) {}
    }

    void disconnect() {
        generation++;
        IridiumModem active = modem;
        modem = null;
        if (active != null) active.close();
        main.post(this::stopScan);
        work.post(() -> {
            transport = "";
            prefs.edit().putString("transport", "").apply();
            link = "idle"; message = "Bağlantı kesildi."; busy = ""; signal = -1;
            refresh();
        });
    }

    void send(String kind, String text) {
        work.post(() -> {
            enqueue(kind, text);
            if (modem == null) message = "Mesaj sıraya alındı; uydu cihazı bağlanınca gönderilecek.";
            refresh();
        });
    }

    void setSos(boolean on) {
        work.post(() -> {
            if (on == sos) return;
            sos = on;
            if (on) {
                sosSince = System.currentTimeMillis();
                nextSos = now() + SOS_REPEAT;
                retryAt = 0;
                enqueue("sos", "");
                if (modem == null) message = "SOS sıraya alındı; uydu cihazını bağla!";
            } else {
                for (int i = 0; i < outbox.length(); i++) {
                    JSONObject item = outbox.optJSONObject(i);
                    if (item != null && "sos".equals(item.optString("kind")) && "queued".equals(item.optString("state")))
                        put(item, "state", "cancelled");
                }
                enqueue("cancel", "");
                message = modem == null ? "SOS kapatıldı; \"güvendeyim\" mesajı cihaz bağlanınca gidecek." : "SOS kapatıldı.";
            }
            prefs.edit().putBoolean("sos", sos).putLong("sosSince", sosSince).apply();
            refresh();
        });
    }

    void setTracking(int minutes) {
        work.post(() -> {
            trackMinutes = Math.max(0, Math.min(minutes, 240));
            nextTrack = trackMinutes > 0 ? now() : 0;
            prefs.edit().putInt("track", trackMinutes).apply();
            refresh();
        });
    }

    void checkMailbox() {
        work.post(() -> {
            if (modem == null) { message = "Önce uydu cihazını bağla."; emit(); return; }
            mailbox = true;
            refresh();
        });
    }

    void saveSettings(String json) {
        work.post(() -> {
            try {
                JSONObject next = new JSONObject(json);
                settings = new JSONObject().put("name", next.optString("name", "").trim())
                        .put("plate", next.optString("plate", "").trim()).put("note", next.optString("note", "").trim())
                        .put("link", next.optBoolean("link", true));
                prefs.edit().putString("settings", settings.toString()).apply();
            } catch (JSONException ignored) {}
            emit();
        });
    }

    void clearHistory() {
        work.post(() -> {
            JSONArray kept = new JSONArray();
            for (int i = 0; i < outbox.length(); i++) {
                JSONObject item = outbox.optJSONObject(i);
                if (item != null && ("queued".equals(item.optString("state")) || "sending".equals(item.optString("state")))) kept.put(item);
            }
            outbox = kept;
            inbox = new JSONArray();
            save();
            emit();
        });
    }

    void cancelQueued(long id) {
        work.post(() -> {
            for (int i = 0; i < outbox.length(); i++) {
                JSONObject item = outbox.optJSONObject(i);
                if (item != null && item.optLong("id") == id && "queued".equals(item.optString("state"))) put(item, "state", "cancelled");
            }
            save();
            emit();
        });
    }

    boolean needsService() { return sos || trackMinutes > 0; }
    boolean sosActive() { return sos; }
    String serviceText() {
        String base = sos ? "SOS AKTİF · konum 10 dakikada bir gönderiliyor" : "Konum takibi · " + trackMinutes + " dakikada bir";
        return base + (modem == null ? " · cihaz bağlı değil!" : "");
    }

    // ------------------------------------------------------------------ worker ---

    private interface PortFactory { IridiumModem.Port open() throws IOException; }

    private void open(String kind, PortFactory factory) {
        IridiumModem previous = modem;
        modem = null;
        if (previous != null) previous.close();
        int token = ++generation;
        work.post(() -> {
            link = "connecting"; busy = ""; message = "Uydu modemi başlatılıyor…"; emit();
            IridiumModem.Port port = null;
            try {
                port = factory.open();
                IridiumModem next = new IridiumModem(port);
                next.init();
                if (generation != token) { next.close(); return; }
                modem = next;
                transport = kind;
                prefs.edit().putString("transport", kind).apply();
                link = "ready"; message = ""; failures = 0; retryAt = 0;
                try { signal = next.signal(); signalAt = now(); } catch (IridiumModem.ModemError ignored) {}
            } catch (IOException | RuntimeException ex) {
                if (port != null) port.close();
                if (generation != token) return;
                link = "error";
                message = ex.getMessage() == null ? "Uydu modemine bağlanılamadı." : ex.getMessage();
                reconnectAt = now() + 20_000;
            }
            refresh();
        });
    }

    private void fail(String text) {
        link = modem != null ? "ready" : "idle";
        message = text;
        emit();
    }

    /** Timers, retries and the outbox. Re-arms itself while there is anything to do. */
    private void tick() {
        ticking = false;
        long t = now();
        if (sos && t >= nextSos) { nextSos = t + SOS_REPEAT; if (!queued("sos")) enqueue("sos", ""); }
        if (trackMinutes > 0 && t >= nextTrack) { nextTrack = t + trackMinutes * 60_000L; if (!queued("track")) enqueue("track", ""); }
        IridiumModem m = modem;
        if (m == null) {
            if (active() && !transport.isEmpty() && t >= reconnectAt && !"connecting".equals(link)) reconnect();
        } else {
            try {
                JSONObject next = next();
                if (next != null && t >= retryAt) deliver(m, next);
                else if (mailbox) { mailbox = false; mailbox(m); }
                else if (t - signalAt > 45_000) { signal = m.signal(); signalAt = now(); }
            } catch (IridiumModem.ModemError ex) {
                message = ex.getMessage();
            } catch (IOException ex) {
                lost(m, ex);
            }
            busy = "";
        }
        refresh();
    }

    private void deliver(IridiumModem m, JSONObject item) throws IOException {
        busy = "Uydu sinyali ölçülüyor…"; emit();
        signal = m.signal(); signalAt = now();
        if (signal == 0) { retry(item, "Uydu sinyali yok (gökyüzünü gören yere geç)", 20_000); return; }
        String kind = item.optString("kind");
        String body = SatMessage.build(kind, rider(), currentFix(), System.currentTimeMillis(), TimeZone.getDefault(), item.optString("text"));
        byte[] data = SatMessage.encode(body);
        put(item, "state", "sending");
        busy = "Uyduya gönderiliyor… (en fazla 1 dk)"; emit();
        m.write(data);
        IridiumModem.Session session = m.session();
        if (session.sent()) {
            put(item, "state", "sent"); put(item, "sentAt", System.currentTimeMillis());
            put(item, "body", body); put(item, "bytes", data.length); put(item, "credits", SatMessage.credits(data.length));
            put(item, "error", ""); put(item, "momsn", session.momsn);
            failures = 0; retryAt = 0;
            message = SatMessage.title(kind) + " uyduya iletildi.";
            try { m.clearOutgoing(); } catch (IridiumModem.ModemError ignored) {}
        } else {
            put(item, "state", "queued");
            long wait = session.mo == 36 ? 180_000 : Math.min(20_000L << Math.min(failures, 3), 120_000);
            retry(item, IridiumModem.moStatusText(session.mo), wait);
        }
        incoming(m, session);
        save();
    }

    private void retry(JSONObject item, String error, long wait) {
        failures++;
        int attempts = item.optInt("attempts") + 1;
        put(item, "attempts", attempts);
        put(item, "error", error);
        boolean urgent = "sos".equals(item.optString("kind")) || "cancel".equals(item.optString("kind"));
        if (!urgent && attempts >= 30) put(item, "state", "failed");
        retryAt = now() + wait;
        message = error + " · tekrar denenecek";
        save();
    }

    private void mailbox(IridiumModem m) throws IOException {
        busy = "Gelen mesajlar kontrol ediliyor… (en fazla 1 dk)"; emit();
        m.clearOutgoing();
        IridiumModem.Session session = m.session();
        if (!session.sent() && session.mt == 0) message = "Kontrol edilemedi: " + IridiumModem.moStatusText(session.mo);
        else if (session.mt == 0) message = "Yeni mesaj yok.";
        incoming(m, session);
        save();
    }

    private void incoming(IridiumModem m, IridiumModem.Session session) throws IOException {
        if (session.received()) {
            String text = SatMessage.decode(m.readIncoming());
            JSONObject entry = new JSONObject();
            put(entry, "text", text); put(entry, "at", System.currentTimeMillis()); put(entry, "mtmsn", session.mtmsn);
            inbox = prepend(inbox, entry);
            message = "Uydudan yeni mesaj geldi.";
        }
        if (session.queued > 0) mailbox = true;
    }

    private void lost(IridiumModem m, IOException ex) {
        if (modem == m) modem = null;
        m.close();
        link = "error";
        message = "Bağlantı koptu: " + (ex.getMessage() == null ? "modem yanıt vermiyor" : ex.getMessage());
        signal = -1;
        reconnectAt = now() + 15_000;
        for (int i = 0; i < outbox.length(); i++) {
            JSONObject item = outbox.optJSONObject(i);
            if (item != null && "sending".equals(item.optString("state"))) put(item, "state", "queued");
        }
        save();
    }

    private void reconnect() {
        reconnectAt = now() + 30_000;
        if ("usb".equals(transport)) {
            UsbManager usb = (UsbManager) context.getSystemService(Context.USB_SERVICE);
            if (usb == null) return;
            for (UsbDevice d : usb.getDeviceList().values()) {
                if (UsbSerialPort.supported(d) && usb.hasPermission(d)) { open("usb", () -> new UsbSerialPort(usb, d)); return; }
            }
        } else if ("ble".equals(transport)) {
            String address = prefs.getString("bleAddress", "");
            BluetoothManager manager = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            if (address.isEmpty() || adapter == null || !adapter.isEnabled()) return;
            if (Build.VERSION.SDK_INT >= 31 && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    != PackageManager.PERMISSION_GRANTED) return;
            try {
                BluetoothDevice device = adapter.getRemoteDevice(address);
                open("ble", () -> new BleSerialPort(context, device));
            } catch (IllegalArgumentException ignored) {}
        }
    }

    /** Anything that should keep the worker ticking (and the modem reconnecting). */
    private boolean active() { return sos || trackMinutes > 0 || next() != null; }

    private void refresh() {
        boolean want = modem != null || active() || mailbox;
        if (want && !ticking) { ticking = true; work.postDelayed(this::tick, 1500); }
        main.post(this::updateLocating);
        main.post(this::updateService);
        emit();
    }

    private void updateService() {
        Intent service = new Intent(context, SatelliteService.class);
        String text = needsService() ? serviceText() : null;
        if (java.util.Objects.equals(text, serviceShown)) return;
        serviceShown = text;
        if (text != null) {
            try {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(service);
                else context.startService(service);
            } catch (RuntimeException ex) { serviceShown = null; }   // not allowed from the background: retried on the next change
        } else context.stopService(service);
    }

    // ------------------------------------------------------------------ outbox ---

    private void enqueue(String kind, String text) {
        JSONObject item = new JSONObject();
        put(item, "id", System.currentTimeMillis() * 10 + (long) (Math.random() * 10));
        put(item, "kind", kind); put(item, "text", text == null ? "" : text.trim());
        put(item, "created", System.currentTimeMillis()); put(item, "state", "queued"); put(item, "attempts", 0);
        outbox = prepend(outbox, item);
        if ("sos".equals(kind) || "cancel".equals(kind)) retryAt = 0;
        save();
    }

    private boolean queued(String kind) {
        for (int i = 0; i < outbox.length(); i++) {
            JSONObject item = outbox.optJSONObject(i);
            if (item != null && kind.equals(item.optString("kind")) && "queued".equals(item.optString("state"))) return true;
        }
        return false;
    }

    /** SOS and its cancellation first, then the oldest queued message. */
    private JSONObject next() {
        JSONObject oldest = null;
        for (int i = outbox.length() - 1; i >= 0; i--) {
            JSONObject item = outbox.optJSONObject(i);
            if (item == null || !"queued".equals(item.optString("state"))) continue;
            String kind = item.optString("kind");
            if ("sos".equals(kind) || "cancel".equals(kind)) return item;
            if (oldest == null) oldest = item;
        }
        return oldest;
    }

    private static JSONArray prepend(JSONArray list, JSONObject item) {
        JSONArray out = new JSONArray().put(item);
        for (int i = 0; i < list.length() && out.length() < HISTORY; i++) {
            JSONObject old = list.optJSONObject(i);
            if (old == null) continue;
            String state = old.optString("state");
            // never drop a message that still has to go out
            if (out.length() >= HISTORY - 1 && !"queued".equals(state) && !"sending".equals(state)) continue;
            out.put(old);
        }
        return out;
    }

    private void save() {
        prefs.edit().putString("outbox", outbox.toString()).putString("inbox", inbox.toString()).apply();
    }

    private SatMessage.Rider rider() {
        return new SatMessage.Rider(settings.optString("name"), settings.optString("plate"), settings.optString("note"),
                settings.optBoolean("link", true));
    }

    // ------------------------------------------------------------------ location ---

    private void updateLocating() {
        LocationManager locations = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        boolean want = locations != null && (modem != null || needsService())
                && context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (want && !locating) {
            try {
                List<String> providers = locations.getAllProviders();
                if (providers.contains(LocationManager.GPS_PROVIDER))
                    locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 5000L, 0f, this, Looper.getMainLooper());
                if (providers.contains(LocationManager.NETWORK_PROVIDER) && locations.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
                    locations.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 30000L, 0f, this, Looper.getMainLooper());
                locating = true;
                for (String provider : providers) {
                    Location last = locations.getLastKnownLocation(provider);
                    if (last != null) onLocationChanged(last);
                }
            } catch (SecurityException | IllegalArgumentException ignored) {}
        } else if (!want && locating) {
            locations.removeUpdates(this);
            locating = false;
        }
    }

    @Override public void onLocationChanged(Location location) {
        Location current = fix;
        // keep a fresh GPS fix over a coarser network one
        if (current != null && location.getElapsedRealtimeNanos() - current.getElapsedRealtimeNanos() < 20_000_000_000L
                && location.hasAccuracy() && current.hasAccuracy() && location.getAccuracy() > current.getAccuracy() * 2) return;
        if (current != null && location.getElapsedRealtimeNanos() < current.getElapsedRealtimeNanos()) return;
        fix = location;
    }
    @Override public void onProviderEnabled(String provider) {}
    @Override public void onProviderDisabled(String provider) {}
    @Override public void onStatusChanged(String provider, int status, Bundle extras) {}

    private SatMessage.Fix currentFix() {
        Location l = fix;
        if (l == null) return null;
        long age = (SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos()) / 1_000_000L;
        return new SatMessage.Fix(l.getLatitude(), l.getLongitude(), l.hasAccuracy() ? l.getAccuracy() : Float.NaN,
                l.hasSpeed() ? l.getSpeed() : Float.NaN, l.hasBearing() ? l.getBearing() : Float.NaN, age);
    }

    private void watchNetwork() {
        ConnectivityManager connectivity = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (connectivity == null) return;
        try {
            connectivity.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    boolean online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                    if (online != internet) { internet = online; work.post(SatelliteLink.this::emit); }
                }
                @Override public void onLost(Network network) { internet = false; work.post(SatelliteLink.this::emit); }
            });
        } catch (RuntimeException ignored) {}
    }

    // ------------------------------------------------------------------ state ---

    private void emit() {
        JSONObject s = new JSONObject();
        try {
            s.put("link", link).put("transport", transport).put("message", message).put("busy", busy)
                    .put("model", modem != null ? modem.model : "").put("imei", modem != null ? modem.imei : "")
                    .put("signal", signal).put("signalAge", signalAt == 0 ? -1 : now() - signalAt)
                    .put("sos", sos).put("sosSince", sosSince).put("track", trackMinutes)
                    .put("internet", internet).put("outbox", outbox).put("inbox", inbox).put("settings", settings)
                    .put("retryIn", retryAt > now() ? retryAt - now() : 0);
            SatMessage.Fix f = currentFix();
            if (f != null) s.put("fix", new JSONObject().put("lat", f.lat).put("lng", f.lng)
                    .put("accuracy", Float.isFinite(f.accuracy) ? f.accuracy : JSONObject.NULL).put("age", f.ageMs));
            String preview = SatMessage.build("sos", rider(), f, System.currentTimeMillis(), TimeZone.getDefault(), "");
            s.put("sosPreview", preview).put("sosBytes", SatMessage.encode(preview).length);
        } catch (JSONException ex) { return; }
        snapshot = s.toString();
        Consumer<JSONObject> target = listener;
        if (target != null) target.accept(s);
    }

    private static long now() { return SystemClock.elapsedRealtime(); }

    private static JSONArray array(String json) {
        try { return new JSONArray(json); } catch (JSONException ex) { return new JSONArray(); }
    }

    private static void put(JSONObject o, String key, Object value) {
        try { o.put(key, value); } catch (JSONException ignored) {}
    }
}
