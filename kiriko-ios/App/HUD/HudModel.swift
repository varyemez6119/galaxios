import SwiftUI

/// Renk temaları (Android KIRIKO HUD PRO ile aynı renkler).
enum HudTheme: String, CaseIterable, Codable, Identifiable {
    case glass, iron, pilot, kiriko, cyberpunk, minimal, tactical, sport, jet
    var id: String { rawValue }

    var title: String {
        switch self {
        case .glass: return "Glass"
        case .iron: return "Iron Man esintili"
        case .pilot: return "Pilot"
        case .kiriko: return "Kiriko"
        case .cyberpunk: return "Cyberpunk"
        case .minimal: return "Minimal"
        case .tactical: return "Askeri / Taktik"
        case .sport: return "Spor telemetri"
        case .jet: return "Savaş uçağı"
        }
    }

    var subtitle: String {
        switch self {
        case .glass: return "Yarı saydam cam paneller"
        case .iron: return "İç içe holografik halkalar"
        case .pilot: return "Yeşil ufuk çizgisi ve kokpit ızgarası"
        case .kiriko: return "Elektrik mavisi ve turuncu yaylar"
        case .cyberpunk: return "Pembe, cyan ve sarı neon"
        case .minimal: return "İnce beyaz çizgiler"
        case .tactical: return "Gece görüşü yeşili, kehribar uyarılar"
        case .sport: return "Beyaz ince hatlar, mavi hız yayı"
        case .jet: return "Soluk fosfor yeşili jet HUD'u"
        }
    }

    private var hex: (UInt32, UInt32, UInt32) {
        switch self {
        case .glass: return (0xC8F2FF, 0x9DABFF, 0xFFFFFF)
        case .iron: return (0xFF5F61, 0x77F3FF, 0xFFD36B)
        case .pilot: return (0x80FF92, 0xC8FFD0, 0xE8FFE0)
        case .kiriko: return (0x28BDFF, 0xFF8A35, 0xFFFFFF)
        case .cyberpunk: return (0xFF0080, 0x00FFFF, 0xFCEE09)
        case .minimal: return (0xFFFFFF, 0xBFC9D5, 0xFFFFFF)
        case .tactical: return (0x39FF14, 0xA6FF6E, 0xFFB000)
        case .sport: return (0xF4F6F8, 0x3FA9F5, 0xFF8A3D)
        case .jet: return (0x8FE3A0, 0xE4F4E4, 0xFFB547)
        }
    }
    var primary: Color { Color(hex: hex.0) }
    var secondary: Color { Color(hex: hex.1) }
    var accent: Color { Color(hex: hex.2) }
    var lineWeight: CGFloat {
        switch self {
        case .minimal: return 0.6
        case .tactical: return 0.9
        case .sport: return 0.8
        case .jet: return 0.75
        default: return 1
        }
    }
    var glass: Bool { self == .glass || self == .sport }
}

/// Gösterge türleri. width/height ekranın kısa kenarına oran.
enum WidgetType: String, CaseIterable, Codable, Identifiable {
    case frame, speed, compass, horizon, altitude, gforce, clock, battery, coords, tilt, pressure, worldHorizon, max, map
    case rpm, coolant, throttle, load, fuel, voltage, intake
    var id: String { rawValue }

    var title: String {
        switch self {
        case .frame: return "Tema nişangahı"
        case .speed: return "Hız (GPS)"
        case .compass: return "Pusula şeridi"
        case .horizon: return "Yapay ufuk"
        case .altitude: return "İrtifa"
        case .gforce: return "G-kuvveti"
        case .clock: return "Saat"
        case .battery: return "Pil"
        case .coords: return "Konum"
        case .tilt: return "Eğim / yatış"
        case .pressure: return "Basınç"
        case .worldHorizon: return "Gerçek ufuk çizgisi (kamera)"
        case .max: return "Maksimumlar"
        case .map: return "GPS haritası"
        case .rpm: return "Devir (OBD)"
        case .coolant: return "Su sıcaklığı (OBD)"
        case .throttle: return "Gaz kelebeği (OBD)"
        case .load: return "Motor yükü (OBD)"
        case .fuel: return "Yakıt seviyesi (OBD)"
        case .voltage: return "Akü voltajı (OBD)"
        case .intake: return "Emme havası (OBD)"
        }
    }

    var size: CGSize {
        switch self {
        case .frame: return CGSize(width: 0.55, height: 0.55)
        case .map: return CGSize(width: 0.42, height: 0.42)
        case .speed, .rpm: return CGSize(width: 0.42, height: 0.34)
        case .compass: return CGSize(width: 0.80, height: 0.16)
        case .horizon: return CGSize(width: 0.40, height: 0.40)
        case .gforce: return CGSize(width: 0.30, height: 0.30)
        case .clock, .altitude, .coolant, .throttle, .load, .fuel, .intake: return CGSize(width: 0.38, height: 0.13)
        case .battery: return CGSize(width: 0.30, height: 0.10)
        case .coords, .max: return CGSize(width: 0.62, height: 0.13)
        case .tilt: return CGSize(width: 0.40, height: 0.12)
        case .pressure, .voltage: return CGSize(width: 0.34, height: 0.12)
        case .worldHorizon: return CGSize(width: 0.9, height: 0.12)
        }
    }

