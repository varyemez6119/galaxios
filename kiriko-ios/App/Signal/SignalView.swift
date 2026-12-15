import SwiftUI
import MapKit
import Network
import CoreTelephony
import CoreLocation

struct Tower: Identifiable {
    let id: String
    let coordinate: CLLocationCoordinate2D
    let radio: String
    let cells: Int
    let samples: Int
    let range: Int
    var distance: Double = 0
    var bearing: Double = 0
}

/// iPhone bağlı olunan baz istasyonunu uygulamalara vermediği için, Sinyal Pusulası iOS'ta
/// OpenCelliD'deki kayıtlı kuleleri konuma göre bulur ve en yakın kuleyi gösterir.
final class SignalModel: ObservableObject {
    static let operators: [(Int, String, Color)] = [(1, "Turkcell", Color(hex: 0xFFC20E)), (2, "Vodafone", Color(hex: 0xE60000)), (3, "Türk Telekom", Color(hex: 0x00A0E3))]

    @Published var mnc: Int = UserDefaults.standard.object(forKey: "sig.mnc") as? Int ?? 1 {
        didSet { UserDefaults.standard.set(mnc, forKey: "sig.mnc"); towers = []; lastFetch = nil }
    }
    @Published var apiKey: String = UserDefaults.standard.string(forKey: "sig.key") ?? "" {
        didSet { UserDefaults.standard.set(apiKey.trimmingCharacters(in: .whitespaces), forKey: "sig.key") }
    }
    @Published var radioFilter = "Hepsi"
    @Published var towers: [Tower] = []
    @Published var loading = false
    @Published var error: String?
    @Published var tech = "—"
    @Published var path = "—"

    private var lastFetch: CLLocation?
    private let monitor = NWPathMonitor()
    private let tel = CTTelephonyNetworkInfo()

    init() {
        monitor.pathUpdateHandler = { [weak self] p in
            let s: String
            if p.status != .satisfied { s = "İnternet yok" }
            else if p.usesInterfaceType(.wifi) { s = "Wi-Fi" }
            else if p.usesInterfaceType(.cellular) { s = "Hücresel veri" }
            else { s = "Bağlı" }
            DispatchQueue.main.async { self?.path = s; self?.refreshTech() }
        }
        monitor.start(queue: DispatchQueue(label: "sig.path"))
        refreshTech()
    }

    func refreshTech() {
        let all = tel.serviceCurrentRadioAccessTechnology?.values.map { $0 } ?? []
        func name(_ r: String) -> String {
            switch r {
            case CTRadioAccessTechnologyNR: return "5G"
            case CTRadioAccessTechnologyNRNSA: return "5G (NSA)"
            case CTRadioAccessTechnologyLTE: return "4.5G / LTE"
            case CTRadioAccessTechnologyWCDMA, CTRadioAccessTechnologyHSDPA, CTRadioAccessTechnologyHSUPA: return "3G"
            case CTRadioAccessTechnologyEdge: return "EDGE"
            case CTRadioAccessTechnologyGPRS: return "GPRS"
            default: return r.replacingOccurrences(of: "CTRadioAccessTechnology", with: "")
            }
        }
        tech = all.isEmpty ? "Şebeke yok" : all.map(name).joined(separator: " · ")
    }

    var visible: [Tower] {
        radioFilter == "Hepsi" ? towers : towers.filter { $0.radio == radioFilter }
    }

    func update(location: CLLocation) {
        // Konum değişince mesafe/yön tazelenir, 600 m'den fazla gidince yeniden sorgulanır
        towers = towers.map { var t = $0; Self.measure(&t, from: location); return t }.sorted { $0.distance < $1.distance }
        if let last = lastFetch, last.distance(from: location) < 600 { return }
        fetch(location)
    }

