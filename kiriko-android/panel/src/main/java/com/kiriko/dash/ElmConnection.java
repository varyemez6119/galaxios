package com.kiriko.dash;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.json.JSONObject;

@SuppressLint("MissingPermission")
final class ElmConnection {
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");
    private static final UUID CCCD = uuid(0x2902);
    private final Activity activity;
    private final Consumer<JSONObject> emit;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Channel current;
    private volatile int generation;
    private ScanCallback scan;
    private BluetoothLeScanner scanner;

    ElmConnection(Activity activity, Consumer<JSONObject> emit) {
        this.activity = activity;
        this.emit = emit;
    }

    void status(String state, String message) {
        JSONObject event = new JSONObject();
        try { event.put("state", state).put("message", message); }
        catch (org.json.JSONException ex) { throw new AssertionError(ex); }
        emit.accept(event);
    }

    void choose(boolean ble) {
        try {
            BluetoothManager manager = (BluetoothManager) activity.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            if (adapter == null || !adapter.isEnabled()) {
                status("idle", "Telefonun Bluetooth ayarını aç.");
                return;
            }
            stopScan();
            if (!ble) {
                showDevices(new ArrayList<>(adapter.getBondedDevices()), false);
                return;
            }
            scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) { status("idle", "BLE taraması başlatılamadı."); return; }
            LinkedHashMap<String, BluetoothDevice> found = new LinkedHashMap<>();
            ScanCallback callback = new ScanCallback() {
                @Override public void onScanResult(int type, ScanResult result) {
                    if (scan == this) found.put(result.getDevice().getAddress(), result.getDevice());
                }
                @Override public void onScanFailed(int error) {
                    if (scan != this) return;
                    stopScan();
                    status("idle", "BLE taraması başarısız (" + error + ").");
                }
            };
            scan = callback;
            status("connecting", "Yakındaki BLE cihazları aranıyor…");
            scanner.startScan(callback);
            main.postDelayed(() -> {
                if (scan != callback) return;
                stopScan();
                showDevices(new ArrayList<>(found.values()), true);
            }, 5500);
        } catch (RuntimeException ex) {
            stopScan();
            status("idle", "Bluetooth erişimi yok. İzinleri ve Bluetooth ayarını kontrol et.");
        }
    }

    private void showDevices(List<BluetoothDevice> devices, boolean ble) {
        if (devices.isEmpty()) {
            status("idle", ble ? "Yakında BLE adaptörü bulunamadı." :
                    "Telefonun Bluetooth ayarlarında klasik ELM327 adaptörünü eşleştir.");
            return;
        }
        String[] names = new String[devices.size()];
        for (int i = 0; i < devices.size(); i++) {
            BluetoothDevice device = devices.get(i);
            String name = device.getName();
            names[i] = (name == null ? "İsimsiz cihaz" : name) + " · " + device.getAddress();
        }
        new AlertDialog.Builder(activity).setTitle(ble ? "BLE adaptörünü seç" : "Eşleştirilmiş ELM327")
                .setItems(names, (dialog, item) -> connect(devices.get(item), ble))
                .setOnCancelListener(dialog -> status("idle", "")).show();
    }

    private void stopScan() {
        ScanCallback previous = scan;
        scan = null;
        if (scanner != null && previous != null) {
            try { scanner.stopScan(previous); } catch (RuntimeException ignored) {}
        }
    }

    void disconnect() {
        generation++;
        stopScan();
        Channel active = current;
        current = null;
        if (active != null) active.close();
        status("idle", "");
    }

    private void connect(BluetoothDevice device, boolean ble) {
        connect(() -> ble ? new Ble(device) : new Classic(device));
    }

    /** Wi-Fi ELM327: the phone joins the adapter's own network (often 192.168.0.10:35000). */
    void connectWifi(String host, int port) {
        connect(() -> new Wifi(activity, host, port));
    }

    private interface ChannelFactory { Channel create() throws IOException; }

    private void connect(ChannelFactory factory) {
        disconnect();
        final int token = generation;
        status("connecting", "ELM327 bağlantısı kuruluyor…");
        new Thread(() -> {
            Channel channel = null;
            try {
                channel = factory.create();
                if (generation != token) return;
                current = channel;
                Channel active = channel;
                Runnable timeout = active::close;
                main.postDelayed(timeout, 22000);
                String supported;
                try {
                    active.open();
                    if (!active.command("ATI").toUpperCase(Locale.ROOT).contains("ELM")
                            && !active.command("AT").contains("OK")) {
                        throw new IOException("Cihaz ELM327 komutlarına yanıt vermiyor.");
                    }
                    for (String setup : new String[]{"ATE0","ATL0","ATS0","ATH0","ATSP0"}) active.command(setup);
                    supported = active.command("0100");
                    if (ElmProtocol.modeOne(supported, 0x00, 4) == null) {
                        throw new IOException("Motor kontrol ünitesinden yanıt gelmedi. Kontağı açıp tekrar dene.");
                    }
                } finally { main.removeCallbacks(timeout); }
                if (generation != token) return;
                // Adaptive timing: the ELM stops waiting for more ECUs as soon as it has learnt
                // how fast this one answers (clones that do not know it just reply "?").
                active.command("ATAT2");
                boolean can = ElmProtocol.isCan(active.command("ATDPN"));
                Poller poll = new Poller(active, can, ElmProtocol.modeOne(supported, 0x00, 4));
                poll.discover();
                long statusAt = 0, codesAt = 0;
                dtcScan = true;                                   // first scan right after connecting
                for (int cycle = 0; generation == token; cycle++) {
                    if (dtcClear) {
                        dtcClear = false;
                        poll.clearCodes();
                        dtcScan = true;
                    }
                    long now = System.currentTimeMillis();
                    if (dtcScan || now - codesAt > 60_000) {
                        boolean asked = dtcScan;
                        dtcScan = false;
                        if (asked) emit.accept(poll.snapshot().put("scanState", "scanning"));
                        poll.scanCodes(asked);
                        codesAt = statusAt = System.currentTimeMillis();
                    } else if (now - statusAt > 10_000) {
                        poll.readStatus();
                        statusAt = now;
                    }
                    // Fast values every cycle; slowly changing ones one at a time in turn.
                    poll.read(0x0C);
                    poll.read(0x0D);
                    poll.readThrottle();
                    poll.read(SLOW[cycle % SLOW.length]);
                    if (generation == token) emit.accept(poll.snapshot());
                    Thread.sleep(15);
                }
            } catch (Exception ex) {
                if (generation == token) status("idle", ex.getMessage() == null
                        ? "OBD bağlantısı kesildi." : ex.getMessage());
            } finally {
                if (channel != null) channel.close();
                if (current == channel) current = null;
            }
        }, "kiriko-elm327").start();
    }

    private volatile boolean dtcScan, dtcClear;

    /** Arıza sayfası "Arıza tara": read stored + pending codes on the next cycle. */
    boolean requestScan() { if (current == null) return false; dtcScan = true; return true; }
    /** "Arızaları sil" (mode 04), followed by a fresh scan. */
    boolean requestClear() { if (current == null) return false; dtcClear = true; return true; }

    /** Talks to the ECU: which PIDs it has, latest values, trouble codes. Runs on the ELM thread. */
    private static final int[] SLOW = {0x05, 0x04, 0x10, 0x2F, 0x5E};
    private static final int[] THROTTLES = {0x11, 0x45, 0x47, 0x49, 0x4C};

    private final class Poller {
        private final Channel channel;
        private final boolean can;
        private final int[][] masks = new int[3][];
        private final Map<Integer, int[]> values = new HashMap<>();
        private final Map<Integer, Integer> misses = new HashMap<>();
        private boolean countSuffix;                       // CAN: "010C1" = stop after one reply
        private int throttlePid = -1;
        private Object mil = JSONObject.NULL, dtcCount = JSONObject.NULL, readiness = JSONObject.NULL;
        private Object dtcs = JSONObject.NULL, pending = JSONObject.NULL, scanAt = JSONObject.NULL;
        private String scanState = "idle", clearState = "";

        Poller(Channel channel, boolean can, int[] first) { this.channel = channel; this.can = can; masks[0] = first; }

        void discover() throws IOException {
            masks[1] = supports(0x20) ? query(0x20, 4) : null;
            masks[2] = supports(0x40) ? query(0x40, 4) : null;
            if (can && supports(0x0C)) {
                String reply = command("010C1");
                countSuffix = ElmProtocol.modeOne(reply, 0x0C, 2) != null;
            }
            for (int pid : THROTTLES) if (supports(pid)) { throttlePid = pid; break; }
        }

        boolean supports(int pid) {
            if (pid == 0) return true;
            int page = (pid - 1) / 32;
            return page < 3 && ElmProtocol.supports(masks[page], pid - page * 32);
        }

        /** Reads a PID unless the ECU lacks it or keeps not answering it. */
        void read(int pid) throws IOException {
            if (!supports(pid) || misses.getOrDefault(pid, 0) >= 4) return;
            int width = pid == 0x0C || pid == 0x10 || pid == 0x5E ? 2 : 1;
            int[] value = query(pid, width);
            if (value == null) {
                misses.merge(pid, 1, Integer::sum);
                if (misses.get(pid) >= 4) values.remove(pid);
            } else { misses.put(pid, 0); values.put(pid, value); }
        }

        /** Standard throttle (11) first; bikes without it often have 45/47/49/4C. */
        void readThrottle() throws IOException {
            if (throttlePid < 0) return;
            read(throttlePid);
            if (misses.getOrDefault(throttlePid, 0) >= 4) {
                int next = -1;
                for (int pid : THROTTLES)
                    if (supports(pid) && misses.getOrDefault(pid, 0) < 4 && pid != throttlePid) { next = pid; break; }
                throttlePid = next;
            }
        }

        void readStatus() throws IOException {
            int[] status = supports(0x01) ? query(0x01, 4) : null;
            if (status == null) return;
            mil = (status[0] & 0x80) != 0;
            dtcCount = status[0] & 0x7F;
            boolean diesel = (status[1] & 0x08) != 0;
            try {
                readiness = new JSONObject()
                        .put("catalyst", ElmProtocol.monitor((status[2] & 0x01) != 0, (status[3] & 0x01) != 0))
                        .put("evap", diesel ? "N/A" : ElmProtocol.monitor((status[2] & 0x04) != 0, (status[3] & 0x04) != 0))
                        .put("fuel", ElmProtocol.monitor((status[1] & 0x02) != 0, (status[1] & 0x20) != 0));
            } catch (org.json.JSONException ex) { throw new AssertionError(ex); }
        }

        void scanCodes(boolean asked) throws IOException {
            readStatus();
            List<String> stored = ElmProtocol.troubleCodes(command("03"), can, 3);
            List<String> waiting = ElmProtocol.troubleCodes(command("07"), can, 7);
            if (stored != null) dtcs = new org.json.JSONArray(stored);
            if (waiting != null) pending = new org.json.JSONArray(waiting);
            if (stored != null || !asked) scanAt = System.currentTimeMillis();
            if (asked) scanState = stored == null ? "error" : "done";
        }

        void clearCodes() throws IOException {
            String reply = command("04").toUpperCase(Locale.ROOT).replaceAll("\\s", "");
            clearState = reply.contains("44") ? "ok" : "error";
        }

        JSONObject snapshot() throws org.json.JSONException {
            JSONObject data = new JSONObject().put("state", "connected");
            int[] rpm = values.get(0x0C), temp = values.get(0x05), load = values.get(0x04), speed = values.get(0x0D);
            int[] maf = values.get(0x10), fuel = values.get(0x2F), rate = values.get(0x5E);
            int[] throttle = throttlePid < 0 ? null : values.get(throttlePid);
            data.put("rpm", rpm == null ? JSONObject.NULL : (rpm[0] * 256 + rpm[1]) / 4);
            data.put("engineTemp", temp == null ? JSONObject.NULL : temp[0] - 40);
            data.put("load", load == null ? JSONObject.NULL : Math.round(load[0] * 100.0 / 255));
            data.put("throttle", throttle == null ? JSONObject.NULL : Math.round(throttle[0] * 100.0 / 255));
            data.put("throttleSource", throttlePid < 0 ? JSONObject.NULL : String.format(Locale.ROOT, "%02X", throttlePid));
            data.put("fuelLevel", fuel == null ? JSONObject.NULL : Math.round(fuel[0] * 100.0 / 255));
            data.put("vehicleSpeed", speed == null ? JSONObject.NULL : speed[0]);
            data.put("maf", maf == null ? JSONObject.NULL : (maf[0] * 256 + maf[1]) / 100.0);
            data.put("fuelRate", rate == null ? JSONObject.NULL : (rate[0] * 256 + rate[1]) / 20.0);
            data.put("mil", mil).put("dtcCount", dtcCount).put("readiness", readiness).put("dtcs", dtcs)
                    .put("pendingDtcs", pending).put("scanAt", scanAt).put("scanState", scanState).put("clearState", clearState);
            org.json.JSONArray list = new org.json.JSONArray();
            for (int pid = 1; pid <= 0x60; pid++)
                if (pid % 0x20 != 0 && supports(pid)) list.put(String.format(Locale.ROOT, "%02X", pid));
            data.put("supportedPids", list);
            org.json.JSONArray silent = new org.json.JSONArray();
            for (Map.Entry<Integer, Integer> miss : misses.entrySet())
                if (miss.getValue() >= 4) silent.put(String.format(Locale.ROOT, "%02X", miss.getKey()));
            data.put("silentPids", silent);
            return data;
        }

        private int[] query(int pid, int width) throws IOException {
            String cmd = String.format(Locale.ROOT, countSuffix ? "01%02X1" : "01%02X", pid);
            return ElmProtocol.modeOne(command(cmd), pid, width);
        }

        private String command(String value) throws IOException {
            Runnable stop = channel::close;
            main.postDelayed(stop, 8000);
            try { return channel.command(value); }
            finally { main.removeCallbacks(stop); }
        }
    }

    private interface Channel {
        void open() throws IOException;
        void close();
        String command(String value) throws IOException;
    }

    /**
     * TCP to a Wi-Fi ELM327. Its network has no internet, so Android would happily send the
     * socket over mobile data instead; the socket is therefore bound to the Wi-Fi network.
     */
    private static final class Wifi implements Channel {
        private final Context context;
        private final String host;
        private final int port;
        private java.net.Socket socket;

        Wifi(Context context, String host, int port) { this.context = context; this.host = host; this.port = port; }

        public void open() throws IOException {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.Network wifi = null;
            if (cm != null) {
                for (android.net.Network network : cm.getAllNetworks()) {
                    android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                    if (caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) { wifi = network; break; }
                }
            }
            if (wifi == null) throw new IOException("Telefon bir Wi-Fi ağına bağlı değil. Önce adaptörün Wi-Fi ağına (ör. WiFi_OBDII) bağlan.");
            socket = wifi.getSocketFactory().createSocket();
            try {
                socket.connect(new java.net.InetSocketAddress(host, port), 6000);
            } catch (IOException ex) {
                throw new IOException("Adaptöre ulaşılamadı (" + host + ":" + port + "). Wi-Fi ağını ve adresi kontrol et.");
            }
            socket.setSoTimeout(8000);
            socket.setTcpNoDelay(true);
        }

        public void close() { try { if (socket != null) socket.close(); } catch (IOException ignored) {} }

        public String command(String value) throws IOException {
            if (socket == null) throw new IOException("Bağlantı yok.");
            OutputStream output = socket.getOutputStream();
            output.write((value + "\r").getBytes(StandardCharsets.US_ASCII));
            output.flush();
            InputStream input = socket.getInputStream();
            StringBuilder result = new StringBuilder();
            int next;
            try {
                while ((next = input.read()) != -1) {
                    if (next == '>') return result.toString();
                    result.append((char) next);
                    if (result.length() > 16384) break;
                }
            } catch (java.net.SocketTimeoutException ex) {
                throw new IOException("ELM327 Wi-Fi yanıt vermedi.");
            }
            throw new IOException("ELM327 yanıtı tamamlanmadı.");
        }
    }

    private static final class Classic implements Channel {
        private final BluetoothSocket socket;
        Classic(BluetoothDevice device) throws IOException { socket = device.createRfcommSocketToServiceRecord(SPP); }
        public void open() throws IOException { socket.connect(); }
        public void close() { try { socket.close(); } catch (IOException ignored) {} }
        public String command(String value) throws IOException {
            OutputStream output = socket.getOutputStream();
            output.write((value + "\r").getBytes(StandardCharsets.US_ASCII));
            output.flush();
            InputStream input = socket.getInputStream();
            StringBuilder result = new StringBuilder();
            int next;
            while ((next = input.read()) != -1) {
                if (next == '>') return result.toString();
                result.append((char) next);
                if (result.length() > 16384) break;
            }
            throw new IOException("ELM327 yanıtı tamamlanmadı.");
        }
    }

    private final class Ble extends BluetoothGattCallback implements Channel {
        private final BluetoothDevice device;
        private final BlockingQueue<String> responses = new LinkedBlockingQueue<>(256);
        private final CountDownLatch ready = new CountDownLatch(1);
        private volatile BluetoothGatt gatt;
        private BluetoothGattCharacteristic tx;
        private BluetoothGattCharacteristic rx;
        private volatile String failure;
        private volatile boolean closed;

        Ble(BluetoothDevice device) { this.device = device; }
        public void open() throws IOException {
            if (closed) throw new IOException("Bağlantı iptal edildi.");
            gatt = device.connectGatt(activity, false, this, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) throw new IOException("BLE bağlantısı başlatılamadı.");
            if (closed) { gatt.close(); throw new IOException("Bağlantı iptal edildi."); }
            try {
                if (!ready.await(12, TimeUnit.SECONDS)) throw new IOException("BLE cihazı yanıt vermedi.");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException(ex);
            }
            if (failure != null) throw new IOException(failure);
        }

        @Override public void onConnectionStateChange(BluetoothGatt link, int status, int state) {
            if (closed) return;
            if (status == BluetoothGatt.GATT_SUCCESS && state == BluetoothProfile.STATE_CONNECTED) {
                if (!link.discoverServices()) fail("BLE servisleri bulunamadı.");
            } else fail("BLE bağlantısı kesildi (" + status + ").");
        }

        @Override public void onServicesDiscovered(BluetoothGatt link, int status) {
            if (closed) return;
            if (status != BluetoothGatt.GATT_SUCCESS) { fail("BLE servisleri okunamadı."); return; }
            service(link, uuid(0xffe0), uuid(0xffe1), uuid(0xffe1));
            if (tx == null) service(link, uuid(0xfff0), uuid(0xfff2), uuid(0xfff1));
            if (tx == null) service(link,
                    UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e"),
                    UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e"),
                    UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e"));
            if (tx == null || rx == null || !link.setCharacteristicNotification(rx, true)) {
                fail("Bu BLE adaptöründe desteklenen ELM327 UART servisi bulunamadı.");
                return;
            }
            BluetoothGattDescriptor desc = rx.getDescriptor(CCCD);
            if (desc == null) { fail("BLE bildirim ayarı bulunamadı."); return; }
            byte[] enable = (rx.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                    ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE : BluetoothGattDescriptor.ENABLE_INDICATION_VALUE;
            desc.setValue(enable);
            if (!link.writeDescriptor(desc)) fail("BLE bildirimleri etkinleştirilemedi.");
        }

        private void service(BluetoothGatt link, UUID service, UUID write, UUID notify) {
            BluetoothGattService entry = link.getService(service);
            if (entry == null) return;
            BluetoothGattCharacteristic writer = entry.getCharacteristic(write);
            BluetoothGattCharacteristic notifier = entry.getCharacteristic(notify);
            if (writer != null && notifier != null) { tx = writer; rx = notifier; }
        }

        @Override public void onDescriptorWrite(BluetoothGatt link, BluetoothGattDescriptor desc, int status) {
            if (status == BluetoothGatt.GATT_SUCCESS) ready.countDown();
            else fail("BLE bildirimleri reddedildi.");
        }

        @Override public void onCharacteristicChanged(BluetoothGatt link, BluetoothGattCharacteristic characteristic) {
            // Android 13+ delivers the value through the overload below; handling both would
            // duplicate every notification and corrupt the ELM327 reply.
            if (android.os.Build.VERSION.SDK_INT < 33) received(characteristic.getValue());
        }
        @Override public void onCharacteristicChanged(BluetoothGatt link, BluetoothGattCharacteristic characteristic, byte[] value) {
            received(value);
        }
        @Override public void onCharacteristicWrite(BluetoothGatt link, BluetoothGattCharacteristic characteristic, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) fail("BLE adaptörüne komut yazılamadı.");
        }
        private void received(byte[] data) {
            if (!closed && data != null && data.length > 0) responses.offer(new String(data, StandardCharsets.US_ASCII));
        }

        private void fail(String message) {
            failure = message;
            ready.countDown();
            responses.offer("");
        }

        public String command(String value) throws IOException {
            BluetoothGatt link = gatt;
            if (closed || link == null || failure != null) throw new IOException(failure);
            responses.clear();
            int mode = (tx.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                    ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
            tx.setWriteType(mode);
            tx.setValue((value + "\r").getBytes(StandardCharsets.US_ASCII));
            if (!link.writeCharacteristic(tx)) throw new IOException("BLE komutu gönderilemedi.");
            try {
                StringBuilder result = new StringBuilder();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(7);
                while (result.length() < 16384) {
                    String block = responses.poll(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                    if (failure != null || closed) throw new IOException(failure);
                    if (block == null) break;
                    int prompt = block.indexOf('>');
                    if (prompt >= 0) return result.append(block, 0, prompt).toString();
                    result.append(block);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException(ex);
            }
            throw new IOException("BLE ELM327 yanıt vermedi.");
        }

        public void close() {
            closed = true;
            fail("BLE bağlantısı kapatıldı.");
            BluetoothGatt link = gatt;
            gatt = null;
            if (link != null) {
                try { link.disconnect(); link.close(); } catch (RuntimeException ignored) {}
            }
        }
    }

    private static UUID uuid(int value) {
        return UUID.fromString(String.format(Locale.ROOT, "%08x-0000-1000-8000-00805f9b34fb", value));
    }
}