    var obd: Bool { [.rpm, .coolant, .throttle, .load, .fuel, .voltage, .intake].contains(self) }
}

struct HudWidget: Identifiable, Codable, Equatable {
    var id: String = UUID().uuidString
    var type: WidgetType
    var x: CGFloat
    var y: CGFloat
    var scale: CGFloat = 1
}

struct HudLayout: Codable {
    var theme: HudTheme = .kiriko
    var opacity: Double = 1
    var portrait: [HudWidget] = HudLayout.defaultPortrait
    var landscape: [HudWidget] = HudLayout.defaultLandscape

    static let defaultPortrait: [HudWidget] = [
        HudWidget(type: .compass, x: 0.5, y: 0.08, scale: 1.1),
        HudWidget(type: .battery, x: 0.15, y: 0.15, scale: 0.8),
        HudWidget(type: .clock, x: 0.82, y: 0.15, scale: 0.8),
        HudWidget(type: .worldHorizon, x: 0.5, y: 0.45),
        HudWidget(type: .frame, x: 0.5, y: 0.45, scale: 0.9),
        HudWidget(type: .speed, x: 0.27, y: 0.72, scale: 1.1),
        HudWidget(type: .horizon, x: 0.75, y: 0.72, scale: 0.9),
        HudWidget(type: .altitude, x: 0.27, y: 0.86, scale: 0.9),
        HudWidget(type: .tilt, x: 0.75, y: 0.86, scale: 0.9),
        HudWidget(type: .max, x: 0.5, y: 0.94, scale: 0.9),
        HudWidget(type: .map, x: 0.8, y: 0.27, scale: 0.75),
    ]

    static let defaultLandscape: [HudWidget] = [
        HudWidget(type: .compass, x: 0.5, y: 0.1, scale: 0.9),
        HudWidget(type: .battery, x: 0.09, y: 0.08, scale: 0.7),
        HudWidget(type: .clock, x: 0.89, y: 0.08, scale: 0.7),
        HudWidget(type: .worldHorizon, x: 0.5, y: 0.5),
        HudWidget(type: .frame, x: 0.5, y: 0.52, scale: 0.8),
        HudWidget(type: .speed, x: 0.13, y: 0.6, scale: 1.05),
        HudWidget(type: .horizon, x: 0.87, y: 0.6, scale: 0.85),
        HudWidget(type: .altitude, x: 0.13, y: 0.9, scale: 0.75),
        HudWidget(type: .tilt, x: 0.87, y: 0.9, scale: 0.75),
        HudWidget(type: .map, x: 0.87, y: 0.3, scale: 0.7),
    ]
}

final class HudStore: ObservableObject {
    @Published var layout: HudLayout {
        didSet { save() }
    }

    init() {
        if let d = UserDefaults.standard.data(forKey: "hud.layout"),
           let l = try? JSONDecoder().decode(HudLayout.self, from: d) {
            layout = l
        } else {
            layout = HudLayout()
        }
    }

    private func save() {
        if let d = try? JSONEncoder().encode(layout) { UserDefaults.standard.set(d, forKey: "hud.layout") }
    }

    func widgets(landscape: Bool) -> [HudWidget] { landscape ? layout.landscape : layout.portrait }

    func update(landscape: Bool, _ f: (inout [HudWidget]) -> Void) {
        if landscape { f(&layout.landscape) } else { f(&layout.portrait) }
    }

    func reset(landscape: Bool) {
        update(landscape: landscape) { $0 = landscape ? HudLayout.defaultLandscape : HudLayout.defaultPortrait }
    }
}

/// Bir karede çizilecek tüm değerler.
struct HudData {
    var speed: Double?
    var heading: Double?
    var pitch: Double = 0
    var roll: Double = 0
    var hasMotion = false
    var gLat: Double = 0
    var gLong: Double = 0
    var altitude: Double?
    var pressure: Double?
    var battery: Int?
    var charging = false
    var lat: Double?
    var lon: Double?
    var accuracy: Double?
    var maxSpeed: Double = 0
    var maxG: Double = 0
    var maxLeanL: Double = 0
    var maxLeanR: Double = 0
    var now = Date()
    // OBD
    var obdConnected = false
    var rpm: Double?
    var coolant: Double?
    var throttle: Double?
    var load: Double?
    var fuel: Double?
    var voltage: Double?
    var intake: Double?
    /// Kameranın dikey görüş açısı (derece), gerçek ufuk çizgisi için.
    var vfov: Double = 60
}
