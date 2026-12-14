import Foundation

/// Standart mod 01 PID'i: ad, birim, bayt sayısı, çözüm formülü.
struct Pid: Identifiable {
    let id: Int
    let name: String
    let unit: String
    let width: Int
    var min: Double = 0
    var max: Double = 100
    var decimals: Int = 0
    let calc: ([Int]) -> Double
}

private func ab(_ v: [Int]) -> Double { Double(v[0]) * 256 + Double(v[1]) }
private func pct(_ v: [Int]) -> Double { Double(v[0]) * 100 / 255 }
private func trim(_ v: [Int]) -> Double { Double(v[0] - 128) * 100 / 128 }
private func temp(_ v: [Int]) -> Double { Double(v[0]) - 40 }

enum Pids {
    static let LOAD = 0x04, COOLANT = 0x05, MAP = 0x0B, RPM = 0x0C, SPEED = 0x0D, TIMING = 0x0E
    static let INTAKE = 0x0F, MAF = 0x10, THROTTLE = 0x11, FUEL_LEVEL = 0x2F, BARO = 0x33
    static let MODULE_V = 0x42, AMBIENT = 0x46, OIL = 0x5C, FUEL_RATE = 0x5E

    static let all: [Pid] = [
        Pid(id: 0x04, name: "Motor yükü", unit: "%", width: 1) { pct($0) },
        Pid(id: 0x05, name: "Soğutma suyu sıcaklığı", unit: "°C", width: 1, min: -40, max: 130) { temp($0) },
        Pid(id: 0x06, name: "Kısa yakıt trimi (B1)", unit: "%", width: 1, min: -25, max: 25, decimals: 1) { trim($0) },
        Pid(id: 0x07, name: "Uzun yakıt trimi (B1)", unit: "%", width: 1, min: -25, max: 25, decimals: 1) { trim($0) },
        Pid(id: 0x08, name: "Kısa yakıt trimi (B2)", unit: "%", width: 1, min: -25, max: 25, decimals: 1) { trim($0) },
        Pid(id: 0x09, name: "Uzun yakıt trimi (B2)", unit: "%", width: 1, min: -25, max: 25, decimals: 1) { trim($0) },
        Pid(id: 0x0A, name: "Yakıt basıncı", unit: "kPa", width: 1, min: 0, max: 765) { Double($0[0]) * 3 },
        Pid(id: 0x0B, name: "Emme manifoldu basıncı", unit: "kPa", width: 1, min: 0, max: 255) { Double($0[0]) },
        Pid(id: 0x0C, name: "Motor devri", unit: "rpm", width: 2, min: 0, max: 8000) { ab($0) / 4 },
        Pid(id: 0x0D, name: "Araç hızı", unit: "km/sa", width: 1, min: 0, max: 240) { Double($0[0]) },
        Pid(id: 0x0E, name: "Ateşleme avansı", unit: "°", width: 1, min: -64, max: 64, decimals: 1) { Double($0[0]) / 2 - 64 },
        Pid(id: 0x0F, name: "Emme havası sıcaklığı", unit: "°C", width: 1, min: -40, max: 100) { temp($0) },
        Pid(id: 0x10, name: "Hava akışı (MAF)", unit: "g/s", width: 2, min: 0, max: 300, decimals: 2) { ab($0) / 100 },
        Pid(id: 0x11, name: "Gaz kelebeği", unit: "%", width: 1) { pct($0) },
        Pid(id: 0x14, name: "O₂ sensörü B1S1", unit: "V", width: 2, min: 0, max: 1.275, decimals: 3) { Double($0[0]) / 200 },
        Pid(id: 0x15, name: "O₂ sensörü B1S2", unit: "V", width: 2, min: 0, max: 1.275, decimals: 3) { Double($0[0]) / 200 },
        Pid(id: 0x1F, name: "Motor çalışma süresi", unit: "sn", width: 2, min: 0, max: 65535) { ab($0) },
        Pid(id: 0x21, name: "MIL yanarken gidilen yol", unit: "km", width: 2, min: 0, max: 65535) { ab($0) },
        Pid(id: 0x22, name: "Yakıt rayı basıncı (bağıl)", unit: "kPa", width: 2, min: 0, max: 5177, decimals: 1) { ab($0) * 0.079 },
        Pid(id: 0x23, name: "Yakıt rayı basıncı", unit: "kPa", width: 2, min: 0, max: 655350) { ab($0) * 10 },
        Pid(id: 0x2C, name: "EGR komutu", unit: "%", width: 1) { pct($0) },
        Pid(id: 0x2D, name: "EGR hatası", unit: "%", width: 1, min: -100, max: 100, decimals: 1) { trim($0) },
        Pid(id: 0x2E, name: "Buharlaşma tahliyesi", unit: "%", width: 1) { pct($0) },
        Pid(id: 0x2F, name: "Yakıt seviyesi", unit: "%", width: 1) { pct($0) },
        Pid(id: 0x30, name: "Kod silindikten sonra ısınma", unit: "adet", width: 1, min: 0, max: 255) { Double($0[0]) },
        Pid(id: 0x31, name: "Kod silindikten sonra yol", unit: "km", width: 2, min: 0, max: 65535) { ab($0) },
        Pid(id: 0x33, name: "Barometrik basınç", unit: "kPa", width: 1, min: 0, max: 255) { Double($0[0]) },
        Pid(id: 0x3C, name: "Katalizör sıcaklığı B1S1", unit: "°C", width: 2, min: -40, max: 1000) { ab($0) / 10 - 40 },
        Pid(id: 0x3D, name: "Katalizör sıcaklığı B2S1", unit: "°C", width: 2, min: -40, max: 1000) { ab($0) / 10 - 40 },
        Pid(id: 0x42, name: "Modül voltajı", unit: "V", width: 2, min: 0, max: 16, decimals: 2) { ab($0) / 1000 },
        Pid(id: 0x43, name: "Mutlak yük", unit: "%", width: 2, min: 0, max: 400) { ab($0) * 100 / 255 },
        Pid(id: 0x44, name: "Hedef lambda", unit: "λ", width: 2, min: 0, max: 2, decimals: 3) { ab($0) * 2 / 65536 },
        Pid(id: 0x45, name: "Bağıl gaz kelebeği", unit: "%", width: 1) { pct($0) },
        Pid(id: 0x46, name: "Ortam sıcaklığı", unit: "°C", width: 1, min: -40, max: 60) { temp($0) },
        Pid(id: 0x47, name: "Gaz kelebeği B", unit: "%", width: 1) { pct($0) },
        Pid(id: 0x49, name: "Gaz pedalı D", unit: "%", width: 1) { pct($0) },
        Pid(id: 0x4A, name: "Gaz pedalı E", unit: "%", width: 1) { pct($0) },
        Pid(id: 0x4C, name: "Gaz kelebeği komutu", unit: "%", width: 1) { pct($0) },
        Pid(id: 0x4D, name: "MIL yanarken süre", unit: "dk", width: 2, min: 0, max: 65535) { ab($0) },
        Pid(id: 0x4E, name: "Kod silindikten sonra süre", unit: "dk", width: 2, min: 0, max: 65535) { ab($0) },
        Pid(id: 0x52, name: "Etanol oranı", unit: "%", width: 1) { pct($0) },
        Pid(id: 0x59, name: "Yakıt rayı basıncı (mutlak)", unit: "kPa", width: 2, min: 0, max: 655350) { ab($0) * 10 },
        Pid(id: 0x5A, name: "Bağıl gaz pedalı", unit: "%", width: 1) { pct($0) },
        Pid(id: 0x5B, name: "Hibrit batarya ömrü", unit: "%", width: 1) { pct($0) },
        Pid(id: 0x5C, name: "Motor yağı sıcaklığı", unit: "°C", width: 1, min: -40, max: 160) { temp($0) },
        Pid(id: 0x5D, name: "Enjeksiyon zamanlaması", unit: "°", width: 2, min: -210, max: 302, decimals: 1) { ab($0) / 128 - 210 },
        Pid(id: 0x5E, name: "Yakıt tüketimi", unit: "L/sa", width: 2, min: 0, max: 30, decimals: 2) { ab($0) / 20 },
        Pid(id: 0x61, name: "Sürücü tork talebi", unit: "%", width: 1, min: -125, max: 130) { Double($0[0]) - 125 },
        Pid(id: 0x62, name: "Gerçek motor torku", unit: "%", width: 1, min: -125, max: 130) { Double($0[0]) - 125 },
        Pid(id: 0x63, name: "Referans motor torku", unit: "Nm", width: 2, min: 0, max: 65535) { ab($0) },
    ]

