import SwiftUI

struct HudView: View {
    // Gözlemlenmez: HUD kendi zamanlayıcısıyla (TimelineView) çizilir, sekme çubuğu donmaz
    private var s: SensorHub { SensorHub.shared }
    private var obd: ObdEngine { ObdEngine.shared }
    @StateObject private var store = HudStore()
    @StateObject private var camera = CameraFeed(frames: false)
    @AppStorage("hud.camera") private var cameraOn = true
    @State private var fullscreen = false
    @State private var controlsHidden = false
    @State private var editing = false
    @State private var selected: String?
    @State private var showThemes = false
    @State private var showAdd = false
    @State private var dragStart: [String: CGPoint] = [:]
    @State private var scaleStart: [String: CGFloat] = [:]

    var body: some View {
        GeometryReader { geo in
            let size = geo.size
            let landscape = size.width > size.height
            let short = min(size.width, size.height)
            let widgets = store.widgets(landscape: landscape)
            ZStack {
                if cameraOn && camera.authorized {
                    CameraPreview(session: camera.session).ignoresSafeArea()
                } else {
                    Color.black.ignoresSafeArea()
                }

                ForEach(widgets.filter { $0.type == .map }) { w in
                    let ws = HudDraw.widgetSize(w, short: short)
                    TimelineView(.periodic(from: .now, by: 3)) { _ in
                        TrackMap(track: s.track, follow: .followWithHeading, interactive: false)
                    }
                    .frame(width: ws.width, height: ws.height)
                    .clipShape(RoundedRectangle(cornerRadius: min(ws.width, ws.height) * 0.12))
                    .opacity(store.layout.opacity * 0.9)
                    .position(x: w.x * size.width, y: w.y * size.height)
                    .allowsHitTesting(false)
                }

                TimelineView(.periodic(from: .now, by: 1.0 / 20)) { tl in
                    Canvas { ctx, sz in
                        let data = makeData(now: tl.date, landscape: landscape)
                        for w in widgets {
                            let ws = HudDraw.widgetSize(w, short: short)
                            var c = ctx
                            c.opacity = store.layout.opacity
                            c.translateBy(x: w.x * sz.width, y: w.y * sz.height)
                            HudDraw.draw(c, w.type, size: ws, theme: store.layout.theme, data: data, view: sz)
                        }
                    }
                }
                .allowsHitTesting(false)

                // Boş yere dokununca düğmeleri gizle/göster
                if !editing {
                    Color.clear.contentShape(Rectangle())
                        .onTapGesture { withAnimation { controlsHidden.toggle() } }
                }

                if editing {
                    ForEach(widgets) { w in
                        let ws = HudDraw.widgetSize(w, short: short)
                        Rectangle()
                            .fill(Color.white.opacity(0.001))
                            .overlay(Rectangle().stroke(selected == w.id ? K.orange : Color.white.opacity(0.35),
                                                        style: StrokeStyle(lineWidth: selected == w.id ? 2 : 1, dash: [6, 4])))
                            .frame(width: max(ws.width, 44), height: max(ws.height, 44))
                            .position(x: w.x * size.width, y: w.y * size.height)
                            .onTapGesture { selected = w.id }
                            .gesture(
                                DragGesture()
                                    .onChanged { v in
                                        selected = w.id
                                        let start = dragStart[w.id] ?? CGPoint(x: w.x, y: w.y)
                                        dragStart[w.id] = start
                                        move(w.id, landscape: landscape,
                                             x: start.x + v.translation.width / size.width,
                                             y: start.y + v.translation.height / size.height)
                                    }
                                    .onEnded { _ in dragStart[w.id] = nil }
                                    .simultaneously(with: MagnificationGesture()
                                        .onChanged { m in
                                            let start = scaleStart[w.id] ?? w.scale
                                            scaleStart[w.id] = start
                                            store.update(landscape: landscape) { arr in
                                                if let i = arr.firstIndex(where: { $0.id == w.id }) {
                                                    arr[i].scale = max(0.4, min(3, start * m))
                                                }
                                            }
                                        }
                                        .onEnded { _ in scaleStart[w.id] = nil })
                            )
                    }
                }

                controls(landscape: landscape)

                if cameraOn && camera.denied {
                    Text("Kamera izni yok. Ayarlar → Kiriko → Kamera.")
                        .font(.footnote).padding(8).background(Capsule().fill(.black.opacity(0.6)))
                }
            }
            .onAppear {
                updateOrientation()
                if cameraOn { camera.start() }
            }
            .onDisappear { camera.stop() }
            .onChange(of: landscape) { _ in updateOrientation() }
            .onChange(of: cameraOn) { on in on ? camera.start() : camera.stop() }
            .sheet(isPresented: $showThemes) { themeSheet }
            .sheet(isPresented: $showAdd) { addSheet(landscape: landscape) }
        }
        .onChange(of: fullscreen) { HudChrome.shared.hidden = $0 }
        .onDisappear { HudChrome.shared.hidden = false; fullscreen = false }
        .statusBarHidden(fullscreen)
        .persistentSystemOverlays(fullscreen ? .hidden : .automatic)
    }

    private func updateOrientation() {
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        s.interfaceOrientation = scene?.interfaceOrientation ?? .portrait
    }

    private func move(_ id: String, landscape: Bool, x: CGFloat, y: CGFloat) {
        store.update(landscape: landscape) { arr in
            if let i = arr.firstIndex(where: { $0.id == id }) {
                arr[i].x = max(0.02, min(0.98, x))
                arr[i].y = max(0.02, min(0.98, y))
            }
        }
    }

