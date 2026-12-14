import Foundation
import SwiftUI

enum ObdConn: Equatable { case idle, connecting, connected, failed }

enum LinkKind: String, CaseIterable, Identifiable {
    case ble, wifi, demo
    var id: String { rawValue }
    var title: String {
        switch self {
        case .ble: return "Bluetooth LE"
        case .wifi: return "Wi-Fi"
        case .demo: return "Demo"
        }
    }
}

/// OBD-II oturumu: bağlanır, desteklenen PID'leri bulur, canlı değerleri ve arıza kodlarını okur.
/// HUD de aynı motoru kullanır (devir, su sıcaklığı vb. göstergeler).
final class ObdEngine: ObservableObject {
    static let shared = ObdEngine()

    @Published var conn: ObdConn = .idle
    @Published var message = ""
    @Published var elm = ""
    @Published var protocolName = ""
    @Published var linkLabel = ""
    @Published var supported: [Int] = []
    @Published var values: [Int: Double] = [:]
    @Published var history: [Int: [Double]] = [:]
    @Published var vin: String?
    @Published var voltage: Double?
    @Published var milOn: Bool?
    @Published var stored: [String] = []
    @Published var pending: [String] = []
    @Published var permanent: [String] = []
    @Published var codesRead = false
    @Published var busy: String?
    @Published var clearResult: String?

    // Ayarlar
    private static let d = UserDefaults.standard
    @Published var kind: LinkKind = LinkKind(rawValue: ObdEngine.d.string(forKey: "obd.kind") ?? "") ?? .ble {
        didSet { Self.d.set(kind.rawValue, forKey: "obd.kind") }
    }
    @Published var wifiHost = ObdEngine.d.string(forKey: "obd.host") ?? "192.168.0.10" {
        didSet { Self.d.set(wifiHost, forKey: "obd.host") }
    }
    @Published var wifiPort = (ObdEngine.d.object(forKey: "obd.port") as? Int) ?? 35000 {
        didSet { Self.d.set(wifiPort, forKey: "obd.port") }
    }
    /// 6 = CAN 11 bit 500k. Berlingo gibi PSA araçlarında otomatik tarama (ATSP0) lambaları yakabildiği için varsayılan sabit.
    @Published var protocolNo = (ObdEngine.d.object(forKey: "obd.protocol") as? Int) ?? 6 {
        didSet { Self.d.set(protocolNo, forKey: "obd.protocol") }
    }
    @Published var lastBle = ObdEngine.d.string(forKey: "obd.ble") ?? "" {
        didSet { Self.d.set(lastBle, forKey: "obd.ble") }
    }

    /// Canlı sekmesi açıkken okunacak ek PID'ler.
    var livePids: Set<Int> = []

    private var task: Task<Void, Never>?
    private var transport: ObdTransport?
    private var wantScan = false
    private var wantClear = false
    private var can = true

    var isConnected: Bool { conn == .connected }
    func value(_ pid: Int) -> Double? { isConnected ? values[pid] : nil }

    func connect(bleId: UUID? = nil) {
        disconnect()
        let t: ObdTransport
        switch kind {
        case .ble:
            guard let id = bleId ?? UUID(uuidString: lastBle) else { message = "Önce bir BLE adaptör seç."; conn = .failed; return }
            lastBle = id.uuidString
            t = BleTransport(target: id)
        case .wifi:
            t = WifiTransport(host: wifiHost, port: UInt16(clamping: wifiPort))
        case .demo:
            t = DemoTransport()
        }
        transport = t
        conn = .connecting
        message = "Bağlanıyor…"
        clearResult = nil
        let proto = kind == .demo ? 6 : protocolNo
        task = Task.detached(priority: .userInitiated) { [weak self] in
            await self?.run(t, protocol: proto)
        }
    }

    func disconnect() {
        task?.cancel()
        task = nil
        transport?.close()
        transport = nil
        if conn != .failed { conn = .idle }
        values = [:]
        history = [:]
    }

    func scanCodes() { wantScan = true; busy = "Arıza kodları okunuyor…" }
    func clearCodes() { wantClear = true; busy = "Arıza kodları siliniyor…" }

    // MARK: - Oturum


    private func ui(_ f: @escaping (ObdEngine) -> Void) async {
        await MainActor.run { f(self) }
    }

    private func cmd(_ t: ObdTransport, _ c: String, _ timeout: TimeInterval = 4) async throws -> String {
        try Task.checkCancellation()
        return try await t.command(c, timeout: timeout)
    }

    private func mode01(_ t: ObdTransport, _ pid: Int, _ width: Int, _ timeout: TimeInterval = 4) async throws -> [Int]? {
        Elm.mode01(try await cmd(t, String(format: "01%02X", pid), timeout), pid: pid, width: width)
    }

