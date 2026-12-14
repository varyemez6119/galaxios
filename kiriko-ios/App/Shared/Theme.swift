import SwiftUI

/// Kiriko uygulamalarının koyu teması (Android'deki K nesnesiyle aynı renkler).
enum K {
    static let bg = Color(hex: 0x050505)
    static let card = Color(hex: 0x121214)
    static let stat = Color(hex: 0x1C1C1E)
    static let border = Color(hex: 0x222222)
    static let text = Color.white
    static let muted = Color(hex: 0x8A8A8E)
    static let orange = Color(hex: 0xFF5F1F)
    static let blue = Color(hex: 0x00D1FF)
    static let green = Color(hex: 0x34C759)
    static let red = Color(hex: 0xFF3B30)
    static let yellow = Color(hex: 0xFFCC00)
}

extension Color {
    init(hex: UInt32, alpha: Double = 1) {
        self.init(.sRGB,
                  red: Double((hex >> 16) & 0xFF) / 255,
                  green: Double((hex >> 8) & 0xFF) / 255,
                  blue: Double(hex & 0xFF) / 255,
                  opacity: alpha)
    }
}

/// Kiriko kartı: koyu zemin, ince kenarlık, yuvarlak köşe.
struct KCard<Content: View>: View {
    var tint: Color? = nil
    var padding: CGFloat = 12
    @ViewBuilder var content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 8) { content() }
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: 16)
                    .fill(K.card)
                    .overlay(RoundedRectangle(cornerRadius: 16).fill((tint ?? .clear).opacity(0.08)))
            )
            .overlay(RoundedRectangle(cornerRadius: 16).stroke((tint ?? K.border).opacity(tint == nil ? 1 : 0.35), lineWidth: 1))
    }
}

/// Küçük değer kutusu: başlık, büyük değer, birim.
struct StatTile: View {
    let title: String
    let value: String
    var unit: String = ""
    var color: Color = K.text

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title).font(.caption).foregroundColor(K.muted).lineLimit(1)
            HStack(alignment: .firstTextBaseline, spacing: 4) {
                Text(value).font(.system(size: 26, weight: .bold, design: .rounded)).foregroundColor(color)
                    .minimumScaleFactor(0.5).lineLimit(1)
                if !unit.isEmpty { Text(unit).font(.caption).foregroundColor(K.muted) }
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 14).fill(K.stat))
    }
}

/// Yay şeklinde gösterge (devir, hız, basınç).
struct ArcGauge: View {
    let value: Double?
    let min: Double
    let max: Double
    let title: String
    let unit: String
    var color: Color = K.orange
    var decimals = 0
    var redFrom: Double? = nil

    var body: some View {
        GeometryReader { g in
            let s = Swift.min(g.size.width, g.size.height)
            let frac = value.map { Swift.max(0, Swift.min(1, ($0 - min) / (max - min))) } ?? 0
            ZStack {
                Circle().trim(from: 0, to: 0.75)
                    .stroke(K.border, style: StrokeStyle(lineWidth: s * 0.07, lineCap: .round))
                    .rotationEffect(.degrees(135))
                if let r = redFrom {
                    let rf = (r - min) / (max - min)
                    Circle().trim(from: 0.75 * rf, to: 0.75)
                        .stroke(K.red.opacity(0.35), style: StrokeStyle(lineWidth: s * 0.07))
                        .rotationEffect(.degrees(135))
                }
                Circle().trim(from: 0, to: 0.75 * frac)
                    .stroke(color, style: StrokeStyle(lineWidth: s * 0.07, lineCap: .round))
                    .rotationEffect(.degrees(135))
                    .shadow(color: color.opacity(0.6), radius: 6)
                    .animation(.easeOut(duration: 0.25), value: frac)
                VStack(spacing: 2) {
                    Text(value.map { Fmt.num($0, decimals) } ?? "—")
                        .font(.system(size: s * 0.22, weight: .bold, design: .rounded))
                        .foregroundColor(.white).minimumScaleFactor(0.4).lineLimit(1)
                    Text(unit).font(.system(size: s * 0.08)).foregroundColor(K.muted)
                    Text(title).font(.system(size: s * 0.075, weight: .semibold)).foregroundColor(color)
                }
            }
            .frame(width: s, height: s)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }
}

enum Fmt {
    static let tr = Locale(identifier: "tr_TR")
    static func num(_ v: Double, _ decimals: Int = 0) -> String {
        let f = NumberFormatter()
        f.locale = tr
        f.minimumFractionDigits = decimals
        f.maximumFractionDigits = decimals
        f.numberStyle = .decimal
        return f.string(from: NSNumber(value: v)) ?? "\(v)"
    }
    static func dist(_ m: Double) -> String {
        m < 1000 ? "\(Int(m.rounded())) m" : num(m / 1000, m < 10000 ? 2 : 1) + " km"
    }
    static func dir(_ deg: Double) -> String {
        let names = ["K", "KD", "D", "GD", "G", "GB", "B", "KB"]
        let i = Int(((deg.truncatingRemainder(dividingBy: 360) + 360 + 22.5) / 45).rounded(.down)) % 8
        return names[i]
    }
}

extension View {
    func kScreen() -> some View {
        self.background(K.bg.ignoresSafeArea())
    }
}
