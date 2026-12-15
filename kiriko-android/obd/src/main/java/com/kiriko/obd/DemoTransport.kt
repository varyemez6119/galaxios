package com.kiriko.obd

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Araç olmadan denemek için sahte ELM327. Otomobil kipinde CAN aracı (motor, şanzıman, ABS,
 * hava yastığı, gösterge modülleri; UDS), ATSPA ile J1939 kamyon/iş makinesi simülasyonu.
 */
class DemoTransport(private val profile: Profile = Profile.CAR) : Transport {
    override val label = "Demo araç"
    private val start = System.currentTimeMillis()
    private var codes = mutableListOf("0133", "0420")   // P0133, P0420
    private val pending = mutableListOf("0301")         // P0301
    private var headers = false
    private var spaces = true
    private var header = 0x7DFL
    private var j1939 = false
    /** Kamyon kipinde ATSP7/9: 29 bit UDS (18DAxxF1). */
    private var can29 = false
    /** Motosiklet kipi: K-line (ISO 14230), başlık 81 tt F1. */
    private val kline = profile == Profile.MOTO
    private var jActive = true
    private var jPrevious = true

    private class DemoModule(
        val rx: Int, val name: String, val part: String, var dtcs: MutableList<IntArray>, var session: Int = 1, val secured: Boolean = false,
        /** Desteklenen çıkış (2F) ve rutin (31) kimlikleri; değer: güvenlik ister mi. */
        val io: Map<Int, Boolean> = emptyMap(), val routines: Map<Int, Boolean> = emptyMap(), val data: Map<Int, List<Int>> = emptyMap(),
    ) { val running = mutableSetOf<Int>(); var unlocked = false; var badKeys = 0; var seed = listOf(0x3A, 0x9C, 0x11, 0x5E) }
    private val modules = mapOf(
        0x7E0 to DemoModule(0x7E8, "MOTOR 1.6 TSI", "04E906016", mutableListOf(intArrayOf(0x01, 0x33, 0x00, 0x09), intArrayOf(0x04, 0x20, 0x00, 0x08)),
            io = mapOf(0x0110 to false, 0x0111 to false, 0x0120 to false, 0x0121 to false, 0x0122 to false, 0x0123 to false, 0x0130 to true),
            routines = mapOf(0x0101 to false, 0x0240 to true),
            data = mapOf(0x0100 to listOf(0x03, 0x2A), 0x0101 to listOf(0x5A), 0x0105 to listOf(0x0E, 0x10))),
        0x7E1 to DemoModule(0x7E9, "SANZIMAN DSG", "0CW300041", mutableListOf()),
        0x713 to DemoModule(0x77D, "ABS ESP MK100", "5Q0907379", mutableListOf(intArrayOf(0x40, 0x35, 0x1C, 0x09)),
            io = mapOf(0x0201 to false, 0x0202 to false, 0x0203 to false, 0x0204 to false, 0x0205 to false, 0x0206 to false,
                0x0207 to false, 0x0208 to false, 0x0209 to false),
            routines = mapOf(0x0310 to false, 0x0311 to false, 0x0320 to true),
            data = mapOf(0x0200 to listOf(0x00, 0x00, 0x00, 0x00), 0x0210 to listOf(0x0C, 0x80))),
        0x715 to DemoModule(0x77F, "HAVA YASTIGI", "5Q0959655", mutableListOf(intArrayOf(0x80, 0x01, 0x13, 0x88)), secured = true),
        0x714 to DemoModule(0x77E, "GOSTERGE", "5G1920740", mutableListOf(),
            io = mapOf(0x0300 to false, 0x0301 to false, 0x0302 to false), routines = mapOf(0x0350 to false),
            data = mapOf(0x0302 to listOf(0x01, 0xE2, 0x40))),
    )

