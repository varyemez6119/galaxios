import AppIntents

/// What Siri, Shortcuts and controls can ask for. The app fills these in when it starts: iOS
/// starts it in the background for these actions, so the widget itself never runs them.
@MainActor
enum WatchActions {
    /// False when the watch isn't near.
    static var findWatch: ((Bool) async -> Bool)?
    static var setDoNotDisturb: ((Bool) -> Void)?
}

struct WatchNotNear: Error, CustomLocalizedStringResourceConvertible {
    var localizedStringResource: LocalizedStringResource { "Saatin şu an bağlı değil." }
}

/// A LiveActivityIntent, since those always run in the app, where the Bluetooth link is.
struct FindWatchIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Saatimi Bul"
    static let description = IntentDescription("Galaxy Watch'unda yüksek ses çalar.")

    @MainActor
    func perform() async throws -> some IntentResult {
        guard await WatchActions.findWatch?(true) == true else { throw WatchNotNear() }
        return .result()
    }
}
