import SwiftUI

/// HUD göstergelerinin çizimi. Her gösterge kendi merkezine göre (0,0) çizilir.
enum HudDraw {
    static func widgetSize(_ w: HudWidget, short: CGFloat) -> CGSize {
        CGSize(width: w.type.size.width * short * w.scale, height: w.type.size.height * short * w.scale)
    }

    static func draw(_ c: GraphicsContext, _ type: WidgetType, size: CGSize, theme t: HudTheme, data d: HudData, view: CGSize) {
        var g = c
        let glow: CGFloat = {
            switch t {
            case .minimal: return 0
            case .glass: return 0.015
            case .sport: return 0.008
            case .jet: return 0.02
            case .cyberpunk, .tactical: return 0.05
            default: return 0.03
            }
        }() * min(size.width, size.height)
        if glow > 0 { g.addFilter(.shadow(color: t.primary.opacity(0.7), radius: glow)) }
        let w = size.width, h = size.height
        let lw = max(1.2, min(w, h) * 0.018) * t.lineWeight
        switch type {
        case .frame: HudFrames.draw(g, w: w, h: h, theme: t, data: d)
        case .map:
            // Haritanın kendisi ayrı katmanda; burada sadece çerçeve
            let r = CGRect(x: -w / 2, y: -h / 2, width: w, height: h)
            g.stroke(Path(roundedRect: r, cornerRadius: min(w, h) * 0.12), with: .color(t.primary), lineWidth: lw * 1.2)
            text(g, "GPS", CGPoint(x: -w / 2 + h * 0.1, y: -h / 2 + h * 0.09), size: h * 0.08, color: t.accent, weight: .bold, anchor: .leading)
        case .speed:
            arcGauge(g, w, h, t, lw, value: d.speed, max: 200, text: d.speed.map { "\(Int($0.rounded()))" } ?? "--", unit: "km/sa", label: "HIZ")
        case .rpm:
            arcGauge(g, w, h, t, lw, value: d.rpm, max: 7000, text: d.rpm.map { "\(Int($0.rounded()))" } ?? (d.obdConnected ? "…" : "OBD"), unit: "rpm", label: "DEVİR", red: 5000)
        case .compass: compass(g, w, h, t, lw, d.heading)
        case .horizon: horizon(g, w, h, t, lw, d)
        case .gforce: gforce(g, w, h, t, lw, d)
        case .altitude: valueBox(g, w, h, t, lw, "İRTİFA", d.altitude.map { "\(Int($0.rounded()))" } ?? "--", "m")
        case .clock:
            let f = DateFormatter(); f.dateFormat = "HH:mm:ss"
            valueBox(g, w, h, t, lw, "SAAT", f.string(from: d.now), "")
        case .battery:
            valueBox(g, w, h, t, lw, d.charging ? "PİL ⚡" : "PİL", d.battery.map { "\($0)" } ?? "--", "%",
                     warn: (d.battery ?? 100) < 15)
        case .coords:
            let s = (d.lat != nil && d.lon != nil) ? String(format: "%.5f°  %.5f°", d.lat!, d.lon!) : "Konum bekleniyor"
            valueBox(g, w, h, t, lw, d.accuracy.map { "KONUM ±\(Int($0)) m" } ?? "KONUM", s, "", small: true)
        case .tilt:
            let side = d.roll > 1 ? "S" : (d.roll < -1 ? "L" : "")
            valueBox(g, w, h, t, lw, "YATIŞ · EĞİM", "\(Int(abs(d.roll).rounded()))°\(side)  \(Int(d.pitch.rounded()))°", "", small: false)
        case .pressure: valueBox(g, w, h, t, lw, "BASINÇ", d.pressure.map { String(format: "%.1f", $0) } ?? "--", "hPa")
        case .worldHorizon: worldHorizon(g, w, h, t, lw, d, view)
        case .max:
            let s = "\(Int(d.maxSpeed.rounded())) km/sa · \(String(format: "%.2f", d.maxG)) G · L\(Int(d.maxLeanL))° S\(Int(d.maxLeanR))°"
            valueBox(g, w, h, t, lw, "MAKSİMUM", s, "", small: true)
        case .coolant: obdBox(g, w, h, t, lw, "SU", d.coolant, "°C", 0, d.obdConnected, warn: (d.coolant ?? 0) > 105)
        case .throttle: obdBox(g, w, h, t, lw, "GAZ", d.throttle, "%", 0, d.obdConnected, bar: (d.throttle ?? 0) / 100)
        case .load: obdBox(g, w, h, t, lw, "YÜK", d.load, "%", 0, d.obdConnected, bar: (d.load ?? 0) / 100)
        case .fuel: obdBox(g, w, h, t, lw, "YAKIT", d.fuel, "%", 0, d.obdConnected, bar: (d.fuel ?? 0) / 100, warn: (d.fuel ?? 100) < 12)
        case .voltage: obdBox(g, w, h, t, lw, "AKÜ", d.voltage, "V", 1, d.obdConnected, warn: (d.voltage ?? 13) < 12)
        case .intake: obdBox(g, w, h, t, lw, "EMME", d.intake, "°C", 0, d.obdConnected)
        }
    }

