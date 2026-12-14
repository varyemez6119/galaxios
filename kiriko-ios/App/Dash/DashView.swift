import SwiftUI

struct DashView: View {
    @EnvironmentObject var obd: ObdEngine
    @State private var page = 0

    var body: some View {
        NavigationStack {
            Group {
                if obd.isConnected {
                    VStack(spacing: 0) {
                        Picker("", selection: $page) {
                            Text("Gösterge").tag(0)
                            Text("Canlı").tag(1)
                            Text("Arızalar").tag(2)
                            Text("Araç").tag(3)
                        }
                        .pickerStyle(.segmented)
                        .padding(.horizontal)
                        .padding(.vertical, 8)
                        switch page {
                        case 0: GaugesPage()
                        case 1: LivePage()
                        case 2: DtcPage()
                        default: VehiclePage()
                        }
                    }
                } else {
                    ConnectPage()
                }
            }
            .kScreen()
            .navigationTitle("Kiriko Dash")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if obd.isConnected {
                    Button("Ayrıl") { obd.disconnect() }.foregroundColor(K.red)
                }
            }
        }
    }
}

// MARK: - Bağlan

private struct ConnectPage: View {
    @EnvironmentObject var obd: ObdEngine
    @StateObject private var scanner = BleScanner()

    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                KCard {
                    Text("Bağlantı türü").font(.headline)
                    Picker("Tür", selection: $obd.kind) {
                        ForEach(LinkKind.allCases) { Text($0.title).tag($0) }
                    }
                    .pickerStyle(.segmented)
                    switch obd.kind {
                    case .ble:
                        Text("iPhone sadece **BLE** (Bluetooth 4.0+) OBD adaptörleriyle çalışır. Klasik Bluetooth ELM327 (Android'de kullandığın türden ucuz mavi adaptörler) iPhone'da görünmez.")
                            .font(.footnote).foregroundColor(K.muted)
                    case .wifi:
                        Text("Önce iPhone'u adaptörün Wi-Fi ağına (ör. WiFi_OBDII) bağla. Çoğu adaptörde adres 192.168.0.10, port 35000.")
                            .font(.footnote).foregroundColor(K.muted)
                        HStack {
                            TextField("Adres", text: $obd.wifiHost).textFieldStyle(.roundedBorder).keyboardType(.numbersAndPunctuation)
                            TextField("Port", value: $obd.wifiPort, format: .number.grouping(.never)).textFieldStyle(.roundedBorder)
                                .keyboardType(.numberPad).frame(width: 90)
                        }
                    case .demo:
                        Text("Araç olmadan uygulamayı denemek için sahte veri üretir.")
                            .font(.footnote).foregroundColor(K.muted)
                    }
                }

                if obd.kind != .demo {
                    KCard {
                        Text("Protokol").font(.headline)
                        Picker("Protokol", selection: $obd.protocolNo) {
                            ForEach(Elm.protocols, id: \.0) { Text($0.1).tag($0.0) }
                        }
                        .pickerStyle(.menu)
                        Text("Berlingo gibi 2008 sonrası araçların çoğu **CAN 11 bit 500k**. Otomatik tarama bazı araçlarda tüm arıza lambalarını yakabildiği için sabit protokol önerilir.")
                            .font(.footnote).foregroundColor(K.muted)
                    }
                }

                if obd.kind == .ble {
                    KCard {
                        HStack {
                            Text("Yakındaki cihazlar").font(.headline)
                            Spacer()
                            if scanner.scanning { ProgressView() }
                            Button(scanner.scanning ? "Durdur" : "Tara") {
                                scanner.scanning ? scanner.stop() : scanner.start()
                            }
                        }
                        if scanner.state == .poweredOff {
                            Text("Bluetooth kapalı.").foregroundColor(K.red).font(.footnote)
                        } else if scanner.state == .unauthorized {
                            Text("Bluetooth izni verilmemiş. Ayarlar → Kiriko → Bluetooth.").foregroundColor(K.red).font(.footnote)
                        }
                        if scanner.devices.isEmpty {
                            Text(scanner.scanning ? "Aranıyor… Adaptör takılı ve kontak açık olmalı." : "Taramak için Tara'ya bas.")
                                .font(.footnote).foregroundColor(K.muted)
                        }
                        ForEach(scanner.devices) { d in
                            Button {
                                scanner.stop()
                                obd.connect(bleId: d.id)
                            } label: {
                                HStack {
                                    Image(systemName: "dot.radiowaves.right").foregroundColor(K.blue)
                                    Text(d.name).foregroundColor(.white)
                                    if d.id.uuidString == obd.lastBle {
                                        Text("son kullanılan").font(.caption2).foregroundColor(K.orange)
                                    }
                                    Spacer()
                                    Text("\(d.rssi) dBm").font(.caption).foregroundColor(K.muted)
                                }
                                .padding(.vertical, 6)
                            }
                            Divider().background(K.border)
                        }
                    }
                } else {
                    Button {
                        obd.connect()
                    } label: {
                        Text(obd.kind == .demo ? "Demo'yu başlat" : "Bağlan")
                            .font(.headline).frame(maxWidth: .infinity).padding()
                            .background(RoundedRectangle(cornerRadius: 14).fill(K.orange))
                            .foregroundColor(.white)
                    }
                }

