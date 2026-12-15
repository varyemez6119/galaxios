import Foundation
import CoreImage
import CoreGraphics
import CoreML


struct Detection: Identifiable {
    var box: CGRect      // kare (piksel) koordinatlarında
    let cls: Int
    let score: Float
    var id: Int = 0
}

/// Modelin sınıf listesi (kiriko_classes.txt: "ingilizce|türkçe"; ">hedef|istem" satırları hedef sınıfa birleşir).
enum Classes {
    private(set) static var en: [String] = []
    private(set) static var tr: [String] = []
    private(set) static var channel: [Int] = []

    static func load() {
        guard en.isEmpty, let url = Bundle.main.url(forResource: "kiriko_classes", withExtension: "txt"),
              let text = try? String(contentsOf: url, encoding: .utf8) else { return }
        let all = text.components(separatedBy: .newlines).filter { $0.contains("|") }
            .map { $0.split(separator: "|", omittingEmptySubsequences: false).map { $0.trimmingCharacters(in: .whitespaces) } }
        let rows = all.filter { !$0[0].hasPrefix(">") }
        en = rows.map { $0[0] }
        tr = rows.map { $0[1] }
        channel = all.map { r in
            let name = r[0].hasPrefix(">") ? String(r[0].dropFirst()) : r[0]
            return en.firstIndex(of: name) ?? -1
        }
    }

    static func index(_ name: String) -> Int { en.firstIndex(of: name) ?? -1 }
    static var count: Int { en.count }

    static func name(_ cls: Int) -> String {
        guard cls >= 0 && cls < tr.count else { return "?" }
        return tr[cls]
    }

    static let vehicleNames = ["car", "motorcycle", "bus", "truck", "van", "pickup truck", "minibus", "taxi", "ambulance",
                               "police car", "fire truck", "tractor", "tow truck", "tanker truck", "camper van", "bicycle", "scooter",
                               "atv quad bike", "dump truck", "concrete mixer truck", "crane truck", "trailer"]
    static var vehicles: Set<Int> { Set(vehicleNames.map(index).filter { $0 >= 0 }) }
    static var defaultEnabled: Set<Int> {
        vehicles.union([index("person"), index("license plate"), index("traffic light"), index("stop sign"),
                        index("dog"), index("cat"), index("horse"), index("cow")].filter { $0 >= 0 })
    }
}

/// YOLOv8 biçimli nesne tespiti, Core ML ile (iPhone'un yapay zekâ çipinde).
/// Model: Android'deki kiriko_vision.onnx'in Core ML'e çevrilmiş hali (giriş 1x3x320x320, çıkış 1x(4+C)xN).
final class Detector {
    let size = 320
    private var model: MLModel
    private let ci = CIContext(options: [.cacheIntermediates: false])
    private var rgba: [UInt8]
    private let input: MLMultiArray
    private(set) var lastMs: Double = 0
    private(set) var accelerated = true

    init(size: Int = 320, useCoreML: Bool = true) throws {
        Classes.load()
        guard let url = Bundle.main.url(forResource: "KirikoVision", withExtension: "mlmodelc") else {
            throw NSError(domain: "Kiriko", code: 1, userInfo: [NSLocalizedDescriptionKey: "Model dosyası bulunamadı"])
        }
        let cfg = MLModelConfiguration()
        cfg.computeUnits = useCoreML ? .all : .cpuOnly
        model = try MLModel(contentsOf: url, configuration: cfg)
        accelerated = useCoreML
        rgba = [UInt8](repeating: 0, count: 320 * 320 * 4)
        input = try MLMultiArray(shape: [1, 3, 320, 320], dataType: .float32)
    }

