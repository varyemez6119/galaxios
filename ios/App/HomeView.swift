import SwiftUI
import PhotosUI
import UniformTypeIdentifiers

struct HomeView: View {
    @EnvironmentObject private var link: WatchLink

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    WatchCard()
                    if link.link == .bluetoothOff || link.link == .notAllowed || link.watch == nil {
                        ConnectCard()
                    }
                    Text("Bugün")
                        .font(.title2.bold())
                        .padding(.top, 8)
                    ActivityCard()
                    LazyVGrid(columns: [GridItem(.flexible(), spacing: 12), GridItem(.flexible())], spacing: 12) {
                        NavigationLink(value: Metric.heartRate) { MetricCard(metric: .heartRate) }
                        NavigationLink(value: Metric.heartRate) { RestingCard() }
                        NavigationLink(value: Metric.sleep) { MetricCard(metric: .sleep) }
                        NavigationLink(value: Metric.energy) { MetricCard(metric: .energy) }
                    }
                    .buttonStyle(.plain)
                    HealthCard(health: link.health)
                    ShareCard()
                }
                .padding(.horizontal)
                .padding(.bottom, 24)
            }
            .background(Color(.systemGroupedBackground))
            .navigationTitle("Özet")
            .navigationDestination(for: Metric.self) { MetricView(metric: $0) }
            .refreshable { link.refresh() }
        }
    }
}

extension View {
    /// The rounded card used throughout.
    func card() -> some View {
        padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                Color(.secondarySystemGroupedBackground),
                in: RoundedRectangle(cornerRadius: 20, style: .continuous)
            )
    }
}

/// The watch at a glance: battery ring, name and what it's doing. Opens its details.
private struct WatchCard: View {
    @EnvironmentObject private var link: WatchLink

    var body: some View {
        NavigationLink { WatchDetailsView() } label: {
            HStack(spacing: 18) {
                BatteryRing(battery: link.watch?.battery, isCharging: link.watch?.isCharging ?? false)
                    .frame(width: 84, height: 84)
                VStack(alignment: .leading, spacing: 3) {
                    Text(link.watch?.name ?? "Galaxy Watch")
                        .font(.headline)
                    Text(link.watch?.battery.map { "\($0)%" } ?? "--")
                        .font(.system(.largeTitle, design: .rounded, weight: .semibold))
                        .contentTransition(.numericText())
                    Text(caption)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
                Image(systemName: "chevron.right")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(.tertiary)
            }
            .card()
        }
        .buttonStyle(.plain)
    }

    private var caption: String {
        guard let watch = link.watch else { return link.link.text }
        guard link.link == .connected else {
            return "Son görülme \(watch.updatedAt.formatted(.relative(presentation: .named)))"
        }
        if link.isSyncing { return "Güncelleniyor…" }
        if watch.isCharging { return "Şarj oluyor" }
        switch watch.isOnWrist {
        case true?: return "Bileğinde"
        case false?: return "Takılı değil"
        case nil: return "Bağlı"
        }
    }
}

extension WatchLink.Link {
    var text: String {
        switch self {
        case .bluetoothOff: "Bluetooth kapalı"
        case .notAllowed: "Bluetooth'a izin verilmedi"
        case .searching: "Saatin aranıyor…"
        case .connecting: "Bağlanıyor…"
        case .connected: "Bağlı"
        }
    }
}

/// What to do when there's no watch to show.
private struct ConnectCard: View {
    @EnvironmentObject private var link: WatchLink

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title).font(.headline)
            Text(message).font(.subheadline).foregroundStyle(.secondary)
            if link.link == .notAllowed, let settings = URL(string: UIApplication.openSettingsURLString) {
                Link("Ayarları Aç", destination: settings)
                    .font(.headline)
                    .padding(.top, 4)
            }
        }
        .card()
    }

    private var title: String {
        switch link.link {
        case .bluetoothOff: "Bluetooth'u Aç"
        case .notAllowed: "Bluetooth'a İzin Ver"
        default: "Saatini Bağla"
        }
    }

    private var message: String {
        switch link.link {
        case .bluetoothOff: "Galaxios saatine ulaşmak için Bluetooth kullanır."
        case .notAllowed: "Galaxios saatinin pil ve sağlık verilerini okumak için Bluetooth'a ihtiyaç duyar."
        default: "Saatinde Galaxios'u aç ve bu iPhone ile eşle. Sonra burada kendiliğinden görünür."
        }
    }
}

