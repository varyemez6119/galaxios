import Foundation
import CoreLocation
import CoreMotion
import UIKit
import Combine

/// Telefonun tüm sensörleri tek yerde: GPS, pusula, hareket (ufuk, yatış, G), barometre, pil.
/// HUD, Sensör ve Sinyal modülleri aynı veriyi kullanır.
final class SensorHub: NSObject, ObservableObject, CLLocationManagerDelegate {
    static let shared = SensorHub()

    // Konum
    @Published var location: CLLocation?
    @Published var speedKmh: Double?
    @Published var course: Double?
    @Published var locationAuthorized = false
    @Published var locationDenied = false

    // Yön
    /// Telefonun üst kenarının baktığı yön (düz tutarken pusula).
    @Published var heading: Double?
    /// Arka kameranın baktığı yön (dik tutarken). Telefon düz yatıyorsa nil.
    @Published var cameraHeading: Double?

    // Hareket
    /// Kamera ekseninin ufka göre açısı: dik tutup ileri bakarken 0, yukarı bakınca pozitif.
    @Published var pitch: Double = 0
    /// Ekranın sağ tarafı aşağı inince pozitif (yatış).
    @Published var roll: Double = 0
    /// Düz zemindeki eğim (telefon yatay dururken): ön/arka ve sağ/sol.
    @Published var flatPitch: Double = 0
    @Published var flatRoll: Double = 0
    @Published var gLateral: Double = 0
    @Published var gLongitudinal: Double = 0
    @Published var gTotal: Double = 1
    @Published var hasMotion = false

    // Barometre
    @Published var pressureHpa: Double?
    @Published var baroAltitude: Double?
    @Published var relativeAltitude: Double?
    @Published var verticalSpeed: Double = 0

    // Pil
    @Published var battery: Int?
    @Published var charging = false

    // Rekorlar
    @Published var maxSpeed: Double = 0
    @Published var maxG: Double = 0
    @Published var maxLeanLeft: Double = 0
    @Published var maxLeanRight: Double = 0
    @Published var distance: Double = 0
    @Published var startedAt = Date()
    /// Gidilen yol (harita izi)
    @Published var track: [CLLocationCoordinate2D] = []

    /// Ekran yönü; yatış ve kamera yönü buna göre hesaplanır.
    var interfaceOrientation: UIInterfaceOrientation = .portrait

    private let lm = CLLocationManager()
    private let motion = CMMotionManager()
    private let altimeter = CMAltimeter()
    private let motionQueue = OperationQueue()
    private var started = false
    private var lastLoc: CLLocation?
    private var lastAlt: (Double, Date)?
    private var smoothLat = 0.0, smoothLong = 0.0
    private var motionTick = 0
    /// Yapay ufuk sıfırlama: telefonun o anki duruşu yeni "düz" kabul edilir
    private var zeroPitch = UserDefaults.standard.double(forKey: "horizon.zeroPitch")
    private var zeroRoll = UserDefaults.standard.double(forKey: "horizon.zeroRoll")
    @Published var horizonZeroed = UserDefaults.standard.bool(forKey: "horizon.zeroed")
    private var rawFlatPitch = 0.0, rawFlatRoll = 0.0

    func zeroHorizon() {
        zeroPitch = rawFlatPitch; zeroRoll = rawFlatRoll
        horizonZeroed = true
        let d = UserDefaults.standard
        d.set(zeroPitch, forKey: "horizon.zeroPitch"); d.set(zeroRoll, forKey: "horizon.zeroRoll"); d.set(true, forKey: "horizon.zeroed")
    }

    func clearHorizonZero() {
        zeroPitch = 0; zeroRoll = 0; horizonZeroed = false
        let d = UserDefaults.standard
        d.removeObject(forKey: "horizon.zeroPitch"); d.removeObject(forKey: "horizon.zeroRoll"); d.set(false, forKey: "horizon.zeroed")
    }

    func start() {
        guard !started else { return }
        started = true
        lm.delegate = self
        lm.desiredAccuracy = kCLLocationAccuracyBestForNavigation
        lm.activityType = .automotiveNavigation
        lm.headingFilter = 1
        lm.requestWhenInUseAuthorization()
        lm.startUpdatingLocation()
        if CLLocationManager.headingAvailable() { lm.startUpdatingHeading() }

        UIDevice.current.isBatteryMonitoringEnabled = true
        NotificationCenter.default.addObserver(self, selector: #selector(batteryChanged),
                                               name: UIDevice.batteryLevelDidChangeNotification, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(batteryChanged),
                                               name: UIDevice.batteryStateDidChangeNotification, object: nil)
        batteryChanged()

        startMotion()

        if CMAltimeter.isRelativeAltitudeAvailable() {
            altimeter.startRelativeAltitudeUpdates(to: .main) { [weak self] data, _ in
                guard let self, let d = data else { return }
                let hpa = d.pressure.doubleValue * 10
                self.pressureHpa = hpa
                self.baroAltitude = 44330 * (1 - pow(hpa / 1013.25, 1 / 5.255))
                let rel = d.relativeAltitude.doubleValue
                let now = Date()
                if let (a, t) = self.lastAlt {
                    let dt = now.timeIntervalSince(t)
                    if dt > 0.2 {
                        let v = (rel - a) / dt
                        self.verticalSpeed = self.verticalSpeed * 0.7 + v * 0.3
                        self.lastAlt = (rel, now)
                    }
                } else { self.lastAlt = (rel, now) }
                self.relativeAltitude = rel
            }
        }
    }

