import SwiftUI
import Vision
import AudioToolbox
import UIKit

final class RadarModel: ObservableObject {
    struct Plate: Identifiable {
        let id = UUID()
        let text: String
        let vehicle: String
        let time: Date
        let match: Bool
    }

    @Published var dets: [Detection] = []
    @Published var frameSize = CGSize(width: 720, height: 1280)
    @Published var ms: Double = 0
    @Published var status = "Model yükleniyor…"
    @Published var ready = false
    @Published var accelerated = false
    @Published var counts: [Int: Int] = [:]
    @Published var plates: [Plate] = []
    @Published var alarm: String?

    @Published var conf: Double = UserDefaults.standard.object(forKey: "radar.conf") as? Double ?? 0.35 {
        didSet { UserDefaults.standard.set(conf, forKey: "radar.conf") }
    }
    @Published var enabled: Set<Int> = [] {
        didSet { UserDefaults.standard.set(enabled.sorted(), forKey: "radar.classes") }
    }
    @Published var lineOn = UserDefaults.standard.bool(forKey: "radar.line") {
        didSet { UserDefaults.standard.set(lineOn, forKey: "radar.line"); tracker.reset() }
    }
    @Published var lineY: Double = 0.6
    @Published var ocrOn = UserDefaults.standard.object(forKey: "radar.ocr") as? Bool ?? true {
        didSet { UserDefaults.standard.set(ocrOn, forKey: "radar.ocr") }
    }
    @Published var watchlist: String = UserDefaults.standard.string(forKey: "radar.watch") ?? "" {
        didSet { UserDefaults.standard.set(watchlist, forKey: "radar.watch") }
    }

    private var detector: Detector?
    private let tracker = Tracker()
    private var busy = false
    private var plateTried: [Int: Date] = [:]
    private var plateIds: Set<Int> = []
    private let lock = NSLock()

    func load() {
        guard detector == nil else { return }
        DispatchQueue.global(qos: .userInitiated).async {
            do {
                let d = try Detector()
                DispatchQueue.main.async {
                    self.detector = d
                    self.accelerated = d.accelerated
                    if let saved = UserDefaults.standard.array(forKey: "radar.classes") as? [Int], !saved.isEmpty {
                        self.enabled = Set(saved)
                    } else {
                        self.enabled = Classes.defaultEnabled
                    }
                    self.ready = true
                    self.status = ""
                }
            } catch {
                DispatchQueue.main.async { self.status = "Model açılamadı: \(error.localizedDescription)" }
            }
        }
    }

    /// Kamera kuyruğunda çağrılır.
    func process(_ pb: CVPixelBuffer) {
        lock.lock()
        if busy || detector == nil { lock.unlock(); return }
        busy = true
        lock.unlock()
        defer { lock.lock(); busy = false; lock.unlock() }

        let w = CGFloat(CVPixelBufferGetWidth(pb)), h = CGFloat(CVPixelBufferGetHeight(pb))
        let allowed = enabled
        do {
            guard let det = detector else { return }
            var dets = try det.detect(pb, conf: Float(conf), allowed: allowed)
            let crossings = tracker.update(&dets, lineY: lineOn ? CGFloat(lineY) * h : nil)
            if ocrOn { readPlates(pb, dets: dets, size: CGSize(width: w, height: h)) }
            let ms = det.lastMs
            DispatchQueue.main.async {
                self.frameSize = CGSize(width: w, height: h)
                self.dets = dets
                self.ms = self.ms * 0.8 + ms * 0.2
                for c in crossings { self.counts[c.1, default: 0] += 1 }
            }
        } catch {
            // CoreML hızlandırma bu modelde çalışmazsa CPU ile yeniden aç
            if detector?.accelerated == true, let cpu = try? Detector(useCoreML: false) {
                detector = cpu
                DispatchQueue.main.async { self.accelerated = false }
            } else {
                DispatchQueue.main.async { self.status = "Tespit hatası: \(error.localizedDescription)" }
            }
        }
    }

    func resetCounts() { counts = [:]; tracker.reset() }

    // MARK: Plaka okuma (Apple Vision OCR)

    private static let plateRegex = try! NSRegularExpression(pattern: "^(0[1-9]|[1-7][0-9]|8[01])[A-Z]{1,3}[0-9]{2,4}$")