    // MARK: - Yardımcılar

    static func text(_ g: GraphicsContext, _ s: String, _ p: CGPoint, size: CGFloat, color: Color,
                     weight: Font.Weight = .semibold, anchor: UnitPoint = .center, mono: Bool = true) {
        let font = mono ? Font.system(size: size, weight: weight, design: .monospaced) : Font.system(size: size, weight: weight)
        g.draw(Text(s).font(font).foregroundColor(color), at: p, anchor: anchor)
    }

    private static func panel(_ g: GraphicsContext, _ w: CGFloat, _ h: CGFloat, _ t: HudTheme, _ lw: CGFloat) {
        let r = CGRect(x: -w / 2, y: -h / 2, width: w, height: h)
        if t.glass {
            g.fill(Path(roundedRect: r, cornerRadius: h * 0.25), with: .color(.white.opacity(0.08)))
            g.stroke(Path(roundedRect: r, cornerRadius: h * 0.25), with: .color(t.primary.opacity(0.5)), lineWidth: lw * 0.7)
        } else if t == .sport || t == .jet || t == .tactical {
            // köşeleri kesik çerçeve
            let k = h * 0.25
            var p = Path()
            p.move(to: CGPoint(x: r.minX + k, y: r.minY)); p.addLine(to: CGPoint(x: r.maxX, y: r.minY))
            p.addLine(to: CGPoint(x: r.maxX, y: r.maxY - k)); p.addLine(to: CGPoint(x: r.maxX - k, y: r.maxY))
            p.addLine(to: CGPoint(x: r.minX, y: r.maxY)); p.addLine(to: CGPoint(x: r.minX, y: r.minY + k)); p.closeSubpath()
            g.fill(p, with: .color(.black.opacity(0.25)))
            g.stroke(p, with: .color(t.primary.opacity(0.7)), lineWidth: lw * 0.7)
        } else {
            // köşe parantezleri
            let k = min(w, h) * 0.25
            var p = Path()
            for (sx, sy) in [(-1.0, -1.0), (1, -1), (1, 1), (-1, 1)] {
                let cx = CGFloat(sx) * w / 2, cy = CGFloat(sy) * h / 2
                p.move(to: CGPoint(x: cx - CGFloat(sx) * k, y: cy)); p.addLine(to: CGPoint(x: cx, y: cy))
                p.addLine(to: CGPoint(x: cx, y: cy - CGFloat(sy) * k))
            }
            g.fill(Path(CGRect(x: -w / 2, y: -h / 2, width: w, height: h)), with: .color(.black.opacity(0.18)))
            g.stroke(p, with: .color(t.primary), lineWidth: lw)
        }
    }

    private static func valueBox(_ g: GraphicsContext, _ w: CGFloat, _ h: CGFloat, _ t: HudTheme, _ lw: CGFloat,
                                 _ label: String, _ value: String, _ unit: String, small: Bool = false, warn: Bool = false) {
        panel(g, w, h, t, lw)
        text(g, label, CGPoint(x: -w / 2 + h * 0.3, y: -h * 0.22), size: h * 0.22, color: t.secondary, anchor: .leading)
        let color = warn ? Color(hex: 0xFF3B30) : t.accent
        let vs = small ? h * 0.3 : h * 0.42
        text(g, value + (unit.isEmpty ? "" : " " + unit), CGPoint(x: -w / 2 + h * 0.3, y: h * 0.17), size: vs, color: color, weight: .bold, anchor: .leading)
    }

