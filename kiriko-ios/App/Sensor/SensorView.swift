import SwiftUI
import Charts
import CoreLocation

/// Saniyede bir örnek alır: grafikler (son 60 sn) ve CSV kaydı.
final class TelemetryLog: ObservableObject {
    struct Sample: Identifiable {
        let id = UUID()
        let t: Date
        let speed: Double
        let altitude: Double?
        let pressure: Double?
        let g: Double
        let roll: Double
        let pitch: Double
        let lat: Double?
        let lon: Double?
    }

    @Published var samples: [Sample] = []
    @Published var recording = false
    @Published var recorded: [Sample] = []
    private var timer: Timer?

    func start(_ s: SensorHub) {
        guard timer == nil else { return }
        timer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self, weak s] _ in
            guard let self, let s else { return }
            let x = Sample(t: Date(), speed: max(0, s.speedKmh ?? 0), altitude: s.baroAltitude ?? s.location?.altitude,
                           pressure: s.pressureHpa, g: sqrt(s.gLateral * s.gLateral + s.gLongitudinal * s.gLongitudinal),
                           roll: s.roll, pitch: s.flatPitch,
                           lat: s.location?.coordinate.latitude, lon: s.location?.coordinate.longitude)
            self.samples.append(x)
            if self.samples.count > 60 { self.samples.removeFirst(self.samples.count - 60) }
            if self.recording { self.recorded.append(x) }
        }
    }

    func csv() -> URL? {
        let f = ISO8601DateFormatter()
        var out = "zaman,hiz_kmh,irtifa_m,basinc_hpa,g,yatis_derece,egim_derece,enlem,boylam\n"
        for x in recorded {
            out += [f.string(from: x.t), String(format: "%.1f", x.speed), x.altitude.map { String(format: "%.1f", $0) } ?? "",
                    x.pressure.map { String(format: "%.2f", $0) } ?? "", String(format: "%.3f", x.g),
                    String(format: "%.1f", x.roll), String(format: "%.1f", x.pitch),
                    x.lat.map { String(format: "%.6f", $0) } ?? "", x.lon.map { String(format: "%.6f", $0) } ?? ""]
                .joined(separator: ",") + "\n"
        }
        let df = DateFormatter(); df.dateFormat = "yyyyMMdd-HHmm"
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("kiriko-sensor-\(df.string(from: Date())).csv")
        do { try out.write(to: url, atomically: true, encoding: .utf8); return url } catch { return nil }
    }
}