    private func readPlates(_ pb: CVPixelBuffer, dets: [Detection], size: CGSize) {
        let plateCls = Classes.index("license plate")
        guard plateCls >= 0 else { return }
        let now = Date()
        for d in dets where d.cls == plateCls && !plateIds.contains(d.id) {
            if let last = plateTried[d.id], now.timeIntervalSince(last) < 0.5 { continue }
            plateTried[d.id] = now
            guard d.box.width > 40 else { continue }
            let roi = CGRect(x: d.box.minX / size.width, y: 1 - d.box.maxY / size.height,
                             width: d.box.width / size.width, height: d.box.height / size.height)
                .insetBy(dx: -0.01, dy: -0.01).intersection(CGRect(x: 0, y: 0, width: 1, height: 1))
            let req = VNRecognizeTextRequest()
            req.recognitionLevel = .accurate
            req.usesLanguageCorrection = false
            req.regionOfInterest = roi
            let handler = VNImageRequestHandler(cvPixelBuffer: pb, orientation: .up)
            try? handler.perform([req])
            let raw = (req.results ?? []).compactMap { $0.topCandidates(1).first?.string }.joined()
            let text = Self.normalize(raw)
            guard Self.plateRegex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)) != nil else { continue }
            plateIds.insert(d.id)
            let vehicle = dets.filter { Classes.vehicles.contains($0.cls) && $0.box.intersects(d.box) }
                .max { $0.box.width < $1.box.width }.map { Classes.name($0.cls) } ?? "araç"
            let list = Set(watchlist.components(separatedBy: CharacterSet(charactersIn: ",;\n ")).map(Self.normalize).filter { $0.count >= 4 })
            let match = list.contains(text) || list.contains { Self.oneOff($0, text) }
            DispatchQueue.main.async {
                if self.plates.contains(where: { $0.text == text && now.timeIntervalSince($0.time) < 60 }) { return }
                self.plates.insert(Plate(text: Self.pretty(text), vehicle: vehicle, time: now, match: match), at: 0)
                if match { self.fireAlarm("Aranan plaka: \(Self.pretty(text))") }
            }
        }
        if plateTried.count > 300 { plateTried = [:] }
    }

    static func normalize(_ s: String) -> String {
        s.uppercased().replacingOccurrences(of: "TR", with: "", options: .anchored)
            .filter { $0.isASCII && ($0.isLetter || $0.isNumber) }
    }

    static func pretty(_ p: String) -> String {
        // 34ABC123 -> 34 ABC 123
        let chars = Array(p)
        var out = ""
        for (i, c) in chars.enumerated() {
            if i > 0 && (c.isLetter != chars[i - 1].isLetter) { out += " " }
            out.append(c)
        }
        return out
    }

    static func oneOff(_ a: String, _ b: String) -> Bool {
        guard a.count == b.count else { return false }
        return zip(a, b).filter { $0 != $1 }.count == 1
    }

    func fireAlarm(_ text: String) {
        alarm = text
        AudioServicesPlaySystemSound(1005)
        UINotificationFeedbackGenerator().notificationOccurred(.warning)
        DispatchQueue.main.asyncAfter(deadline: .now() + 4) { if self.alarm == text { self.alarm = nil } }
    }
}

struct RadarView: View {
    @StateObject private var model = RadarModel()
    @StateObject private var camera = CameraFeed(frames: true)
    @State private var showSettings = false
    @State private var showPlates = false

    var body: some View {
        GeometryReader { geo in
            ZStack {
                if camera.authorized {
                    CameraPreview(session: camera.session).ignoresSafeArea()
                } else {
                    Color.black.ignoresSafeArea()
                }
                overlay(geo.size)
                    .allowsHitTesting(false)
                    .ignoresSafeArea()
                VStack(spacing: 8) {
                    topBar
                    if let a = model.alarm {
                        Label(a, systemImage: "bell.and.waves.left.and.right.fill")
                            .font(.headline).padding(12)
                            .background(RoundedRectangle(cornerRadius: 12).fill(K.red))
                            .transition(.move(edge: .top))
                    }
                    Spacer()
                    bottomPanel
                }
                .padding(.horizontal)
                .padding(.bottom, 8)
                if !model.status.isEmpty {
                    Text(model.status).padding().background(RoundedRectangle(cornerRadius: 12).fill(.black.opacity(0.7)))
                }
                if camera.denied {
                    Text("Kamera izni yok. Ayarlar → Kiriko → Kamera.").padding()
                        .background(RoundedRectangle(cornerRadius: 12).fill(.black.opacity(0.7)))
                }
            }
        }
        .onAppear {
            model.load()
            let m = model
            camera.onFrame = { [weak m] pb in m?.process(pb) }
            camera.start()
            UIApplication.shared.isIdleTimerDisabled = true
        }
        .onDisappear {
            camera.stop()
            UIApplication.shared.isIdleTimerDisabled = false
        }
        .sheet(isPresented: $showSettings) { RadarSettings(model: model) }
        .sheet(isPresented: $showPlates) { PlateList(model: model) }
    }