    static let byId: [Int: Pid] = Dictionary(uniqueKeysWithValues: all.map { ($0.id, $0) })

    /// Gösterge ekranının her turda okuduğu hızlı değerler.
    static let fast = [RPM, SPEED, THROTTLE, LOAD]
    /// Daha seyrek okunanlar (gösterge kutucukları).
    static let slow = [COOLANT, INTAKE, FUEL_LEVEL, MODULE_V, OIL, MAP, FUEL_RATE, AMBIENT, MAF, TIMING]

    static func format(_ pid: Pid, _ v: Double) -> String { Fmt.num(v, pid.decimals) }
}

/// ELM327 yanıtlarını çözen saf fonksiyonlar (Android'deki Elm nesnesinin birebir karşılığı).
enum Elm {
    static func lines(_ reply: String) -> [String] {
        reply.uppercased()
            .components(separatedBy: CharacterSet(charactersIn: "\r\n"))
            .map { l -> String in
                var s = l.replacingOccurrences(of: "SEARCHING...", with: "")
                s = s.replacingOccurrences(of: "BUSINIT:...OK", with: "")
                s = s.replacingOccurrences(of: "BUSINIT:", with: "")
                s = s.replacingOccurrences(of: ">", with: "")
                return s.filter { !$0.isWhitespace }
            }
            .filter { !$0.isEmpty }
    }