    private static func obdBox(_ g: GraphicsContext, _ w: CGFloat, _ h: CGFloat, _ t: HudTheme, _ lw: CGFloat,
                               _ label: String, _ v: Double?, _ unit: String, _ dec: Int, _ conn: Bool,
                               bar: Double? = nil, warn: Bool = false) {
        let s = v.map { String(format: "%.\(dec)f", $0) } ?? (conn ? "…" : "OBD yok")
        valueBox(g, w, h, t, lw, label, s, v == nil ? "" : unit, warn: warn)
        if let b = bar, v != nil {
            let bw = w * 0.32, bh = h * 0.14
            let r = CGRect(x: w / 2 - bw - h * 0.25, y: -bh / 2, width: bw, height: bh)
            g.stroke(Path(r), with: .color(t.secondary.opacity(0.6)), lineWidth: 1)
            g.fill(Path(CGRect(x: r.minX, y: r.minY, width: bw * CGFloat(max(0, min(1, b))), height: bh)), with: .color(t.primary))
        }
    }

    private static func arcGauge(_ g: GraphicsContext, _ w: CGFloat, _ h: CGFloat, _ t: HudTheme, _ lw: CGFloat,
                                 value: Double?, max m: Double, text s: String, unit: String, label: String, red: Double? = nil) {
        let r = min(w, h * 1.25) * 0.46
        let center = CGPoint(x: 0, y: h * 0.08)
        let start = Angle.degrees(150), sweep = 240.0
        var bg = Path()
        bg.addArc(center: center, radius: r, startAngle: start, endAngle: start + .degrees(sweep), clockwise: false)
        g.stroke(bg, with: .color(t.secondary.opacity(0.25)), style: StrokeStyle(lineWidth: lw * 3, lineCap: .round))
        // çentikler
        for i in 0...12 {
            let a = (150 + sweep * Double(i) / 12) * .pi / 180
            let inner = r - lw * (i % 3 == 0 ? 6 : 3.5)
            var p = Path()
            p.move(to: CGPoint(x: center.x + cos(a) * inner, y: center.y + sin(a) * inner))
            p.addLine(to: CGPoint(x: center.x + cos(a) * (r - lw * 2), y: center.y + sin(a) * (r - lw * 2)))
            g.stroke(p, with: .color(t.secondary.opacity(0.7)), lineWidth: lw * 0.6)
        }
        if let red {
            var rp = Path()
            rp.addArc(center: center, radius: r, startAngle: start + .degrees(sweep * red / m), endAngle: start + .degrees(sweep), clockwise: false)
            g.stroke(rp, with: .color(Color(hex: 0xFF3B30).opacity(0.5)), style: StrokeStyle(lineWidth: lw * 3))
        }
        if let v = value {
            let f = max(0, min(1, v / m))
            var p = Path()
            p.addArc(center: center, radius: r, startAngle: start, endAngle: start + .degrees(sweep * f), clockwise: false)
            let col = (red != nil && v >= red!) ? Color(hex: 0xFF3B30) : t.primary
            g.stroke(p, with: .color(col), style: StrokeStyle(lineWidth: lw * 3, lineCap: .round))
        }
        text(g, s, CGPoint(x: center.x, y: center.y - r * 0.08), size: r * 0.62, color: t.accent, weight: .bold)
        text(g, unit, CGPoint(x: center.x, y: center.y + r * 0.42), size: r * 0.2, color: t.secondary)
        text(g, label, CGPoint(x: center.x, y: center.y + r * 0.78), size: r * 0.18, color: t.primary)
    }