struct SensorView: View {
    @EnvironmentObject var s: SensorHub
    @StateObject private var log = TelemetryLog()
    @State private var page = 0

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Picker("", selection: $page) {
                    Text("Gösterge").tag(0)
                    Text("GPS").tag(1)
                    Text("Barometre").tag(2)
                    Text("Grafik").tag(3)
                    Text("Kayıt").tag(4)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal).padding(.vertical, 8)
                ScrollView {
                    VStack(spacing: 12) {
                        switch page {
                        case 0: dashboard
                        case 1: gps
                        case 2: baro
                        case 3: charts
                        default: records
                        }
                    }
                    .padding()
                }
            }
            .kScreen()
            .navigationTitle("Kiriko Sensör Pro")
            .navigationBarTitleDisplayMode(.inline)
        }
        .onAppear { log.start(s) }
    }

    // MARK: Gösterge

    private var dashboard: some View {
        VStack(spacing: 12) {
            HStack(spacing: 12) {
                KCard(padding: 8) {
                    Text("YAPAY UFUK").font(.caption2.bold()).foregroundColor(K.blue)
                    AttitudeIndicator(pitch: s.flatPitch, roll: s.flatRoll).frame(height: 150)
                }
                KCard(padding: 8) {
                    Text("PUSULA").font(.caption2.bold()).foregroundColor(K.orange)
                    CompassDial(heading: s.heading).frame(height: 150)
                }
            }
            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 12) {
                StatTile(title: "Hız", value: s.speedKmh.map { Fmt.num(max(0, $0), 0) } ?? "—", unit: "km/sa", color: K.orange)
                StatTile(title: "İrtifa (GPS)", value: s.location.map { Fmt.num($0.altitude, 0) } ?? "—", unit: "m")
                StatTile(title: "Basınç", value: s.pressureHpa.map { Fmt.num($0, 1) } ?? "—", unit: "hPa", color: K.blue)
                StatTile(title: "Barometrik irtifa", value: s.baroAltitude.map { Fmt.num($0, 0) } ?? "—", unit: "m")
                StatTile(title: "Ön/arka eğim", value: Fmt.num(s.flatPitch, 1), unit: "°")
                StatTile(title: "Sağ/sol eğim", value: Fmt.num(s.flatRoll, 1), unit: "°")
                StatTile(title: "Yanal G", value: Fmt.num(s.gLateral, 2), unit: "G")
                StatTile(title: "Boyuna G", value: Fmt.num(s.gLongitudinal, 2), unit: "G")
            }
            Text("Sıcaklık sensörü iPhone'da uygulamalara açık değil; bu yüzden Android sürümündeki sıcaklık kutusu burada yok.")
                .font(.caption).foregroundColor(K.muted)
        }
    }

    // MARK: GPS

    private var gps: some View {
        VStack(spacing: 12) {
            if s.locationDenied {
                KCard(tint: K.red) { Text("Konum izni kapalı. Ayarlar → Kiriko → Konum → Uygulamayı Kullanırken.") }
            }
            KCard(padding: 0) {
                TrackMap(track: s.track, follow: .follow, interactive: true)
                    .frame(height: 300)
                    .clipShape(RoundedRectangle(cornerRadius: 16))
                    .overlay(alignment: .bottomLeading) {
                        Text("İz: \(Fmt.dist(s.distance))").font(.caption.bold()).padding(6)
                            .background(Capsule().fill(.black.opacity(0.6))).padding(8)
                    }
            }
            KCard {
                Text("KONUM").font(.caption2.bold()).foregroundColor(K.blue)
                if let l = s.location {
                    Text(String(format: "%.6f°, %.6f°", l.coordinate.latitude, l.coordinate.longitude))
                        .font(.system(.title3, design: .monospaced).bold())
                    HStack {
                        Text("Doğruluk ±\(Int(l.horizontalAccuracy)) m")
                        Spacer()
                        Text(l.timestamp, style: .time)
                    }
                    .font(.footnote).foregroundColor(K.muted)
                } else {
                    Text("Uydu bekleniyor…").foregroundColor(K.muted)
                }
            }
            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 12) {
                StatTile(title: "Hız", value: s.speedKmh.map { Fmt.num(max(0, $0), 1) } ?? "—", unit: "km/sa", color: K.orange)
                StatTile(title: "Gidiş yönü", value: s.course.map { "\(Int($0))° \(Fmt.dir($0))" } ?? "—")
                StatTile(title: "İrtifa", value: s.location.map { Fmt.num($0.altitude, 0) } ?? "—", unit: "m")
                StatTile(title: "Dikey doğruluk", value: s.location.map { "±\(Int($0.verticalAccuracy))" } ?? "—", unit: "m")
                StatTile(title: "Hız doğruluğu", value: s.location.map { $0.speedAccuracy >= 0 ? Fmt.num($0.speedAccuracy * 3.6, 1) : "—" } ?? "—", unit: "km/sa")
                StatTile(title: "Kat bilgisi", value: s.location?.floor.map { "\($0.level)" } ?? "—")
            }
            Text("iPhone, uydu sayısı ve uydu konumlarını (gökyüzü haritası, HDOP) uygulamalara vermiyor; bunun yerine doğruluk değerleri gösteriliyor.")
                .font(.caption).foregroundColor(K.muted)
        }
    }

    // MARK: Barometre

    private var baro: some View {
        VStack(spacing: 12) {
            KCard(padding: 8) {
                ArcGauge(value: s.pressureHpa, min: 950, max: 1050, title: "BASINÇ", unit: "hPa", color: K.blue, decimals: 1)
                    .frame(height: 220)
            }
            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 12) {
                StatTile(title: "Barometrik irtifa", value: s.baroAltitude.map { Fmt.num($0, 0) } ?? "—", unit: "m")
                StatTile(title: "Göreli irtifa", value: s.relativeAltitude.map { Fmt.num($0, 1) } ?? "—", unit: "m")
                StatTile(title: "Dikey hız", value: Fmt.num(s.verticalSpeed, 2), unit: "m/s",
                         color: s.verticalSpeed > 0.3 ? K.green : (s.verticalSpeed < -0.3 ? K.red : K.text))
                StatTile(title: "Hava", value: weather, color: K.yellow)
            }
            Text("Barometrik irtifa deniz seviyesi standart basıncına (1013,25 hPa) göre hesaplanır; hava değiştikçe birkaç on metre kayabilir. Göreli irtifa uygulama açıldığından beri değişimdir.")
                .font(.caption).foregroundColor(K.muted)
        }
    }

    private var weather: String {
        guard let p = s.pressureHpa, let alt = s.location?.altitude else { return "—" }
        // deniz seviyesine indirgenmiş basınç
        let sea = p / pow(1 - alt / 44330, 5.255)
        return sea > 1020 ? "Açık" : (sea > 1005 ? "Değişken" : "Yağışlı")
    }

    // MARK: Grafik

    private var charts: some View {
        VStack(spacing: 12) {
            chart("Hız (km/sa)", K.orange) { $0.speed }
            chart("İrtifa (m)", K.blue) { $0.altitude }
            chart("Basınç (hPa)", K.yellow) { $0.pressure }
            chart("G-kuvveti", K.red) { $0.g }
            chart("Yatış (°)", K.green) { $0.roll }
        }
    }

    private func chart(_ title: String, _ color: Color, _ value: @escaping (TelemetryLog.Sample) -> Double?) -> some View {
        KCard {
            Text(title).font(.caption.bold()).foregroundColor(color)
            Chart(log.samples) { x in
                if let v = value(x) {
                    LineMark(x: .value("Zaman", x.t), y: .value(title, v))
                        .foregroundStyle(color)
                        .interpolationMethod(.monotone)
                }
            }
            .chartXAxis(.hidden)
            .chartYScale(domain: .automatic(includesZero: false))
            .frame(height: 110)
        }
    }

    // MARK: Kayıtlar

    private var records: some View {
        VStack(spacing: 12) {
            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 12) {
                StatTile(title: "Maks. hız", value: Fmt.num(s.maxSpeed, 0), unit: "km/sa", color: K.orange)
                StatTile(title: "Maks. G", value: Fmt.num(s.maxG, 2), unit: "G", color: K.red)
                StatTile(title: "Maks. sol yatış", value: Fmt.num(s.maxLeanLeft, 0), unit: "°")
                StatTile(title: "Maks. sağ yatış", value: Fmt.num(s.maxLeanRight, 0), unit: "°")
                StatTile(title: "Mesafe", value: Fmt.dist(s.distance))
                StatTile(title: "Süre", value: duration)
            }
            Button("Rekorları sıfırla") { s.resetRecords() }
                .frame(maxWidth: .infinity).padding(12)
                .background(RoundedRectangle(cornerRadius: 12).fill(K.stat))
            KCard {
                HStack {
                    Text("CSV kaydı").font(.headline)
                    Spacer()
                    Text("\(log.recorded.count) satır").foregroundColor(K.muted).font(.caption)
                }
                HStack {
                    Button(log.recording ? "Durdur" : (log.recorded.isEmpty ? "Kaydı başlat" : "Devam et")) { log.recording.toggle() }
                        .buttonStyle(.borderedProminent)
                        .tint(log.recording ? K.red : K.orange)
                    if !log.recorded.isEmpty, !log.recording, let url = log.csv() {
                        ShareLink(item: url) { Label("Paylaş", systemImage: "square.and.arrow.up") }
                            .buttonStyle(.bordered)
                        Button("Temizle") { log.recorded = [] }.buttonStyle(.bordered).tint(K.red)
                    }
                }
            }
        }
    }

    private var duration: String {
        let sec = Int(Date().timeIntervalSince(s.startedAt))
        return String(format: "%d:%02d:%02d", sec / 3600, (sec / 60) % 60, sec % 60)
    }
}