    static func isError(_ reply: String) -> Bool {
        let t = reply.uppercased().filter { !$0.isWhitespace && $0 != ">" }
        if t.isEmpty { return true }
        return ["NODATA", "UNABLETOCONNECT", "CANERROR", "BUSERROR", "STOPPED", "ERROR", "?",
                "BUFFERFULL", "BUSBUSY", "FBERROR", "DATAERROR"].contains { t.contains($0) }
    }

    private static func hexBytes(_ s: Substring, count: Int) -> [Int]? {
        var out: [Int] = []
        var i = s.startIndex
        for _ in 0..<count {
            guard let j = s.index(i, offsetBy: 2, limitedBy: s.endIndex), let v = Int(s[i..<j], radix: 16) else { return nil }
            out.append(v); i = j
        }
        return out
    }

    /// "41 0C 1A F8" -> [0x1A, 0xF8]
    static func mode01(_ reply: String, pid: Int, width: Int) -> [Int]? {
        let head = String(format: "41%02X", pid)
        for raw in lines(reply) {
            var line = Substring(raw)
            if raw.count > 2, raw[raw.index(after: raw.startIndex)] == ":" { line = raw.dropFirst(2) }
            guard line.hasPrefix(head), line.count >= 4 + width * 2 else { continue }
            return hexBytes(line.dropFirst(4), count: width)
        }
        return nil
    }

    static func supports(_ mask: [Int]?, _ offset: Int) -> Bool {
        guard let m = mask, m.count == 4, (1...32).contains(offset) else { return false }
        let bit = offset - 1
        return m[bit / 8] & (128 >> (bit % 8)) != 0
    }

    static func protocolNumber(_ reply: String) -> Int? {
        var v = reply.uppercased().filter { "0123456789ABC".contains($0) }
        if v.count > 1 && v.hasPrefix("A") { v.removeFirst() }
        return v.last.flatMap { Int(String($0), radix: 16) }
    }

    static func isCan(_ p: Int?) -> Bool { p.map { (6...9).contains($0) } ?? false }

    static let protocols: [(Int, String)] = [
        (0, "Otomatik"), (6, "ISO 15765-4 CAN (11 bit, 500k)"), (7, "ISO 15765-4 CAN (29 bit, 500k)"),
        (8, "ISO 15765-4 CAN (11 bit, 250k)"), (9, "ISO 15765-4 CAN (29 bit, 250k)"),
        (5, "ISO 14230-4 KWP (hızlı)"), (4, "ISO 14230-4 KWP (5 baud)"), (3, "ISO 9141-2"),
        (1, "SAE J1850 PWM"), (2, "SAE J1850 VPW"),
    ]
    static func protocolName(_ p: Int?) -> String {
        guard let p else { return "?" }
        return protocols.first { $0.0 == p }?.1 ?? "Protokol \(p)"
    }

    static func joined(_ reply: String) -> [String] {
        var rows: [String] = []
        var frames = ""
        for line in lines(reply) {
            if line.count >= 2, line[line.index(after: line.startIndex)] == ":",
               line.first.map({ $0.isHexDigit }) == true {
                frames += line.dropFirst(2)
            } else if line.count == 3, line.allSatisfy({ $0.isHexDigit }) {
                continue
            } else { rows.append(line) }
        }
        if !frames.isEmpty { rows.insert(frames, at: 0) }
        return rows
    }

    /// Mod 03 / 07 / 0A arıza kodları. Anlaşılamazsa nil.
    static func troubleCodes(_ reply: String, can: Bool, mode: Int) -> [String]? {
        let head = String(format: "%02X", 0x40 + mode)
        var codes: [String] = []
        var understood = reply.uppercased().filter { !$0.isWhitespace }.contains("NODATA")
        for line in joined(reply) {
            guard line.hasPrefix(head), line.allSatisfy({ $0.isHexDigit }) else { continue }
            understood = true
            let chars = Array(line)
            var start = 2
            var end = chars.count
            if can {
                guard chars.count >= 4, let n = Int(String(chars[2...3]), radix: 16) else { continue }
                start = 4
                end = min(end, start + n * 4)
            }
            var i = start
            while i + 4 <= end {
                if let a = Int(String(chars[i..<i + 2]), radix: 16), let b = Int(String(chars[i + 2..<i + 4]), radix: 16),
                   let c = decode(a, b), !codes.contains(c) { codes.append(c) }
                i += 4
            }
        }
        return understood ? codes : nil
    }

