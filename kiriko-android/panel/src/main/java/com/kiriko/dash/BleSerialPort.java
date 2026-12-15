package com.kiriko.dash;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Serial line over Bluetooth LE using the Nordic UART service: the Kiriko ESP32 bridge
 * (firmware/kiriko-uydu-kopru) forwards it 1:1 to the RockBLOCK's serial pins.
 */
@SuppressWarnings({"MissingPermission", "deprecation"})
final class BleSerialPort extends BluetoothGattCallback implements IridiumModem.Port {
    static final UUID SERVICE = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e");
    private static final UUID RX_WRITE = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e");
    private static final UUID TX_NOTIFY = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private final BlockingQueue<byte[]> incoming = new LinkedBlockingQueue<>(1024);
    private final CountDownLatch ready = new CountDownLatch(1);
    private final Semaphore writing = new Semaphore(1);
    private volatile BluetoothGatt gatt;
    private BluetoothGattCharacteristic tx;
    private volatile String failure;
    private volatile boolean closed;
    private volatile int payload = 20;
    private byte[] pending;
    private int pendingAt;

    BleSerialPort(Context context, BluetoothDevice device) throws IOException {
        gatt = device.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE);
        if (gatt == null) throw new IOException("Bluetooth bağlantısı başlatılamadı.");
        try {
            if (!ready.await(15, TimeUnit.SECONDS)) failure = "Uydu köprüsü yanıt vermedi.";
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            failure = "Bağlantı iptal edildi.";
        }
        if (failure != null) { close(); throw new IOException(failure); }
    }

    @Override public void onConnectionStateChange(BluetoothGatt link, int status, int state) {
        if (closed) return;
        if (status == BluetoothGatt.GATT_SUCCESS && state == BluetoothProfile.STATE_CONNECTED) {
            if (!link.requestMtu(185) && !link.discoverServices()) fail("Bluetooth servisleri bulunamadı.");
        } else fail("Uydu köprüsü bağlantısı kesildi (" + status + ").");
    }

    @Override public void onMtuChanged(BluetoothGatt link, int mtu, int status) {
        if (status == BluetoothGatt.GATT_SUCCESS && mtu > 23) payload = Math.min(mtu - 3, 180);
        if (!link.discoverServices()) fail("Bluetooth servisleri bulunamadı.");
    }

    @Override public void onServicesDiscovered(BluetoothGatt link, int status) {
        if (closed) return;
        BluetoothGattService service = status == BluetoothGatt.GATT_SUCCESS ? link.getService(SERVICE) : null;
        BluetoothGattCharacteristic rx = service == null ? null : service.getCharacteristic(TX_NOTIFY);
        tx = service == null ? null : service.getCharacteristic(RX_WRITE);
        if (tx == null || rx == null) { fail("Bu cihaz Kiriko uydu köprüsü değil (UART servisi yok)."); return; }
        if (!link.setCharacteristicNotification(rx, true)) { fail("Bluetooth bildirimleri açılamadı."); return; }
        BluetoothGattDescriptor desc = rx.getDescriptor(CCCD);
        if (desc == null) { fail("Bluetooth bildirim ayarı bulunamadı."); return; }
        desc.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
        if (!link.writeDescriptor(desc)) fail("Bluetooth bildirimleri açılamadı.");
    }

    @Override public void onDescriptorWrite(BluetoothGatt link, BluetoothGattDescriptor desc, int status) {
        if (status == BluetoothGatt.GATT_SUCCESS) ready.countDown();
        else fail("Bluetooth bildirimleri reddedildi.");
    }

    @Override public void onCharacteristicChanged(BluetoothGatt link, BluetoothGattCharacteristic characteristic) {
        if (android.os.Build.VERSION.SDK_INT < 33) received(characteristic.getValue());
    }

    @Override public void onCharacteristicChanged(BluetoothGatt link, BluetoothGattCharacteristic characteristic, byte[] value) {
        received(value);
    }

    @Override public void onCharacteristicWrite(BluetoothGatt link, BluetoothGattCharacteristic characteristic, int status) {
        if (status != BluetoothGatt.GATT_SUCCESS) failure = "Uydu köprüsüne yazılamadı.";
        writing.release();
    }

    private void received(byte[] data) {
        if (!closed && data != null && data.length > 0) incoming.offer(data.clone());
    }

    private void fail(String message) {
        failure = message;
        ready.countDown();
        writing.release();
        incoming.offer(new byte[0]);
    }

    @Override public void write(byte[] data) throws IOException {
        for (int offset = 0; offset < data.length; ) {
            BluetoothGatt link = gatt;
            if (closed || link == null || failure != null) throw new IOException(failure != null ? failure : "Bağlantı kapalı.");
            try {
                if (!writing.tryAcquire(5, TimeUnit.SECONDS)) throw new IOException("Uydu köprüsü yazmayı onaylamadı.");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException(ex);
            }
            if (failure != null) throw new IOException(failure);
            int size = Math.min(payload, data.length - offset);
            byte[] chunk = new byte[size];
            System.arraycopy(data, offset, chunk, 0, size);
            tx.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            tx.setValue(chunk);
            if (!link.writeCharacteristic(tx)) { writing.release(); throw new IOException("Uydu köprüsüne yazılamadı."); }
            offset += size;
        }
        // wait for the last chunk's acknowledgement so commands are not reordered
        try {
            if (writing.tryAcquire(5, TimeUnit.SECONDS)) writing.release();
        } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
        if (failure != null) throw new IOException(failure);
    }

    @Override public int read(byte[] buffer, int timeoutMs) throws IOException {
        if (pending == null) {
            byte[] next;
            try { next = incoming.poll(Math.max(timeoutMs, 1), TimeUnit.MILLISECONDS); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IOException(ex); }
            if (failure != null || closed) throw new IOException(failure != null ? failure : "Bağlantı kapalı.");
            if (next == null || next.length == 0) return 0;
            pending = next;
            pendingAt = 0;
        }
        int count = Math.min(buffer.length, pending.length - pendingAt);
        System.arraycopy(pending, pendingAt, buffer, 0, count);
        pendingAt += count;
        if (pendingAt >= pending.length) pending = null;
        return count;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (failure == null) failure = "Bağlantı kapatıldı.";
        fail(failure);
        BluetoothGatt link = gatt;
        gatt = null;
        if (link != null) {
            try { link.disconnect(); link.close(); } catch (RuntimeException ignored) {}
        }
    }
}
