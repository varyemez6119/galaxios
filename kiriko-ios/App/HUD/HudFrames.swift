import SwiftUI

/// Temaya özel nişangah (Android KIRIKO HUD PRO'daki `frame()` çiziminin birebir karşılığı).
/// Her tema hız, yön, irtifa, eğim/yatış, G ve pil bilgisini kendi tarzında gösterir.
/// Koordinatlar 110 birimlik bir kare içinde; merkez (0,0).
enum HudFrames {
    static func draw(_ ctx: GraphicsContext, w: CGFloat, h: CGFloat, theme t: HudTheme, data d: HudData) {
        let unit = min(w, h) / 110
        let primary = t.primary, secondary = t.secondary, acc = t.accent
        let speed = d.speed
        let speedText = speed.map { "\(Int($0.rounded()))" } ?? "--"
        let headingText = d.heading.map { String(format: "%03d", ((Int($0.rounded()) % 360) + 360) % 360) } ?? "---"
        let altText = d.altitude.map { "\(Int($0.rounded()))" } ?? "--"
        let speedFraction = CGFloat(max(0, min(1, (speed ?? 0) / 240)))
        let batteryFraction = CGFloat(max(0, min(1, Double(d.battery ?? 0) / 100)))
        let speedColor = primary
        let pxPerDeg = unit * 1.1
        let roll = d.roll, pitch = d.pitch
        let gTotal = sqrt(d.gLat * d.gLat + d.gLong * d.gLong)
        let cardinal: String = d.heading.map {
            ["N", "NE", "E", "SE", "S", "SW", "W", "NW"][((Int(($0 + 22.5) / 45) % 8) + 8) % 8]
        } ?? ""

        func seg(_ c: GraphicsContext, _ x: CGFloat, _ y: CGFloat, _ ex: CGFloat, _ ey: CGFloat, _ col: Color,
                 _ weight: CGFloat = 0.65, _ a: Double = 1) {
            var p = Path()
            p.move(to: CGPoint(x: x * unit, y: y * unit))
            p.addLine(to: CGPoint(x: ex * unit, y: ey * unit))
            c.stroke(p, with: .color(col.opacity(a)), style: StrokeStyle(lineWidth: max(0.5, weight * unit * t.lineWeight), lineCap: .round))
        }
        func ring(_ c: GraphicsContext, _ r: CGFloat, _ start: Double, _ sweep: Double, _ col: Color, _ weight: CGFloat, _ a: Double = 1) {
            guard sweep > 0.01 else { return }
            var p = Path()
            p.addArc(center: .zero, radius: r * unit, startAngle: .degrees(start), endAngle: .degrees(start + sweep), clockwise: false)
            c.stroke(p, with: .color(col.opacity(a)), style: StrokeStyle(lineWidth: max(0.5, weight * unit * t.lineWeight), lineCap: .butt))
        }
        func label(_ c: GraphicsContext, _ s: String, _ x: CGFloat, _ y: CGFloat, _ size: CGFloat, _ col: Color,
                   _ a: Double = 1, _ anchor: UnitPoint = .center) {
            let font: Font = t == .minimal ? .system(size: size * unit, weight: .light) :
                (t.glass ? .system(size: size * unit, weight: .semibold, design: .rounded) :
                    .system(size: size * unit, weight: .bold, design: .monospaced))
            // Android'de y taban çizgisi; burada metnin ortasına çevir
            c.draw(Text(s).font(font).foregroundColor(col.opacity(a)), at: CGPoint(x: x * unit, y: (y - size * 0.35) * unit), anchor: anchor)
        }
        func dot(_ c: GraphicsContext, _ x: CGFloat, _ y: CGFloat, _ r: CGFloat, _ col: Color) {
            c.fill(Path(ellipseIn: CGRect(x: x * unit - r * unit, y: y * unit - r * unit, width: 2 * r * unit, height: 2 * r * unit)), with: .color(col))
        }
        func rotated(_ c: GraphicsContext, _ deg: Double) -> GraphicsContext {
            var r = c; r.rotate(by: .degrees(deg)); return r
        }
        let g = ctx

        switch t {
        case .glass:
            let titles = ["HIZ", "YÖN", "İRT"]
            let values = [speedText, "\(headingText)°", altText]
            for (i, cx) in [-34.0, 0, 34].map({ CGFloat($0) }).enumerated() {
                let r = CGRect(x: (cx - 15) * unit, y: -22 * unit, width: 30 * unit, height: 44 * unit)
                g.fill(Path(roundedRect: r, cornerRadius: 6 * unit), with: .color(primary.opacity(0.16)))
                g.stroke(Path(roundedRect: r, cornerRadius: 6 * unit), with: .color(primary.opacity(0.75)), lineWidth: 0.5 * unit)
                label(g, titles[i], cx, -12, 4.5, secondary, 0.85)
                label(g, values[i], cx, 3, 9, i == 0 ? speedColor : primary)
                switch i {
                case 0:
                    seg(g, cx - 10, 13, cx + 10, 13, secondary, 0.9, 0.3)
                    seg(g, cx - 10, 13, cx - 10 + 20 * speedFraction, 13, secondary, 0.9)
                case 1:
                    var c = g; c.translateBy(x: cx * unit, y: 13 * unit); c.rotate(by: .degrees(-roll))
                    seg(c, -10, 0, 10, 0, secondary, 0.9)
                default:
                    seg(g, cx - 10, 13, cx + 10, 13, secondary, 0.9, 0.3)
                    seg(g, cx - 10, 13, cx - 10 + 20 * batteryFraction, 13, secondary, 0.9)
                }
            }

        case .iron:
            ring(g, 39, 0, 360, primary, 0.5, 0.3)
            let lit = speedFraction * 6
            for i in 0..<6 {
                let fill = Double(max(0, min(1, lit - CGFloat(i))))
                ring(g, 34, -90 + Double(i) * 60 + 5, 50, primary, 1.8, 0.22)
                if fill > 0 { ring(g, 34, -90 + Double(i) * 60 + 5, 50 * fill, speedColor, 1.8) }
            }
            let rc = rotated(g, -roll)
            ring(rc, 25, 195, 140, secondary, 0.9)
            ring(rc, 25, 15, 140, secondary, 0.9)
            seg(rc, -54, 0, -39, 0, secondary)
            seg(rc, 39, 0, 54, 0, secondary)
            ring(g, 14, 0, 360, primary, 0.65)
            dot(g, CGFloat(max(-1, min(1, d.gLat))) * 12, -CGFloat(max(-1, min(1, d.gLong))) * 12, 1.6, secondary)
            label(g, speedText, 0, 4, 10, speedColor)
            label(g, "km/h", 0, 10, 3.5, secondary, 0.8)
            label(g, "\(headingText)° \(cardinal)", 0, -44, 5, primary)
            label(g, "ALT \(altText)", 0, 49, 4.5, secondary, 0.85)

        case .pilot:
            var lc = g
            lc.clip(to: Path(CGRect(x: -46 * unit, y: -26 * unit, width: 92 * unit, height: 60 * unit)))
            lc.rotate(by: .degrees(-roll))
            lc.translateBy(x: 0, y: CGFloat(pitch) * pxPerDeg)
            for deg in stride(from: -30, through: 30, by: 5) {
                let y = -CGFloat(deg) * pxPerDeg / unit
                let spanX: CGFloat = deg == 0 ? 42 : (deg % 10 == 0 ? 19 : 11)
                seg(lc, -spanX, y, -7, y, primary, deg == 0 ? 0.8 : 0.55)
                seg(lc, 7, y, spanX, y, primary, deg == 0 ? 0.8 : 0.55)
                if deg != 0 && deg % 10 == 0 { label(lc, "\(abs(deg))", spanX + 4, y + 1.5, 3.5, primary, 0.8) }
            }
            var hc = g
            hc.clip(to: Path(CGRect(x: -43 * unit, y: -40 * unit, width: 86 * unit, height: 13 * unit)))
            seg(hc, -43, -31, 43, -31, primary)
            if let hd = d.heading {
                var deg = Int((hd - 40) / 5) * 5 - 5
                while Double(deg) <= hd + 45 {
                    let x = CGFloat(Double(deg) - hd)
                    seg(hc, x, -31, x, deg % 10 == 0 ? -27.5 : -29, secondary, 0.5)
                    if deg % 30 == 0 { label(hc, "\(((deg % 360) + 360) % 360)", x, -33, 3.5, secondary, 0.85) }
                    deg += 5
                }
            }
            label(g, "\(headingText)°", 0, -37.5, 4, primary)
            seg(g, -9, 1, -3, 1, secondary, 1)
            seg(g, 3, 1, 9, 1, secondary, 1)
            g.stroke(Path(ellipseIn: CGRect(x: -1.2 * unit, y: -1.2 * unit, width: 2.4 * unit, height: 2.4 * unit)), with: .color(secondary), lineWidth: 0.45 * unit)
            for x in [-54.0, 38.0] {
                g.stroke(Path(CGRect(x: CGFloat(x) * unit, y: -4 * unit, width: 16 * unit, height: 9 * unit)), with: .color(primary.opacity(0.9)), lineWidth: 0.5 * unit)
            }
            label(g, speedText, -46, 2.8, 6, speedColor)
            label(g, altText, 46, 2.8, 6, primary)
            label(g, "SPD", -46, -6, 3, secondary, 0.8)
            label(g, "ALT", 46, -6, 3, secondary, 0.8)

        case .kiriko:
            ring(g, 38, 145, 166, primary, 3, 0.25)
            ring(g, 38, 145, 166 * Double(speedFraction), speedColor, 3)
            let rpmFraction = d.rpm.map { CGFloat(max(0, min(1, $0 / 7000))) }
            let right = rpmFraction ?? batteryFraction
            let rightColor = (rpmFraction ?? 0) > 0.85 ? Color(hex: 0xFF2D2D) : secondary
            ring(g, 38, 318, 74, secondary, 3, 0.25)
            ring(g, 38, 318 + 74 * Double(1 - right), 74 * Double(right), rightColor, 3)
            for i in 0..<13 {
                let litTick = CGFloat(i) / 12 <= speedFraction
                ring(g, 31, 145 + Double(i) * 13.8, 2.5, primary, 1.7, litTick ? 1 : 0.35)
            }
            label(g, speedText, 0, 4, 15, speedColor)
            label(g, "km/h", 0, 12, 4, secondary, 0.85)
            label(g, "\(headingText)° \(cardinal)", 0, -14, 5, primary, 0.9)
            let rightText = d.rpm.map { String(format: "%.1fk", $0 / 1000) } ?? "%\(d.battery.map { "\($0)" } ?? "--")"
            label(g, rightText, 41, 2, 3.5, rightColor, 0.85, .leading)
            seg(g, -48, 25, -25, 32, primary, 1.3)
            seg(g, 25, 32, 48, 25, secondary, 1.3)
            seg(g, -12, 24, 12, 24, secondary, 1.5, 0.45)
            dot(g, CGFloat(max(-1, min(1, d.gLat))) * 12, 24, 1.6, secondary)
            label(g, String(format: "G %.2f", gTotal), 0, 31, 3.5, secondary, 0.8)

        case .cyberpunk:
            let blue = Color(hex: 0x00BFFF), purple = Color(hex: 0xA855F7), yellow = acc
            for dir in [-1.0, 1.0].map({ CGFloat($0) }) {
                seg(g, 49 * dir, -23, 39 * dir, -33, primary, 1.6)
                seg(g, 39 * dir, -33, 13 * dir, -33, primary, 1.6)
                seg(g, 49 * dir, -23, 49 * dir, 13, blue)
                seg(g, 49 * dir, 13, 35 * dir, 28, blue)
                seg(g, 35 * dir, 28, 19 * dir, 28, yellow, 1.3)
            }
            var sc = g
            sc.clip(to: Path(CGRect(x: -30 * unit, y: -22 * unit, width: 60 * unit, height: 44 * unit)))
            sc.rotate(by: .degrees(-roll))
            sc.translateBy(x: 0, y: CGFloat(pitch) * pxPerDeg)
            for hgt in stride(from: -18, through: 18, by: 6) {
                seg(sc, -40, CGFloat(hgt), 40, CGFloat(hgt), purple, 0.45, 0.6)
            }
            seg(sc, -40, 0, 40, 0, secondary, 1)
            seg(g, -10, -24, 10, -24, yellow, 1.3)
            label(g, "\(headingText)° \(cardinal)", 0, -26, 4.5, yellow)
            label(g, "SPD \(speedText)", -45, 20, 4.5, speedColor, 1, .leading)
            label(g, "ALT \(altText)", 45, 20, 4.5, blue, 1, .trailing)
            label(g, String(format: "G %.1f", gTotal), 0, 33, 4, yellow)

        case .sport:
            for sx in [-1.0, 1.0].map({ CGFloat($0) }) {
                for sy in [-1.0, 1.0].map({ CGFloat($0) }) {
                    seg(g, 50 * sx, 22 * sy, 50 * sx, 44 * sy, primary, 0.5, 0.85)
                    seg(g, 50 * sx, 44 * sy, 44 * sx, 50 * sy, primary, 0.5, 0.85)
                    seg(g, 44 * sx, 50 * sy, 22 * sx, 50 * sy, primary, 0.5, 0.85)
                }
            }
            seg(g, -40, -50, -26, -50, secondary, 1.4)
            seg(g, -18, -40, 18, -40, primary, 0.35, 0.6)
            for k in -3...3 { seg(g, CGFloat(k) * 6, -40, CGFloat(k) * 6, k == 0 ? -36.5 : -38.5, primary, 0.35, 0.7) }
            label(g, "\(headingText)° \(cardinal)", 0, -43, 4.5, primary)
            let rc = rotated(g, -roll)
            seg(rc, -14, 0, -5, 0, primary, 0.45)
            seg(rc, 5, 0, 14, 0, primary, 0.45)
            seg(g, 0, -3, 0, 3, primary, 0.4, 0.7)
            g.stroke(Path(ellipseIn: CGRect(x: -44 * unit, y: 24 * unit, width: 16 * unit, height: 16 * unit)), with: .color(primary.opacity(0.55)), lineWidth: 0.35 * unit)
            dot(g, -36 + CGFloat(max(-1, min(1, d.gLat))) * 7, 32 - CGFloat(max(-1, min(1, d.gLong))) * 7, 1.6, Color(hex: 0xEF4444))
            label(g, String(format: "%.1f G", gTotal), -26, 34, 4.5, primary, 1, .leading)
            let cx: CGFloat = 30, cy: CGFloat = 30, rr: CGFloat = 15
            for i in 0...12 {
                let a = (135 + 270 * Double(i) / 12) * .pi / 180
                let r1 = i % 2 == 0 ? rr - 2.2 : rr - 1.2
                seg(g, cx + CGFloat(cos(a)) * r1, cy + CGFloat(sin(a)) * r1, cx + CGFloat(cos(a)) * rr, cy + CGFloat(sin(a)) * rr, primary, 0.3, 0.8)
                if i % 2 == 0 { label(g, "\(i * 20)", cx + CGFloat(cos(a)) * (rr + 3.5), cy + CGFloat(sin(a)) * (rr + 3.5) + 1, 2.6, primary, 0.8) }
            }
            if speedFraction > 0 {
                var p = Path()
                p.addArc(center: CGPoint(x: cx * unit, y: cy * unit), radius: (rr - 3) * unit, startAngle: .degrees(135),
                         endAngle: .degrees(135 + 270 * Double(speedFraction)), clockwise: false)
                g.stroke(p, with: .color(secondary), lineWidth: 1.6 * unit)
            }
            let ka = (135 + 270 * Double(speedFraction)) * .pi / 180
            dot(g, cx + CGFloat(cos(ka)) * (rr - 3), cy + CGFloat(sin(ka)) * (rr - 3), 1.5, secondary)
            label(g, speedText, cx, cy + 3, 9, speedColor)
            label(g, "km/h", cx, cy + 8, 3, primary, 0.85)

        case .jet:
            let amber = acc
            var hc = g
            hc.clip(to: Path(CGRect(x: -26 * unit, y: -52 * unit, width: 52 * unit, height: 14 * unit)))
            seg(hc, -26, -42, 26, -42, primary, 0.35)
            if let hd = d.heading {
                var deg = Int((hd - 30) / 5) * 5 - 5
                while Double(deg) <= hd + 30 {
                    let x = CGFloat(Double(deg) - hd) * 0.8
                    seg(hc, x, -42, x, deg % 10 == 0 ? -45 : -43.5, primary, 0.35)
                    if deg % 10 == 0 { label(hc, String(format: "%03d", ((deg % 360) + 360) % 360), x, -47, 2.8, primary, 0.9) }
                    deg += 5
                }
            }
            seg(g, -1.2, -38.5, 0, -40, amber, 0.4); seg(g, 0, -40, 1.2, -38.5, amber, 0.4)
            let rc = rotated(g, -roll)
            seg(rc, -20, 0, -6, 0, primary, 0.45)
            seg(rc, 6, 0, 20, 0, primary, 0.45)
            seg(g, 0, -20, 0, -6, primary, 0.45)
            seg(g, 0, 6, 0, 20, primary, 0.45)
            for sx in [-1.0, 1.0].map({ CGFloat($0) }) {
                for sy in [-1.0, 1.0].map({ CGFloat($0) }) {
                    seg(g, 3.5 * sx, 3.5 * sy, 3.5 * sx, 1.5 * sy, primary, 0.45)
                    seg(g, 3.5 * sx, 3.5 * sy, 1.5 * sx, 3.5 * sy, primary, 0.45)
                    seg(g, 8 * sx, 8 * sy, 11 * sx, 11 * sy, amber, 0.5)
                }
            }
            seg(g, 0, -34, 0, -26, primary, 0.45)
            label(g, "AUTO", 2, -29, 3.2, secondary, 0.9, .leading)
            // iki yanda altı çizili hız ve irtifa
            label(g, speedText, -38, 2, 6, primary, 1, .trailing)
            seg(g, -50, 4, -30, 4, primary, 0.4)
            label(g, altText, 38, 2, 6, primary, 1, .leading)
            seg(g, 30, 4, 50, 4, primary, 0.4)
            label(g, String(format: "G %.2f   YATIŞ %+d°", gTotal, Int(roll.rounded())), 0, 44, 3.2, secondary, 0.9)

        case .minimal:
            var mc = g
            mc.rotate(by: .degrees(-roll))
            mc.translateBy(x: 0, y: max(-30 * unit, min(30 * unit, CGFloat(pitch) * pxPerDeg)))
            seg(mc, -39, 0, -14, 0, primary, 0.45)
            seg(mc, 14, 0, 39, 0, primary, 0.45)
            seg(g, 0, -17, 0, -9, secondary, 0.45)
            seg(g, 0, 9, 0, 17, secondary, 0.45)
            g.stroke(Path(ellipseIn: CGRect(x: -2 * unit, y: -2 * unit, width: 4 * unit, height: 4 * unit)), with: .color(primary), lineWidth: 0.45 * unit)
            label(g, "\(headingText)°", 0, -22, 4, primary, 0.9)
            label(g, "\(speedText) km/h", 0, 26, 4, speedColor, 0.9)

        case .tactical:
            let amber = acc
            seg(g, -44, 0, -6, 0, primary, 0.5)
            seg(g, 6, 0, 44, 0, primary, 0.5)
            seg(g, 0, -36, 0, -6, primary, 0.5)
            seg(g, 0, 6, 0, 36, primary, 0.5)
            for k in [-40, -32, -24, -16, 16, 24, 32, 40] {
                dot(g, CGFloat(k), 0, 0.9, primary)
                if abs(k) <= 32 { dot(g, 0, CGFloat(k), 0.9, primary) }
            }
            dot(g, 0, 0, 0.8, amber)
            for sx in [-1.0, 1.0].map({ CGFloat($0) }) {
                for sy in [-1.0, 1.0].map({ CGFloat($0) }) {
                    seg(g, 22 * sx, 18 * sy, 15 * sx, 18 * sy, secondary, 0.7)
                    seg(g, 22 * sx, 18 * sy, 22 * sx, 11 * sy, secondary, 0.7)
                }
            }
            ring(g, 42, 60, 60, primary, 0.45, 0.7)
            for deg in [-30, -15, 0, 15, 30] {
                let a = Double(90 + deg) * .pi / 180
                seg(g, CGFloat(cos(a) * 42), CGFloat(sin(a) * 42), CGFloat(cos(a) * 45), CGFloat(sin(a) * 45), primary, 0.45)
            }
            let ra = (90 - max(-45, min(45, roll))) * .pi / 180
            seg(g, CGFloat(cos(ra) * 37), CGFloat(sin(ra) * 37), CGFloat(cos(ra) * 41), CGFloat(sin(ra) * 41), amber, 0.9)
            label(g, "AZ \(headingText) \(cardinal)", 0, -40, 4.5, primary)
            label(g, "SPD " + (speed.map { String(format: "%03d", Int($0.rounded())) } ?? "---"), -50, -6, 4, primary, 1, .leading)
            label(g, String(format: "ELV %+03d", Int(pitch.rounded())), 50, -6, 4, primary, 1, .trailing)
            label(g, "ALT " + (d.altitude.map { String(format: "%04d", Int($0.rounded())) } ?? "----"), -50, 8, 3.5, secondary, 0.85, .leading)
            label(g, String(format: "BNK %+03d", Int(roll.rounded())), 50, 8, 3.5, secondary, 0.85, .trailing)
            let f = DateFormatter(); f.dateFormat = "HH:mm:ss'Z'"; f.timeZone = TimeZone(identifier: "UTC")
            label(g, f.string(from: d.now), 0, 52, 3.8, secondary, 0.85)
            if (d.battery ?? 100) <= 20 { label(g, "LOW BATT", 0, -48, 3.5, amber) }
            if let r = d.rpm { label(g, String(format: "RPM %04d", Int(r.rounded())), -50, 20, 3.5, r > 6300 ? amber : primary, 1, .leading) }
            if let c = d.coolant { label(g, String(format: "ENG %03d°", Int(c.rounded())), 50, 20, 3.5, c >= 105 ? amber : primary, 1, .trailing) }
        }
    }
}