                if obd.conn == .connecting {
                    KCard(tint: K.blue) {
                        HStack { ProgressView(); Text(obd.message).font(.subheadline) }
                    }
                } else if obd.conn == .failed {
                    KCard(tint: K.red) {
                        Text("Bağlanamadı").font(.headline).foregroundColor(K.red)
                        Text(obd.message).font(.subheadline)
                    }
                }
            }
            .padding()
        }
        .onAppear { if obd.kind == .ble { scanner.start() } }
        .onChange(of: obd.kind) { k in if k == .ble { scanner.start() } else { scanner.stop() } }
    }
}

// MARK: - Gösterge

private struct GaugesPage: View {
    @EnvironmentObject var obd: ObdEngine
    private let cols = [GridItem(.flexible()), GridItem(.flexible())]

    var body: some View {
        ScrollView {
            VStack(spacing: 12) {
                if obd.milOn == true || !obd.stored.isEmpty {
                    KCard(tint: K.yellow) {
                        Label("Arıza lambası yanıyor · \(obd.stored.count) kayıtlı kod", systemImage: "engine.combustion.badge.exclamationmark")
                            .foregroundColor(K.yellow).font(.subheadline.bold())
                    }
                }
                HStack(spacing: 12) {
                    KCard(padding: 6) {
                        ArcGauge(value: obd.values[Pids.RPM], min: 0, max: 7000, title: "DEVİR", unit: "rpm", redFrom: 5000)
                            .frame(height: 170)
                    }
                    KCard(padding: 6) {
                        ArcGauge(value: obd.values[Pids.SPEED], min: 0, max: 200, title: "HIZ", unit: "km/sa", color: K.blue)
                            .frame(height: 170)
                    }
                }
                LazyVGrid(columns: cols, spacing: 12) {
                    tile(Pids.COOLANT, "Su sıcaklığı", warn: 105)
                    tile(Pids.OIL, "Yağ sıcaklığı", warn: 125)
                    tile(Pids.LOAD, "Motor yükü")
                    tile(Pids.THROTTLE, "Gaz kelebeği")
                    tile(Pids.INTAKE, "Emme havası")
                    tile(Pids.MAP, "Manifold basıncı")
                    tile(Pids.FUEL_LEVEL, "Yakıt seviyesi")
                    tile(Pids.FUEL_RATE, "Anlık tüketim")
                    StatTile(title: "Akü (ATRV)", value: obd.voltage.map { Fmt.num($0, 1) } ?? "—", unit: "V",
                             color: (obd.voltage ?? 13) < 12 ? K.red : K.green)
                    tile(Pids.MODULE_V, "Modül voltajı")
                }
            }
            .padding()
        }
    }

    @ViewBuilder private func tile(_ pid: Int, _ title: String, warn: Double? = nil) -> some View {
        if obd.supported.contains(pid), let p = Pids.byId[pid] {
            let v = obd.values[pid]
            StatTile(title: title, value: v.map { Pids.format(p, $0) } ?? "…", unit: p.unit,
                     color: (warn != nil && (v ?? 0) >= warn!) ? K.red : K.text)
        }
    }
}

// MARK: - Canlı

private struct LivePage: View {
    @EnvironmentObject var obd: ObdEngine

    var body: some View {
        List {
            Section(footer: Text("Desteklenen \(obd.supported.count) değer sırayla okunur; liste uzunsa güncellemeler birkaç saniye sürebilir.")) {
                ForEach(obd.supported.compactMap { Pids.byId[$0] }) { p in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(p.name).font(.subheadline)
                            Text(String(format: "PID 01 %02X", p.id)).font(.caption2).foregroundColor(K.muted)
                        }
                        Spacer()
                        if let h = obd.history[p.id], h.count > 2 {
                            Sparkline(values: h).frame(width: 60, height: 22)
                        }
                        Text(obd.values[p.id].map { Pids.format(p, $0) } ?? "…")
                            .font(.system(.body, design: .rounded).bold()).frame(minWidth: 60, alignment: .trailing)
                        Text(p.unit).font(.caption).foregroundColor(K.muted).frame(width: 44, alignment: .leading)
                    }
                    .listRowBackground(K.card)
                }
            }
        }
        .scrollContentBackground(.hidden)
        .onAppear { obd.livePids = Set(obd.supported) }
        .onDisappear { obd.livePids = [] }
    }
}

