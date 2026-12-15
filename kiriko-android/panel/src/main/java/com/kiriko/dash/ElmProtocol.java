package com.kiriko.dash;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class ElmProtocol {
    private ElmProtocol() {}

    static int[] modeOne(String reply, int pid, int width) {
        if (reply == null) return null;
        String header = String.format(Locale.ROOT, "41%02X", pid);
        for (String row : reply.toUpperCase(Locale.ROOT).split("[\\r\\n]+")) {
            String line = row.replace("SEARCHING...", "").replaceAll("[ \\t]", "");
            // Headers are disabled by the ELM initialization. Keep the parser strict enough
            // that an echoed command or unrelated ECU response cannot become a measurement.
            if (!line.startsWith(header) || line.length() < 4 + width * 2) continue;
            int[] result = new int[width];
            try {
                for (int i = 0; i < width; i++) {
                    result[i] = Integer.parseInt(line.substring(4 + 2 * i, 6 + 2 * i), 16);
                }
                return result;
            } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    static boolean supports(int[] mask, int offset) {
        if (mask == null || mask.length != 4 || offset < 1 || offset > 32) return false;
        int bit = offset - 1;
        return (mask[bit / 8] & (128 >>> (bit % 8))) != 0;
    }

    /** Reply of ATDPN, e.g. "A6" or "6". Protocols 6-9 are ISO 15765-4 CAN. */
    static boolean isCan(String reply) {
        if (reply == null) return false;
        String value = reply.toUpperCase(Locale.ROOT).replaceAll("[^0-9A-F]", "");
        if (value.startsWith("A") && value.length() > 1) value = value.substring(1);
        if (value.isEmpty()) return false;
        char protocol = value.charAt(value.length() - 1);
        return protocol >= '6' && protocol <= '9';
    }

    /**
     * Decodes a mode 03 reply (headers off). Returns an empty list for "NO DATA" and
     * null when the reply cannot be understood.
     */
    static List<String> troubleCodes(String reply, boolean can) { return troubleCodes(reply, can, 3); }

    /** Mode 03 (stored), 07 (pending) and 0A (permanent) replies share one layout. */
    static List<String> troubleCodes(String reply, boolean can, int mode) {
        if (reply == null) return null;
        String header = String.format(Locale.ROOT, "%02X", 0x40 + mode);
        String text = reply.toUpperCase(Locale.ROOT).replace("SEARCHING...", "");
        List<String> rows = new ArrayList<>();
        StringBuilder frames = new StringBuilder();
        for (String row : text.split("[\\r\\n]+")) {
            String line = row.replaceAll("[ \\t]", "");
            if (line.isEmpty()) continue;
            if (line.matches("[0-9A-F]:[0-9A-F]*")) frames.append(line.substring(2));
            else if (line.matches("[0-9A-F]{3}") ) continue; // multi-frame byte count
            else rows.add(line);
        }
        if (frames.length() > 0) rows.add(0, frames.toString());
        List<String> codes = new ArrayList<>();
        boolean understood = false;
        for (String line : rows) {
            if (line.contains("NODATA")) { understood = true; continue; }
            if (!line.startsWith(header) || !line.matches("[0-9A-F]+")) continue;
            understood = true;
            int start = 2;
            int end = line.length();
            if (can) {
                if (line.length() < 4) continue;
                int count = Integer.parseInt(line.substring(2, 4), 16);
                start = 4;
                end = Math.min(end, start + count * 4);
            }
            for (int i = start; i + 4 <= end; i += 4) {
                String code = decode(Integer.parseInt(line.substring(i, i + 2), 16),
                        Integer.parseInt(line.substring(i + 2, i + 4), 16));
                if (code != null && !codes.contains(code)) codes.add(code);
            }
        }
        return understood ? codes : null;
    }

    static String decode(int first, int second) {
        if (first == 0 && second == 0) return null;
        char system = "PCBU".charAt((first >> 6) & 3);
        return String.format(Locale.ROOT, "%c%d%X%02X", system, (first >> 4) & 3, first & 0xF, second);
    }

    /** Readiness of a monitor from PID 01: "OK" complete, "INC" incomplete, "N/A" not supported. */
    static String monitor(boolean available, boolean incomplete) {
        return !available ? "N/A" : incomplete ? "INC" : "OK";
    }
}