    /** Kamyon / iş makinesi beyinleri (J1939 kaynak adresine göre). */
    private val heavyModules = mapOf(
        0x00 to DemoModule(0x18DAF100, "MOTOR ECM D13", "21695317", mutableListOf(intArrayOf(0x0C, 0xB3, 0x10, 0x09)),
            io = mapOf(0x0110 to false, 0x0111 to false, 0x0120 to false, 0x0121 to false, 0x0122 to false, 0x0123 to false,
                0x0124 to false, 0x0125 to false, 0x0140 to false),
            routines = mapOf(0x0240 to false, 0x0241 to false, 0x0250 to true),
            data = mapOf(0x0100 to listOf(0x05, 0xDC), 0x0101 to listOf(0x58))),
        0x0B to DemoModule(0x18DAF10B, "FREN EBS", "4461350", mutableListOf(),
            io = mapOf(0x0201 to false, 0x0202 to false, 0x0203 to false, 0x0204 to false, 0x0205 to false, 0x0206 to false),
            routines = mapOf(0x0310 to false)),
        0x17 to DemoModule(0x18DAF117, "GOSTERGE PANELI", "22174531", mutableListOf(),
            io = mapOf(0x0300 to false, 0x0301 to false), routines = mapOf(0x0350 to false)),
        0x80 to DemoModule(0x18DAF180, "HIDROLIK KONTROL", "VOE14594", mutableListOf(intArrayOf(0x09, 0x87, 0x07, 0x08)),
            io = mapOf(0x0401 to false, 0x0402 to false, 0x0403 to false, 0x0404 to false, 0x0405 to false, 0x0410 to false),
            routines = mapOf(0x0420 to false, 0x0421 to false), data = mapOf(0x0400 to listOf(0x0F, 0xA0))),
    )

    /** K-line motosiklet beyinleri (KWP2000, 1 baytlık yerel kimlikler). */
    private val kwpModules = mapOf(
        0x11 to DemoModule(0x11, "MOTOR ECU 4C", "21175-0912", mutableListOf(intArrayOf(0x01, 0x15, 0x22)),
            io = mapOf(0x01 to false, 0x02 to false, 0x03 to false, 0x04 to false, 0x10 to false, 0x11 to false, 0x20 to true),
            routines = mapOf(0x30 to false, 0x31 to false), data = mapOf(0x01 to listOf(0x1F, 0x40), 0x02 to listOf(0x5A), 0x05 to listOf(0x82))),
        0x28 to DemoModule(0x28, "ABS MOTO", "43053-0080", mutableListOf(),
            io = mapOf(0x01 to false, 0x02 to false, 0x03 to false, 0x04 to false), routines = mapOf(0x40 to false)),
    )
    private var kSession = 0x81
    /** Akü testi: ATRV hızlı sorgulanınca marş anı benzetimi. */
    private val rvTimes = ArrayDeque<Long>()
    private var crankStart = 0L
    /** J1939 kipinde ATSH ile ayarlanan başlık (DM7 için). */
    private var jHeader = 0xEAFFF9L

    override fun open() = Thread.sleep(400)
    override fun close() {}

    private fun h2(v: Int) = String.format(Locale.ROOT, "%02X", v and 0xFF)
    private fun hex(vararg b: Int) = b.joinToString(if (spaces) " " else "") { h2(it) }

    /** ISO-TP çerçeveleri (başlıklı). */
    private fun isoTp(rx: Int, payload: List<Int>): String {
        val id = if (rx > 0x7FF) String.format(Locale.ROOT, "%08X", rx).chunked(2).joinToString(if (spaces) " " else "")
            else String.format(Locale.ROOT, "%03X", rx)
        val sp = if (spaces) " " else ""
        fun line(bytes: List<Int>) = (if (headers) id + sp else "") + bytes.joinToString(sp) { h2(it) }
        if (payload.size <= 7) return line(listOf(payload.size) + payload) + "\r\r"
        val out = StringBuilder()
        out.append(line(listOf(0x10 or (payload.size shr 8), payload.size and 0xFF) + payload.take(6))).append('\r')
        var seq = 1; var i = 6
        while (i < payload.size) {
            out.append(line(listOf(0x20 or (seq and 0xF)) + payload.drop(i).take(7))).append('\r')
            seq++; i += 7
        }
        return out.append('\r').toString()
    }