    func resetRecords() {
        maxSpeed = 0; maxG = 0; maxLeanLeft = 0; maxLeanRight = 0; distance = 0; startedAt = Date(); track = []
    }

    private func startMotion() {
        guard motion.isDeviceMotionAvailable else { return }
        motion.deviceMotionUpdateInterval = 1.0 / 30
        let frames = CMMotionManager.availableAttitudeReferenceFrames()
        let frame: CMAttitudeReferenceFrame =
            frames.contains(.xTrueNorthZVertical) ? .xTrueNorthZVertical :
            frames.contains(.xMagneticNorthZVertical) ? .xMagneticNorthZVertical : .xArbitraryCorrectedZVertical
        let hasNorth = frame != .xArbitraryCorrectedZVertical
        motion.startDeviceMotionUpdates(using: frame, to: motionQueue) { [weak self] m, _ in
            guard let self, let m else { return }
            self.process(m, hasNorth: hasNorth)
        }
    }

    private func process(_ m: CMDeviceMotion, hasNorth: Bool) {
        let g = m.gravity
        // Ekranın "aşağı" ve "sağ" yönleri cihaz eksenlerinde
        let (down, right): ((Double, Double), (Double, Double)) = {
            switch interfaceOrientation {
            case .landscapeRight: return ((-1, 0), (0, -1))
            case .landscapeLeft: return ((1, 0), (0, 1))
            case .portraitUpsideDown: return ((0, 1), (-1, 0))
            default: return ((0, -1), (1, 0))
            }
        }()
        let gDown = g.x * down.0 + g.y * down.1
        let gRight = g.x * right.0 + g.y * right.1
        let roll = atan2(gRight, gDown) * 180 / .pi
        let pitch = asin(max(-1, min(1, g.z))) * 180 / .pi

        // Düz yatarken su terazisi
        rawFlatPitch = atan2(g.y, -g.z) * 180 / .pi
        rawFlatRoll = atan2(g.x, -g.z) * 180 / .pi
        func wrap(_ a: Double) -> Double { var x = a; while x > 180 { x -= 360 }; while x < -180 { x += 360 }; return x }
        let flatPitch = wrap(rawFlatPitch - zeroPitch)
        let flatRoll = wrap(rawFlatRoll - zeroRoll)

        let ua = m.userAcceleration
        let lat = ua.x * right.0 + ua.y * right.1
        let lon = -ua.z
        smoothLat = smoothLat * 0.8 + lat * 0.2
        smoothLong = smoothLong * 0.8 + lon * 0.2
        let total = sqrt(pow(ua.x + g.x, 2) + pow(ua.y + g.y, 2) + pow(ua.z + g.z, 2))

        var camHeading: Double? = nil
        if hasNorth && abs(pitch) < 70 {
            let r = m.attitude.rotationMatrix
            // Kamera (-z) dünyada: kuzey = -m31, batı = -m32
            let north = -r.m31, west = -r.m32
            var h = atan2(-west, north) * 180 / .pi
            if h < 0 { h += 360 }
            camHeading = h
        }

        // Ekranı 15 Hz'de güncelle (30 Hz ölçüm); ana iş parçacığını boğmamak için
        motionTick += 1
        if motionTick % 2 != 0 { return }
        DispatchQueue.main.async {
            self.hasMotion = true
            self.pitch = pitch
            self.roll = roll
            self.flatPitch = flatPitch
            self.flatRoll = flatRoll
            self.gLateral = self.smoothLat
            self.gLongitudinal = self.smoothLong
            self.gTotal = total
            self.cameraHeading = camHeading
            let gNow = sqrt(self.smoothLat * self.smoothLat + self.smoothLong * self.smoothLong)
            if gNow > self.maxG { self.maxG = gNow }
            if (self.speedKmh ?? 0) > 5 {
                if roll < 0 { self.maxLeanLeft = max(self.maxLeanLeft, -roll) }
                else { self.maxLeanRight = max(self.maxLeanRight, roll) }
            }
        }
    }

    @objc private func batteryChanged() {
        let l = UIDevice.current.batteryLevel
        battery = l < 0 ? nil : Int((l * 100).rounded())
        let s = UIDevice.current.batteryState
        charging = s == .charging || s == .full
    }

    // MARK: CLLocationManagerDelegate

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        let s = manager.authorizationStatus
        locationAuthorized = s == .authorizedWhenInUse || s == .authorizedAlways
        locationDenied = s == .denied || s == .restricted
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let loc = locations.last else { return }
        location = loc
        if loc.speed >= 0 {
            let kmh = loc.speed * 3.6
            speedKmh = kmh
            maxSpeed = max(maxSpeed, kmh)
        } else { speedKmh = nil }
        course = loc.course >= 0 ? loc.course : nil
        if let last = lastLoc, loc.horizontalAccuracy < 30, loc.speed > 0.8 {
            distance += loc.distance(from: last)
        }
        if loc.horizontalAccuracy < 30 { lastLoc = loc }
        if loc.horizontalAccuracy < 40 {
            if let last = track.last {
                if CLLocation(latitude: last.latitude, longitude: last.longitude).distance(from: loc) > 5 { track.append(loc.coordinate) }
            } else { track.append(loc.coordinate) }
            if track.count > 5000 { track.removeFirst(track.count - 5000) }
        }
    }

    func locationManager(_ manager: CLLocationManager, didUpdateHeading newHeading: CLHeading) {
        let h = newHeading.trueHeading >= 0 ? newHeading.trueHeading : newHeading.magneticHeading
        heading = h
    }
}
