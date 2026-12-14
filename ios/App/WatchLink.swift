import CoreBluetooth
import Foundation

/// Saatteki SaatKöprü servisine Bluetooth LE ile bağlanır.
/// Saat iPhone'a zaten bağlı (bildirimler için); bu sınıf aynı bağlantıyı bulup kullanır.
final class WatchLink: NSObject, ObservableObject, CBCentralManagerDelegate, CBPeripheralDelegate {

    static let service = CBUUID(string: "5A7C0001-8E2B-4C1D-9F3A-6B5D2E1F0A01")
    static let toPhone = CBUUID(string: "5A7C0002-8E2B-4C1D-9F3A-6B5D2E1F0A01")
    static let toWatch = CBUUID(string: "5A7C0003-8E2B-4C1D-9F3A-6B5D2E1F0A01")

    @Published private(set) var status = "Başlatılıyor"
    @Published private(set) var connected = false
    @Published private(set) var watchName: String?

    var onMessage: (([String: Any]) -> Void)?
    var onConnected: (() -> Void)?

    private var central: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var writeCharacteristic: CBCharacteristic?
    private var inbox = Data()
    private var outbox: [Data] = []
    private var writing = false
    private var retryTimer: Timer?

    private let savedKey = "watchIdentifier"

    override init() {
        super.init()
        central = CBCentralManager(
            delegate: self, queue: .main,
            options: [CBCentralManagerOptionRestoreIdentifierKey: "saatkopru"]
        )
    }

    // MARK: Bulma

    func findWatch() {
        guard central.state == .poweredOn else { return }
        if let p = peripheral {
            if p.state == .connected {
                if writeCharacteristic == nil { p.discoverServices([Self.service]) }
                return
            }
            if p.state == .disconnected { central.connect(p) }
        }
        var candidates = central.retrieveConnectedPeripherals(withServices: [Self.service])
        if candidates.isEmpty, let id = UserDefaults.standard.string(forKey: savedKey).flatMap(UUID.init) {
            candidates = central.retrievePeripherals(withIdentifiers: [id])
        }
        if let p = candidates.first, p != peripheral {
            use(p)
        } else if peripheral == nil {
            status = "Saat bulunamadı. Saatte SaatKöprü açık ve iPhone'a bağlı mı?"
            if !central.isScanning { central.scanForPeripherals(withServices: [Self.service]) }
        }
        scheduleRetry()
    }

    private func use(_ p: CBPeripheral) {
        peripheral = p
        p.delegate = self
        watchName = p.name
        status = "Saate bağlanılıyor…"
        central.stopScan()
        central.connect(p)
    }

    private func scheduleRetry() {
        retryTimer?.invalidate()
        guard !connected else { return }
        retryTimer = Timer.scheduledTimer(withTimeInterval: 5, repeats: false) { [weak self] _ in self?.findWatch() }
    }

    // MARK: CBCentralManagerDelegate

    func centralManager(_ central: CBCentralManager, willRestoreState dict: [String: Any]) {
        if let p = (dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral])?.first {
            peripheral = p
            p.delegate = self
        }
    }

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn: findWatch()
        case .unauthorized: status = "Bluetooth izni yok (Ayarlar > SaatKöprü)"
        default: status = "Bluetooth kapalı"
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover p: CBPeripheral, advertisementData: [String: Any], rssi RSSI: NSNumber) {
        use(p)
    }

    func centralManager(_ central: CBCentralManager, didConnect p: CBPeripheral) {
        UserDefaults.standard.set(p.identifier.uuidString, forKey: savedKey)
        status = "Servis aranıyor…"
        p.discoverServices([Self.service])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) {
        status = "Bağlanamadı, yeniden deneniyor"
        scheduleRetry()
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral p: CBPeripheral, error: Error?) {
        connected = false
        writeCharacteristic = nil
        outbox.removeAll()
        writing = false
        inbox.removeAll()
        status = "Saat bağlantısı koptu, bekleniyor"
        // Bekleyen bağlantı: saat geri gelince iOS uygulamayı arka planda uyandırır
        central.connect(p)
        scheduleRetry()
    }

    // MARK: CBPeripheralDelegate

    func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        guard let s = p.services?.first(where: { $0.uuid == Self.service }) else {
            status = "Saatte SaatKöprü servisi yok. Saat uygulaması açık mı?"
            scheduleRetry()
            return
        }
        p.discoverCharacteristics([Self.toPhone, Self.toWatch], for: s)
    }

    func peripheral(_ p: CBPeripheral, didModifyServices invalidatedServices: [CBService]) {
        connected = false
        writeCharacteristic = nil
        p.discoverServices([Self.service])
    }

    func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor s: CBService, error: Error?) {
        for c in s.characteristics ?? [] {
            if c.uuid == Self.toWatch { writeCharacteristic = c }
            if c.uuid == Self.toPhone { p.setNotifyValue(true, for: c) }
        }
    }

    func peripheral(_ p: CBPeripheral, didUpdateNotificationStateFor c: CBCharacteristic, error: Error?) {
        guard c.uuid == Self.toPhone, c.isNotifying, error == nil else {
            status = "Abonelik başarısız: \(error?.localizedDescription ?? "")"
            return
        }
        connected = true
        watchName = p.name
        status = "Bağlı"
        retryTimer?.invalidate()
        onConnected?()
    }

    func peripheral(_ p: CBPeripheral, didUpdateValueFor c: CBCharacteristic, error: Error?) {
        guard c.uuid == Self.toPhone, let value = c.value, !value.isEmpty else { return }
        // İlk bayt 1 ise son parça
        inbox.append(value.dropFirst())
        if value.first == 1 {
            let data = inbox
            inbox.removeAll()
            if let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                onMessage?(json)
            }
        }
    }

    func peripheral(_ p: CBPeripheral, didWriteValueFor c: CBCharacteristic, error: Error?) {
        writing = false
        sendNext()
    }

    // MARK: Gönderme

    func send(_ message: [String: Any]) {
        guard connected, let p = peripheral,
              let data = try? JSONSerialization.data(withJSONObject: message) else { return }
        let size = max(19, p.maximumWriteValueLength(for: .withoutResponse) - 1)
        var i = 0
        while i < data.count {
            let end = min(data.count, i + size)
            var packet = Data([end == data.count ? 1 : 0])
            packet.append(data.subdata(in: i..<end))
            outbox.append(packet)
            i = end
        }
        sendNext()
    }

    private func sendNext() {
        guard !writing, let p = peripheral, let c = writeCharacteristic, !outbox.isEmpty else { return }
        writing = true
        p.writeValue(outbox.removeFirst(), for: c, type: .withResponse)
    }
}
