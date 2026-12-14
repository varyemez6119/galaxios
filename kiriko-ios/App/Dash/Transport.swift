import Foundation
import CoreBluetooth
import Network

struct ObdError: LocalizedError {
    let message: String
    init(_ m: String) { message = m }
    var errorDescription: String? { message }
}

/// ELM327'ye komut gönderip ">" istemine kadar yanıtı bekleyen bağlantı.
protocol ObdTransport: AnyObject {
    var label: String { get }
    func open() async throws
    func close()
    func command(_ cmd: String, timeout: TimeInterval) async throws -> String
}

/// Gelen baytları biriktirip ">" gelince bekleyen komuta teslim eder.
final class PromptBuffer {
    private let lock = NSLock()
    private var buffer = ""
    private var waiter: CheckedContinuation<String, Error>?

    func reset() {
        lock.lock(); buffer = ""; lock.unlock()
    }

    func feed(_ data: Data) {
        let s = String(decoding: data, as: UTF8.self)
        lock.lock()
        buffer += s
        var done: (CheckedContinuation<String, Error>, String)?
        if buffer.contains(">"), let w = waiter {
            let reply = buffer.components(separatedBy: ">").first ?? buffer
            buffer = ""
            waiter = nil
            done = (w, reply)
        }
        lock.unlock()
        if let (w, r) = done { w.resume(returning: r) }
    }

    func fail(_ e: Error) {
        lock.lock(); let w = waiter; waiter = nil; lock.unlock()
        w?.resume(throwing: e)
    }

    func wait(timeout: TimeInterval, send: @escaping () -> Void) async throws -> String {
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<String, Error>) in
            lock.lock()
            buffer = ""
            waiter = c
            lock.unlock()
            send()
            DispatchQueue.global().asyncAfter(deadline: .now() + timeout) { [weak self] in
                guard let self else { return }
                self.lock.lock()
                let w = self.waiter
                let partial = self.buffer
                self.waiter = nil
                self.lock.unlock()
                // Zaman aşımında elimizdekini (ör. "NO DATA" yarım) döndür
                w?.resume(returning: partial)
            }
        }
    }
}

// MARK: - Wi-Fi (TCP)

final class WifiTransport: ObdTransport {
    let host: String
    let port: UInt16
    var label: String { "Wi-Fi \(host):\(port)" }
    private var conn: NWConnection?
    private let buf = PromptBuffer()
    private let queue = DispatchQueue(label: "obd.wifi")

    init(host: String, port: UInt16) { self.host = host; self.port = port }

    func open() async throws {
        let c = NWConnection(host: NWEndpoint.Host(host), port: NWEndpoint.Port(rawValue: port) ?? 35000, using: .tcp)
        conn = c
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            var resumed = false
            let lock = NSLock()
            func finish(_ e: Error?) {
                lock.lock(); defer { lock.unlock() }
                if resumed { return }
                resumed = true
                if let e { cont.resume(throwing: e) } else { cont.resume() }
            }
            c.stateUpdateHandler = { [weak self] st in
                switch st {
                case .ready: finish(nil)
                case .failed(let e): finish(ObdError("Wi-Fi bağlantısı kurulamadı: \(e.localizedDescription)")); self?.buf.fail(e)
                case .waiting(let e): finish(ObdError("Adaptöre ulaşılamadı. Telefon adaptörün Wi-Fi ağına bağlı mı? (\(e.localizedDescription))"))
                case .cancelled: self?.buf.fail(ObdError("Bağlantı kapandı"))
                default: break
                }
            }
            c.start(queue: queue)
            queue.asyncAfter(deadline: .now() + 8) { finish(ObdError("Wi-Fi adaptörü yanıt vermedi.")) }
        }
        receive()
    }

    private func receive() {
        conn?.receive(minimumIncompleteLength: 1, maximumLength: 4096) { [weak self] data, _, done, err in
            guard let self else { return }
            if let d = data, !d.isEmpty { self.buf.feed(d) }
            if let err { self.buf.fail(err); return }
            if done { self.buf.fail(ObdError("Adaptör bağlantıyı kapattı")); return }
            self.receive()
        }
    }

    func close() { conn?.cancel(); conn = nil }

    func command(_ cmd: String, timeout: TimeInterval) async throws -> String {
        guard let c = conn else { throw ObdError("Bağlı değil") }
        return try await buf.wait(timeout: timeout) {
            c.send(content: (cmd + "\r").data(using: .ascii), completion: .contentProcessed { _ in })
        }
    }
}

