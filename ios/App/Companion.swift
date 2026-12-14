import Combine
import SwiftUI
import WidgetKit

/// Everything the two apps do together beyond health records: answers the watch's messages and
/// keeps it supplied. See PhoneLink.kt for the other side.
@MainActor
final class Companion: ObservableObject {
    static let shared = Companion()

    let link = WatchLink.shared
    let library: WorkoutLibrary
    let weather = WeatherService()
    let agenda = AgendaService()
    let faith = FaithService()
    let finder = PhoneFinder()
    let camera = RemoteCamera()

    @Published private(set) var isWatchRinging = false
    /// Nil until the watch has said so.
    @Published private(set) var watchDoNotDisturb: Bool?
    @Published private(set) var canSetDoNotDisturb = false
    @Published var showsCamera = false
    @Published var maxHeartRate = UserDefaults.standard.object(forKey: "maxHeartRate") as? Int ?? 190 {
        didSet {
            UserDefaults.standard.set(maxHeartRate, forKey: "maxHeartRate")
            if maxHeartRate != oldValue { hello() }
        }
    }

    /// Steps a day.
    @Published var stepGoal = UserDefaults.standard.object(forKey: "stepGoal") as? Int ?? 8000 {
        didSet {
            guard stepGoal != oldValue else { return }
            UserDefaults.standard.set(stepGoal, forKey: "stepGoal")
            hello()
            // Choosing a goal isn't reaching it
            shareSteps(celebrates: false)
        }
    }
    @Published var batteryAlerts = UserDefaults.standard.object(forKey: "batteryAlerts") as? Bool ?? true {
        didSet { UserDefaults.standard.set(batteryAlerts, forKey: "batteryAlerts") }
    }
    @Published var goalAlerts = UserDefaults.standard.object(forKey: "goalAlerts") as? Bool ?? true {
        didSet { UserDefaults.standard.set(goalAlerts, forKey: "goalAlerts") }
    }

    private var sharedSteps: StepsSnapshot?
    private var stepsReloadedAt = Date.distantPast
    private var toldUnits: String?
    private var toldCharging: Bool?
    /// Asked for while the watch was away: told to it when it's back.
    private var waitingDoNotDisturb: Bool?
    private var wantsCamera = false
    private var watchRinging: Task<Void, Never>?
    private var wokenAt = Date.distantPast
    private var subscriptions: Set<AnyCancellable> = []