/// Today's movement: the ring closes when the step goal is reached.
private struct ActivityCard: View {
    @EnvironmentObject private var link: WatchLink
    @EnvironmentObject private var companion: Companion

    var body: some View {
        let steps = link.archive.today(.steps) ?? 0
        let progress = steps / Double(max(companion.stepGoal, 1))
        HStack(spacing: 20) {
            ProgressRing(progress: progress, lineWidth: 13) {
                Image(systemName: "figure.walk").font(.title2.weight(.semibold)).foregroundStyle(Color.move)
            }
            .frame(width: 112, height: 112)
            .animation(.smooth, value: progress)
            VStack(alignment: .leading, spacing: 10) {
                row(.steps, detail: "/\(companion.stepGoal.formatted())")
                row(.distance, detail: Metric.distance.unit)
                row(.floors, detail: nil)
            }
            Spacer(minLength: 0)
        }
        .card()
    }

    private func row(_ metric: Metric, detail: String?) -> some View {
        NavigationLink(value: metric) {
            HStack {
                VStack(alignment: .leading, spacing: 0) {
                    Text(metric.title).font(.caption).foregroundStyle(.secondary)
                    HStack(alignment: .firstTextBaseline, spacing: 2) {
                        Text(link.archive.today(metric).map(metric.text) ?? "--")
                            .font(.system(.title3, design: .rounded, weight: .semibold))
                            .foregroundStyle(metric == .steps ? Color.move : .primary)
                            .contentTransition(.numericText())
                        if let detail {
                            Text(detail).font(.system(.footnote, design: .rounded, weight: .medium))
                                .foregroundStyle(.secondary)
                        }
                    }
                    .lineLimit(1)
                }
                Spacer(minLength: 0)
                Image(systemName: "chevron.right").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
    }
}

private struct MetricCard: View {
    @EnvironmentObject private var link: WatchLink
    let metric: Metric

    var body: some View {
        let value = link.archive.today(metric)
        ValueCard(
            title: metric.title, symbol: metric.symbol, color: metric.color,
            value: value.map(metric.text), unit: metric.unit, caption: caption
        )
    }

    private var caption: String {
        guard let latest = link.archive.latest(metric) else { return "Henüz veri yok" }
        return switch metric {
        case .heartRate: latest.startDate.formatted(.relative(presentation: .named))
        case .sleep: "Dün gece"
        default: "Bugün"
        }
    }
}

private struct RestingCard: View {
    @EnvironmentObject private var link: WatchLink

    var body: some View {
        let rate = link.archive.restingHeartRate(days: 7)
        ValueCard(
            title: "Dinlenme Nabzı", symbol: "heart", color: .pink, value: rate.map(Metric.heartRate.text),
            unit: "nabız", caption: rate == nil ? "Bir günlük veri gerekiyor" : "Tahmin, 7 gün"
        )
    }
}

private struct ValueCard: View {
    let title: String, symbol: String, color: Color
    let value: String?, unit: String, caption: String

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Label(title, systemImage: symbol)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(color)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
            Spacer(minLength: 10)
            HStack(alignment: .firstTextBaseline, spacing: 3) {
                Text(value ?? "--")
                    .font(.system(.title, design: .rounded, weight: .semibold))
                    .contentTransition(.numericText())
                Text(unit)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.secondary)
            }
            .lineLimit(1)
            .minimumScaleFactor(0.7)
            Text(caption)
                .font(.caption)
                .foregroundStyle(.secondary)
                .lineLimit(1)
        }
        .frame(minHeight: 92)
        .card()
        .accessibilityElement(children: .combine)
    }
}