struct Sparkline: View {
    let values: [Double]
    var color: Color = K.orange
    var body: some View {
        GeometryReader { g in
            let lo = values.min() ?? 0, hi = values.max() ?? 1
            let span = max(hi - lo, 0.0001)
            Path { p in
                for (i, v) in values.enumerated() {
                    let x = g.size.width * CGFloat(i) / CGFloat(max(values.count - 1, 1))
                    let y = g.size.height * (1 - CGFloat((v - lo) / span))
                    i == 0 ? p.move(to: CGPoint(x: x, y: y)) : p.addLine(to: CGPoint(x: x, y: y))
                }
            }
            .stroke(color, lineWidth: 1.5)
        }
    }
}

// MARK: - Arızalar

private struct DtcPage: View {
    @EnvironmentObject var obd: ObdEngine
    @State private var confirm = false

    var body: some View {
        ScrollView {
            VStack(spacing: 12) {
                KCard(tint: obd.milOn == true ? K.yellow : K.green) {
                    HStack {
                        Image(systemName: obd.milOn == true ? "exclamationmark.triangle.fill" : "checkmark.seal.fill")
                            .foregroundColor(obd.milOn == true ? K.yellow : K.green)
                        Text(obd.milOn == true ? "Motor arıza lambası (MIL) yanıyor" : "Motor arıza lambası sönük")
                            .font(.subheadline.bold())
                    }
                }
                if let b = obd.busy { HStack { ProgressView(); Text(b) }.foregroundColor(K.muted) }
                codeList("Kayıtlı arızalar", obd.stored, K.red)
                codeList("Bekleyen arızalar", obd.pending, K.yellow)
                codeList("Kalıcı arızalar", obd.permanent, K.orange)

                HStack(spacing: 12) {
                    Button { obd.scanCodes() } label: {
                        Label("Yeniden oku", systemImage: "arrow.clockwise")
                            .frame(maxWidth: .infinity).padding(12)
                            .background(RoundedRectangle(cornerRadius: 12).fill(K.stat))
                    }
                    Button { confirm = true } label: {
                        Label("Kodları sil", systemImage: "trash")
                            .frame(maxWidth: .infinity).padding(12)
                            .background(RoundedRectangle(cornerRadius: 12).fill(K.red.opacity(0.25)))
                            .foregroundColor(K.red)
                    }
                    .disabled(obd.stored.isEmpty && obd.pending.isEmpty)
                }
                if let r = obd.clearResult { Text(r).font(.footnote).foregroundColor(K.muted) }
                Text("Silme (mod 04) sadece motor beynindeki kodları siler; ABS, airbag ve BSI kodları için servis cihazı (Diagbox) gerekir.")
                    .font(.caption).foregroundColor(K.muted)
            }
            .padding()
        }
        .confirmationDialog("Arıza kodları silinsin mi?", isPresented: $confirm, titleVisibility: .visible) {
            Button("Sil", role: .destructive) { obd.clearCodes() }
            Button("Vazgeç", role: .cancel) {}
        } message: {
            Text("Motor KAPALI, kontak AÇIK olmalı. Silmek arızanın sebebini gidermez ve hazırlık monitörlerini (readiness) sıfırlar; muayene/emisyon ölçümü yakınsa silme.")
        }
    }

    @ViewBuilder private func codeList(_ title: String, _ codes: [String], _ color: Color) -> some View {
        KCard {
            HStack {
                Text(title).font(.headline)
                Spacer()
                Text(obd.codesRead ? "\(codes.count)" : "…").foregroundColor(codes.isEmpty ? K.muted : color).bold()
            }
            if obd.codesRead && codes.isEmpty {
                Text("Kod yok").font(.footnote).foregroundColor(K.muted)
            }
            ForEach(codes, id: \.self) { c in
                HStack(alignment: .top) {
                    Text(c).font(.system(.body, design: .monospaced).bold()).foregroundColor(color).frame(width: 70, alignment: .leading)
                    Text(DtcInfo.describe(c)).font(.subheadline)
                }
            }
        }
    }
}

// MARK: - Araç

private struct VehiclePage: View {
    @EnvironmentObject var obd: ObdEngine
    var body: some View {
        ScrollView {
            VStack(spacing: 12) {
                KCard {
                    row("Bağlantı", obd.linkLabel)
                    row("Adaptör", obd.elm)
                    row("Protokol", obd.protocolName)
                    row("Şasi no (VIN)", obd.vin ?? "okunamadı")
                    row("Desteklenen PID", "\(obd.supported.count)")
                }
                Text("HUD Pro sekmesinde OBD göstergeleri (devir, su sıcaklığı, gaz, yük, akü) bu bağlantıdan beslenir.")
                    .font(.footnote).foregroundColor(K.muted)
            }
            .padding()
        }
    }
    private func row(_ k: String, _ v: String) -> some View {
        HStack { Text(k).foregroundColor(K.muted); Spacer(); Text(v).multilineTextAlignment(.trailing) }.font(.subheadline)
    }
}