    private func run(_ t: ObdTransport, protocol proto: Int) async {
        do {
            try await t.open()
            await ui { $0.linkLabel = t.label; $0.message = "ELM327 başlatılıyor…" }
            var id = try await cmd(t, "ATZ", 5)
            try await Task.sleep(nanoseconds: 300_000_000)
            if !id.uppercased().contains("ELM") { id = try await cmd(t, "ATI", 3) }
            if !id.uppercased().contains("ELM") {
                let ok = try await cmd(t, "AT", 3)
                if !ok.uppercased().contains("OK") { throw ObdError("Cihaz ELM327 komutlarına yanıt vermiyor.") }
            }
            let elm = id.components(separatedBy: CharacterSet(charactersIn: "\r\n")).map { $0.trimmingCharacters(in: .whitespaces) }
                .last { $0.uppercased().contains("ELM") } ?? "ELM327"
            for c in ["ATE0", "ATL0", "ATS0", "ATH0"] { _ = try await cmd(t, c, 3) }
            _ = try await cmd(t, (1...9).contains(proto) ? "ATSP\(proto)" : "ATSP0", 3)
            await ui { $0.elm = elm; $0.message = "Araç protokolü aranıyor (kontak açık olmalı)…" }

            var mask0 = try await mode01(t, 0x00, 4, 15)
            if mask0 == nil {
                try await Task.sleep(nanoseconds: 1_000_000_000)
                mask0 = try await mode01(t, 0x00, 4, 15)
            }
            guard mask0 != nil else {
                throw ObdError("Motor beyninden yanıt gelmedi. Kontağı açıp tekrar dene. Olmazsa protokolü değiştir (çoğu araç için CAN 11 bit 500k).")
            }
            _ = try await cmd(t, "ATAT2", 2)
            let pn = Elm.protocolNumber(try await cmd(t, "ATDPN", 2)) ?? proto
            can = Elm.isCan(pn)

            var masks: [[Int]?] = [mask0, nil, nil, nil]
            for page in 1...3 {
                guard Elm.supports(masks[page - 1], 32) else { break }
                masks[page] = try await mode01(t, page * 0x20, 4)
            }
            func supports(_ pid: Int) -> Bool {
                if pid == 0 { return true }
                let page = (pid - 1) / 32
                return page < 4 && Elm.supports(masks[page], pid - page * 32)
            }
            let sup = (1...0x80).filter { $0 % 0x20 != 0 && supports($0) }
            await ui {
                $0.protocolName = Elm.protocolName(pn)
                $0.supported = sup
                $0.message = "Araç bilgileri okunuyor…"
            }
            let vin = Elm.vin(try await cmd(t, "0902", 6))
            await ui { $0.vin = vin; $0.conn = .connected; $0.message = "" }
            try await readStatus(t, supports(0x01))
            try await readCodes(t)

            var lastSlow = Date.distantPast
            var lastVolt = Date.distantPast
            var slowIndex = 0
            while !Task.isCancelled {
                if wantClear {
                    wantClear = false
                    let ok = Elm.cleared(try await cmd(t, "04", 8))
                    await ui { $0.clearResult = ok ? "Arıza kodları silindi." : "Silme başarısız. Motor kapalı, kontak açık olmalı." }
                    try await Task.sleep(nanoseconds: 500_000_000)
                    try await readStatus(t, supports(0x01))
                    try await readCodes(t)
                }
                if wantScan {
                    wantScan = false
                    try await readStatus(t, supports(0x01))
                    try await readCodes(t)
                }

                for pid in Pids.fast where sup.contains(pid) {
                    try await read(t, pid)
                    try await Task.sleep(nanoseconds: 50_000_000)
                }
                let now = Date()
                if now.timeIntervalSince(lastSlow) > 1.5 {
                    lastSlow = now
                    var extra = Pids.slow.filter { sup.contains($0) }
                    extra += livePids.filter { sup.contains($0) && !Pids.fast.contains($0) && !Pids.slow.contains($0) }.sorted()
                    if !extra.isEmpty {
                        // her turda en fazla 4 tane, sırayla
                        for _ in 0..<min(4, extra.count) {
                            slowIndex = (slowIndex + 1) % extra.count
                            try await read(t, extra[slowIndex])
                            try await Task.sleep(nanoseconds: 50_000_000)
                        }
                    }
                }
                if now.timeIntervalSince(lastVolt) > 5 {
                    lastVolt = now
                    if let v = Elm.voltage(try await cmd(t, "ATRV", 2)) { await ui { $0.voltage = v } }
                }
                try await Task.sleep(nanoseconds: 60_000_000)
            }
        } catch is CancellationError {
            // kullanıcı ayrıldı
        } catch {
            t.close()
            let msg = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
            await ui { $0.conn = .failed; $0.message = msg; $0.busy = nil }
        }
    }