    override fun command(cmd: String, timeoutMs: Int): String {
        val c = cmd.uppercase(Locale.ROOT).replace(" ", "")
        Thread.sleep(if (c.startsWith("AT")) 5 else 35)
        val t = (System.currentTimeMillis() - start) / 1000.0
        val speed = max(0.0, 50 + 58 * sin(t / 9))
        val gear = min(5.0, 1 + speed / 22)
        val rpm = if (speed < 2) 820.0 else 900 + speed / gear * 95
        val throttle = max(4.0, 18 + 30 * sin(t / 9 + 1.2))
        val coolant = min(90.0, 25 + t * 1.5)

        if (c.startsWith("AT")) return at(c)
        if (j1939) return j1939(c, t)
        if (kline) { if (headers) kwp(c)?.let { return it } }
        else if (headers || header != 0x7DFL) uds(c)?.let { return it }

        return when {
            c == "0100" -> "41 00 BE 3F 80 03\r\r"
            c == "0120" -> "41 20 80 02 A0 11\r\r"
            c == "0140" -> "41 40 44 00 00 10\r\r"
            c == "0160" -> "NO DATA\r\r"
            c == "0101" -> hex(0x41, 0x01, (if (codes.isEmpty()) 0 else 0x80) or codes.size, 0x07, 0x65, 0x04) + "\r\r"
            c.startsWith("01") && c.length >= 4 -> {
                val pids = (if (c.length % 2 == 1) c.dropLast(1) else c).drop(2).chunked(2).map { it.toInt(16) }
                val out = mutableListOf(0x41)
                for (p in pids) pid01(p, rpm, speed, throttle, coolant, t)?.let { out += p; out += it }
                when {
                    out.size == 1 -> "NO DATA\r\r"
                    pids.size > 1 && kline -> "NO DATA\r\r"
                    out.size <= 7 -> hex(*out.toIntArray()) + "\r\r"
                    else -> canMulti(out)
                }
            }
            c == "020200" -> "42 02 00 01 33\r\r"
            c.startsWith("02") && c.length == 6 -> {
                val pid = c.substring(2, 4).toInt(16)
                pid01(pid, 2450.0, 87.0, 31.0, 88.0, 100.0)?.let { hex(0x42, pid, 0x00, *it.toIntArray()) + "\r\r" } ?: "NO DATA\r\r"
            }
            c.startsWith("06") && !kline -> mode06(c.substring(2).toIntOrNull(16) ?: 0)
            c == "08010000000000" -> "48 01\r\r"
            c == "0900" -> "49 00 54 40 00 00\r\r"
            c == "0904" -> canMulti(listOf(0x49, 0x04, 0x01) + "04E906016AQ90010".map { it.code })
            c == "0906" -> "49 06 01 1A 2B 3C 4D\r\r"
            c == "090A" -> canMulti(listOf(0x49, 0x0A, 0x01) + "ECM-EngineControl".padEnd(20, '\u0000').map { it.code })
            c == "03" -> "43 " + hex(codes.size, *codes.flatMap { listOf(it.substring(0, 2).toInt(16), it.substring(2).toInt(16)) }.toIntArray()) + "\r\r"
            c == "07" -> "47 " + hex(pending.size, *pending.flatMap { listOf(it.substring(0, 2).toInt(16), it.substring(2).toInt(16)) }.toIntArray()) + "\r\r"
            c == "0A" -> "4A 00\r\r"
            c == "04" -> { codes.clear(); pending.clear(); modules[0x7E0]?.dtcs?.clear(); "44\r\r" }
            c == "0902" -> "014\r0: 49 02 01 57 56 57\r1: 5A 5A 5A 31 4B 5A 36\r2: 57 30 30 30 30 30 31\r\r"
            else -> "NO DATA\r\r"
        }
    }

