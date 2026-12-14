import MapKit
import SwiftUI
import UIKit

@main
struct SaatKopruApp: App {
    @StateObject private var companion = Companion()

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(companion)
                .environmentObject(companion.link)
                .environmentObject(companion.navigator)
        }
    }
}

/// Saatten gelenleri işler, saate gidenleri hazırlar.
final class Companion: ObservableObject {
    let link = WatchLink()
    let locator = Locator()
    let health = HealthWriter()
    lazy var navigator = Navigator(locator: locator)

    @Published var weather: WeatherReport?
    @Published var lastHealthSync: Date?
    @Published var savedRecords = 0
    @Published var watchSteps: Int?
    @Published var healthAllowed = UserDefaults.standard.bool(forKey: "healthAllowed")

    private var weatherTimer: Timer?

    init() {
        navigator.send = { [weak self] in self?.link.send($0) }
        locator.onUpdate = { [weak self] l in self?.navigator.update(l) }
        locator.onAuthorization = { [weak self] in self?.refreshWeather(force: true) }
        link.onConnected = { [weak self] in self?.watchConnected() }
        link.onMessage = { [weak self] in self?.handle($0) }

        NotificationCenter.default.addObserver(forName: UIDevice.batteryLevelDidChangeNotification, object: nil, queue: .main) { [weak self] _ in
            self?.link.send(Battery.message)
        }
        NotificationCenter.default.addObserver(forName: UIDevice.batteryStateDidChangeNotification, object: nil, queue: .main) { [weak self] _ in
            self?.link.send(Battery.message)
        }
        weatherTimer = Timer.scheduledTimer(withTimeInterval: 1800, repeats: true) { [weak self] _ in
            self?.refreshWeather(force: true)
        }
        locator.requestPermission()
        PhoneFinder.requestPermission()
    }

    func allowHealth() {
        Task {
            let ok = await health.requestAccess()
            await MainActor.run {
                healthAllowed = ok
                UserDefaults.standard.set(ok, forKey: "healthAllowed")
            }
        }
    }

    private func watchConnected() {
        link.send(Battery.message)
        if let w = weather { link.send(w.message) }
        refreshWeather(force: false)
    }

    func refreshWeather(force: Bool) {
        if !force, let w = weather, Date().timeIntervalSince(w.time) < 1800 { return }
        Task {
            guard let location = await locator.current() else { return }
            guard let report = try? await WeatherService.fetch(at: location) else { return }
            await MainActor.run {
                weather = report
                link.send(report.message)
            }
        }
    }

    private func handle(_ m: [String: Any]) {
        switch m["t"] as? String {
        case "hello":
            watchSteps = m["steps"] as? Int
        case "health":
            let hr = (m["hr"] as? [[Double]]) ?? []
            let steps = (m["steps"] as? [[Double]]) ?? []
            Task {
                let ok = await health.save(hr: hr, steps: steps)
                await MainActor.run {
                    if ok {
                        savedRecords += hr.count + steps.count
                        lastHealthSync = Date()
                        link.send(["t": "ack"])
                    }
                }
            }
            // Saat her 10 dakikada bir veri gönderir: hava durumunu da güncel tut
            refreshWeather(force: false)
        case "findPhone":
            PhoneFinder.ring()
        default:
            break
        }
    }
}