    private var topBar: some View {
        HStack(spacing: 8) {
            HStack(spacing: 6) {
                Circle().fill(model.ready ? K.green : K.yellow).frame(width: 8)
                Text("AI Radar").bold()
                Text(model.ready ? "\(Int(model.ms)) ms\(model.accelerated ? " · NE" : "")" : "…")
                    .font(.caption.monospacedDigit()).foregroundColor(K.muted)
            }
            .padding(.horizontal, 12).padding(.vertical, 8)
            .background(Capsule().fill(.black.opacity(0.55)))
            Spacer()
            Button { showPlates = true } label: { roundIcon("text.viewfinder", badge: model.plates.count) }
            Button { model.lineOn.toggle() } label: { roundIcon(model.lineOn ? "line.horizontal.3.decrease.circle.fill" : "line.horizontal.3.decrease.circle") }
            Button { showSettings = true } label: { roundIcon("slider.horizontal.3") }
        }
        .padding(.top, 6)
    }

    private func roundIcon(_ name: String, badge: Int = 0) -> some View {
        Image(systemName: name).font(.system(size: 17, weight: .semibold)).foregroundColor(.white)
            .frame(width: 40, height: 40).background(Circle().fill(.black.opacity(0.55)))
            .overlay(alignment: .topTrailing) {
                if badge > 0 {
                    Text("\(badge)").font(.caption2.bold()).padding(4).background(Circle().fill(K.orange)).offset(x: 4, y: -4)
                }
            }
    }

    private var bottomPanel: some View {
        let live = Dictionary(grouping: model.dets, by: { $0.cls }).mapValues { $0.count }
        let rows = (model.lineOn ? model.counts : live).sorted { $0.value > $1.value }.prefix(6)
        return VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(model.lineOn ? "Çizgiyi geçen" : "Ekranda").font(.caption.bold()).foregroundColor(K.blue)
                Spacer()
                if model.lineOn {
                    Button("Sıfırla") { model.resetCounts() }.font(.caption.bold())
                }
            }
            if rows.isEmpty {
                Text(model.lineOn ? "Henüz geçen yok" : "Nesne yok").font(.caption).foregroundColor(K.muted)
            }
            ForEach(Array(rows), id: \.key) { e in
                HStack {
                    Text(Classes.name(e.key).capitalized(with: Fmt.tr)).font(.subheadline)
                    Spacer()
                    Text("\(e.value)").font(.subheadline.monospacedDigit().bold()).foregroundColor(K.orange)
                }
            }
        }
        .padding(12)
        .frame(maxWidth: 260)
        .background(RoundedRectangle(cornerRadius: 14).fill(.black.opacity(0.6)))
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// Kare koordinatlarını ekran koordinatlarına çevirip kutuları çizer (önizleme ekranı doldurur).
    private func overlay(_ view: CGSize) -> some View {
        Canvas { ctx, size in
            let fw = model.frameSize.width, fh = model.frameSize.height
            let s = max(size.width / fw, size.height / fh)
            let ox = (size.width - fw * s) / 2, oy = (size.height - fh * s) / 2
            func map(_ r: CGRect) -> CGRect {
                CGRect(x: r.minX * s + ox, y: r.minY * s + oy, width: r.width * s, height: r.height * s)
            }
            if model.lineOn {
                let y = CGFloat(model.lineY) * fh * s + oy
                var p = Path()
                p.move(to: CGPoint(x: 0, y: y)); p.addLine(to: CGPoint(x: size.width, y: y))
                ctx.stroke(p, with: .color(K.yellow), style: StrokeStyle(lineWidth: 2, dash: [10, 6]))
            }
            let plateCls = Classes.index("license plate")
            for d in model.dets {
                let r = map(d.box)
                let color: Color = d.cls == plateCls ? K.yellow : (Classes.vehicles.contains(d.cls) ? K.orange :
                                    (d.cls == Classes.index("person") ? K.blue : K.green))
                ctx.stroke(Path(roundedRect: r, cornerRadius: 6), with: .color(color), lineWidth: 2.5)
                let label = "\(Classes.name(d.cls)) #\(d.id) \(Int(d.score * 100))%"
                let text = ctx.resolve(Text(label).font(.system(size: 12, weight: .bold)).foregroundColor(.black))
                let ts = text.measure(in: CGSize(width: 400, height: 40))
                let bg = CGRect(x: r.minX, y: max(0, r.minY - ts.height - 4), width: ts.width + 8, height: ts.height + 4)
                ctx.fill(Path(roundedRect: bg, cornerRadius: 4), with: .color(color))
                ctx.draw(text, at: CGPoint(x: bg.minX + 4, y: bg.midY), anchor: .leading)
            }
        }
    }
}

