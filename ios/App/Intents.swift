import AppIntents

struct SetWatchDoNotDisturbIntent: AppIntent {
    static let title: LocalizedStringResource = "Saatte Rahatsız Etmeyin'i Ayarla"
    static let description = IntentDescription("Galaxy Watch'unda Rahatsız Etmeyin'i açar ya da kapatır.")
    static var parameterSummary: some ParameterSummary { Summary("Saatte Rahatsız Etmeyin: \(\.$isOn)") }

    @Parameter(title: "Açık", default: true) var isOn: Bool

    @MainActor
    func perform() async throws -> some IntentResult {
        WatchActions.setDoNotDisturb?(isOn)
        return .result()
    }
}

/// Settings > Focus > a Focus > Add Filter: the watch goes quiet with the iPhone.
struct WatchFocusFilter: SetFocusFilterIntent {
    static let title: LocalizedStringResource = "Galaxy Watch"
    static let description = IntentDescription("Bu Odak sırasında saatinde Rahatsız Etmeyin'i açar.")

    /// Off by default: iOS runs the filter with the defaults when the Focus ends.
    @Parameter(title: "Saatte Rahatsız Etmeyin", default: false) var isQuiet: Bool

    var displayRepresentation: DisplayRepresentation {
        DisplayRepresentation(title: "Saatte Rahatsız Etmeyin", subtitle: isQuiet ? "Açık" : "Kapalı")
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        WatchActions.setDoNotDisturb?(isQuiet)
        return .result()
    }
}

struct WatchBatteryIntent: AppIntent {
    static let title: LocalizedStringResource = "Saat Pilini Öğren"
    static let description = IntentDescription("Galaxy Watch'unda yüzde kaç şarj kaldığı.")

    @MainActor
    func perform() async throws -> some IntentResult & ReturnsValue<Int> & ProvidesDialog {
        guard let battery = WatchLink.shared.watch?.battery else { throw WatchNotNear() }
        return .result(value: battery, dialog: "Saatinde yüzde \(battery) şarj kaldı.")
    }
}

struct StepsIntent: AppIntent {
    static let title: LocalizedStringResource = "Bugünkü Adımları Öğren"
    static let description = IntentDescription("Galaxy Watch'unun bugün saydığı adımlar.")

    @MainActor
    func perform() async throws -> some IntentResult & ReturnsValue<Int> & ProvidesDialog {
        let steps = Int(WatchLink.shared.archive.today(.steps) ?? 0)
        return .result(value: steps, dialog: "Bugün \(steps) adım attın.")
    }
}

struct WatchShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: FindWatchIntent(),
            phrases: ["\(.applicationName) ile saatimi bul", "\(.applicationName) ile saatimi çaldır"],
            shortTitle: "Saatimi Bul", systemImageName: "applewatch.radiowaves.left.and.right"
        )
        AppShortcut(
            intent: WatchBatteryIntent(),
            phrases: ["\(.applicationName) saat pili", "\(.applicationName) saatimin pili ne kadar"],
            shortTitle: "Saat Pili", systemImageName: "battery.75percent"
        )
        AppShortcut(
            intent: StepsIntent(),
            phrases: ["\(.applicationName) adımlarım", "\(.applicationName) bugün kaç adım"],
            shortTitle: "Bugünkü Adımlar", systemImageName: "figure.walk"
        )
    }
}

/// With Get Clipboard before it, this puts the iPhone's clipboard on the watch.
struct SendTextToWatchIntent: AppIntent {
    static let title: LocalizedStringResource = "Saate Metin Gönder"
    static let description = IntentDescription("Metni Galaxy Watch'unun panosuna koyar, yapıştırmaya hazır.")
    static var parameterSummary: some ParameterSummary { Summary("\(\.$text) saate gönder") }

    @Parameter(title: "Metin") var text: String

    @MainActor
    func perform() async throws -> some IntentResult {
        await Sharing.waitForWatch()
        try Sharing.send(text: text)
        return .result()
    }
}

/// Photos land in the watch's Gallery; other files in its Downloads.
struct SendFileToWatchIntent: AppIntent {
    static let title: LocalizedStringResource = "Saate Dosya Gönder"
    static let description = IntentDescription("Galaxy Watch'una Bluetooth ile fotoğraf ya da dosya gönderir. Fotoğraflar önce küçültülür.")
    static var parameterSummary: some ParameterSummary { Summary("\(\.$file) saate gönder") }

    @Parameter(title: "Dosya") var file: IntentFile

    @MainActor
    func perform() async throws -> some IntentResult {
        await Sharing.waitForWatch()
        try Sharing.send(file: file.data, name: file.filename, type: file.type)
        return .result()
    }
}
