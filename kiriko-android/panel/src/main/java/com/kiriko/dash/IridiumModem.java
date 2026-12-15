package com.kiriko.dash;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Iridium 9602/9603 short burst data (SBD) modem, as used in RockBLOCK 9603: AT commands
 * over a 19200 8N1 serial line (USB adapter or Bluetooth bridge). Not for RockBLOCK 9704,
 * which speaks a different (JSON) protocol.
 *
 * Sending a message: AT+SBDWB (load the MO buffer) then AT+SBDIX (one session with the
 * satellite, which also downloads a waiting MT message). A session needs open sky and can
 * take up to about a minute.
 */
final class IridiumModem {
    static final int MO_MAX = 340;     // 9603 mobile-originated buffer (bytes)

    interface Port {
        void write(byte[] data) throws IOException;
        /** Reads up to buffer.length bytes; returns 0 on timeout. */
        int read(byte[] buffer, int timeoutMs) throws IOException;
        void close();
    }

    static final class ModemError extends IOException {
        ModemError(String message) { super(message); }
    }

    /** +SBDIX: MO status, MOMSN, MT status, MTMSN, MT length, MT queued. */
    static final class Session {
        final int mo, momsn, mt, mtmsn, mtLength, queued;
        Session(int mo, int momsn, int mt, int mtmsn, int mtLength, int queued) {
            this.mo = mo; this.momsn = momsn; this.mt = mt; this.mtmsn = mtmsn; this.mtLength = mtLength; this.queued = queued;
        }
        boolean sent() { return mo >= 0 && mo <= 4; }
        boolean received() { return mt == 1; }
    }

    private final Port port;
    private final byte[] buffer = new byte[512];
    private int head, tail;
    String model = "", imei = "";

    IridiumModem(Port port) { this.port = port; }

    void close() { port.close(); }

    /** Wakes the modem, turns echo and hardware flow control off, reads model and IMEI. */
    void init() throws IOException {
        IOException last = null;
        for (int i = 0; i < 4; i++) {
            try { command("AT", 2500); last = null; break; }
            catch (IOException ex) { last = ex; }
        }
        if (last != null) throw new ModemError("Modem yanıt vermiyor. Kabloyu/köprüyü ve modemin beslemesini kontrol et.");
        command("ATE0", 3000);
        command("AT&K0", 3000);          // RockBLOCK: RTS/CTS lines are usually not wired
        try { command("AT+SBDMTA=0", 3000); } catch (ModemError ignored) {}
        model = String.join(" ", command("AT+CGMM", 3000)).trim();
        imei = String.join("", command("AT+CGSN", 3000)).trim();
    }

    /** Signal 0–5 (0 = no satellite visible). Can take several seconds. */
    int signal() throws IOException { return parseCsq(command("AT+CSQ", 20000)); }

    /** Loads the MO buffer with binary data (max 340 bytes). */
    void write(byte[] data) throws IOException {
        if (data.length == 0 || data.length > MO_MAX) throw new ModemError("Mesaj boyutu geçersiz (" + data.length + " bayt).");
        drain();
        port.write(("AT+SBDWB=" + data.length + "\r").getBytes(StandardCharsets.US_ASCII));
        long deadline = now() + 5000;
        while (true) {
            String line = readLine(deadline);
            if (line.isEmpty() || line.startsWith("AT+SBDWB")) continue;
            if (line.equals("READY")) break;
            if (line.equals("ERROR")) throw new ModemError("Modem mesajı kabul etmedi.");
        }
        int sum = checksum(data);
        byte[] framed = new byte[data.length + 2];
        System.arraycopy(data, 0, framed, 0, data.length);
        framed[data.length] = (byte) (sum >> 8);
        framed[data.length + 1] = (byte) sum;
        port.write(framed);
        deadline = now() + 10000;
        String code = null;
        while (true) {
            String line = readLine(deadline);
            if (line.isEmpty()) continue;
            if (line.equals("OK")) break;
            if (line.equals("ERROR")) throw new ModemError("Modem mesajı yazamadı.");
            code = line;
        }
        if (!"0".equals(code)) throw new ModemError(code == null ? "Modem yazma sonucunu bildirmedi."
                : code.equals("1") ? "Modem veri beklerken zaman aşımı." : code.equals("2") ? "Sağlama toplamı hatası."
                : code.equals("3") ? "Mesaj boyutu hatalı." : "Modem yazma hatası (" + code + ").");
    }

    /** One SBD session: sends the MO buffer (if loaded) and fetches a waiting MT message. */
    Session session() throws IOException {
        for (String line : command("AT+SBDIX", 100000)) {
            Session s = parseSbdix(line);
            if (s != null) return s;
        }
        throw new ModemError("Modem oturum sonucunu bildirmedi.");
    }

    /** Clears the MO buffer so a later mailbox check does not send it again. */
    void clearOutgoing() throws IOException { command("AT+SBDD0", 5000); }

