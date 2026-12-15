import SwiftUI

@main
struct KirikoApp: App {
    init() {
        let tab = UITabBarAppearance()
        tab.configureWithOpaqueBackground()
        tab.backgroundColor = UIColor(K.card)
        UITabBar.appearance().standardAppearance = tab
        UITabBar.appearance().scrollEdgeAppearance = tab
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .preferredColorScheme(.dark)
                .tint(K.orange)
        }
    }
}

struct RootView: View {
    @AppStorage("tab") private var tab = "dash"
    // Paylaşılan nesneler burada gözlenmez: her sensör güncellemesinde tüm sekmelerin yeniden çizilmesini önler
    private let obd = ObdEngine.shared
    private let sensors = SensorHub.shared

    var body: some View {
        TabView(selection: $tab) {
            DashView().tag("dash")
                .tabItem { Label("Dash", systemImage: "gauge.with.dots.needle.67percent") }
            HudView().tag("hud")
                .tabItem { Label("HUD Pro", systemImage: "viewfinder") }
            SensorView().tag("sensor")
                .tabItem { Label("Sensör", systemImage: "sensor") }
            RadarView().tag("radar")
                .tabItem { Label("AI Radar", systemImage: "dot.radiowaves.left.and.right") }
            SignalView().tag("signal")
                .tabItem { Label("Sinyal", systemImage: "antenna.radiowaves.left.and.right") }
        }
        .environmentObject(obd)
        .environmentObject(sensors)
        .onAppear { sensors.start() }
    }
}