    /** Mod 01 PID verisi (demo değerleri). */
    private fun pid01(pid: Int, rpm: Double, speed: Double, throttle: Double, coolant: Double, t: Double): List<Int>? = when (pid) {
        0x0C -> listOf((rpm * 4).toInt() shr 8 and 0xFF, (rpm * 4).toInt() and 0xFF)
        0x0D -> listOf(speed.toInt())
        0x11 -> listOf((throttle * 2.55).toInt())
        0x04 -> listOf(((throttle * 1.4 + 15) * 2.55).toInt().coerceAtMost(255))
        0x05 -> listOf(coolant.toInt() + 40)
        0x0F -> listOf(68)
        0x10 -> { val m = (rpm / 1000 * (3 + throttle / 4) * 100).toInt(); listOf(m shr 8 and 0xFF, m and 0xFF) }
        0x0B -> listOf((30 + throttle * 0.7).toInt())
        0x2F -> listOf(160)
        0x42 -> listOf(0x36, 0x4C)
        0x46 -> listOf(57)
        0x33 -> listOf(100)
        0x06 -> listOf(0x83)
        0x07 -> listOf(0x7C)
        0x0E -> listOf((128 + 20 - throttle / 5).toInt())
        0x1F -> { val s = t.toInt(); listOf(s shr 8 and 0xFF, s and 0xFF) }
        0x31 -> listOf(0x01, 0x2C)
        0x5C -> listOf((coolant + 35).toInt())
        else -> Pids.BY_ID[pid]?.let { if (it.width == 2) listOf(0x10, 0x00) else listOf(0x50) }
    }

    /** Başlıksız CAN çok çerçeveli yanıt ("014", "0: ..", "1: .."). */
    private fun canMulti(payload: List<Int>): String {
        if (payload.size <= 7) return hex(*payload.toIntArray()) + "\r\r"
        val sb = StringBuilder(String.format(Locale.ROOT, "%03X\r", payload.size))
        sb.append("0: ").append(hex(*payload.take(6).toIntArray())).append('\r')
        var i = 6; var seq = 1
        while (i < payload.size) { sb.append(Integer.toHexString(seq and 0xF).uppercase(Locale.ROOT)).append(": ").append(hex(*payload.drop(i).take(7).toIntArray())).append('\r'); i += 7; seq++ }
        return sb.append('\r').toString()
    }

    /** Mod 06: MID 01, 02 (O₂), 21 (katalizör), A2, A3 (tekleme). */
    private fun mode06(mid: Int): String = when (mid) {
        0x00 -> "46 00 C0 00 00 01\r\r"
        0x20 -> "46 20 80 00 00 01\r\r"
        0x40, 0x60, 0x80 -> hex(0x46, mid, 0x00, 0x00, 0x00, 0x01) + "\r\r"
        0xA0 -> "46 A0 60 00 00 00\r\r"
        0x01 -> canMulti(listOf(0x46, 0x01, 0x01, 0x0A, 0x0B, 0xB8, 0x00, 0x00, 0x0E, 0x10, 0x01, 0x02, 0x0A, 0x01, 0x90, 0x00, 0x00, 0x03, 0x20))
        0x02 -> canMulti(listOf(0x46, 0x02, 0x07, 0x0A, 0x16, 0x80, 0x15, 0x7C, 0xFF, 0xFF))
        0x21 -> canMulti(listOf(0x46, 0x21, 0x80, 0x20, 0x00, 0x9A, 0x00, 0x00, 0x00, 0x8C))
        0xA2 -> canMulti(listOf(0x46, 0xA2, 0x0B, 0x24, 0x00, 0x00, 0x00, 0x00, 0xFF, 0xFF, 0xA2, 0x0C, 0x24, 0x00, 0x00, 0x00, 0x00, 0xFF, 0xFF))
        0xA3 -> canMulti(listOf(0x46, 0xA3, 0x0B, 0x24, 0x00, 0x2E, 0x00, 0x00, 0x00, 0x1E, 0xA3, 0x0C, 0x24, 0x00, 0x31, 0x00, 0x00, 0xFF, 0xFF))
        else -> "NO DATA\r\r"
    }

