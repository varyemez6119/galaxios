package com.kiriko.dash;

import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Builds the text sent over Iridium. Plain ASCII (Turkish letters transliterated) so it
 * reads correctly in the RockBLOCK portal, e-mail and webhooks, and stays short: the
 * service bills in 50-byte credits.
 */
final class SatMessage {
    static final class Fix {
        final double lat, lng;
        final float accuracy, speed, bearing;   // NaN when unknown (speed m/s)
        final long ageMs;
        Fix(double lat, double lng, float accuracy, float speed, float bearing, long ageMs) {
            this.lat = lat; this.lng = lng; this.accuracy = accuracy; this.speed = speed; this.bearing = bearing; this.ageMs = ageMs;
        }
    }

    static final class Rider {
        final String name, plate, note;
        final boolean link;
        Rider(String name, String plate, String note, boolean link) {
            this.name = name == null ? "" : name; this.plate = plate == null ? "" : plate;
            this.note = note == null ? "" : note; this.link = link;
        }
    }

    private SatMessage() {}

    static String title(String kind) {
        switch (kind) {
            case "sos": return "SOS";
            case "cancel": return "SOS IPTAL - GUVENDEYIM";
            case "ok": return "IYIYIM";
            case "help": return "YARDIM LAZIM (ACIL DEGIL)";
            case "breakdown": return "ARIZA - YOLDA BEKLIYORUM";
            case "track": return "KONUM";
            default: return "MESAJ";
        }
    }

    /** Message text for `kind`; `text` is the rider's own words (custom message / extra note). */
    static String build(String kind, Rider rider, Fix fix, long nowMs, TimeZone zone, String text) {
        StringBuilder out = new StringBuilder();
        out.append(title(kind));
        String who = join(rider.name, rider.plate);
        if (!who.isEmpty()) out.append(' ').append(who);
        if (fix != null) {
            String lat = String.format(Locale.ROOT, "%.5f", fix.lat), lng = String.format(Locale.ROOT, "%.5f", fix.lng);
            out.append('\n');
            if (rider.link || "sos".equals(kind)) out.append("https://maps.google.com/?q=").append(lat).append(',').append(lng);
            else out.append(lat).append(',').append(lng);
            StringBuilder detail = new StringBuilder();
            if (Float.isFinite(fix.accuracy)) detail.append("+-").append(Math.round(fix.accuracy)).append("m ");
            if (Float.isFinite(fix.speed) && fix.speed * 3.6f >= 3) {
                detail.append(Math.round(fix.speed * 3.6f)).append("kmh ");
                if (Float.isFinite(fix.bearing)) detail.append(Math.round(fix.bearing) % 360).append("d ");
            }
            if (fix.ageMs > 120_000) detail.append("(konum ").append(Math.round(fix.ageMs / 60_000.0)).append("dk once) ");
            out.append('\n').append(detail).append(time(nowMs, zone));
        } else {
            out.append("\nkonum yok (GPS bekleniyor) ").append(time(nowMs, zone));
        }
        if ("sos".equals(kind) && !rider.note.trim().isEmpty()) out.append("\nNot: ").append(rider.note.trim());
        if (text != null && !text.trim().isEmpty()) out.append('\n').append(text.trim());
        return ascii(out.toString());
    }

    /** Encodes for the modem (≤ 340 bytes). */
    static byte[] encode(String message) {
        byte[] bytes = ascii(message).getBytes(StandardCharsets.US_ASCII);
        if (bytes.length <= IridiumModem.MO_MAX) return bytes;
        byte[] cut = new byte[IridiumModem.MO_MAX];
        System.arraycopy(bytes, 0, cut, 0, cut.length);
        return cut;
    }

    /** Rock7 bills one credit per started 50 bytes. */
    static int credits(int bytes) { return Math.max(1, (bytes + 49) / 50); }

    static String decode(byte[] data) {
        String text = new String(data, StandardCharsets.UTF_8);
        StringBuilder clean = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            clean.append(c == '\n' || c >= 0x20 ? c : ' ');
        }
        return clean.toString().trim();
    }

    static String time(long nowMs, TimeZone zone) {
        Calendar c = Calendar.getInstance(zone, Locale.ROOT);
        c.setTimeInMillis(nowMs);
        int offset = zone.getOffset(nowMs) / 60_000;
        String sign = offset < 0 ? "-" : "+";
        offset = Math.abs(offset);
        String zoneText = offset % 60 == 0 ? String.format(Locale.ROOT, "%s%02d", sign, offset / 60)
                : String.format(Locale.ROOT, "%s%02d:%02d", sign, offset / 60, offset % 60);
        return String.format(Locale.ROOT, "%02d.%02d %02d:%02d%s", c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.MONTH) + 1,
                c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), zoneText);
    }

    static String ascii(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case 'ç': out.append('c'); break;  case 'Ç': out.append('C'); break;
                case 'ğ': out.append('g'); break;  case 'Ğ': out.append('G'); break;
                case 'ı': out.append('i'); break;  case 'İ': out.append('I'); break;
                case 'ö': out.append('o'); break;  case 'Ö': out.append('O'); break;
                case 'ş': out.append('s'); break;  case 'Ş': out.append('S'); break;
                case 'ü': out.append('u'); break;  case 'Ü': out.append('U'); break;
                case 'â': out.append('a'); break;  case 'Â': out.append('A'); break;
                case 'î': out.append('i'); break;  case 'û': out.append('u'); break;
                case '±': out.append("+-"); break;
                case '°': out.append('d'); break;
                case '\r': break;
                default:
                    if (c == '\n' || (c >= 0x20 && c < 0x7f)) out.append(c);
                    else if (Character.isWhitespace(c)) out.append(' ');
                    else out.append('?');
            }
        }
        return out.toString();
    }

    private static String join(String a, String b) {
        a = a.trim(); b = b.trim();
        return a.isEmpty() ? b : b.isEmpty() ? a : a + " " + b;
    }
}