private struct RadarSettings: View {
    @ObservedObject var model: RadarModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                Section("Algılama") {
                    VStack(alignment: .leading) {
                        Text("Güven eşiği: %\(Int(model.conf * 100))")
                        Slider(value: $model.conf, in: 0.15...0.8)
                    }
                    Toggle("Sayım çizgisi", isOn: $model.lineOn)
                    if model.lineOn {
                        VStack(alignment: .leading) {
                            Text("Çizgi konumu")
                            Slider(value: $model.lineY, in: 0.2...0.9)
                        }
                    }
                }
                Section(header: Text("Plaka okuma"), footer: Text("Plakalar iPhone'un kendi metin tanıma motoruyla, internet olmadan okunur. Listedeki bir plaka (tek harf farkıyla da) görülürse sesli ve titreşimli alarm çalar.")) {
                    Toggle("Plakaları oku", isOn: $model.ocrOn)
                    TextField("Aranan plakalar (virgülle ayır)", text: $model.watchlist, axis: .vertical)
                        .textInputAutocapitalization(.characters).autocorrectionDisabled()
                }
                Section {
                    Button("Araç + insan") { model.enabled = Classes.defaultEnabled }
                    Button("Hepsini seç") { model.enabled = Set(0..<Classes.count) }
                    Button("Hiçbiri", role: .destructive) { model.enabled = [] }
                } header: { Text("Sınıflar (\(model.enabled.count)/\(Classes.count))") }
                Section {
                    ForEach(0..<Classes.count, id: \.self) { i in
                        Toggle(Classes.name(i).capitalized(with: Fmt.tr), isOn: Binding(
                            get: { model.enabled.contains(i) },
                            set: { on in if on { model.enabled.insert(i) } else { model.enabled.remove(i) } }))
                    }
                }
            }
            .navigationTitle("Radar ayarları")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Kapat") { dismiss() } }
        }
    }
}

private struct PlateList: View {
    @ObservedObject var model: RadarModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                if model.plates.isEmpty {
                    Text("Henüz plaka okunmadı. Plaka sınıfı açık olmalı ve plaka kamerada yeterince büyük görünmeli.")
                        .foregroundColor(K.muted)
                }
                ForEach(model.plates) { p in
                    HStack {
                        VStack(alignment: .leading) {
                            Text(p.text).font(.system(.title3, design: .monospaced).bold())
                                .foregroundColor(p.match ? K.red : .white)
                            Text(p.vehicle.capitalized(with: Fmt.tr)).font(.caption).foregroundColor(K.muted)
                        }
                        Spacer()
                        Text(p.time, style: .time).font(.caption).foregroundColor(K.muted)
                    }
                }
            }
            .navigationTitle("Okunan plakalar")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Temizle", role: .destructive) { model.plates = [] }.disabled(model.plates.isEmpty)
                }
                ToolbarItem(placement: .confirmationAction) {
                    if !model.plates.isEmpty {
                        ShareLink(item: model.plates.map { "\($0.text)\t\($0.vehicle)\t\($0.time.formatted(date: .numeric, time: .standard))" }.joined(separator: "\n"))
                    }
                }
                ToolbarItem(placement: .primaryAction) { Button("Kapat") { dismiss() } }
            }
        }
    }
}