    /** ATRV: normalde 13,9 V; art arda hızlı sorgulanınca (akü testi) marş düşüşü. */
    private fun voltage(): Double {
        val now = System.currentTimeMillis()
        rvTimes.addLast(now)
        while (rvTimes.isNotEmpty() && now - rvTimes.first() > 1500) rvTimes.removeFirst()
        if (rvTimes.size < 8) return if (profile == Profile.HEAVY) 27.6 else 13.9
        if (crankStart == 0L || now - crankStart > 15_000) crankStart = now
        val dt = now - crankStart
        val v = when { dt < 1500 -> 12.45; dt < 2300 -> 9.9 + 0.3 * sin(dt / 60.0); dt < 3000 -> 10.8; else -> 14.2 }
        return if (profile == Profile.HEAVY) v * 2 else v
    }

    private fun at(c: String): String {
        when {
            c == "ATZ" || c == "ATI" -> { headers = false; spaces = true; header = 0x7DF; j1939 = false; return "ELM327 v1.5\r\r" }
            c == "ATRV" -> return String.format(Locale.ROOT, "%.1fV\r\r", voltage())
            c == "ATDPN" -> return if (j1939) "AA\r\r" else if (kline) "A5\r\r" else "A6\r\r"
            c == "ATH1" -> headers = true
            c == "ATH0" -> headers = false
            c == "ATS1" -> spaces = true
            c == "ATS0" -> spaces = false
            c == "ATSPA" || c == "ATSPB" -> { j1939 = true; can29 = false }
            c == "ATSP7" || c == "ATSP9" -> { j1939 = false; can29 = true }
            c.startsWith("ATSP") -> { j1939 = false; can29 = false }
            c == "ATPC" -> kSession = 0x81
            c.startsWith("ATSH") && j1939 -> jHeader = c.substring(4).toLongOrNull(16) ?: jHeader
            c.startsWith("ATSH") -> header = c.substring(4).toLongOrNull(16) ?: header
        }
        return "OK\r\r"
    }