// MARK: - Bluetooth LE

struct BleDevice: Identifiable, Hashable {
    let id: UUID
    let name: String
    let rssi: Int
}

/// BLE ELM327 (Vgate iCar Pro BLE, Veepeak BLE, OBDLink CX vb.).
/// FFE0 / FFF0 / Nordic UART servislerini dener. Klasik Bluetooth (SPP) adaptörler iPhone'da çalışmaz.
final class BleTransport: NSObject, ObdTransport, CBCentralManagerDelegate, CBPeripheralDelegate {
    static let services = [CBUUID(string: "FFE0"), CBUUID(string: "FFF0"), CBUUID(string: "6E400001-B5A3-F393-E0A9-E50E24DCCA9E")]

    private(set) var label = "BLE"
    private let queue = DispatchQueue(label: "obd.ble")
    private var central: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var tx: CBCharacteristic?
    private var rx: CBCharacteristic?
    private let buf = PromptBuffer()
    private var openCont: CheckedContinuation<Void, Error>?
    private var poweredCont: CheckedContinuation<Void, Error>?
    private let targetId: UUID

    /// Tarama için (bağlanmadan cihaz listesi).
    var onDiscover: ((BleDevice) -> Void)?

    init(target: UUID) {
        targetId = target
        super.init()
        central = CBCentralManager(delegate: self, queue: queue)
    }

    func open() async throws {
        try await waitPowered()
        guard let p = central.retrievePeripherals(withIdentifiers: [targetId]).first else {
            throw ObdError("Seçilen BLE cihazı bulunamadı. Yeniden tara.")
        }
        peripheral = p
        label = "BLE \(p.name ?? "OBD")"
        p.delegate = self
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
            queue.async {
                self.openCont = c
                self.central.connect(p)
                self.queue.asyncAfter(deadline: .now() + 15) {
                    if let oc = self.openCont { self.openCont = nil; oc.resume(throwing: ObdError("BLE cihazı yanıt vermedi. Adaptör takılı ve kontak açık mı?")) }
                }
            }
        }
    }

    private func waitPowered() async throws {
        if central.state == .poweredOn { return }
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
            queue.async {
                if self.central.state == .poweredOn { c.resume(); return }
                self.poweredCont = c
                self.queue.asyncAfter(deadline: .now() + 5) {
                    if let pc = self.poweredCont { self.poweredCont = nil; pc.resume(throwing: ObdError("Bluetooth kapalı veya izin verilmedi.")) }
                }
            }
        }
    }

    func close() {
        if let p = peripheral { central.cancelPeripheralConnection(p) }
        peripheral = nil
    }

    func command(_ cmd: String, timeout: TimeInterval) async throws -> String {
        guard let p = peripheral, let tx else { throw ObdError("Bağlı değil") }
        let data = Data((cmd + "\r").utf8)
        let type: CBCharacteristicWriteType = tx.properties.contains(.write) ? .withResponse : .withoutResponse
        return try await buf.wait(timeout: timeout) {
            self.queue.async {
                var i = 0
                while i < data.count {
                    let chunk = data.subdata(in: i..<min(i + 20, data.count))
                    p.writeValue(chunk, for: tx, type: type)
                    i += 20
                }
            }
        }
    }

    // MARK: CBCentralManagerDelegate

    func centralManagerDidUpdateState(_ c: CBCentralManager) {
        if c.state == .poweredOn, let pc = poweredCont { poweredCont = nil; pc.resume() }
    }

    func centralManager(_ c: CBCentralManager, didConnect p: CBPeripheral) {
        p.discoverServices(nil)
    }

    func centralManager(_ c: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) {
        if let oc = openCont { openCont = nil; oc.resume(throwing: ObdError("BLE bağlantısı kurulamadı.")) }
    }

    func centralManager(_ c: CBCentralManager, didDisconnectPeripheral p: CBPeripheral, error: Error?) {
        buf.fail(ObdError("BLE bağlantısı koptu"))
        if let oc = openCont { openCont = nil; oc.resume(throwing: ObdError("BLE bağlantısı koptu")) }
    }

    // MARK: CBPeripheralDelegate

    func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        guard let services = p.services, !services.isEmpty else {
            if let oc = openCont { openCont = nil; oc.resume(throwing: ObdError("Cihazda servis bulunamadı.")) }
            return
        }
        for s in services { p.discoverCharacteristics(nil, for: s) }
    }

    func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard tx == nil, let chars = service.characteristics else { return }
        let id = service.uuid.uuidString.uppercased()
        var w: CBCharacteristic?
        var r: CBCharacteristic?
        func find(_ s: String) -> CBCharacteristic? { chars.first { $0.uuid == CBUUID(string: s) } }
        if id == "FFE0" { w = find("FFE1"); r = find("FFE1") }
        else if id == "FFF0" { w = find("FFF2"); r = find("FFF1") }
        else if id.hasPrefix("6E400001") {
            w = find("6E400002-B5A3-F393-E0A9-E50E24DCCA9E"); r = find("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
        } else {
            // Bilinmeyen servis: yazılabilir + bildirimli ilk karakteristikleri dene
            w = chars.first { $0.properties.contains(.write) || $0.properties.contains(.writeWithoutResponse) }
            r = chars.first { $0.properties.contains(.notify) || $0.properties.contains(.indicate) }
            if w == nil || r == nil { return }
            // Standart GATT servislerini atla
            if id.count == 4, ["1800", "1801", "180A", "180F"].contains(id) { return }
        }
        guard let wc = w, let rc = r else { return }
        tx = wc; rx = rc
        p.setNotifyValue(true, for: rc)
    }

    func peripheral(_ p: CBPeripheral, didUpdateNotificationStateFor ch: CBCharacteristic, error: Error?) {
        guard ch == rx else { return }
        if let error {
            if let oc = openCont { openCont = nil; oc.resume(throwing: ObdError("BLE bildirimi açılamadı: \(error.localizedDescription)")) }
            return
        }
        if let oc = openCont { openCont = nil; oc.resume() }
    }

    func peripheral(_ p: CBPeripheral, didUpdateValueFor ch: CBCharacteristic, error: Error?) {
        if let d = ch.value { buf.feed(d) }
    }
}