    private static func frame(_ g: GraphicsContext, _ w: CGFloat, _ h: CGFloat, _ t: HudTheme, _ lw: CGFloat) {
        let r = min(w, h) / 2
        var p = Path()
        switch t {
        case .iron:
            for (k, a0) in [(0.95, 20.0), (0.75, 60.0), (0.55, 100.0)] {
                for q in 0..<3 {
                    let s = a0 + Double(q) * 120
                    var arc = Path()
                    arc.addArc(center: .zero, radius: r * k, startAngle: .degrees(s), endAngle: .degrees(s + 80), clockwise: false)
                    g.stroke(arc, with: .color(q == 0 ? t.accent : t.primary.opacity(0.8)), lineWidth: lw)
                }
            }
        case .pilot, .jet:
            // uçuş yolu işareti
            p.addEllipse(in: CGRect(x: -r * 0.08, y: -r * 0.08, width: r * 0.16, height: r * 0.16))
            p.move(to: CGPoint(x: -r * 0.3, y: 0)); p.addLine(to: CGPoint(x: -r * 0.08, y: 0))
            p.move(to: CGPoint(x: r * 0.08, y: 0)); p.addLine(to: CGPoint(x: r * 0.3, y: 0))
            p.move(to: CGPoint(x: 0, y: -r * 0.08)); p.addLine(to: CGPoint(x: 0, y: -r * 0.2))
            g.stroke(p, with: .color(t.primary), lineWidth: lw * 1.3)
            var box = Path()
            box.addRoundedRect(in: CGRect(x: -r * 0.9, y: -r * 0.9, width: r * 1.8, height: r * 1.8), cornerSize: CGSize(width: r * 0.1, height: r * 0.1))
            g.stroke(box, with: .color(t.secondary.opacity(0.35)), style: StrokeStyle(lineWidth: lw * 0.6, dash: [r * 0.06, r * 0.06]))
        case .tactical:
            p.move(to: CGPoint(x: -r, y: 0)); p.addLine(to: CGPoint(x: r, y: 0))
            p.move(to: CGPoint(x: 0, y: -r)); p.addLine(to: CGPoint(x: 0, y: r))
            g.stroke(p, with: .color(t.primary.opacity(0.8)), lineWidth: lw * 0.8)
            for i in -4...4 where i != 0 {
                let o = CGFloat(i) * r / 5
                g.fill(Path(ellipseIn: CGRect(x: o - lw * 1.3, y: -lw * 1.3, width: lw * 2.6, height: lw * 2.6)), with: .color(t.primary))
                g.fill(Path(ellipseIn: CGRect(x: -lw * 1.3, y: o - lw * 1.3, width: lw * 2.6, height: lw * 2.6)), with: .color(t.primary))
            }
            g.stroke(Path(ellipseIn: CGRect(x: -r * 0.12, y: -r * 0.12, width: r * 0.24, height: r * 0.24)), with: .color(t.accent), lineWidth: lw)
        default:
            g.stroke(Path(ellipseIn: CGRect(x: -r * 0.85, y: -r * 0.85, width: r * 1.7, height: r * 1.7)),
                     with: .color(t.primary.opacity(0.5)), style: StrokeStyle(lineWidth: lw, dash: [r * 0.2, r * 0.12]))
            let k = r * 0.25
            for (sx, sy) in [(-1.0, -1.0), (1, -1), (1, 1), (-1, 1)] {
                let cx = CGFloat(sx) * r, cy = CGFloat(sy) * r
                p.move(to: CGPoint(x: cx - CGFloat(sx) * k, y: cy)); p.addLine(to: CGPoint(x: cx, y: cy)); p.addLine(to: CGPoint(x: cx, y: cy - CGFloat(sy) * k))
            }
            p.move(to: CGPoint(x: -r * 0.12, y: 0)); p.addLine(to: CGPoint(x: r * 0.12, y: 0))
            p.move(to: CGPoint(x: 0, y: -r * 0.12)); p.addLine(to: CGPoint(x: 0, y: r * 0.12))
            g.stroke(p, with: .color(t.primary), lineWidth: lw * 1.2)
            g.fill(Path(ellipseIn: CGRect(x: -lw * 1.5, y: -lw * 1.5, width: lw * 3, height: lw * 3)), with: .color(t.accent))
        }
    }