    func fetch(_ loc: CLLocation) {
        let key = apiKey.trimmingCharacters(in: .whitespaces)
        guard !key.isEmpty else { error = nil; return }
        guard !loading else { return }
        loading = true
        error = nil
        lastFetch = loc
        let lat = loc.coordinate.latitude, lon = loc.coordinate.longitude
        let dLat = 0.0085, dLon = 0.0085 / max(0.2, cos(lat * .pi / 180))
        let bbox = String(format: "%.5f,%.5f,%.5f,%.5f", lat - dLat, lon - dLon, lat + dLat, lon + dLon)
        var c = URLComponents(string: "https://opencellid.org/cell/getInArea")!
        c.queryItems = [URLQueryItem(name: "key", value: key), URLQueryItem(name: "BBOX", value: bbox),
                        URLQueryItem(name: "mcc", value: "286"), URLQueryItem(name: "mnc", value: "\(mnc)"),
                        URLQueryItem(name: "limit", value: "50"), URLQueryItem(name: "format", value: "json")]
        URLSession.shared.dataTask(with: c.url!) { data, resp, err in
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            var towers: [Tower] = []
            var message: String?
            if err != nil {
                message = "İnternet bağlantısı yok."
            } else if let data, let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                if let cells = json["cells"] as? [[String: Any]] {
                    towers = Self.group(cells)
                    if towers.isEmpty { message = "Bu çevrede kayıtlı kule yok." }
                } else if json["count"] != nil {
                    message = "Bu çevrede kayıtlı kule yok."
                } else {
                    let e = ((json["error"] as? String) ?? "") + " " + ((json["message"] as? String) ?? "")
                    let l = e.lowercased()
                    if code == 401 || code == 403 || l.contains("key") || l.contains("token") { message = "API anahtarı geçersiz." }
                    else if code == 429 || l.contains("limit") || l.contains("exceed") { message = "Günlük sorgu sınırı doldu." }
                    else { message = "Sunucu hatası: \(e.trimmingCharacters(in: .whitespaces))" }
                }
            } else {
                message = "Sunucudan anlaşılmayan yanıt (HTTP \(code))."
            }
            DispatchQueue.main.async {
                self.loading = false
                self.error = message
                self.towers = towers.map { var t = $0; Self.measure(&t, from: loc); return t }.sorted { $0.distance < $1.distance }
                if message != nil && towers.isEmpty { self.lastFetch = nil }
            }
        }.resume()
    }

    /// Aynı kulenin antenlerini birleştirir (LTE: eNB = hücre kimliği / 256).
    private static func group(_ cells: [[String: Any]]) -> [Tower] {
        struct Acc { var lat = 0.0, lon = 0.0, w = 0.0, n = 0, samples = 0, range = 0, radio = "" }
        var acc: [String: Acc] = [:]
        for c in cells {
            guard let lat = (c["lat"] as? NSNumber)?.doubleValue, let lon = (c["lon"] as? NSNumber)?.doubleValue else { continue }
            let radio = (c["radio"] as? String) ?? "?"
            let cid = (c["cellid"] as? NSNumber)?.int64Value ?? 0
            let samples = (c["samples"] as? NSNumber)?.intValue ?? 1
            let key: String
            switch radio {
            case "LTE": key = "L\(cid / 256)"
            case "NR": key = "N\(cid / 4096)"
            default: key = "\(radio)-\(Int((lat * 2000).rounded()))-\(Int((lon * 2000).rounded()))"
            }
            let w = Double(max(1, samples))
            var a = acc[key] ?? Acc()
            a.lat += lat * w; a.lon += lon * w; a.w += w; a.n += 1; a.samples += samples
            a.range = max(a.range, (c["range"] as? NSNumber)?.intValue ?? 0)
            a.radio = radio
            acc[key] = a
        }
        return acc.map { k, a in
            Tower(id: k, coordinate: CLLocationCoordinate2D(latitude: a.lat / a.w, longitude: a.lon / a.w),
                  radio: a.radio, cells: a.n, samples: a.samples, range: a.range)
        }
    }

    static func measure(_ t: inout Tower, from loc: CLLocation) {
        let to = CLLocation(latitude: t.coordinate.latitude, longitude: t.coordinate.longitude)
        t.distance = loc.distance(from: to)
        let φ1 = loc.coordinate.latitude * .pi / 180, φ2 = t.coordinate.latitude * .pi / 180
        let Δλ = (t.coordinate.longitude - loc.coordinate.longitude) * .pi / 180
        let y = sin(Δλ) * cos(φ2)
        let x = cos(φ1) * sin(φ2) - sin(φ1) * cos(φ2) * cos(Δλ)
        var b = atan2(y, x) * 180 / .pi
        if b < 0 { b += 360 }
        t.bearing = b
    }
}