/// Turns on saving to Apple Health, or says why it can't.
private struct HealthCard: View {
    @EnvironmentObject private var link: WatchLink
    @ObservedObject var health: HealthExporter

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "heart.fill")
                .font(.title3)
                .foregroundStyle(.pink)
                .frame(width: 40, height: 40)
                .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            VStack(alignment: .leading, spacing: 2) {
                Text("Apple Sağlık").font(.headline)
                Text(message).font(.subheadline).foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
            if health.state != .unavailable {
                Toggle("Apple Sağlık", isOn: isOn).labelsHidden()
            }
        }
        .card()
        .padding(.top, 8)
    }

    private var isOn: Binding<Bool> {
        Binding(
            get: { health.state != .off },
            set: { on in
                if on {
                    Task { await link.turnOnHealth() }
                } else {
                    health.turnOff()
                }
            }
        )
    }

    private var message: String {
        switch health.state {
        case .off: "Saatinin verilerini Sağlık'a kaydet"
        case .on: "Adım, nabız ve uyku kaydediliyor"
        case .unavailable: "Galaxios'un bu kurulumu Sağlık'ı kullanamıyor. Verilerin bu uygulamada kalır."
        case .failed(let reason): reason
        }
    }
}

/// Sends the clipboard or a photo to the watch.
private struct ShareCard: View {
    @EnvironmentObject private var link: WatchLink
    @State private var photo: PhotosPickerItem?
    @State private var picksFile = false
    @State private var status: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Saatle Paylaş").font(.headline)
            HStack(spacing: 10) {
                Button {
                    guard let text = UIPasteboard.general.string, !text.isEmpty else {
                        status = "Pano boş."
                        return
                    }
                    report { try Sharing.send(text: text) } done: { "Saatin panosuna kopyalandı." }
                } label: {
                    Label("Pano", systemImage: "doc.on.clipboard").frame(maxWidth: .infinity)
                }
                PhotosPicker(selection: $photo, matching: .images) {
                    Label("Fotoğraf", systemImage: "photo").frame(maxWidth: .infinity)
                }
                Button {
                    picksFile = true
                } label: {
                    Label("Dosya", systemImage: "doc").frame(maxWidth: .infinity)
                }
            }
            .buttonStyle(.bordered)
            .disabled(link.link != .connected)
            Text(status ?? "Text you copy on the watch comes to this iPhone's clipboard. Send a Wear OS app or watch face as a file, and the watch offers to install it.")
                .font(.footnote)
                .foregroundStyle(.secondary)
        }
        .card()
        .fileImporter(isPresented: $picksFile, allowedContentTypes: [.item]) { result in
            guard case .success(let url) = result else { return }
            let opened = url.startAccessingSecurityScopedResource()
            defer { if opened { url.stopAccessingSecurityScopedResource() } }
            guard let data = try? Data(contentsOf: url) else {
                status = "Dosya açılamadı."
                return
            }
            let isApp = url.pathExtension.lowercased() == "apk"
            status = "Gönderiliyor…"
            report { try Sharing.send(file: data, name: url.lastPathComponent, type: UTType(filenameExtension: url.pathExtension)) } done: {
                isApp ? "Yolda. Saat yüklemeden önce soracak." : "Yolda. Saatin İndirilenler, Müzik ya da Galeri'sinde olacak."
            }
        }
        .onChange(of: photo) { _, item in
            guard let item else { return }
            photo = nil
            status = "Gönderiliyor…"
            Task {
                guard let data = try? await item.loadTransferable(type: Data.self) else {
                    status = "Fotoğraf açılamadı."
                    return
                }
                report { try Sharing.send(file: data, name: "Photo.jpg", type: .image) } done: {
                    "Yolda. Saatin Galeri'sinde görünecek."
                }
            }
        }
    }

    private func report(_ send: () throws -> Void, done: () -> String) {
        do {
            try send()
            status = done()
        } catch let failure as Sharing.Failure {
            status = String(localized: failure.localizedStringResource)
        } catch {
            status = error.localizedDescription
        }
    }
}
