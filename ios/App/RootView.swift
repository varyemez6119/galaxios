import SwiftUI

struct RootView: View {
    @EnvironmentObject private var companion: Companion

    var body: some View {
        TabView {
            HomeView()
                .tabItem { Label("Özet", systemImage: "heart.text.square.fill") }
            WorkoutsView()
                .tabItem { Label("Antrenmanlar", systemImage: "figure.run") }
            ControlsView()
                .tabItem { Label("Saat", systemImage: "applewatch") }
        }
        .fullScreenCover(isPresented: $companion.showsCamera) {
            RemoteCameraView(camera: companion.camera) { companion.showsCamera = false }
        }
        .overlay(alignment: .top) { FindingBanner(finder: companion.finder) }
    }
}

/// On top of everything while the iPhone rings for the watch.
private struct FindingBanner: View {
    @ObservedObject var finder: PhoneFinder

    var body: some View {
        if finder.isRinging {
            HStack(spacing: 12) {
                Image(systemName: "iphone.radiowaves.left.and.right").font(.title2)
                Text("iPhone'unu Buldun mu?").font(.headline)
                Spacer()
                Button("Durdur") { finder.stop() }.buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
            }
            .padding(14)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
            .padding(.horizontal)
            .shadow(color: .black.opacity(0.15), radius: 12, y: 4)
        }
    }
}

/// What the iPhone does for the watch, and the other way round.
struct ControlsView: View {
    @EnvironmentObject private var companion: Companion
    @EnvironmentObject private var link: WatchLink
    @State private var alertsAllowed = true

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Button {
                        companion.findWatch(!companion.isWatchRinging)
                    } label: {
                        IconLabel(
                            companion.isWatchRinging ? "Sesi Durdur" : "Saatimi Bul",
                            symbol: "applewatch.radiowaves.left.and.right", color: .green
                        )
                    }
                    Toggle(isOn: doNotDisturb) {
                        IconLabel("Saatte Rahatsız Etmeyin", symbol: "moon.fill", color: .indigo)
                    }
                    .disabled(!companion.canSetDoNotDisturb)
                    Button { companion.showsCamera = true } label: {
                        IconLabel("Saat İçin Kamera", symbol: "camera.fill", color: .gray)
                    }
                } footer: { Text(controlsNote) }
                .disabled(!link.canTalk)

                Section {
                    WeatherRow(weather: companion.weather)
                    AgendaRow(agenda: companion.agenda)
                } header: {
                    Text("Saatte Göster")
                } footer: {
                    Text("Hava Durumu yaklaşık konumunu Open-Meteo.com'a gönderir. Takvim ve Anımsatıcılar sadece saatine gider.")
                }

                FaithSection(faith: companion.faith)

                Section {
                    Stepper(value: $companion.stepGoal, in: 1000...50_000, step: 500) {
                        LabeledContent("Günlük Adım", value: companion.stepGoal.formatted())
                    }
                } header: {
                    Text("Hedef")
                }

                Section {
                    Toggle(isOn: $companion.batteryAlerts) {
                        IconLabel("Saat Pili", symbol: "battery.25percent", color: .green)
                    }
                    Toggle(isOn: $companion.goalAlerts) {
                        IconLabel("Adım Hedefi", symbol: "figure.walk", color: .pink)
                    }
                    if !alertsAllowed {
                        Button("Bildirimlere İzin Ver") {
                            Task {
                                if await !Alerts.ask(), let url = URL(string: UIApplication.openNotificationSettingsURLString) {
                                    await UIApplication.shared.open(url)
                                }
                                alertsAllowed = await Alerts.areAllowed()
                            }
                        }
                    }
                } header: {
                    Text("Uyarılar")
                } footer: {
                    Text(alertsAllowed
                        ? "Saatin pili azalınca ya da dolunca ve hedefine ulaşınca."
                        : "Galaxios için bildirimler kapalı. iPhone'u Bul ve kamera için de gerekli.")
                }

                Section {
                    Stepper(value: $companion.maxHeartRate, in: 140...220) {
                        LabeledContent("En Yüksek Nabız", value: "\(companion.maxHeartRate) nabız")
                    }
                } header: {
                    Text("Nabız Bölgeleri")
                } footer: {
                    Text("Yaygın bir tahmin: 220 eksi yaşın.")
                }

                Section {
                    NavigationLink { WatchDetailsView() } label: {
                        IconLabel("\(link.watch?.name ?? "Saatin") Hakkında", symbol: "info", color: .blue)
                    }
                    ExportRow()
                } footer: {
                    Text("Antrenmanlar GPX dosyası, son 30 günün sağlık verisi tablo olarak.")
                }
            }
            .navigationTitle("Saat")
            .task { alertsAllowed = await Alerts.areAllowed() }
        }
    }

    private var doNotDisturb: Binding<Bool> {
        Binding(get: { companion.watchDoNotDisturb ?? false }, set: { companion.setDoNotDisturb($0) })
    }

    private var controlsNote: String {
        if link.link != .connected { return "Saatin şu an bağlı değil." }
        if !link.canTalk { return "Bunları kullanmak için saatindeki Galaxios'u güncelle." }
        if !companion.canSetDoNotDisturb {
            return "Rahatsız Etmeyin için install-watch.ps1'i tekrar çalıştır ya da saatte Rahatsız Etmeyin erişiminde Galaxios'a izin ver."
        }
        return "Saati iPhone'unla sessize almak için Ayarlar'da bir Odak'a Galaxy Watch filtresini ekle."
    }
}