    /// Dikey kamera karesinde nesneleri bulur. Kutular kare piksel koordinatlarında döner.
    func detect(_ pb: CVPixelBuffer, conf: Float, iou: Float = 0.45, allowed: Set<Int>) throws -> [Detection] {
        let t0 = CFAbsoluteTimeGetCurrent()
        let img = CIImage(cvPixelBuffer: pb)
        let iw = img.extent.width, ih = img.extent.height
        let S = CGFloat(size)
        let r = min(S / iw, S / ih)
        let nw = iw * r, nh = ih * r
        let dx = (S - nw) / 2, dy = (S - nh) / 2
        let scaled = img.transformed(by: CGAffineTransform(scaleX: r, y: r).concatenating(CGAffineTransform(translationX: dx, y: dy)))
        let gray = CIImage(color: CIColor(red: 114 / 255, green: 114 / 255, blue: 114 / 255)).cropped(to: CGRect(x: 0, y: 0, width: S, height: S))
        let composed = scaled.composited(over: gray)
        let sz = size
        rgba.withUnsafeMutableBytes { buf in
            ci.render(composed, toBitmap: buf.baseAddress!, rowBytes: sz * 4,
                      bounds: CGRect(x: 0, y: 0, width: S, height: S), format: .RGBA8,
                      colorSpace: CGColorSpaceCreateDeviceRGB())
        }
        let area = size * size
        let out = input.dataPointer.bindMemory(to: Float.self, capacity: 3 * area)
        rgba.withUnsafeBufferPointer { px in
            for i in 0..<area {
                out[i] = Float(px[i * 4]) / 255
                out[area + i] = Float(px[i * 4 + 1]) / 255
                out[2 * area + i] = Float(px[i * 4 + 2]) / 255
            }
        }
        let provider = try MLDictionaryFeatureProvider(dictionary: ["images": MLFeatureValue(multiArray: input)])
        let result: MLFeatureProvider
        do {
            result = try model.prediction(from: provider)
        } catch where accelerated {
            // Sinir motoru bu modeli çalıştıramazsa işlemciye geç
            let cfg = MLModelConfiguration(); cfg.computeUnits = .cpuOnly
            if let url = Bundle.main.url(forResource: "KirikoVision", withExtension: "mlmodelc") { model = try MLModel(contentsOf: url, configuration: cfg) }
            accelerated = false
            result = try model.prediction(from: provider)
        }
        let name = result.featureNames.contains("output0") ? "output0" : (result.featureNames.first ?? "output0")
        guard let o = result.featureValue(for: name)?.multiArrayValue, o.shape.count == 3 else { return [] }
        let ch = o.shape[1].intValue, n = o.shape[2].intValue
        let s1 = o.strides[1].intValue, s2 = o.strides[2].intValue
        var vals = [Float](repeating: 0, count: ch * n)
        if o.dataType == .float16 {
            let p = o.dataPointer.bindMemory(to: Float16.self, capacity: o.count)
            for c in 0..<ch { for i in 0..<n { vals[c * n + i] = Float(p[c * s1 + i * s2]) } }
        } else if o.dataType == .double {
            let p = o.dataPointer.bindMemory(to: Double.self, capacity: o.count)
            for c in 0..<ch { for i in 0..<n { vals[c * n + i] = Float(p[c * s1 + i * s2]) } }
        } else {
            let p = o.dataPointer.bindMemory(to: Float.self, capacity: o.count)
            for c in 0..<ch { for i in 0..<n { vals[c * n + i] = p[c * s1 + i * s2] } }
        }
        var dets: [Detection] = []
        let map = Classes.channel
        for i in 0..<n {
            var best: Float = 0
            var bestC = -1
            for c in 4..<ch {
                let s = vals[c * n + i]
                if s > best { best = s; bestC = c - 4 }
            }
            if best < conf || bestC < 0 { continue }
            if bestC < map.count { bestC = map[bestC] }
            if bestC < 0 || !allowed.contains(bestC) { continue }
            let cx = CGFloat(vals[i]), cy = CGFloat(vals[n + i]), w = CGFloat(vals[2 * n + i]), h = CGFloat(vals[3 * n + i])
            let x1 = ((cx - w / 2) - dx) / r, y1 = ((cy - h / 2) - dy) / r
            let x2 = ((cx + w / 2) - dx) / r, y2 = ((cy + h / 2) - dy) / r
            let box = CGRect(x: max(0, x1), y: max(0, y1), width: min(iw, x2) - max(0, x1), height: min(ih, y2) - max(0, y1))
            if box.width > 1 && box.height > 1 { dets.append(Detection(box: box, cls: bestC, score: best)) }
        }
        lastMs = (CFAbsoluteTimeGetCurrent() - t0) * 1000
        return Detector.nms(dets, iou)
    }