/// Yakındaki BLE cihazlarını listeler.
final class BleScanner: NSObject, ObservableObject, CBCentralManagerDelegate {
    @Published var devices: [BleDevice] = []
    @Published var scanning = false
    @Published var state: CBManagerState = .unknown
    private var central: CBCentralManager?

    func start() {
        devices = []
        if central == nil { central = CBCentralManager(delegate: self, queue: .main) }
        if central?.state == .poweredOn { begin() }
    }

    private func begin() {
        scanning = true
        central?.scanForPeripherals(withServices: nil, options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
        DispatchQueue.main.asyncAfter(deadline: .now() + 12) { [weak self] in self?.stop() }
    }

    func stop() {
        central?.stopScan()
        scanning = false
    }

    func centralManagerDidUpdateState(_ c: CBCentralManager) {
        state = c.state
        if c.state == .poweredOn && !scanning { begin() }
    }

    func centralManager(_ c: CBCentralManager, didDiscover p: CBPeripheral, advertisementData: [String: Any], rssi: NSNumber) {
        let name = p.name ?? (advertisementData[CBAdvertisementDataLocalNameKey] as? String) ?? ""
        guard !name.isEmpty else { return }
        let d = BleDevice(id: p.identifier, name: name, rssi: rssi.intValue)
        if let i = devices.firstIndex(where: { $0.id == d.id }) { devices[i] = d } else { devices.append(d) }
        // OBD gibi görünenler en üstte
        let hint = ["OBD", "ELM", "VGATE", "VLINK", "V-LINK", "VEEPEAK", "IOS", "ICAR", "KONNWEI", "CX"]
        devices.sort { a, b in
            let ha = hint.contains { a.name.uppercased().contains($0) }
            let hb = hint.contains { b.name.uppercased().contains($0) }
            return ha != hb ? ha : a.rssi > b.rssi
        }
    }
}
