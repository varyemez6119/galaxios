package com.kiriko.dash;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import java.io.IOException;

/**
 * Minimal USB-OTG serial driver for the adapters RockBLOCK cables use: FTDI (FT232R/FT-X),
 * Silicon Labs CP210x and standard CDC-ACM. Fixed at 19200 8N1, no flow control.
 */
final class UsbSerialPort implements IridiumModem.Port {
    static final int BAUD = 19200;
    private static final int FTDI = 0x0403, SILABS = 0x10C4, WCH = 0x1A86, PROLIFIC = 0x067B;

    private final UsbDeviceConnection connection;
    private final UsbInterface[] claimed;
    private final UsbEndpoint in, out;
    private final boolean ftdi;
    private final byte[] raw;
    private volatile boolean closed;

    /** Which chip, for the UI; null when the device is not a supported serial adapter. */
    static String kind(UsbDevice device) {
        switch (device.getVendorId()) {
            case FTDI: return "FTDI";
            case SILABS: return "CP210x";
            case WCH: return "CH340";
            case PROLIFIC: return "PL2303";
            default: return dataInterface(device) != null ? "CDC" : null;
        }
    }

    static boolean supported(UsbDevice device) {
        String kind = kind(device);
        return kind != null && !kind.equals("CH340") && !kind.equals("PL2303");
    }

    UsbSerialPort(UsbManager manager, UsbDevice device) throws IOException {
        if (!supported(device)) throw new IOException("Bu USB çevirici (" + kind(device) + ") desteklenmiyor. FTDI veya CP210x kablo kullan.");
        connection = manager.openDevice(device);
        if (connection == null) throw new IOException("USB cihazı açılamadı (izin verilmedi mi?).");
        ftdi = device.getVendorId() == FTDI;
        try {
            if (ftdi || device.getVendorId() == SILABS) {
                UsbInterface data = device.getInterface(0);
                claimed = new UsbInterface[] {data};
                claim(data);
                UsbEndpoint[] ends = bulk(data);
                in = ends[0]; out = ends[1];
                if (ftdi) setupFtdi(); else setupCp210x();
            } else {
                UsbInterface data = dataInterface(device), control = controlInterface(device);
                claimed = control == null ? new UsbInterface[] {data} : new UsbInterface[] {control, data};
                for (UsbInterface i : claimed) claim(i);
                UsbEndpoint[] ends = bulk(data);
                in = ends[0]; out = ends[1];
                setupCdc(control == null ? 0 : control.getId());
            }
        } catch (IOException | RuntimeException ex) {
            connection.close();
            throw ex instanceof IOException ? (IOException) ex : new IOException("USB seri port ayarlanamadı.", ex);
        }
        raw = new byte[Math.max(64, in.getMaxPacketSize()) * 4];
    }

    private void claim(UsbInterface i) throws IOException {
        if (!connection.claimInterface(i, true)) throw new IOException("USB arayüzü alınamadı.");
    }