    private func makeData(now: Date, landscape: Bool) -> HudData {
        var d = HudData()
        d.now = now
        d.speed = s.speedKmh.map { max(0, $0) }
        d.heading = s.cameraHeading ?? s.heading
        d.pitch = s.pitch
        d.roll = s.roll
        d.hasMotion = s.hasMotion
        d.gLat = s.gLateral
        d.gLong = s.gLongitudinal
        d.altitude = s.location.map { $0.altitude } ?? s.baroAltitude
        d.pressure = s.pressureHpa
        d.battery = s.battery
        d.charging = s.charging
        d.lat = s.location?.coordinate.latitude
        d.lon = s.location?.coordinate.longitude
        d.accuracy = s.location?.horizontalAccuracy
        d.maxSpeed = s.maxSpeed
        d.maxG = s.maxG
        d.maxLeanL = s.maxLeanLeft
        d.maxLeanR = s.maxLeanRight
        d.obdConnected = obd.isConnected
        d.rpm = obd.value(Pids.RPM)
        d.coolant = obd.value(Pids.COOLANT)
        d.throttle = obd.value(Pids.THROTTLE)
        d.load = obd.value(Pids.LOAD)
        d.fuel = obd.value(Pids.FUEL_LEVEL)
        d.voltage = obd.voltage
        d.intake = obd.value(Pids.INTAKE)
        // iPhone 14 Pro ana kamera, ekranı dolduracak şekilde kırpılmış yaklaşık görüş açısı
        d.vfov = landscape ? 45 : 70
        return d
    }

    // MARK: - Kontroller

    @ViewBuilder private func controls(landscape: Bool) -> some View {
        VStack {
            HStack(spacing: 10) {
                if editing {
                    Button { showAdd = true } label: { icon("plus") }
                    if let sel = selected {
                        Button {
                            store.update(landscape: landscape) { $0.removeAll { $0.id == sel } }
                            selected = nil
                        } label: { icon("trash", K.red) }
                    }
                    Button { store.reset(landscape: landscape); selected = nil } label: { icon("arrow.counterclockwise") }
                    Spacer()
                    Button {
                        editing = false; selected = nil
                    } label: {
                        Text("Bitti").bold().padding(.horizontal, 14).padding(.vertical, 8)
                            .background(Capsule().fill(K.orange)).foregroundColor(.white)
                    }
                } else {
                    Button { cameraOn.toggle() } label: { icon(cameraOn ? "camera.fill" : "camera") }
                    Button { showThemes = true } label: { icon("paintpalette") }
                    Button { editing = true } label: { icon("slider.horizontal.3") }
                    Spacer()
                    Button { s.resetRecords() } label: { icon("gauge.with.needle") }
                    Button { fullscreen.toggle() } label: {
                        icon(fullscreen ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right")
                    }
                }
            }
            .padding(.horizontal)
            .padding(.top, 6)
            .opacity(controlsHidden && !editing ? 0 : 1)
            .allowsHitTesting(!(controlsHidden && !editing))
            Spacer()
            if controlsHidden && !editing {
                Text("Düğmeler için ekrana dokun").font(.caption2).foregroundColor(.white.opacity(0.5)).padding(.bottom, 6)
            }
            if editing {
                Text("Sürükle: taşı · İki parmak: büyüt/küçült · Dokun: seç")
                    .font(.caption).padding(8).background(Capsule().fill(.black.opacity(0.6)))
                    .padding(.bottom, 10)
            }
        }
    }

    private func icon(_ name: String, _ color: Color = .white) -> some View {
        Image(systemName: name)
            .font(.system(size: 16, weight: .semibold))
            .foregroundColor(color)
            .frame(width: 40, height: 40)
            .background(Circle().fill(.black.opacity(0.45)))
    }

    private var themeSheet: some View {
        NavigationStack {
            List {
                Section("Tema") {
                    ForEach(HudTheme.allCases) { t in
                        Button {
                            store.layout.theme = t
                        } label: {
                            HStack {
                                HStack(spacing: 3) {
                                    Circle().fill(t.primary).frame(width: 14)
                                    Circle().fill(t.secondary).frame(width: 14)
                                    Circle().fill(t.accent).frame(width: 14)
                                }
                                VStack(alignment: .leading) {
                                    Text(t.title).foregroundColor(.white)
                                    Text(t.subtitle).font(.caption).foregroundColor(K.muted)
                                }
                                Spacer()
                                if store.layout.theme == t { Image(systemName: "checkmark").foregroundColor(K.orange) }
                            }
                        }
                    }
                }
                Section("Saydamlık") {
                    Slider(value: $store.layout.opacity, in: 0.3...1)
                }
                Section(footer: Text("Videoya HUD ile birlikte kaydetmek için iPhone'un Ekran Kaydı'nı kullan (Denetim Merkezi → ⏺). Tam ekran modunda düğmeler soluklaşır.")) {
                    EmptyView()
                }
            }
            .navigationTitle("Görünüm")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Kapat") { showThemes = false } }
        }
        .presentationDetents([.medium, .large])
    }

    private func addSheet(landscape: Bool) -> some View {
        NavigationStack {
            List {
                ForEach(WidgetType.allCases) { t in
                    Button {
                        store.update(landscape: landscape) { $0.append(HudWidget(type: t, x: 0.5, y: 0.5)) }
                        showAdd = false
                    } label: {
                        HStack {
                            Text(t.title).foregroundColor(.white)
                            Spacer()
                            if t.obd { Text("OBD").font(.caption2).foregroundColor(K.orange) }
                        }
                    }
                }
            }
            .navigationTitle("Gösterge ekle")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Kapat") { showAdd = false } }
        }
        .presentationDetents([.medium, .large])
    }
}