struct SignalView: View {
    @EnvironmentObject var s: SensorHub
    @StateObject private var model = SignalModel()
    @State private var region = MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: 39.0, longitude: 35.0),
                                                   span: MKCoordinateSpan(latitudeDelta: 0.03, longitudeDelta: 0.03))
    @State private var centered = false
    @State private var showSettings = false

    private var opColor: Color { SignalModel.operators.first { $0.0 == model.mnc }?.2 ?? K.orange }
    private var opName: String { SignalModel.operators.first { $0.0 == model.mnc }?.1 ?? "" }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 12) {
                    Picker("Operatör", selection: $model.mnc) {
                        ForEach(SignalModel.operators, id: \.0) { Text($0.1).tag($0.0) }
                    }
                    .pickerStyle(.segmented)

                    HStack(spacing: 12) {
                        StatTile(title: "Şebeke", value: model.tech, color: K.blue)
                        StatTile(title: "Veri", value: model.path)
                    }

                    if model.apiKey.trimmingCharacters(in: .whitespaces).isEmpty {
                        KCard(tint: K.yellow) {
                            Text("OpenCelliD anahtarı gerekli").font(.headline)
                            Text("Kule konumları için ücretsiz OpenCelliD anahtarı gir (Android'deki Sinyal Pusulası'nda kullandığın anahtar da olur). Günde 1.000 sorgu hakkı var.")
                                .font(.footnote)
                            Link("Anahtar al: opencellid.org", destination: URL(string: "https://opencellid.org/register.php")!)
                            Button("Anahtarı gir") { showSettings = true }.buttonStyle(.borderedProminent).tint(K.orange)
                        }
                    }

                    pointer

                    KCard(padding: 0) {
                        Map(coordinateRegion: $region, showsUserLocation: true, annotationItems: model.visible) { t in
                            MapAnnotation(coordinate: t.coordinate) {
                                Image(systemName: "antenna.radiowaves.left.and.right")
                                    .font(.system(size: 13, weight: .bold))
                                    .foregroundColor(.black)
                                    .padding(6)
                                    .background(Circle().fill(t.id == model.visible.first?.id ? opColor : Color.white))
                            }
                        }
                        .frame(height: 280)
                        .clipShape(RoundedRectangle(cornerRadius: 16))
                        .overlay(alignment: .bottomTrailing) {
                            LocateButton {
                                if let l = s.location {
                                    withAnimation { region = MKCoordinateRegion(center: l.coordinate,
                                        span: MKCoordinateSpan(latitudeDelta: 0.012, longitudeDelta: 0.012)) }
                                }
                            }
                            .padding(10)
                        }
                    }

                    Picker("Teknoloji", selection: $model.radioFilter) {
                        ForEach(["Hepsi", "LTE", "NR", "UMTS", "GSM"], id: \.self) { Text($0 == "NR" ? "5G" : $0).tag($0) }
                    }
                    .pickerStyle(.segmented)

                    if let e = model.error {
                        Text(e).font(.footnote).foregroundColor(K.red)
                    }
                    KCard {
                        HStack {
                            Text("Yakındaki \(opName) kuleleri").font(.headline)
                            Spacer()
                            if model.loading { ProgressView() }
                            Button { if let l = s.location { model.fetch(l) } } label: { Image(systemName: "arrow.clockwise") }
                        }
                        if model.visible.isEmpty && !model.loading {
                            Text(s.location == nil ? "Konum bekleniyor…" : "Liste boş.").font(.footnote).foregroundColor(K.muted)
                        }
                        ForEach(model.visible.prefix(12)) { t in
                            HStack {
                                Text(t.radio == "NR" ? "5G" : t.radio).font(.caption.bold()).frame(width: 44, alignment: .leading)
                                    .foregroundColor(opColor)
                                Text(Fmt.dist(t.distance)).font(.subheadline.monospacedDigit())
                                Text("\(Int(t.bearing))° \(Fmt.dir(t.bearing))").font(.caption).foregroundColor(K.muted)
                                Spacer()
                                Text("\(t.cells) anten").font(.caption).foregroundColor(K.muted)
                            }
                        }
                    }

                    KCard(tint: K.blue) {
                        Text("Sinyal gücünü (dBm) görmek için").font(.subheadline.bold())
                        Text("iPhone bağlı olduğun kuleyi ve sinyal gücünü uygulamalara vermiyor. Ama Telefon uygulamasında **\\*3001#12345#\\*** numarasını arayınca açılan Field Test ekranında (Serving Cell Info → RSRP) görebilirsin. -80 dBm iyi, -100 dBm zayıf, -110 dBm altı çok zayıf.")
                            .font(.footnote)
                        Text("Not: OpenCelliD konumları ölçümlerin ortalamasıdır; gerçek kule yerinden 100–300 m sapabilir.")
                            .font(.caption).foregroundColor(K.muted)
                    }
                }
                .padding()
            }
            .kScreen()
            .navigationTitle("Sinyal Pusulası")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button { showSettings = true } label: { Image(systemName: "key") } }
            .sheet(isPresented: $showSettings) { settings }
            .onAppear {
                model.refreshTech()
                if let l = s.location { model.update(location: l); center(l) }
            }
            .onReceive(s.$location.compactMap { $0 }) { l in
                model.update(location: l)
                if !centered { center(l) }
            }
            .onChange(of: model.mnc) { _ in if let l = s.location { model.fetch(l) } }
        }
    }

    private func center(_ l: CLLocation) {
        centered = true
        region = MKCoordinateRegion(center: l.coordinate, span: MKCoordinateSpan(latitudeDelta: 0.025, longitudeDelta: 0.025))
    }

    private var pointer: some View {
        KCard(tint: opColor) {
            if let t = model.visible.first {
                HStack(spacing: 16) {
                    ZStack {
                        Circle().stroke(K.border, lineWidth: 2)
                        Image(systemName: "location.north.fill")
                            .font(.system(size: 54, weight: .bold))
                            .foregroundColor(opColor)
                            .rotationEffect(.degrees(t.bearing - (s.heading ?? 0)))
                            .animation(.easeOut(duration: 0.25), value: s.heading)
                    }
                    .frame(width: 110, height: 110)
                    VStack(alignment: .leading, spacing: 4) {
                        Text("En yakın \(opName) kulesi").font(.caption).foregroundColor(K.muted)
                        Text(Fmt.dist(t.distance)).font(.system(size: 34, weight: .bold, design: .rounded))
                        Text("\(Int(t.bearing))° · \(Fmt.dir(t.bearing)) · \(t.radio == "NR" ? "5G" : t.radio)").font(.subheadline)
                        Text("Telefonu düz tut; ok kuleyi gösterir.").font(.caption2).foregroundColor(K.muted)
                    }
                    Spacer(minLength: 0)
                }
            } else {
                HStack {
                    Image(systemName: "location.north.circle").font(.largeTitle).foregroundColor(K.muted)
                    Text(model.loading ? "Kuleler aranıyor…" : "Kule bulunduğunda ok burada yönü gösterir.")
                        .font(.subheadline).foregroundColor(K.muted)
                }
            }
        }
    }

    private var settings: some View {
        NavigationStack {
            Form {
                Section(header: Text("OpenCelliD API anahtarı"), footer: Text("Anahtar sadece bu iPhone'da saklanır.")) {
                    TextField("pk.xxxxxxxx", text: $model.apiKey)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                        .font(.system(.body, design: .monospaced))
                    Link("Ücretsiz anahtar al", destination: URL(string: "https://opencellid.org/register.php")!)
                }
            }
            .navigationTitle("Ayarlar")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                Button("Kaydet") {
                    showSettings = false
                    if let l = s.location { model.fetch(l) }
                }
            }
        }
        .presentationDetents([.medium])
    }
}