    /** Reads the MT buffer after a session reported a received message. */
    byte[] readIncoming() throws IOException {
        drain();
        port.write("AT+SBDRB\r".getBytes(StandardCharsets.US_ASCII));
        long deadline = now() + 8000;
        int first = nextByte(deadline);
        // Tolerate a leading CR/LF (some firmware) before the 2-byte length.
        while (first == '\r' || first == '\n') first = nextByte(deadline);
        int length = (first << 8) | nextByte(deadline);
        if (length > 1960) throw new ModemError("Gelen mesaj okunamadı.");
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) data[i] = (byte) nextByte(deadline);
        int sum = (nextByte(deadline) << 8) | nextByte(deadline);
        while (true) {
            String line = readLine(deadline);
            if (line.equals("OK")) break;
            if (line.equals("ERROR")) throw new ModemError("Gelen mesaj okunamadı.");
        }
        if (sum != checksum(data)) throw new ModemError("Gelen mesajın sağlama toplamı hatalı.");
        return data;
    }

    /** Sends a command and returns the response lines before OK; ERROR throws. */
    List<String> command(String cmd, long timeoutMs) throws IOException {
        drain();
        port.write((cmd + "\r").getBytes(StandardCharsets.US_ASCII));
        long deadline = now() + timeoutMs;
        List<String> lines = new ArrayList<>();
        while (true) {
            String line = readLine(deadline);
            if (line.isEmpty() || line.equals(cmd)) continue;
            if (line.equals("OK")) return lines;
            if (line.equals("ERROR")) throw new ModemError(cmd + " komutu reddedildi.");
            lines.add(line);
        }
    }

    // ---------------------------------------------------------------- byte stream ---

    private void drain() throws IOException {
        head = tail = 0;
        for (int i = 0; i < 20 && port.read(buffer, 30) > 0; i++) {}
        head = tail = 0;
    }

    private int nextByte(long deadline) throws IOException {
        while (head >= tail) {
            long left = deadline - now();
            if (left <= 0) throw new IOException("Modem zamanında yanıt vermedi.");
            int n = port.read(buffer, (int) Math.min(left, 1000));
            if (n > 0) { head = 0; tail = n; }
        }
        return buffer[head++] & 0xff;
    }

    private String readLine(long deadline) throws IOException {
        StringBuilder line = new StringBuilder();
        while (true) {
            int b = nextByte(deadline);
            if (b == '\n') return line.toString().trim();
            if (b != '\r' && line.length() < 512) line.append((char) b);
        }
    }

    private static long now() { return System.nanoTime() / 1_000_000L; }

    // ------------------------------------------------------------------- parsing ---

    static int checksum(byte[] data) {
        int sum = 0;
        for (byte b : data) sum += b & 0xff;
        return sum & 0xffff;
    }

    static int parseCsq(List<String> lines) throws ModemError {
        for (String line : lines) {
            String t = line.replace(" ", "");
            if (t.startsWith("+CSQ:")) {
                try {
                    int v = Integer.parseInt(t.substring(5));
                    if (v >= 0 && v <= 5) return v;
                } catch (NumberFormatException ignored) {}
            }
        }
        throw new ModemError("Sinyal gücü okunamadı.");
    }

    static Session parseSbdix(String line) {
        String t = line.replace(" ", "");
        if (!t.startsWith("+SBDIX:")) return null;
        String[] parts = t.substring(7).split(",");
        if (parts.length < 6) return null;
        try {
            int[] v = new int[6];
            for (int i = 0; i < 6; i++) v[i] = Integer.parseInt(parts[i]);
            return new Session(v[0], v[1], v[2], v[3], v[4], v[5]);
        } catch (NumberFormatException ex) { return null; }
    }

    /** Turkish explanation of an SBDIX MO status (failures only). */
    static String moStatusText(int code) {
        switch (code) {
            case 10: return "Uydu ağı zaman aşımı";
            case 11: return "Uydu ağında kuyruk dolu";
            case 12: case 14: case 16: return "Uydu ağı hatası (" + code + ")";
            case 13: case 18: return "Bağlantı koptu (gökyüzü görüşü zayıf)";
            case 15: return "Erişim reddedildi (hat/kredi kontrol et)";
            case 17: return "Uydu yanıt vermedi";
            case 19: return "Cihazın erişimi engelli";
            case 32: return "Uydu servisi yok (gökyüzünü gören yere geç)";
            case 33: return "Anten hatası";
            case 34: return "Radyo kapalı";
            case 35: return "Modem meşgul";
            case 36: return "Çok sık deneme, 3 dakika bekleniyor";
            case 37: return "SBD servisi geçici olarak kapalı";
            case 38: return "Uydu ağı yoğun, sonra denenecek";
            default: return "Gönderilemedi (kod " + code + ")";
        }
    }
}