    private init() {
        #if DEBUG
        if Demo.isOn {
            library = WorkoutLibrary(folder: nil, workouts: Demo.workouts)
            watchDoNotDisturb = false
            canSetDoNotDisturb = true
            return
        }
        #endif
        library = WorkoutLibrary(folder: WorkoutLibrary.defaultFolder)
        link.onReady = { [weak self] in self?.hello(); self?.tellBattery(always: true); self?.supply() }
        link.onMessage = { [weak self] in self?.receive($0) }
        link.onStatus = { [weak self] in self?.tellBattery(); self?.wakeUp() }
        link.onChange = { [weak self] in self?.watchChanged(from: $0, to: $1) }
        link.onRecords = { [weak self] in self?.shareSteps() }
        weather.onUpdate = { [weak self] in self?.link.send($0) }
        agenda.onUpdate = { [weak self] in self?.link.send($0) }
        faith.onVerse = { [weak self] in self?.link.send($0) }
        faith.onVerseOff = { [weak self] in self?.link.send(Message.json("forget", ["what": "verse"])) }
        finder.onChange = { [weak self] on in self?.link.send(Message.json("ringing", ["on": on])) }
        camera.canSendPreview = { [weak self] in self?.link.isIdle == true }
        camera.onPreview = { [weak self] in self?.link.send(Message.preview(jpeg: $0), fast: true) }
        camera.$state.removeDuplicates().sink { [weak self] in self?.tellCamera($0) }.store(in: &subscriptions)
        camera.$isRecording.removeDuplicates().dropFirst().sink { [weak self] _ in
            // Published before it changes: tell the watch once it has
            Task { @MainActor in guard let self else { return }; self.tellCamera(self.camera.state) }
        }.store(in: &subscriptions)
        UIDevice.current.isBatteryMonitoringEnabled = true
        NotificationCenter.default.publisher(for: UIDevice.batteryStateDidChangeNotification)
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in self?.tellBattery() }.store(in: &subscriptions)
        WatchActions.findWatch = { [weak self] on in await self?.findWatchWhenNear(on) ?? false }
        WatchActions.setDoNotDisturb = { [weak self] on in self?.setDoNotDisturb(on) }
    }

    // MARK: Talking to the watch

    private func hello() {
        let units = DistanceUnits.current.name
        let isSent = link.send(Message.json("hello", [
            "maxHR": maxHeartRate, "fresh": library.isNew, "units": units, "goal": stepGoal
        ]))
        if isSent { toldUnits = units }
    }

    /// Charging or not. The watch gets the level from iOS itself, and asks for this when someone looks.
    private func tellBattery(always: Bool = false) {
        guard let isCharging = UIDevice.current.batteryState.isPluggedIn, always || isCharging != toldCharging,
              link.send(Message.battery(isCharging: isCharging)) else { return }
        toldCharging = isCharging
    }

    private func supply() {
        if let message = weather.message { link.send(message) }
        if let message = agenda.message { link.send(message) }
        link.send(faith.message ?? Message.json("forget", ["what": "verse"]))
        if let on = waitingDoNotDisturb { setDoNotDisturb(on) }
        Task {
            await agenda.refresh()
            weather.refresh(olderThan: 1800)
            await faith.refresh()
            await sendMaps()
        }
    }

    /// The app came to the front.
    func becameActive() {
        link.refresh()
        // The region may have been changed in Settings
        if toldUnits != nil, toldUnits != DistanceUnits.current.name { hello() }
        shareSteps()
        weather.refresh(olderThan: 1800)
        if wantsCamera {
            wantsCamera = false
            Alerts.remove(Alerts.camera)
            showsCamera = true
        }
        Task {
            if link.health.shouldAskAgain { await link.turnOnHealth() }
            await agenda.refresh()
            await faith.refresh()
            await saveToHealth()
            await sendMaps()
        }
    }

    /// The watch woke the app: a chance to bring the weather and calendar up to date.
    /// The watch reports every few minutes; not each of those is worth the iPhone's battery.
    private func wakeUp() {
        guard -wokenAt.timeIntervalSinceNow > 15 * 60 else { return }
        wokenAt = .now
        let background = UIApplication.shared.beginBackgroundTask()
        weather.refresh(olderThan: 3600)
        Task {
            await agenda.refresh()
            await faith.refresh()
            // Enough for the forecast to arrive
            try? await Task.sleep(for: .seconds(5))
            UIApplication.shared.endBackgroundTask(background)
        }
    }

    private func receive(_ message: Data) {
        if message.first == UInt8(ascii: "F") {
            Sharing.receive(file: message)
            return
        }
        if message.first == UInt8(ascii: "W") {
            receiveWorkout(message)
            return
        }
        guard let json = try? JSONSerialization.jsonObject(with: message) as? [String: Any] else { return }
        switch json["t"] as? String {
        case "find":
            if json["on"] as? Bool == true { finder.start() } else { finder.stop() }
        case "weather":
            weather.refresh(olderThan: 600)
        case "clip":
            if let text = json["text"] as? String { Sharing.receive(text: text) }
        case "battery":
            tellBattery(always: true)
        case "backup":
            // The watch's settings, for when it's reset or replaced
            if let prefs = json["prefs"], let data = try? JSONSerialization.data(withJSONObject: prefs) {
                UserDefaults.standard.set(data, forKey: "watchBackup")
            }
        case "restore?":
            let saved = UserDefaults.standard.data(forKey: "watchBackup").flatMap { try? JSONSerialization.jsonObject(with: $0) }
            link.send(Message.json("restore", saved.map { ["prefs": $0] } ?? [:]))
        case "remind":
            if let text = json["text"] as? String {
                link.send(Message.json("reminded", ["say": agenda.add(spoken: text)]))
            }
        case "done":
            if let id = json["id"] as? String { agenda.complete(id) }
        case "state":
            watchDoNotDisturb = json["dnd"] as? Bool
            canSetDoNotDisturb = json["dndAllowed"] as? Bool ?? false
        case "cam":
            handleCamera(json["do"] as? String)
        default:
            break
        }
    }

    // MARK: Battery and steps

    private func watchChanged(from old: WatchSnapshot?, to new: WatchSnapshot) {
        // Charging now: the warning is out of date
        if new.isCharging, old?.isCharging != true { Alerts.remove(Alerts.battery) }
        guard batteryAlerts, let alert = WatchAlert.of(old, new) else { return }
        switch alert {
        case .lowBattery(let percent):
            Alerts.show(Alerts.battery, title: "Saat Pili Azaldı", text: "\(new.name) için %\(percent) kaldı.")
        case .fullyCharged:
            Alerts.show(Alerts.battery, title: "Saat Tamamen Şarj Oldu", text: "\(new.name) takılmaya hazır.")
        }
    }

    /// Keeps the widget up to date, and says so once a day when the goal is reached.
    private func shareSteps(celebrates: Bool = true) {
        let today = Calendar.current.startOfDay(for: .now)
        let new = StepsSnapshot(day: today, steps: Int(link.archive.today(.steps) ?? 0), goal: stepGoal)
        guard new != sharedSteps else { return }
        let isFirst = sharedSteps == nil || sharedSteps?.goal != new.goal
        sharedSteps = new
        new.save()

        var isReached = false
        if new.steps >= new.goal, UserDefaults.standard.object(forKey: "goalReached") as? Date != today {
            UserDefaults.standard.set(today, forKey: "goalReached")
            isReached = celebrates
        }
        if isReached, goalAlerts {
            Alerts.show(Alerts.goal, title: "Adım Hedefine Ulaşıldı", text: "Bugün \(new.steps.formatted()) adım. Tebrikler!")
        }
        // iOS limits how often a widget may reload while the app is closed
        let isActive = UIApplication.shared.applicationState == .active
        if isFirst || isReached || isActive || -stepsReloadedAt.timeIntervalSinceNow > 20 * 60 {
            stepsReloadedAt = .now
            WidgetCenter.shared.reloadTimelines(ofKind: StepsSnapshot.widgetKind)
        }
    }

    // MARK: Workouts

    private func receiveWorkout(_ data: Data) {
        let background = UIApplication.shared.beginBackgroundTask()
        guard let workout = library.add(data) else {
            UIApplication.shared.endBackgroundTask(background)
            return
        }
        link.send(Message.json("ack", ["id": Int(workout.id)]))
        Task {
            await saveToHealth()
            await sendMaps()
            UIApplication.shared.endBackgroundTask(background)
        }
    }

    func saveToHealth() async {
        for workout in library.workouts where library.notes[workout.id]?.isSavedToHealth != true {
            guard await link.health.save(workout, name: library.name(of: workout), watch: link.details?.model)
            else { return }
            library.update(workout.id) { $0.isSavedToHealth = true }
        }
    }

    /// The watch can't draw a map itself; it gets a picture of each recent route.
    private func sendMaps() async {
        for workout in library.workouts.prefix(10) where workout.hasRoute && library.notes[workout.id]?.isMapSent != true {
            guard link.canTalk,
                  let image = await RouteMap.picture(
                      of: workout, size: CGSize(width: 400, height: 308), scale: 1, dark: true
                  ), let jpeg = image.jpegData(compressionQuality: 0.6) else { return }
            if link.send(Message.map(workout: workout.id, jpeg: jpeg)) {
                library.update(workout.id) { $0.isMapSent = true }
            }
        }
    }

    // MARK: Watch controls

    func findWatch(_ on: Bool) {
        guard link.send(Message.json("find", ["on": on])) else { return }
        isWatchRinging = on
        watchRinging?.cancel()
        guard on else { return }
        // The watch stops by itself after a minute
        watchRinging = Task { [weak self] in
            try? await Task.sleep(for: .seconds(60))
            guard !Task.isCancelled else { return }
            self?.isWatchRinging = false
        }
    }

    /// For Siri and Control Centre, which may have started the app just now.
    private func findWatchWhenNear(_ on: Bool) async -> Bool {
        for _ in 0..<20 where !link.canTalk { try? await Task.sleep(for: .milliseconds(400)) }
        guard link.canTalk else { return false }
        findWatch(on)
        return true
    }

    func setDoNotDisturb(_ on: Bool) {
        if link.send(Message.json("dnd", ["on": on])) {
            waitingDoNotDisturb = nil
            watchDoNotDisturb = on
        } else {
            waitingDoNotDisturb = on
        }
    }

    func setWeather(_ on: Bool) {
        weather.set(on: on)
        if !on { link.send(Message.json("forget", ["what": "weather"])) }
    }

    func setAgenda(_ on: Bool) async {
        await agenda.set(on: on)
        if !on { link.send(Message.json("forget", ["what": "agenda"])) }
    }

    // MARK: Camera

    private func handleCamera(_ action: String?) {
        switch action {
        case "open":
            if UIApplication.shared.applicationState == .active {
                if showsCamera { tellCamera(camera.state) } else { showsCamera = true }
            } else {
                wantsCamera = true
                Alerts.show(Alerts.camera, title: "Kamera", text: "Saatin için kamerayı açmak üzere dokun.")
                link.send(Message.json("cam", ["s": "tap"]))
            }
        case "shot": camera.takePhoto()
        case "rec": Task { await camera.startRecording() }
        case "stop": camera.stopRecording()
        case "flip": camera.flip()
        case "close":
            wantsCamera = false
            showsCamera = false
            Alerts.remove(Alerts.camera)
        default: break
        }
    }

    private func tellCamera(_ state: RemoteCamera.State) {
        let word: String? = switch state {
        case .on: "on"
        case .notAllowed, .unavailable: "denied"
        case .off: "off"
        case .starting: nil
        }
        if let word { link.send(Message.json("cam", ["s": word, "rec": camera.isRecording])) }
    }
}
