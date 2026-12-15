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
                    AttitudeIndicator(pitch: s.flatPitch, roll: s.flatRoll, ready: s.hasMotion).frame(height: 180)
                }
                KCard(padding: 8) {
                    Text("PUSULA").font(.caption2.bold()).foregroundColor(K.orange)
                    CompassDial(heading: s.heading).frame(height: 180)
                }
            }
            HStack(spacing: 10) {
                Button { s.zeroHorizon(); UINotificationFeedbackGenerator().notificationOccurred(.success) } label: {
                    Label("Ufku sıfırla", systemImage: "scope")
                        .font(.subheadline.bold()).frame(maxWidth: .infinity).padding(11)
                        .background(RoundedRectangle(cornerRadius: 12).fill(K.blue.opacity(0.2)))
                        .foregroundColor(K.blue)
                }
                if s.horizonZeroed {
                    Button { s.clearHorizonZero() } label: {
                        Label("Varsayılan", systemImage: "arrow.uturn.backward")
                            .font(.subheadline).padding(11)
                            .background(RoundedRectangle(cornerRadius: 12).fill(K.stat))
                            .foregroundColor(K.muted)
                    }
                }
            }
            Text(s.horizonZeroed ? "Ufuk, telefonun sıfırlandığı andaki duruşuna göre gösteriliyor." :
                    "Telefonu sabitlediğin konumda tutup \"Ufku sıfırla\"ya bas; o duruş 0° kabul edilir.")
                .font(.caption2).foregroundColor(K.muted)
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
            gpsQuality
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
        }
    }

    private var gpsQuality: some View {
        let acc = s.location?.horizontalAccuracy ?? -1
        let level: Int = acc < 0 ? 0 : (acc <= 5 ? 5 : acc <= 10 ? 4 : acc <= 20 ? 3 : acc <= 50 ? 2 : 1)
        let text = ["Konum yok", "Zayıf", "Orta", "İyi", "Çok iyi", "Mükemmel"][level]
        let color: Color = level >= 4 ? K.green : (level >= 2 ? K.yellow : K.red)
        return KCard {
            Text("GPS SİNYAL KALİTESİ").font(.caption2.bold()).foregroundColor(K.blue)
            HStack(alignment: .bottom, spacing: 6) {
                ForEach(1...5, id: \.self) { i in
                    RoundedRectangle(cornerRadius: 3)
                        .fill(i <= level ? color : K.border)
                        .frame(width: 16, height: CGFloat(10 + i * 8))
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(text).font(.title3.bold()).foregroundColor(color)
                    Text(acc >= 0 ? "Yatay doğruluk ±\(Int(acc)) m" : "Uydu bekleniyor").font(.caption).foregroundColor(K.muted)
                }
                .padding(.leading, 10)
            }
            Text("Uydu listesi ve gökyüzü haritası (Android'deki gibi) iPhone'da yapılamıyor: Apple hangi uydulara bağlı olunduğunu, sinyal güçlerini ve HDOP değerini hiçbir uygulamaya vermiyor. Bu yüzden konum doğruluğundan hesaplanan sinyal kalitesi gösteriliyor.")
                .font(.caption2).foregroundColor(K.muted)
        }
    }

    // MARK: Barometre

    /// GPS rakımı ile ölçülen basınçtan deniz seviyesi basıncı (QNH)
    private var qnh: Double? {
        guard let p = s.pressureHpa, let l = s.location, l.verticalAccuracy > 0, l.verticalAccuracy < 30 else { return nil }
        return p / pow(1 - l.altitude / 44330, 5.255)
    }

    /// QNH'a göre düzeltilmiş barometrik irtifa
    private var altimeterAltitude: Double? {
        guard let p = s.pressureHpa else { return nil }
        let ref = qnh ?? 1013.25
        return 44330 * (1 - pow(p / ref, 1 / 5.255))
    }

    private var baro: some View {
        VStack(spacing: 12) {
            KCard(padding: 8) {
                Text("ALTİMETRE").font(.caption2.bold()).foregroundColor(K.blue)
                AltimeterDial(altitude: altimeterAltitude, verticalSpeed: s.verticalSpeed, qnh: qnh)
                    .frame(height: 260)
                Text(qnh == nil ? "QNH için GPS rakımı bekleniyor; şimdilik standart 1013 hPa kullanılıyor." :
                        "QNH, GPS rakımından hesaplandı; altimetre buna göre ayarlı.")
                    .font(.caption2).foregroundColor(K.muted)
            }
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

/// Yapay ufuk: Android Sensör Pro'daki gibi eğim merdiveni (5°'de bir çizgi, 10°'de bir rakam),
/// dışta yatış ölçeği (15°'de bir çentik, 30°'de bir rakam) ve sarı yatış işareti.
struct AttitudeIndicator: View {
    let pitch: Double
    let roll: Double
    var ready = true

    var body: some View {
        Canvas { ctx, size in
            let c = CGPoint(x: size.width / 2, y: size.height / 2)
            let outerPad: CGFloat = 26
            let radius = min(size.width, size.height) / 2 - outerPad
            let ppd = radius / 45
            let shift = CGFloat(pitch) * ppd
            let cyan = Color(hex: 0x00D1FF), orange = K.orange

            // İç daire: gökyüzü / yer ve eğim merdiveni
            var inner = ctx
            inner.clip(to: Path(ellipseIn: CGRect(x: c.x - radius + 2.5, y: c.y - radius + 2.5, width: 2 * radius - 5, height: 2 * radius - 5)))
            inner.translateBy(x: c.x, y: c.y)
            inner.rotate(by: .degrees(-roll))
            let big = radius * 6
            inner.fill(Path(CGRect(x: -big, y: shift - big, width: 2 * big, height: big)),
                       with: .linearGradient(Gradient(colors: [Color(hex: 0x052752), Color(hex: 0x1388F0)]),
                                             startPoint: CGPoint(x: 0, y: shift - 2 * radius), endPoint: CGPoint(x: 0, y: shift)))
            inner.fill(Path(CGRect(x: -big, y: shift, width: 2 * big, height: big)),
                       with: .linearGradient(Gradient(colors: [Color(hex: 0xCC700C), Color(hex: 0x482000)]),
                                             startPoint: CGPoint(x: 0, y: shift), endPoint: CGPoint(x: 0, y: shift + 2 * radius)))
            var hl = Path(); hl.move(to: CGPoint(x: -big, y: shift)); hl.addLine(to: CGPoint(x: big, y: shift))
            inner.stroke(hl, with: .color(.white), lineWidth: 1.5)
            for deg in stride(from: -90, through: 90, by: 5) where deg != 0 {
                let y = shift - CGFloat(deg) * ppd
                if abs(y) > radius * 1.3 { continue }
                let major = deg % 10 == 0
                let half: CGFloat = major ? 17 : 8
                var l = Path(); l.move(to: CGPoint(x: -half, y: y)); l.addLine(to: CGPoint(x: half, y: y))
                inner.stroke(l, with: .color(.white), lineWidth: major ? 1.3 : 0.7)
                if major {
                    inner.draw(Text("\(deg)").font(.system(size: 10, weight: .semibold)).foregroundColor(.white),
                               at: CGPoint(x: -half - 4, y: y), anchor: .trailing)
                    inner.draw(Text("\(deg)").font(.system(size: 10, weight: .semibold)).foregroundColor(.white),
                               at: CGPoint(x: half + 4, y: y), anchor: .leading)
                }
            }

            // Sabit uçak işareti
            var wings = Path()
            wings.move(to: CGPoint(x: c.x - 28, y: c.y)); wings.addLine(to: CGPoint(x: c.x - 6, y: c.y))
            wings.move(to: CGPoint(x: c.x + 6, y: c.y)); wings.addLine(to: CGPoint(x: c.x + 28, y: c.y))
            ctx.stroke(wings, with: .color(.yellow), style: StrokeStyle(lineWidth: 2.5, lineCap: .round))
            ctx.fill(Path(ellipseIn: CGRect(x: c.x - 3, y: c.y - 3, width: 6, height: 6)), with: .color(orange))

            // Çerçeve halkaları
            ctx.stroke(Path(ellipseIn: CGRect(x: c.x - radius + 2, y: c.y - radius + 2, width: 2 * radius - 4, height: 2 * radius - 4)),
                       with: .color(cyan), lineWidth: 4)
            ctx.stroke(Path(ellipseIn: CGRect(x: c.x - radius - 1, y: c.y - radius - 1, width: 2 * radius + 2, height: 2 * radius + 2)),
                       with: .color(.white.opacity(0.9)), lineWidth: 1)
            let outer = min(radius + 24, size.width / 2 - 4)
            for start in [16.0, 137, 196, 317] {
                var arc = Path()
                arc.addArc(center: c, radius: outer, startAngle: .degrees(start), endAngle: .degrees(start + 27), clockwise: false)
                ctx.stroke(arc, with: .color(cyan.opacity(0.18)), lineWidth: 7)
                ctx.stroke(arc, with: .color(cyan), lineWidth: 2)
            }

            // Yatış ölçeği
            func radial(_ d: Double) -> CGPoint {
                let r = d * .pi / 180
                return CGPoint(x: CGFloat(sin(r)), y: CGFloat(-cos(r)))
            }
            for deg in stride(from: -180, to: 180, by: 15) {
                let dir = radial(Double(deg))
                let major = deg % 30 == 0
                var t = Path()
                t.move(to: CGPoint(x: c.x + dir.x * (radius + 2), y: c.y + dir.y * (radius + 2)))
                t.addLine(to: CGPoint(x: c.x + dir.x * (radius + (major ? 8 : 5)), y: c.y + dir.y * (radius + (major ? 8 : 5))))
                ctx.stroke(t, with: .color(.white), lineWidth: 1)
                if major {
                    let p = CGPoint(x: c.x + dir.x * (radius + 16), y: c.y + dir.y * (radius + 16))
                    let label = (deg == 0 || deg == -180) ? "\(abs(deg))°" : (deg > 0 ? "+\(deg)°" : "\(deg)°")
                    ctx.draw(Text(label).font(.system(size: 9, weight: .bold)).foregroundColor(.white), at: p)
                }
            }
            if ready {
                let dir = radial(roll)
                let side = CGPoint(x: -dir.y, y: dir.x)
                let tip = CGPoint(x: c.x + dir.x * (radius + 8), y: c.y + dir.y * (radius + 8))
                let base = CGPoint(x: c.x + dir.x * (radius - 2), y: c.y + dir.y * (radius - 2))
                var m = Path()
                m.move(to: tip)
                m.addLine(to: CGPoint(x: base.x - side.x * 5, y: base.y - side.y * 5))
                m.addLine(to: CGPoint(x: base.x + side.x * 5, y: base.y + side.y * 5))
                m.closeSubpath()
                ctx.fill(m, with: .color(.yellow))
            }
        }
    }
}

/// Uçak tipi analog altimetre (Android Sensör Pro'daki AltimeterDial'in karşılığı):
/// uzun ibre 1000 m'de, kısa ibre 10 000 m'de bir tur atar.
struct AltimeterDial: View {
    let altitude: Double?
    let verticalSpeed: Double
    let qnh: Double?

    var body: some View {
        Canvas { ctx, size in
            let radius = min(size.width, size.height) / 2 - 4
            let c = CGPoint(x: size.width / 2, y: size.height / 2)
            let u = radius / 100
            let cyan = Color(hex: 0x00D1FF), orange = K.orange
            func point(_ deg: Double, _ dist: CGFloat) -> CGPoint {
                let a = deg * .pi / 180
                return CGPoint(x: c.x + CGFloat(sin(a)) * dist, y: c.y - CGFloat(cos(a)) * dist)
            }
            func label(_ s: String, _ p: CGPoint, _ col: Color, _ sz: CGFloat) {
                ctx.draw(Text(s).font(.system(size: sz, weight: .bold)).foregroundColor(col), at: p)
            }
            let face = Path(ellipseIn: CGRect(x: c.x - radius, y: c.y - radius, width: 2 * radius, height: 2 * radius))
            ctx.fill(face, with: .color(Color(hex: 0x020A10)))
            let ring = Gradient(colors: [cyan, orange, cyan, orange, cyan])
            ctx.stroke(face, with: .conicGradient(ring, center: c), lineWidth: 9 * u)
            ctx.stroke(face, with: .color(.black.opacity(0.55)), lineWidth: 5 * u)
            ctx.stroke(face, with: .conicGradient(ring, center: c), lineWidth: 2 * u)
            for i in 0..<50 {
                let major = i % 5 == 0
                let a = Double(i) * 7.2
                var t = Path()
                t.move(to: point(a, radius - 5 * u))
                t.addLine(to: point(a, radius - (major ? 17 : 10) * u))
                ctx.stroke(t, with: .color(.white.opacity(major ? 1 : 0.6)), lineWidth: (major ? 2.4 : 1.2) * u)
            }
            for digit in 0...9 {
                label("\(digit)", point(Double(digit) * 36, radius - 29 * u), digit == 0 ? orange : .white, 15 * u)
            }
            label("ALT", CGPoint(x: c.x, y: c.y - radius * 0.50), cyan, 9 * u)
            label("×100 m", CGPoint(x: c.x, y: c.y - radius * 0.37), cyan.opacity(0.8), 7.5 * u)
            let win = CGRect(x: c.x - 24 * u, y: c.y + radius * 0.13, width: 48 * u, height: 15 * u)
            ctx.fill(Path(win), with: .color(Color(hex: 0x0C2029)))
            ctx.stroke(Path(win), with: .color(cyan.opacity(0.6)), lineWidth: 1 * u)
            label(qnh.map { String(format: "QNH %.0f", $0) } ?? "QNH —", CGPoint(x: win.midX, y: win.midY), .white, 8.5 * u)
            label(altitude.map { "\(Int($0.rounded())) m" } ?? "—", CGPoint(x: c.x, y: c.y + radius * 0.43), orange, 14 * u)
            label(String(format: "%+.1f m/s", verticalSpeed), CGPoint(x: c.x, y: c.y + radius * 0.575), cyan, 8.5 * u)
            func needle(_ deg: Double, _ length: CGFloat, _ width: CGFloat, _ col: Color) {
                var n = ctx
                n.translateBy(x: c.x, y: c.y)
                n.rotate(by: .degrees(deg))
                var p = Path()
                p.move(to: CGPoint(x: 0, y: -length))
                p.addLine(to: CGPoint(x: width / 2, y: -length + width * 2.2))
                p.addLine(to: CGPoint(x: width / 2, y: length * 0.12))
                p.addLine(to: CGPoint(x: -width / 2, y: length * 0.12))
                p.addLine(to: CGPoint(x: -width / 2, y: -length + width * 2.2))
                p.closeSubpath()
                n.fill(p, with: .color(col))
            }
            if let alt = altitude {
                let hundreds = (alt.truncatingRemainder(dividingBy: 1000) + 1000).truncatingRemainder(dividingBy: 1000) / 1000 * 360
                let thousands = (alt.truncatingRemainder(dividingBy: 10000) + 10000).truncatingRemainder(dividingBy: 10000) / 10000 * 360
                needle(thousands, radius * 0.52, 7 * u, .white)
                needle(hundreds, radius * 0.80, 4 * u, orange)
            }
            ctx.fill(Path(ellipseIn: CGRect(x: c.x - 5 * u, y: c.y - 5 * u, width: 10 * u, height: 10 * u)), with: .color(.white))
            ctx.fill(Path(ellipseIn: CGRect(x: c.x - 2 * u, y: c.y - 2 * u, width: 4 * u, height: 4 * u)), with: .color(Color(hex: 0x020A10)))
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