    private static UsbEndpoint[] bulk(UsbInterface i) throws IOException {
        UsbEndpoint in = null, out = null;
        for (int e = 0; e < i.getEndpointCount(); e++) {
            UsbEndpoint end = i.getEndpoint(e);
            if (end.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            if (end.getDirection() == UsbConstants.USB_DIR_IN) in = end; else out = end;
        }
        if (in == null || out == null) throw new IOException("USB seri uç noktaları bulunamadı.");
        return new UsbEndpoint[] {in, out};
    }

    private static UsbInterface dataInterface(UsbDevice device) {
        for (int i = 0; i < device.getInterfaceCount(); i++)
            if (device.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_CDC_DATA) return device.getInterface(i);
        return null;
    }

    private static UsbInterface controlInterface(UsbDevice device) {
        for (int i = 0; i < device.getInterfaceCount(); i++)
            if (device.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_COMM) return device.getInterface(i);
        return null;
    }

    private void control(int type, int request, int value, int index, byte[] data) throws IOException {
        int n = connection.controlTransfer(type, request, value, index, data, data == null ? 0 : data.length, 2000);
        if (n < 0) throw new IOException("USB ayar komutu başarısız (" + request + ").");
    }

    private void setupFtdi() throws IOException {
        control(0x40, 0, 0, 0, null);                       // reset
        // 3 MHz / 19200 = 156.25 → 156 with fractional code 2 (0.25) in bits 14–15.
        control(0x40, 3, 156 | (2 << 14), 0, null);         // baud rate
        control(0x40, 4, 8, 0, null);                       // 8N1
        control(0x40, 2, 0, 0, null);                       // no flow control
        control(0x40, 1, 0x0303, 0, null);                  // DTR + RTS on
        control(0x40, 9, 16, 0, null);                      // 16 ms latency timer
    }

    private void setupCp210x() throws IOException {
        control(0x41, 0x00, 1, 0, null);                    // enable UART
        control(0x41, 0x1E, 0, 0, new byte[] {(byte) BAUD, (byte) (BAUD >> 8), (byte) (BAUD >> 16), 0});
        control(0x41, 0x03, 0x0800, 0, null);               // 8N1
        control(0x41, 0x07, 0x0303, 0, null);               // DTR + RTS on
    }

    private void setupCdc(int controlIndex) throws IOException {
        control(0x21, 0x20, 0, controlIndex, new byte[] {(byte) BAUD, (byte) (BAUD >> 8), (byte) (BAUD >> 16), 0, 0, 0, 8});
        try { control(0x21, 0x22, 0x03, controlIndex, null); } catch (IOException ignored) {}
    }

    @Override public void write(byte[] data) throws IOException {
        int offset = 0;
        while (offset < data.length) {
            if (closed) throw new IOException("USB bağlantısı kapalı.");
            int size = Math.min(data.length - offset, out.getMaxPacketSize() > 0 ? out.getMaxPacketSize() : 64);
            byte[] chunk = new byte[size];
            System.arraycopy(data, offset, chunk, 0, size);
            int n = connection.bulkTransfer(out, chunk, size, 3000);
            if (n <= 0) throw new IOException("USB'ye yazılamadı (kablo çıktı mı?).");
            offset += n;
        }
    }

    @Override public int read(byte[] buffer, int timeoutMs) throws IOException {
        if (closed) throw new IOException("USB bağlantısı kapalı.");
        long deadline = System.nanoTime() / 1_000_000L + Math.max(timeoutMs, 1);
        while (true) {
            int wait = (int) Math.max(1, Math.min(250, deadline - System.nanoTime() / 1_000_000L));
            int n = connection.bulkTransfer(in, raw, raw.length, wait);
            if (closed) throw new IOException("USB bağlantısı kapalı.");
            if (n > 0) {
                int count = ftdi ? stripFtdiStatus(raw, n, in.getMaxPacketSize(), buffer) : copy(raw, n, buffer);
                if (count > 0) return count;
            }
            if (System.nanoTime() / 1_000_000L >= deadline) return 0;
        }
    }

    private static int copy(byte[] src, int n, byte[] dst) {
        int count = Math.min(n, dst.length);
        System.arraycopy(src, 0, dst, 0, count);
        return count;
    }

    /** FTDI chips start every USB packet with two modem-status bytes. */
    static int stripFtdiStatus(byte[] src, int n, int packet, byte[] dst) {
        if (packet <= 2) packet = 64;
        int count = 0;
        for (int start = 0; start < n; start += packet) {
            int end = Math.min(start + packet, n);
            for (int i = start + 2; i < end && count < dst.length; i++) dst[count++] = src[i];
        }
        return count;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { for (UsbInterface i : claimed) connection.releaseInterface(i); } catch (RuntimeException ignored) {}
        connection.close();
    }
}
