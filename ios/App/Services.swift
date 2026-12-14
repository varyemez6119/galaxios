import AudioToolbox
import CoreLocation
import Foundation
import HealthKit
import UIKit
import UserNotifications

// MARK: - Apple Sağlık

final class HealthWriter {
    private let store = HKHealthStore()
    private let heartRate = HKQuantityType.quantityType(forIdentifier: .heartRate)!
    private let steps = HKQuantityType.quantityType(forIdentifier: .stepCount)!
    private let device = HKDevice(name: "Galaxy Watch", manufacturer: "Samsung", model: "Galaxy Watch7",
                                  hardwareVersion: nil, firmwareVersion: nil, softwareVersion: nil,
                                  localIdentifier: nil, udiDeviceIdentifier: nil)

    var available: Bool { HKHealthStore.isHealthDataAvailable() }

    func requestAccess() async -> Bool {
        guard available else { return false }
        do {
            try await store.requestAuthorization(toShare: [heartRate, steps], read: [])
            return store.authorizationStatus(for: heartRate) == .sharingAuthorized
                || store.authorizationStatus(for: steps) == .sharingAuthorized
        } catch {
            return false
        }
    }

    /// hr: [[saniye, nabız]], steps: [[başlangıç, bitiş, adım]]
    func save(hr: [[Double]], steps stepRecords: [[Double]]) async -> Bool {
        guard available else { return false }
        var samples: [HKSample] = []
        let bpm = HKUnit.count().unitDivided(by: .minute())
        for r in hr where r.count >= 2 {
            let date = Date(timeIntervalSince1970: r[0])
            samples.append(HKQuantitySample(
                type: heartRate, quantity: HKQuantity(unit: bpm, doubleValue: r[1]),
                start: date, end: date, device: device,
                metadata: [HKMetadataKeySyncIdentifier: "saatkopru-hr-\(Int(r[0]))", HKMetadataKeySyncVersion: 1]
            ))
        }
        for r in stepRecords where r.count >= 3 && r[2] > 0 {
            let start = Date(timeIntervalSince1970: r[0])
            let end = max(start, Date(timeIntervalSince1970: r[1]))
            samples.append(HKQuantitySample(
                type: steps, quantity: HKQuantity(unit: .count(), doubleValue: r[2]),
                start: start, end: end, device: device,
                metadata: [HKMetadataKeySyncIdentifier: "saatkopru-st-\(Int(r[0]))-\(Int(r[1]))", HKMetadataKeySyncVersion: 1]
            ))
        }
        if samples.isEmpty { return true }
        do {
            try await store.save(samples)
            return true
        } catch {
            return false
        }
    }
}

// MARK: - Konum

final class Locator: NSObject, CLLocationManagerDelegate {
    let manager = CLLocationManager()
    private var waiting: [(CLLocation?) -> Void] = []
    var onUpdate: ((CLLocation) -> Void)?
    var onAuthorization: (() -> Void)?

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
    }

    func requestPermission() {
        switch manager.authorizationStatus {
        case .notDetermined: manager.requestWhenInUseAuthorization()
        case .authorizedWhenInUse: manager.requestAlwaysAuthorization()
        default: break
        }
    }

    /// Tek seferlik konum; alınamazsa son bilinen konum.
    func current() async -> CLLocation? {
        if let l = manager.location, l.timestamp.timeIntervalSinceNow > -600 { return l }
        return await withCheckedContinuation { cont in
            DispatchQueue.main.async {
                self.waiting.append { cont.resume(returning: $0) }
                if self.waiting.count == 1 { self.manager.requestLocation() }
            }
        }
    }

    func locationManager(_ m: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let l = locations.last else { return }
        finish(l)
        onUpdate?(l)
    }

    func locationManager(_ m: CLLocationManager, didFailWithError error: Error) {
        finish(m.location)
    }

    func locationManagerDidChangeAuthorization(_ m: CLLocationManager) {
        onAuthorization?()
    }

    private func finish(_ l: CLLocation?) {
        let w = waiting
        waiting.removeAll()
        w.forEach { $0(l) }
    }
}