/// A row with a symbol on a colored square, as in Settings.
struct IconLabel: View {
    let title: String, symbol: String, color: Color

    init(_ title: String, symbol: String, color: Color) {
        (self.title, self.symbol, self.color) = (title, symbol, color)
    }

    var body: some View {
        Label {
            Text(title).foregroundStyle(Color.primary)
        } icon: {
            Image(systemName: symbol)
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 29, height: 29)
                .background(color.gradient, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
        }
    }
}

private struct WeatherRow: View {
    @EnvironmentObject private var companion: Companion
    @ObservedObject var weather: WeatherService

    var body: some View {
        Toggle(isOn: Binding(get: { weather.isOn }, set: { companion.setWeather($0) })) {
            IconLabel("Hava Durumu", symbol: "cloud.sun.fill", color: .blue)
            if let note { Text(note).font(.footnote).foregroundStyle(.secondary) }
        }
    }

    private var note: String? {
        switch weather.problem {
        case .notAllowed: "Ayarlar'da Galaxios için konuma izin ver."
        case .noLocation: "Konumun henüz bilinmiyor."
        case .noConnection: "Hava tahmini yüklenemedi."
        case nil: nil
        }
    }
}

private struct AgendaRow: View {
    @EnvironmentObject private var companion: Companion
    @ObservedObject var agenda: AgendaService

    var body: some View {
        Toggle(isOn: Binding(get: { agenda.isOn }, set: { on in Task { await companion.setAgenda(on) } })) {
            IconLabel("Takvim ve Anımsatıcılar", symbol: "calendar", color: .red)
            if agenda.isDenied {
                Text("Ayarlar'da Galaxios için takvimlere izin ver.").font(.footnote).foregroundStyle(.secondary)
            }
        }
    }
}

/// Off unless someone turns it on: not everyone wants it.
private struct FaithSection: View {
    @ObservedObject var faith: FaithService

    var body: some View {
        Section {
            Toggle(isOn: Binding(get: { faith.settings.verseOn }, set: { faith.setVerse($0) })) {
                IconLabel("Günün Ayeti", symbol: "book.closed.fill", color: .teal)
            }
            Toggle(isOn: Binding(get: { faith.settings.prayersOn }, set: { faith.setPrayers($0) })) {
                IconLabel("Namaz Vakitleri", symbol: "moon.stars.fill", color: .indigo)
                if faith.locationDenied {
                    Text("Ayarlar'da Galaxios için konuma izin ver.").font(.footnote).foregroundStyle(.secondary)
                }
            }
            if faith.settings.prayersOn {
                Picker("Hesaplama Yöntemi", selection: Binding(get: { faith.settings.method }, set: { faith.setMethod($0) })) {
                    ForEach(PrayerMethod.allCases) { Text($0.name).tag($0) }
                }
                Toggle("İkindi (Hanefi)", isOn: Binding(get: { faith.settings.laterAsr }, set: { faith.setLaterAsr($0) }))
                if let day = PrayerDay(on: .now, settings: faith.settings) {
                    ForEach(day.times, id: \.self) { time in
                        LabeledContent(time.name.title, value: time.date.formatted(date: .omitted, time: .shortened))
                    }
                } else {
                    Text("Konumun bulunuyor…").foregroundStyle(.secondary)
                }
            }
        } header: {
            Text("İslami")
        } footer: {
            Text(footer)
        }
    }

    private var footer: String {
        var text = "Sen açmadıkça kapalıdır. Arapça ve Türkçe ayet saatinde ve Ayet widget'ında görünür; AlQuran Cloud'dan gelir. "
        text += "Namaz vakitleri bu iPhone'da hesaplanır, Namaz Vakitleri widget'ı için"
        if !faith.settings.place.isEmpty { text += ", \(faith.settings.place) için" }
        return text + "."
    }
}