    static func nms(_ dets: [Detection], _ thr: Float) -> [Detection] {
        var sorted = dets.sorted { $0.score > $1.score }
        var keep: [Detection] = []
        while !sorted.isEmpty && keep.count < 100 {
            let d = sorted.removeFirst()
            keep.append(d)
            sorted.removeAll { $0.cls == d.cls && iouOf($0.box, d.box) > thr }
        }
        return keep
    }
}

func iouOf(_ a: CGRect, _ b: CGRect) -> Float {
    let i = a.intersection(b)
    if i.isNull { return 0 }
    let inter = i.width * i.height
    let u = a.width * a.height + b.width * b.height - inter
    return u <= 0 ? 0 : Float(inter / u)
}

/// Basit IoU takipçisi: kareler arası aynı nesneye aynı #ID'yi verir, sayım çizgisi geçişlerini bulur.
final class Tracker {
    private final class Track {
        var box: CGRect
        let cls: Int
        let id: Int
        var missed = 0
        var crossed = false
        init(box: CGRect, cls: Int, id: Int) { self.box = box; self.cls = cls; self.id = id }
    }
    private var tracks: [Track] = []
    private var nextId = 1

    /// lineY: kare koordinatında sayım çizgisi. Geçen izlerin (id, sınıf, aşağı mı) listesi döner.
    func update(_ dets: inout [Detection], lineY: CGFloat?) -> [(Int, Int, Bool)] {
        var crossings: [(Int, Int, Bool)] = []
        var used = Set<ObjectIdentifier>()
        let order = dets.indices.sorted { dets[$0].score > dets[$1].score }
        for di in order {
            let d = dets[di]
            var best: Track?
            var bestIou: Float = 0.2
            for t in tracks where !used.contains(ObjectIdentifier(t)) && t.cls == d.cls {
                let v = iouOf(t.box, d.box)
                if v > bestIou { bestIou = v; best = t }
            }
            if best == nil {
                let reach = max(d.box.width, d.box.height) * 0.6
                var bestDist = reach
                for t in tracks where !used.contains(ObjectIdentifier(t)) && t.cls == d.cls {
                    let dist = hypot(t.box.midX - d.box.midX, t.box.midY - d.box.midY)
                    if dist < bestDist { bestDist = dist; best = t }
                }
            }
            if let t = best {
                if let y = lineY, !t.crossed {
                    let before = t.box.midY - y, after = d.box.midY - y
                    if before != 0 && after != 0 && (before < 0) != (after < 0) {
                        crossings.append((t.id, d.cls, before < 0))
                        t.crossed = true
                    }
                }
                t.box = d.box
                t.missed = 0
                used.insert(ObjectIdentifier(t))
                dets[di].id = t.id
            } else {
                let t = Track(box: d.box, cls: d.cls, id: nextId)
                nextId += 1
                tracks.append(t)
                used.insert(ObjectIdentifier(t))
                dets[di].id = t.id
            }
        }
        for t in tracks where !used.contains(ObjectIdentifier(t)) { t.missed += 1 }
        tracks.removeAll { $0.missed > 20 }
        return crossings
    }

    func reset() { tracks = []; nextId = 1 }
}