    private static func compass(_ g: GraphicsContext, _ w: CGFloat, _ h: CGFloat, _ t: HudTheme, _ lw: CGFloat, _ heading: Double?) {
        let span = 120.0
        let hd = heading ?? 0
        var clip = g
        clip.clip(to: Path(CGRect(x: -w / 2, y: -h / 2, width: w, height: h)))
        let base = h * 0.1
        var ticks = Path()
        var deg = Int((hd - span / 2).rounded(.down) / 5) * 5 - 5
        while Double(deg) <= hd + span / 2 + 5 {
            let x = CGFloat((Double(deg) - hd) / span) * w
            let major = deg % 30 == 0
            ticks.move(to: CGPoint(x: x, y: base))
            ticks.addLine(to: CGPoint(x: x, y: base - (major ? h * 0.35 : (deg % 10 == 0 ? h * 0.22 : h * 0.12))))
            if major {
                let n = ((deg % 360) + 360) % 360
                let names = [0: "K", 90: "D", 180: "G", 270: "B", 45: "KD", 135: "GD", 225: "GB", 315: "KB"]
                let label = names[n] ?? "\(n)"
                clip.draw(Text(label).font(.system(size: h * (names[n] != nil ? 0.3 : 0.22), weight: .bold, design: .monospaced))
                    .foregroundColor(names[n] != nil ? t.accent : t.secondary), at: CGPoint(x: x, y: base + h * 0.22))
            }
            deg += 5
        }
        clip.stroke(ticks, with: .color(t.primary), lineWidth: lw * 0.8)
        // merkez işareti
        var m = Path()
        m.move(to: CGPoint(x: 0, y: base + h * 0.02)); m.addLine(to: CGPoint(x: -h * 0.1, y: h * 0.48)); m.addLine(to: CGPoint(x: h * 0.1, y: h * 0.48)); m.closeSubpath()
        g.fill(m, with: .color(t.accent))
        let label = heading.map { String(format: "%03d°", Int($0.rounded()) % 360) } ?? "---"
        let box = CGRect(x: -h * 0.55, y: -h * 0.5, width: h * 1.1, height: h * 0.32)
        g.fill(Path(roundedRect: box, cornerRadius: 3), with: .color(.black.opacity(0.45)))
        g.stroke(Path(roundedRect: box, cornerRadius: 3), with: .color(t.primary), lineWidth: lw * 0.7)
        text(g, label, CGPoint(x: 0, y: box.midY), size: h * 0.22, color: t.accent, weight: .bold)
    }

    private static func horizon(_ g: GraphicsContext, _ w: CGFloat, _ h: CGFloat, _ t: HudTheme, _ lw: CGFloat, _ d: HudData) {
        let r = min(w, h) / 2
        let circle = Path(ellipseIn: CGRect(x: -r, y: -r, width: 2 * r, height: 2 * r))
        var inner = g
        inner.clip(to: circle)
        let pxPerDeg = r / 45
        inner.translateBy(x: 0, y: CGFloat(d.pitch) * pxPerDeg)
        inner.rotate(by: .degrees(-d.roll))
        inner.fill(Path(CGRect(x: -3 * r, y: -3 * r, width: 6 * r, height: 3 * r)), with: .color(t.secondary.opacity(0.18)))
        inner.fill(Path(CGRect(x: -3 * r, y: 0, width: 6 * r, height: 3 * r)), with: .color(Color(hex: 0x6B3E1E).opacity(0.35)))
        var line = Path()
        line.move(to: CGPoint(x: -3 * r, y: 0)); line.addLine(to: CGPoint(x: 3 * r, y: 0))
        inner.stroke(line, with: .color(t.primary), lineWidth: lw * 1.2)
        for p in stride(from: -30, through: 30, by: 10) where p != 0 {
            var l = Path()
            let y = -CGFloat(p) * pxPerDeg
            let half = r * (p % 20 == 0 ? 0.35 : 0.2)
            l.move(to: CGPoint(x: -half, y: y)); l.addLine(to: CGPoint(x: half, y: y))
            inner.stroke(l, with: .color(t.secondary.opacity(0.8)), lineWidth: lw * 0.6)
            if p % 20 == 0 { inner.draw(Text("\(abs(p))").font(.system(size: r * 0.12, design: .monospaced)).foregroundColor(t.secondary), at: CGPoint(x: half + r * 0.12, y: y)) }
        }
        g.stroke(circle, with: .color(t.primary), lineWidth: lw)
        // uçak simgesi
        var a = Path()
        a.move(to: CGPoint(x: -r * 0.5, y: 0)); a.addLine(to: CGPoint(x: -r * 0.15, y: 0)); a.addLine(to: CGPoint(x: 0, y: r * 0.1))
        a.addLine(to: CGPoint(x: r * 0.15, y: 0)); a.addLine(to: CGPoint(x: r * 0.5, y: 0))
        g.stroke(a, with: .color(t.accent), style: StrokeStyle(lineWidth: lw * 1.6, lineCap: .round, lineJoin: .round))
        // yatış ölçeği
        for a in [-60.0, -45, -30, -20, -10, 0, 10, 20, 30, 45, 60] {
            let rad = (a - 90) * .pi / 180
            var tk = Path()
            let len = a.truncatingRemainder(dividingBy: 30) == 0 ? r * 0.12 : r * 0.07
            tk.move(to: CGPoint(x: cos(rad) * r, y: sin(rad) * r))
            tk.addLine(to: CGPoint(x: cos(rad) * (r - len), y: sin(rad) * (r - len)))
            g.stroke(tk, with: .color(t.secondary), lineWidth: lw * 0.7)
        }
        let rr = (-d.roll - 90) * .pi / 180
        var ptr = Path()
        ptr.move(to: CGPoint(x: cos(rr) * (r - r * 0.14), y: sin(rr) * (r - r * 0.14)))
        ptr.addLine(to: CGPoint(x: cos(rr + 0.08) * (r - r * 0.26), y: sin(rr + 0.08) * (r - r * 0.26)))
        ptr.addLine(to: CGPoint(x: cos(rr - 0.08) * (r - r * 0.26), y: sin(rr - 0.08) * (r - r * 0.26)))
        ptr.closeSubpath()
        g.fill(ptr, with: .color(t.accent))
        if !d.hasMotion { text(g, "SENSÖR YOK", .zero, size: r * 0.14, color: t.accent) }
    }