    /** Fiziksel adrese gelen UDS istekleri (ATSH ile seçilen modül). */
    private fun uds(c: String): String? {
        val mod = if (can29) {
            // ATCP18 + ATSH DA tt F1 → 18 DA tt F1
            if ((header shr 16) and 0xFF != 0xDAL || header and 0xFF != 0xF1L) return "NO DATA\r\r"
            heavyModules[((header shr 8) and 0xFF).toInt()] ?: return "NO DATA\r\r"
        } else modules[header.toInt()] ?: return if (header == 0x7DFL) null else "NO DATA\r\r"
        val b = Uds.parseHex(c) ?: return "?\r\r"
        fun ok(vararg p: Int) = isoTp(mod.rx, p.toList())
        fun no(nrc: Int) = ok(0x7F, b[0], nrc)
        return when (b[0]) {
            0x3E -> ok(0x7E, 0x00)
            0x10 -> { val ns = b.getOrElse(1) { 1 }; if (ns != mod.session) mod.unlocked = false; mod.session = ns; ok(0x50, mod.session, 0x00, 0x32, 0x01, 0xF4) }
            0x11 -> { mod.session = 1; mod.unlocked = false; ok(0x51, b.getOrElse(1) { 1 }) }
            0x19 -> {
                val p = mutableListOf(0x59, 0x02, 0xFF)
                mod.dtcs.forEach { p.addAll(it.toList()) }
                isoTp(mod.rx, p)
            }
            0x14 -> { mod.dtcs.clear(); if (header == 0x7E0L) { codes.clear(); pending.clear() }; ok(0x54) }
            0x22 -> {
                val did = (b.getOrElse(1) { 0 } shl 8) or b.getOrElse(2) { 0 }
                mod.data[did]?.let { return isoTp(mod.rx, listOf(0x62, b[1], b[2]) + it) }
                val text = when (did) {
                    0xF197 -> mod.name; 0xF187 -> mod.part; 0xF18A -> "DEMO SUPPLIER"; 0xF195 -> "0420"
                    0xF190 -> "WVWZZZ1KZ6W000001"; 0xF18C -> "SN" + header.toString(16).uppercase(Locale.ROOT) + "0042"
                    else -> null
                } ?: return no(0x31)
                isoTp(mod.rx, listOf(0x62, b[1], b[2]) + text.map { it.code })
            }
            0x27 -> {
                val lvl = b.getOrElse(1) { 0 }
                when {
                    mod.session != 3 -> no(0x7F)
                    mod.badKeys >= 3 -> no(0x37)
                    lvl % 2 == 1 -> if (mod.unlocked) ok(0x67, lvl, 0, 0, 0, 0) else isoTp(mod.rx, listOf(0x67, lvl) + mod.seed)
                    // Demo anahtarı: tohum XOR 5A
                    b.drop(2) == mod.seed.map { it xor 0x5A } -> { mod.unlocked = true; mod.badKeys = 0; ok(0x67, lvl) }
                    else -> { mod.badKeys++; no(if (mod.badKeys >= 3) 0x36 else 0x35) }
                }
            }
            0x2F -> {
                val did = (b.getOrElse(1) { 0 } shl 8) or b.getOrElse(2) { 0 }
                when {
                    mod.session != 3 -> no(0x7F)
                    mod.secured -> no(0x33)
                    did !in mod.io -> no(0x31)
                    mod.io[did] == true && !mod.unlocked -> no(0x33)
                    b.size < 4 -> no(0x13)
                    else -> isoTp(mod.rx, listOf(0x6F) + b.drop(1))
                }
            }
            0x31 -> {
                val rid = (b.getOrElse(2) { 0 } shl 8) or b.getOrElse(3) { 0 }
                val sub = b.getOrElse(1) { 0 }
                when {
                    mod.session != 3 -> no(0x7F)
                    mod.secured -> no(0x33)
                    rid !in mod.routines -> no(0x31)
                    mod.routines[rid] == true && !mod.unlocked -> no(0x33)
                    sub == 1 -> { mod.running += rid; ok(0x71, 0x01, b[2], b[3], 0x00) }
                    sub == 2 -> { mod.running -= rid; ok(0x71, 0x02, b[2], b[3], 0x00) }
                    sub == 3 && rid !in mod.running -> no(0x24)
                    sub == 3 -> { mod.running -= rid; ok(0x71, 0x03, b[2], b[3], 0x00, 0x02) }
                    else -> no(0x12)
                }
            }
            0x18 -> no(0x11)
            else -> no(0x11)
        }
    }

    // ---------------------------------------------------------------- K-line KWP2000

    /** "83 F1 11 7E 01 xx": biçim (80|uzunluk), hedef F1, kaynak, veri, sağlama toplamı. */
    private fun kLine(src: Int, data: List<Int>): String {
        val b = listOf(0x80 or data.size, 0xF1, src) + data
        return (b + (b.sum() and 0xFF)).joinToString(if (spaces) " " else "") { h2(it) } + "\r\r"
    }

    private fun kwp(c: String): String? {
        val target = ((header shr 8) and 0xFF).toInt()
        if (target == 0x33) return null // işlevsel adres: OBD isteği
        val mod = kwpModules[target] ?: return "BUS INIT: ...ERROR\r\r"
        val b = Uds.parseHex(c) ?: return "?\r\r"
        fun ok(vararg p: Int) = kLine(target, p.toList())
        fun no(nrc: Int) = ok(0x7F, b[0], nrc)
        val lid = b.getOrElse(1) { 0 }
        return when (b[0]) {
            0x3E -> ok(0x7E)
            0x10 -> if (lid in listOf(0x81, 0x86)) { kSession = lid; ok(0x50, lid) } else no(0x12)
            0x1A -> when (lid) {
                0x97 -> kLine(target, listOf(0x5A, 0x97) + mod.name.map { it.code })
                0x91 -> kLine(target, listOf(0x5A, 0x91) + mod.part.map { it.code })
                else -> no(0x12)
            }
            0x18 -> kLine(target, listOf(0x58, mod.dtcs.size) + mod.dtcs.flatMap { it.toList() })
            0x14 -> { mod.dtcs.clear(); ok(0x54, 0xFF, 0x00) }
            0x21 -> mod.data[lid]?.let { kLine(target, listOf(0x61, lid) + it) } ?: no(0x12)
            0x30 -> when {
                kSession != 0x86 -> no(0x80)
                lid !in mod.io -> no(0x12)
                mod.io[lid] == true -> no(0x33)
                else -> ok(0x70, lid, b.getOrElse(2) { 0 }, b.getOrElse(3) { 0 })
            }
            0x31, 0x32, 0x33 -> when {
                kSession != 0x86 -> no(0x80)
                lid !in mod.routines -> no(0x12)
                b[0] == 0x31 -> { mod.running += lid; ok(0x71, lid) }
                b[0] == 0x32 -> { mod.running -= lid; ok(0x72, lid) }
                lid in mod.running -> { mod.running -= lid; ok(0x73, lid, 0x00) }
                else -> no(0x24)
            }
            else -> no(0x11)
        }
    }