/// Yapay ufuk (telefon düz dururken su terazisi gibi).
struct AttitudeIndicator: View {
    let pitch: Double
    let roll: Double
    var body: some View {
        GeometryReader { g in
            let r = min(g.size.width, g.size.height) / 2
            ZStack {
                ZStack {
                    Rectangle().fill(Color(hex: 0x1E6FB8)).frame(width: r * 6, height: r * 3).offset(y: -r * 1.5)
                    Rectangle().fill(Color(hex: 0x6B3E1E)).frame(width: r * 6, height: r * 3).offset(y: r * 1.5)
                    Rectangle().fill(.white).frame(width: r * 6, height: 2)
                    ForEach([-20, -10, 10, 20], id: \.self) { p in
                        Rectangle().fill(.white.opacity(0.7)).frame(width: r * (p % 20 == 0 ? 0.6 : 0.35), height: 1)
                            .offset(y: -CGFloat(p) * r / 45)
                    }
                }
                .offset(y: CGFloat(max(-60, min(60, pitch))) * r / 45)
                .rotationEffect(.degrees(-roll))
                .frame(width: r * 2, height: r * 2)
                .clipShape(Circle())
                Circle().stroke(K.blue, lineWidth: 2).frame(width: r * 2, height: r * 2)
                Path { p in
                    p.move(to: CGPoint(x: r * 0.45, y: r)); p.addLine(to: CGPoint(x: r * 0.85, y: r))
                    p.addLine(to: CGPoint(x: r, y: r * 1.12)); p.addLine(to: CGPoint(x: r * 1.15, y: r)); p.addLine(to: CGPoint(x: r * 1.55, y: r))
                }
                .stroke(K.orange, style: StrokeStyle(lineWidth: 3, lineCap: .round, lineJoin: .round))
                .frame(width: r * 2, height: r * 2)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }
}

struct CompassDial: View {
    let heading: Double?
    var body: some View {
        GeometryReader { g in
            let r = min(g.size.width, g.size.height) / 2
            ZStack {
                Circle().stroke(K.border, lineWidth: 2)
                ForEach(0..<72, id: \.self) { i in
                    Rectangle().fill(i % 18 == 0 ? K.orange : K.muted)
                        .frame(width: i % 6 == 0 ? 2 : 1, height: i % 6 == 0 ? r * 0.14 : r * 0.07)
                        .offset(y: -r + r * 0.1)
                        .rotationEffect(.degrees(Double(i) * 5))
                }
                ForEach([("K", 0.0), ("D", 90.0), ("G", 180.0), ("B", 270.0)], id: \.0) { n, a in
                    Text(n).font(.system(size: r * 0.2, weight: .bold)).foregroundColor(n == "K" ? K.red : .white)
                        .offset(y: -r * 0.62)
                        .rotationEffect(.degrees(a))
                }
            }
            .frame(width: r * 2, height: r * 2)
            .rotationEffect(.degrees(-(heading ?? 0)))
            .overlay(
                VStack(spacing: 0) {
                    Image(systemName: "arrowtriangle.down.fill").foregroundColor(K.orange).font(.system(size: r * 0.14))
                    Spacer()
                }
                .frame(height: r * 2)
            )
            .overlay(
                Text(heading.map { "\(Int($0.rounded()) % 360)°\n\(Fmt.dir($0))" } ?? "—")
                    .multilineTextAlignment(.center)
                    .font(.system(size: r * 0.18, weight: .bold, design: .rounded))
            )
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .animation(.easeOut(duration: 0.2), value: heading)
        }
    }
}
