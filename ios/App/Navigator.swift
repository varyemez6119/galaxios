import CoreLocation
import MapKit

/// Apple Haritalar'ın rotasını adım adım saate gönderir.
final class Navigator: ObservableObject {
    @Published var results: [MKMapItem] = []
    @Published private(set) var active = false
    @Published private(set) var instruction = ""
    @Published private(set) var distance = 0
    @Published private(set) var destinationName = ""
    @Published var walking = false

    var send: (([String: Any]) -> Void)?
    private let locator: Locator
    private var route: MKRoute?
    private var destination: MKMapItem?
    private var stepIndex = 1
    private var lastSent = Date.distantPast
    private var lastReroute = Date.distantPast

    init(locator: Locator) {
        self.locator = locator
    }

    func search(_ query: String) {
        let request = MKLocalSearch.Request()
        request.naturalLanguageQuery = query
        if let l = locator.manager.location {
            request.region = MKCoordinateRegion(center: l.coordinate, latitudinalMeters: 50_000, longitudinalMeters: 50_000)
        }
        MKLocalSearch(request: request).start { [weak self] response, _ in
            self?.results = response?.mapItems ?? []
        }
    }

    func start(to item: MKMapItem) {
        destination = item
        destinationName = item.name ?? "Hedef"
        results = []
        let m = locator.manager
        m.desiredAccuracy = kCLLocationAccuracyBestForNavigation
        m.distanceFilter = 5
        if m.authorizationStatus == .authorizedAlways {
            m.allowsBackgroundLocationUpdates = true
            m.showsBackgroundLocationIndicator = true
        }
        m.startUpdatingLocation()
        active = true
        calculate(from: m.location)
    }

    func stop() {
        active = false
        route = nil
        destination = nil
        instruction = ""
        let m = locator.manager
        m.stopUpdatingLocation()
        m.allowsBackgroundLocationUpdates = false
        m.desiredAccuracy = kCLLocationAccuracyHundredMeters
        m.distanceFilter = kCLDistanceFilterNone
        send?(["t": "nav", "active": false])
    }

    private func calculate(from location: CLLocation?) {
        guard let destination else { return }
        lastReroute = Date()
        let request = MKDirections.Request()
        request.source = location.map { MKMapItem(placemark: MKPlacemark(coordinate: $0.coordinate)) } ?? .forCurrentLocation()
        request.destination = destination
        request.transportType = walking ? .walking : .automobile
        MKDirections(request: request).calculate { [weak self] response, _ in
            guard let self, self.active, let route = response?.routes.first else { return }
            self.route = route
            self.stepIndex = route.steps.count > 1 ? 1 : 0
            if let l = self.locator.manager.location { self.update(l, force: true) }
        }
    }

    /// Konum her değiştiğinde çağrılır.
    func update(_ location: CLLocation, force: Bool = false) {
        guard active, let route else { return }
        let steps = route.steps
        guard stepIndex < steps.count else { return }

        var target = maneuverPoint(steps[stepIndex])
        var toTurn = location.distance(from: target)
        // Dönüş noktasına gelindi: sıradaki adıma geç
        let changed = toTurn < (walking ? 10 : 25) && stepIndex < steps.count - 1
        if changed {
            stepIndex += 1
            target = maneuverPoint(steps[stepIndex])
            toTurn = location.distance(from: target)
        }
        // Varış
        if stepIndex == steps.count - 1 && toTurn < 20 {
            instruction = "Hedefe vardın"
            send?(["t": "nav", "active": true, "instr": instruction, "dist": 0, "dest": destinationName, "remain": 0, "eta": "şimdi"])
            DispatchQueue.main.asyncAfter(deadline: .now() + 20) { [weak self] in self?.stop() }
            self.route = nil
            return
        }
        // Rotadan çıkıldıysa yeniden hesapla
        if offRoute(location, route) && Date().timeIntervalSince(lastReroute) > 15 {
            calculate(from: location)
            return
        }

        var remaining = toTurn
        for s in steps.dropFirst(stepIndex + 1) { remaining += s.distance }
        let eta = Date().addingTimeInterval(route.expectedTravelTime * min(1, remaining / max(route.distance, 1)))
        let text = steps[stepIndex].instructions.isEmpty ? "Düz devam et" : steps[stepIndex].instructions
        instruction = text
        distance = Int(toTurn)

        guard force || changed || Date().timeIntervalSince(lastSent) > 3 else { return }
        lastSent = Date()
        let f = DateFormatter()
        f.dateFormat = "HH:mm"
        send?(["t": "nav", "active": true, "instr": text, "dist": Int(toTurn), "dest": destinationName,
               "remain": Int(remaining), "eta": f.string(from: eta)])
    }

    private func maneuverPoint(_ step: MKRoute.Step) -> CLLocation {
        let c = step.polyline.points()[0].coordinate
        return CLLocation(latitude: c.latitude, longitude: c.longitude)
    }

    private func offRoute(_ l: CLLocation, _ route: MKRoute) -> Bool {
        let line = route.polyline
        let points = line.points()
        let here = MKMapPoint(l.coordinate)
        var best = Double.greatestFiniteMagnitude
        let stride = max(1, line.pointCount / 400)
        for i in Swift.stride(from: 0, to: line.pointCount, by: stride) {
            best = min(best, here.distance(to: points[i]))
        }
        return best > 80
    }
}