    // ---------------------------------------------------------------- J1939

    private fun jl(id: Int, vararg d: Int): String = (listOf(id shr 24, id shr 16, id shr 8, id) + d.toList())
        .joinToString(" ") { h2(it) } + "\r"

    /** J1939 çok paketli yayın (BAM). */
    private fun bam(pgn: Int, sa: Int, data: List<Int>): String {
        val packets = (data.size + 6) / 7
        val sb = StringBuilder(jl(0x1CECFF00 or sa, 0x20, data.size and 0xFF, data.size shr 8, packets, 0xFF, pgn and 0xFF, pgn shr 8 and 0xFF, pgn shr 16))
        for (i in 0 until packets) sb.append(jl(0x1CEBFF00 or sa, i + 1, *(data.drop(i * 7).take(7) + List(7) { 0xFF }).take(7).toIntArray()))
        return sb.toString()
    }

    private fun j1939(c: String, t: Double): String {
        // DM7 (komut, PGN E300) → DM30 (sonuç, PGN A4xx), RTS/CTS yerine BAM benzetimi
        if (c.length == 16 && (jHeader shr 16) and 0xFF == 0xE3L) {
            val sa = ((jHeader shr 8) and 0xFF).toInt()
            val b = Uds.parseHex(c) ?: return "?\r\r"
            if (sa != 0x00) return "NO DATA\r\r"
            val spnBytes = listOf(b[1], b[2], (b[3] and 0xE0) or 0x10)
            val data = listOf(0xF7) + spnBytes + listOf(0x0A, 0x01, 0x40, 0x01, 0x00, 0x02, 0x80, 0x00) +
                listOf(0xF7) + spnBytes + listOf(0x0B, 0x01, 0x30, 0x02, 0x00, 0x02, 0x80, 0x00)
            val packets = (data.size + 6) / 7
            val sb = StringBuilder(jl(0x1CECF900 or sa, 0x10, data.size, 0, packets, 0xFF, 0x00, 0xA4, 0x00))
            for (i in 0 until packets) sb.append(jl(0x1CEBF900 or sa, i + 1, *(data.drop(i * 7).take(7) + List(7) { 0xFF }).take(7).toIntArray()))
            return sb.append('\r').toString()
        }
        val rpm = 1250 + 450 * sin(t / 7)
        val speed = max(0.0, 32 + 28 * sin(t / 11))
        val coolant = min(86.0, 40 + t)
        fun w(v: Double) = v.toInt().coerceIn(0, 0xFAFF)
        val r = when (c) {
            "00F004" -> { val v = w(rpm * 8); jl(0x0CF00400, 0xF0, 0x7D, 125 + 42, v, v shr 8, 0xFF, 0xFF, 0xFF) }
            "00F003" -> jl(0x0CF00300, 0xFF, (38 / 0.4).toInt(), 55, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF)
            "00FEF1" -> { val v = w(speed * 256); jl(0x18FEF100, 0xFF, v, v shr 8, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF) }
            "00FEEE" -> { val o = w((92 + 273) / 0.03125); jl(0x18FEEE00, coolant.toInt() + 40, 75, o, o shr 8, 0xFF, 0xFF, 0xFF, 0xFF) }
            "00FEEF" -> jl(0x18FEEF00, 125, 0xFF, 220, (380 / 4.0).toInt(), 0xFF, 0xFF, 0xFF, 240)
            "00FEF2" -> { val f = w((18 + 10 * sin(t / 7)) / 0.05); val e = w(2.4 * 512); jl(0x18FEF200, f, f shr 8, e, e shr 8, 0xFF, 0xFF, 90, 0xFF) }
            "00FEF6" -> jl(0x18FEF600, 0xFF, (160 / 2.0).toInt(), 78, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF)
            "00FEF7" -> { val v = w(27.6 / 0.05); jl(0x18FEF700, 0xFF, 0xFF, 0xFF, 0xFF, v, v shr 8, 0xFF, 0xFF) }
            "00FEFC" -> jl(0x18FEFC17, 0xFF, (71 / 0.4).toInt(), 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF)
            "00FE56" -> jl(0x18FE563D, (46 / 0.4).toInt(), 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF)
            "00FEE5" -> { val h = (8423.5 / 0.05).toLong(); jl(0x18FEE500, (h and 0xFF).toInt(), (h shr 8 and 0xFF).toInt(), (h shr 16 and 0xFF).toInt(), (h shr 24).toInt(), 0xFF, 0xFF, 0xFF, 0xFF) }
            "00FEE9" -> { val f = (61230 / 0.5).toLong(); jl(0x18FEE900, 0xFF, 0xFF, 0xFF, 0xFF, (f and 0xFF).toInt(), (f shr 8 and 0xFF).toInt(), (f shr 16 and 0xFF).toInt(), (f shr 24).toInt()) }
            "00FEC1" -> { val d = (412345L * 200); jl(0x18FEC117, (d and 0xFF).toInt(), (d shr 8 and 0xFF).toInt(), (d shr 16 and 0xFF).toInt(), (d shr 24 and 0xFF).toInt(), 0xFF, 0xFF, 0xFF, 0xFF) }
            "00FEF5" -> { val a = w((12.5 + 273) / 0.03125); jl(0x18FEF500, 0xFF, 0xFF, 0xFF, a, a shr 8, 0xFF, 0xFF, 0xFF) }
            "00FECA" -> if (jActive) {
                // İki etkin arıza → çok paketli (BAM) yayın
                val data = listOf(0x04, 0xFF, 0xB3, 0x0C, 0x10, 0x03, 0x6E, 0x00, 0x00, 0x01)
                jl(0x1CECFF00, 0x20, data.size, 0x00, 0x02, 0xFF, 0xCA, 0xFE, 0x00) +
                    jl(0x1CEBFF00, 0x01, *data.take(7).toIntArray()) +
                    jl(0x1CEBFF00, 0x02, *(data.drop(7) + listOf(0xFF, 0xFF, 0xFF, 0xFF)).toIntArray())
            } else jl(0x18FECA00, 0x00, 0xFF, 0x00, 0x00, 0x00, 0x00, 0xFF, 0xFF)
            "00FECB" -> if (jPrevious) jl(0x18FECB00, 0x00, 0xFF, 0xE1, 0x06, 0x12, 0x02, 0xFF, 0xFF)
                else jl(0x18FECB00, 0x00, 0xFF, 0x00, 0x00, 0x00, 0x00, 0xFF, 0xFF)
            "00FEEC" -> bam(0xFEEC, 0x00, "YV2RT40A5JB123456*".map { it.code })
            "00FEEB" -> bam(0xFEEB, 0x00, "VOLVO*D13K*A123456*0*".map { it.code })
            "00FEDA" -> bam(0xFEDA, 0x00, listOf(0x01) + "21695317P05*".map { it.code })
            "00FED3" -> { jActive = false; "OK\r" }
            "00FECC" -> { jPrevious = false; "OK\r" }
            else -> "NO DATA\r"
        }
        return "$r\r"
    }
}