    private static func gforce(_ g: GraphicsContext, _ w: CGFloat, _ h: CGFloat, _ t: HudTheme, _ lw: CGFloat, _ d: HudData) {
        let r = min(w, h) / 2
        for k in [1.0, 0.66, 0.33] {
            g.stroke(Path(ellipseIn: CGRect(x: -r * k, y: -r * k, width: 2 * r * k, height: 2 * r * k)),
                     with: .color(t.secondary.opacity(k == 1 ? 0.8 : 0.35)), lineWidth: lw * (k == 1 ? 1 : 0.6))
        }
        var cross = Path()
        cross.move(to: CGPoint(x: -r, y: 0)); cross.addLine(to: CGPoint(x: r, y: 0))
        cross.move(to: CGPoint(x: 0, y: -r)); cross.addLine(to: CGPoint(x: 0, y: r))
        g.stroke(cross, with: .color(t.secondary.opacity(0.35)), lineWidth: lw * 0.5)
        // 1.5 G tam ölçek
        let x = CGFloat(max(-1.5, min(1.5, d.gLat)) / 1.5) * r
        let y = CGFloat(-max(-1.5, min(1.5, d.gLong)) / 1.5) * r
        g.fill(Path(ellipseIn: CGRect(x: x - r * 0.09, y: y - r * 0.09, width: r * 0.18, height: r * 0.18)), with: .color(t.accent))
        let total = sqrt(d.gLat * d.gLat + d.gLong * d.gLong)
        text(g, String(format: "%.2f G", total), CGPoint(x: 0, y: r + r * 0.18), size: r * 0.2, color: t.accent, weight: .bold)
    }

    private static func worldHorizon(_ g: GraphicsContext, _ w: CGFloat, _ h: CGFloat, _ t: HudTheme, _ lw: CGFloat, _ d: HudData, _ view: CGSize) {
        guard d.hasMotion else { return }
        let pxPerDeg = view.height / CGFloat(d.vfov)
        var c = g
        c.translateBy(x: 0, y: CGFloat(d.pitch) * pxPerDeg)
        c.rotate(by: .degrees(-d.roll))
        var p = Path()
        let gap = w * 0.12
        p.move(to: CGPoint(x: -w / 2, y: 0)); p.addLine(to: CGPoint(x: -gap, y: 0))
        p.move(to: CGPoint(x: gap, y: 0)); p.addLine(to: CGPoint(x: w / 2, y: 0))
        c.stroke(p, with: .color(t.primary.opacity(0.85)), style: StrokeStyle(lineWidth: lw * 1.1, dash: t == .minimal ? [] : [w * 0.04, w * 0.015]))
        for deg in [-10, 10] {
            var l = Path()
            let y = -CGFloat(deg) * pxPerDeg
            l.move(to: CGPoint(x: -w * 0.18, y: y)); l.addLine(to: CGPoint(x: -gap, y: y))
            l.move(to: CGPoint(x: gap, y: y)); l.addLine(to: CGPoint(x: w * 0.18, y: y))
            c.stroke(l, with: .color(t.secondary.opacity(0.5)), lineWidth: lw * 0.6)
            c.draw(Text("\(deg)").font(.system(size: h * 0.18, design: .monospaced)).foregroundColor(t.secondary.opacity(0.8)),
                   at: CGPoint(x: w * 0.22, y: y))
        }
    }
}
