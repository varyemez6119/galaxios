import CoreLocation
import Foundation
import HealthKit

/// Saves the watch's records to Apple Health.
@MainActor
final class HealthExporter: ObservableObject {
    enum State: Equatable {
        case off, on
        /// This copy of the app was signed without Apple Health, or the device has none.
        case unavailable
        case failed(String)
    }

    @Published private(set) var state: State
    private let store = HKHealthStore()
    private let defaults = UserDefaults.standard
    private var isExporting = false

    private static let enabledKey = "healthEnabled"
    private static let cursorKey = "healthCursor"
    private static let batchSize = 500

    init() {
        if !HKHealthStore.isHealthDataAvailable() || !Signing.allowsHealthKit {
            state = .unavailable
        } else {
            state = defaults.bool(forKey: Self.enabledKey) ? .on : .off
        }
    }

    private static let types: [HealthType: HKSampleType] = [
        .steps: HKQuantityType(.stepCount),
        .distance: HKQuantityType(.distanceWalkingRunning),
        .floors: HKQuantityType(.flightsClimbed),
        .heartRate: HKQuantityType(.heartRate),
        .sleep: HKCategoryType(.sleepAnalysis)
    ]

    private static let shared = Set(types.values).union([HKWorkoutType.workoutType(), HKSeriesType.workoutRoute()])

    /// Turned on by a version that didn't know workouts yet.
    var shouldAskAgain: Bool {
        state != .off && state != .unavailable
            && store.authorizationStatus(for: HKWorkoutType.workoutType()) == .notDetermined
    }

    func turnOn() async {
        do {
            try await store.requestAuthorization(toShare: Self.shared, read: [])
            defaults.set(true, forKey: Self.enabledKey)
            state = .on
        } catch {
            state = .failed(error.localizedDescription)
        }
    }

    func turnOff() {
        defaults.set(false, forKey: Self.enabledKey)
        state = .off
    }

    /// Saves what hasn't been saved yet. Harmless to repeat: every sample carries a sync
    /// identifier, so Health never ends up with one twice.
    func export(_ archive: HealthArchive, watch: String?) async {
        guard defaults.bool(forKey: Self.enabledKey), state != .unavailable, !isExporting else { return }
        isExporting = true
        defer { isExporting = false }

        let device = HKDevice(
            name: "Galaxy Watch", manufacturer: "Samsung", model: watch, hardwareVersion: nil,
            firmwareVersion: nil, softwareVersion: nil, localIdentifier: nil, udiDeviceIdentifier: nil
        )
        let allowed = Set(Self.types.filter { store.authorizationStatus(for: $0.value) == .sharingAuthorized }.keys)
        guard !allowed.isEmpty else {
            state = .failed("Sağlık › profil resmin › Uygulamalar'da Galaxios'a izin ver.")
            return
        }
        // "store/id", so a reinstalled watch app starts from the beginning
        let saved = defaults.string(forKey: Self.cursorKey)?.split(separator: "/") ?? []
        let cursor = saved.first.map(String.init) == String(archive.storeId) ? UInt32(saved.last ?? "") ?? 0 : 0
        let waiting = archive.records.filter { $0.id > cursor }
        do {
            for start in stride(from: 0, to: waiting.count, by: Self.batchSize) {
                let batch = waiting[start..<min(start + Self.batchSize, waiting.count)]
                let samples = batch.filter { allowed.contains($0.type) }
                    .compactMap { Self.sample($0, storeId: archive.storeId, device: device) }
                if !samples.isEmpty { try await store.save(samples) }
                defaults.set("\(archive.storeId)/\(batch.last!.id)", forKey: Self.cursorKey)
            }
            state = .on
        } catch {
            state = .failed(error.localizedDescription)
        }
    }

    /// Saves a workout with its route; true when it's there. The steps, distance and heart rate
    /// of that time come with the other records, so they aren't added again.
    func save(_ workout: Workout, name: String, watch: String?) async -> Bool {
        guard defaults.bool(forKey: Self.enabledKey), state != .unavailable,
              store.authorizationStatus(for: HKWorkoutType.workoutType()) == .sharingAuthorized else { return false }
        let device = HKDevice(
            name: "Galaxy Watch", manufacturer: "Samsung", model: watch, hardwareVersion: nil,
            firmwareVersion: nil, softwareVersion: nil, localIdentifier: nil, udiDeviceIdentifier: nil
        )
        // The watch's calories include those burned at rest, which Health would count as active
        let saved = HKWorkout(
            activityType: workout.sport.healthType, start: workout.startDate, end: workout.endDate,
            duration: TimeInterval(workout.active), totalEnergyBurned: nil,
            totalDistance: workout.distance > 0 ? HKQuantity(unit: .meter(), doubleValue: workout.distance) : nil,
            device: device,
            metadata: [
                HKMetadataKeySyncIdentifier: "watchbridge-workout-\(workout.id)", HKMetadataKeySyncVersion: 1,
                HKMetadataKeyIndoorWorkout: workout.sport.isIndoor, HKMetadataKeyWorkoutBrandName: name
            ]
        )
        do {
            try await store.save(saved)
        } catch { return false }
        guard workout.hasRoute, store.authorizationStatus(for: HKSeriesType.workoutRoute()) == .sharingAuthorized
        else { return true }
        let locations = workout.points.compactMap { point -> CLLocation? in
            guard let coordinate = point.coordinate else { return nil }
            return CLLocation(
                coordinate: coordinate, altitude: point.altitude ?? 0, horizontalAccuracy: 8,
                verticalAccuracy: point.altitude == nil ? -1 : 5,
                timestamp: workout.startDate.addingTimeInterval(TimeInterval(point.time))
            )
        }
        let route = HKWorkoutRouteBuilder(healthStore: store, device: device)
        // Without the route the workout is still worth keeping
        try? await route.insertRouteData(locations)
        _ = try? await route.finishRoute(with: saved, metadata: nil)
        return true
    }

    static func sample(_ record: HealthRecord, storeId: UInt64, device: HKDevice?) -> HKSample? {
        let metadata: [String: Any] = [
            HKMetadataKeySyncIdentifier: "watchbridge-\(storeId)-\(record.id)",
            HKMetadataKeySyncVersion: 1
        ]
        func quantity(_ type: HKQuantityTypeIdentifier, _ unit: HKUnit, _ value: Double) -> HKSample {
            HKQuantitySample(
                type: HKQuantityType(type), quantity: HKQuantity(unit: unit, doubleValue: value),
                start: record.startDate, end: record.endDate, device: device, metadata: metadata
            )
        }
        let value = Double(record.value)
        switch record.type {
        case .steps: return quantity(.stepCount, .count(), value.rounded())
        case .distance: return quantity(.distanceWalkingRunning, .meter(), value)
        case .floors: return quantity(.flightsClimbed, .count(), value.rounded())
        case .heartRate: return quantity(.heartRate, .count().unitDivided(by: .minute()), value)
        case .sleep:
            return HKCategorySample(
                type: HKCategoryType(.sleepAnalysis),
                value: HKCategoryValueSleepAnalysis.asleepUnspecified.rawValue,
                start: record.startDate, end: record.endDate, device: device, metadata: metadata
            )
        // Includes energy burned at rest, so it would be wrong as active energy
        case .calories: return nil
        }
    }
}