    static func decode(_ a: Int, _ b: Int) -> String? {
        if a == 0 && b == 0 { return nil }
        let sys = Array("PCBU")[(a >> 6) & 3]
        return String(format: "%@%d%X%02X", String(sys), (a >> 4) & 3, a & 0xF, b)
    }

    static func vin(_ reply: String) -> String? {
        var bytes = ""
        for line in joined(reply) {
            guard let r = line.range(of: "4902"), line.allSatisfy({ $0.isHexDigit }) else { continue }
            let start = line.index(r.lowerBound, offsetBy: min(6, line.distance(from: r.lowerBound, to: line.endIndex)))
            bytes += line[start...]
        }
        var text = ""
        let arr = Array(bytes)
        var i = 0
        while i + 2 <= arr.count {
            if let c = Int(String(arr[i..<i + 2]), radix: 16), (0x30...0x5A).contains(c) {
                text.append(Character(UnicodeScalar(c)!))
            }
            i += 2
        }
        return text.count >= 17 ? String(text.suffix(17)) : nil
    }

    static func voltage(_ reply: String) -> Double? {
        guard let r = reply.range(of: #"(\d{1,2}[.,]\d)\s*V"#, options: [.regularExpression, .caseInsensitive]) else { return nil }
        let s = reply[r].replacingOccurrences(of: ",", with: ".").filter { "0123456789.".contains($0) }
        return Double(s)
    }

    static func cleared(_ reply: String) -> Bool { reply.uppercased().filter { !$0.isWhitespace }.contains("44") }
}

/// Arıza kodunun genel açıklaması.
enum DtcInfo {
    static let known: [String: String] = [
        "P0100": "Hava akış (MAF) devresi arızası", "P0101": "MAF sensörü aralık/performans",
        "P0105": "Manifold basınç (MAP) devresi", "P0106": "MAP sensörü aralık/performans",
        "P0110": "Emme havası sıcaklık sensörü devresi", "P0115": "Soğutma suyu sıcaklık sensörü devresi",
        "P0120": "Gaz kelebeği konum sensörü devresi", "P0130": "O₂ sensörü devresi (B1S1)",
        "P0133": "O₂ sensörü yavaş tepki (B1S1)", "P0171": "Karışım çok fakir (B1)", "P0172": "Karışım çok zengin (B1)",
        "P0200": "Enjektör devresi", "P0234": "Turbo aşırı basınç", "P0299": "Turbo düşük basınç",
        "P0300": "Rastgele/çoklu silindir ateşleme hatası", "P0301": "1. silindir ateşleme hatası",
        "P0302": "2. silindir ateşleme hatası", "P0303": "3. silindir ateşleme hatası", "P0304": "4. silindir ateşleme hatası",
        "P0335": "Krank mili konum sensörü devresi", "P0340": "Eksantrik mili konum sensörü devresi",
        "P0380": "Kızdırma bujisi devresi", "P0400": "EGR akış arızası", "P0401": "EGR akışı yetersiz",
        "P0420": "Katalizör verimi eşiğin altında (B1)", "P0440": "Buharlaşma sistemi arızası",
        "P0500": "Araç hız sensörü", "P0505": "Rölanti kontrol sistemi", "P0562": "Sistem voltajı düşük",
        "P0563": "Sistem voltajı yüksek", "P0600": "Seri iletişim bağlantısı", "P0700": "Şanzıman kontrol sistemi",
        "P2002": "Partikül filtresi (DPF) verimi düşük", "P2463": "DPF is birikimi", "P242F": "DPF kül birikimi",
        "P0087": "Yakıt rayı basıncı çok düşük", "P0088": "Yakıt rayı basıncı çok yüksek", "P0093": "Yakıt kaçağı",
    ]

    static func describe(_ code: String) -> String {
        if let d = known[code] { return d }
        let sys: String
        switch code.first {
        case "P": sys = "Motor / şanzıman"
        case "C": sys = "Şasi (fren, direksiyon, süspansiyon)"
        case "B": sys = "Gövde (airbag, klima, kapılar)"
        case "U": sys = "Ağ / modüller arası iletişim"
        default: sys = "Bilinmeyen sistem"
        }
        let generic = code.dropFirst().first == "0" || code.dropFirst().first == "2"
        return sys + (generic ? " · standart kod" : " · üreticiye özel kod")
    }
}