// MARK: - Hava durumu (Open-Meteo, anahtar gerekmez)

struct WeatherReport {
    var city: String
    var temp: Double
    var code: Int
    var high: Double
    var low: Double
    var hourly: [(Int, Double, Int)]
    var time: Date

    var message: [String: Any] {
        ["t": "weather", "city": city, "temp": temp, "code": code, "hi": high, "lo": low,
         "hourly": hourly.map { [$0.0, $0.1, $0.2] as [Any] }]
    }

    static func text(_ code: Int) -> String {
        switch code {
        case 0: return "Açık"
        case 1: return "Az bulutlu"
        case 2: return "Parçalı bulutlu"
        case 3: return "Kapalı"
        case 45, 48: return "Sisli"
        case 51...57: return "Çisenti"
        case 61...67: return "Yağmurlu"
        case 71...77: return "Karlı"
        case 80...82: return "Sağanak"
        case 85, 86: return "Kar sağanağı"
        case 95...99: return "Fırtına"
        default: return "—"
        }
    }
}

enum WeatherService {
    static func fetch(at location: CLLocation) async throws -> WeatherReport {
        let lat = location.coordinate.latitude, lon = location.coordinate.longitude
        let url = URL(string: "https://api.open-meteo.com/v1/forecast?latitude=\(lat)&longitude=\(lon)"
            + "&current=temperature_2m,weather_code&hourly=temperature_2m,weather_code"
            + "&daily=temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=2")!
        let (data, _) = try await URLSession.shared.data(from: url)
        let json = try JSONSerialization.jsonObject(with: data) as? [String: Any] ?? [:]
        let current = json["current"] as? [String: Any] ?? [:]
        let daily = json["daily"] as? [String: Any] ?? [:]
        let hourly = json["hourly"] as? [String: Any] ?? [:]
        let times = hourly["time"] as? [String] ?? []
        let temps = hourly["temperature_2m"] as? [Double] ?? []
        let codes = hourly["weather_code"] as? [Int] ?? []
        let nowKey = (current["time"] as? String).map { String($0.prefix(13)) } ?? ""
        let start = times.firstIndex { String($0.prefix(13)) >= nowKey } ?? 0
        var hours: [(Int, Double, Int)] = []
        let end = max(start, min(start + 12, times.count, temps.count, codes.count))
        for i in start..<end {
            let hour = Int(times[i].dropFirst(11).prefix(2)) ?? 0
            hours.append((hour, temps[i], codes[i]))
        }
        let city = (try? await CLGeocoder().reverseGeocodeLocation(location).first)
            .flatMap { $0.locality ?? $0.subAdministrativeArea ?? $0.administrativeArea } ?? ""
        return WeatherReport(
            city: city,
            temp: current["temperature_2m"] as? Double ?? 0,
            code: current["weather_code"] as? Int ?? 0,
            high: (daily["temperature_2m_max"] as? [Double])?.first ?? 0,
            low: (daily["temperature_2m_min"] as? [Double])?.first ?? 0,
            hourly: hours,
            time: Date()
        )
    }
}

// MARK: - Telefonu bul

enum PhoneFinder {
    static func requestPermission() {
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }
    }

    static func ring() {
        let content = UNMutableNotificationContent()
        content.title = "Telefonun burada!"
        content.body = "Galaxy Watch'un iPhone'unu arıyor."
        content.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "bul", content: content, trigger: nil))
        for i in 0..<6 {
            DispatchQueue.main.asyncAfter(deadline: .now() + Double(i) * 1.5) {
                AudioServicesPlayAlertSound(SystemSoundID(1005))
            }
        }
    }
}

// MARK: - Pil

enum Battery {
    static var message: [String: Any] {
        UIDevice.current.isBatteryMonitoringEnabled = true
        let level = Int((max(0, UIDevice.current.batteryLevel)) * 100)
        let charging = [.charging, .full].contains(UIDevice.current.batteryState)
        return ["t": "battery", "level": level, "charging": charging]
    }
}