    private func read(_ t: ObdTransport, _ pid: Int) async throws {
        guard let p = Pids.byId[pid] else { return }
        guard let raw = try await mode01(t, pid, p.width) else { return }
        let v = p.calc(raw)
        await ui {
            $0.values[pid] = v
            var h = $0.history[pid] ?? []
            h.append(v)
            if h.count > 120 { h.removeFirst(h.count - 120) }
            $0.history[pid] = h
        }
    }

    private func readStatus(_ t: ObdTransport, _ ok: Bool) async throws {
        guard ok, let s = try await mode01(t, 0x01, 4) else { return }
        await ui { $0.milOn = s[0] & 0x80 != 0 }
    }

    private func readCodes(_ t: ObdTransport) async throws {
        await ui { $0.busy = "Arıza kodları okunuyor…" }
        let s = Elm.troubleCodes(try await cmd(t, "03", 6), can: can, mode: 3) ?? []
        let p = Elm.troubleCodes(try await cmd(t, "07", 6), can: can, mode: 7) ?? []
        let k = Elm.troubleCodes(try await cmd(t, "0A", 6), can: can, mode: 0x0A) ?? []
        await ui { $0.stored = s; $0.pending = p; $0.permanent = k; $0.codesRead = true; $0.busy = nil }
    }
}

/// Araç olmadan denemek için sahte ELM327.
final class DemoTransport: ObdTransport {
    let label = "Demo araç"
    private var t0 = Date()
    private var cleared = false
    private let pids: Set<Int> = [0x01, 0x04, 0x05, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x1F, 0x2F, 0x33, 0x42, 0x46, 0x5C, 0x5E]

    func open() async throws { try await Task.sleep(nanoseconds: 400_000_000) }
    func close() {}

    private func mask(_ page: Int) -> String {
        var b = [0, 0, 0, 0]
        for off in 1...32 {
            let pid = page * 0x20 + off
            if pids.contains(pid) || (off == 32 && page < 2) { b[(off - 1) / 8] |= 128 >> ((off - 1) % 8) }
        }
        return String(format: "41%02X%02X%02X%02X%02X", page * 0x20, b[0], b[1], b[2], b[3])
    }

    func command(_ c: String, timeout: TimeInterval) async throws -> String {
        try await Task.sleep(nanoseconds: 25_000_000)
        let s = c.uppercased()
        if s == "ATZ" || s == "ATI" { return "ELM327 v1.5 (Demo)" }
        if s == "ATRV" { return String(format: "%.1fV", 13.8 + sin(Date().timeIntervalSince(t0) / 7) * 0.3) }
        if s == "ATDPN" { return "A6" }
        if s.hasPrefix("AT") { return "OK" }
        if s == "0902" { return "014\n0:490201564631\n1:4B39484D4B364D\n2:4A353836373834" }
        if s == "03" { return cleared ? "4300" : "43020133" + "0420" }
        if s == "07" { return "4700" }
        if s == "0A" { return "4A00" }
        if s == "04" { cleared = true; return "44" }
        guard s.hasPrefix("01"), s.count == 4, let pid = Int(s.dropFirst(2), radix: 16) else { return "NO DATA" }
        if pid % 0x20 == 0 { return mask(pid / 0x20) }
        guard pids.contains(pid) else { return "NO DATA" }
        let e = Date().timeIntervalSince(t0)
        let wave = (sin(e / 3) + 1) / 2 // 0..1
        func b1(_ v: Double) -> String { String(format: "41%02X%02X", pid, Int(max(0, min(255, v)))) }
        func b2(_ v: Double) -> String { let x = Int(max(0, min(65535, v))); return String(format: "41%02X%02X%02X", pid, x >> 8, x & 0xFF) }
        switch pid {
        case 0x01: return String(format: "4101%02X076500", cleared ? 0 : 0x82)
        case 0x0C: return b2((850 + wave * 2800) * 4)
        case 0x0D: return b1(20 + wave * 70)
        case 0x11: return b1((12 + wave * 60) * 2.55)
        case 0x04: return b1((20 + wave * 55) * 2.55)
        case 0x05: return b1(min(90, 40 + e / 4) + 40)
        case 0x0F: return b1(28 + 40)
        case 0x0B: return b1(35 + wave * 120)
        case 0x0E: return b1((8 + wave * 20 + 64) * 2)
        case 0x10: return b2((3 + wave * 30) * 100)
        case 0x1F: return b2(e)
        case 0x2F: return b1(62 * 2.55)
        case 0x33: return b1(101)
        case 0x42: return b2(13900 + wave * 300)
        case 0x46: return b1(14 + 40)
        case 0x5C: return b1(min(95, 35 + e / 5) + 40)
        case 0x5E: return b2((0.8 + wave * 9) * 20)
        default: return "NO DATA"
        }
    }
}
