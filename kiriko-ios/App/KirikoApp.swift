import SwiftUI

@main
struct KirikoApp: App {
    var body: some Scene {
        WindowGroup {
            RootView()
                .preferredColorScheme(.dark)
                .tint(K.orange)
        }
    }
}

struct RootView: View {
    @AppStorage("tab2") private var tab = "panel"
    // Paylaşılan nesneler burada gözlenmez: her sensör güncellemesinde tüm sekmelerin yeniden çizilmesini önler
    private let obd = ObdEngine.shared
    private let sensors = SensorHub.shared
    @ObservedObject private var chrome = HudChrome.shared

    private let tabs: [(id: String, title: String, icon: String)] = [
        ("panel", "Panel", "gauge.open.with.lines.needle.33percent"),
        ("dash", "OBD", "engine.combustion"),
        ("hud", "HUD", "viewfinder"),
        ("sensor", "Sensör", "sensor"),
        ("radar", "Radar", "dot.radiowaves.left.and.right"),
        ("signal", "Sinyal", "antenna.radiowaves.left.and.right"),
    ]

    var body: some View {
        VStack(spacing: 0) {
            Group {
                switch tab {
                case "dash": DashView()
                case "hud": HudView()
                case "sensor": SensorView()
                case "radar": RadarView()
                case "signal": SignalView()
                default: PanelView()
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            if !chrome.hidden || tab != "hud" {
                tabBar
            }
        }
        .background(K.bg.ignoresSafeArea())
        .environmentObject(obd)
        .environmentObject(sensors)
        .onAppear { sensors.start() }
    }

    /// 6 sekme sığsın diye kendi sekme çubuğumuz (iOS'un kendi çubuğu 5'ten fazlasını "Diğer"e atar).
    private var tabBar: some View {
        HStack(spacing: 0) {
            ForEach(tabs, id: \.id) { t in
                Button { tab = t.id } label: {
                    VStack(spacing: 3) {
                        Image(systemName: t.icon).font(.system(size: 19, weight: .semibold)).frame(height: 22)
                        Text(t.title).font(.system(size: 10, weight: .medium))
                    }
                    .foregroundColor(tab == t.id ? K.orange : K.muted)
                    .frame(maxWidth: .infinity)
                    .padding(.top, 7)
                    .padding(.bottom, 2)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
        }
        .background(K.card.ignoresSafeArea(edges: .bottom))
        .overlay(Rectangle().fill(K.border).frame(height: 1), alignment: .top)
    }
}

/// HUD tam ekrandayken sekme çubuğunu gizlemek için.
final class HudChrome: ObservableObject {
    static let shared = HudChrome()
    @Published var hidden = false
}
