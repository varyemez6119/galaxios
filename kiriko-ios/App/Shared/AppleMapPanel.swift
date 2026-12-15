import SwiftUI
import MapKit

/// Apple Haritalar ile çalışan harita ekranı: konumum düğmesi, yer arama, rota ve
/// Apple Haritalar'da yol tarifi. Kiriko Panel'in harita sayfasında kullanılıyor.
final class AppleMapModel: NSObject, ObservableObject {
    @Published var query = ""
    @Published var searching = false
    @Published var destination: MKMapItem?
    @Published var route: MKRoute?
    @Published var error: String?
    @Published var satellite = false
    /// Değiştikçe harita konuma döner
    @Published var recenterTick = 0
    /// Değiştikçe harita rotayı sığdırır
    @Published var fitTick = 0

    func search(near region: MKCoordinateRegion?) {
        let q = query.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty else { return }
        searching = true
        error = nil
        let req = MKLocalSearch.Request()
        req.naturalLanguageQuery = q
        if let region { req.region = region }
        MKLocalSearch(request: req).start { [weak self] resp, err in
            guard let self else { return }
            guard let item = resp?.mapItems.first else {
                DispatchQueue.main.async { self.searching = false; self.error = "Bu yer bulunamadı, daha açık bir adres yaz." }
                return
            }
            let dir = MKDirections.Request()
            dir.source = MKMapItem.forCurrentLocation()
            dir.destination = item
            dir.transportType = .automobile
            MKDirections(request: dir).calculate { r, _ in
                DispatchQueue.main.async {
                    self.searching = false
                    self.destination = item
                    self.route = r?.routes.first
                    self.fitTick += 1
                }
            }
        }
    }

    func clear() { destination = nil; route = nil; query = ""; error = nil; recenterTick += 1 }

    func openInMaps() {
        guard let d = destination else { return }
        MKMapItem.openMaps(with: [MKMapItem.forCurrentLocation(), d],
                           launchOptions: [MKLaunchOptionsDirectionsModeKey: MKLaunchOptionsDirectionsModeDriving])
    }
}

struct AppleMapPanel: View {
    @StateObject private var m = AppleMapModel()
    @State private var region: MKCoordinateRegion?
    @FocusState private var focused: Bool

    var body: some View {
        ZStack {
            AppleMapView(model: m, region: $region).ignoresSafeArea()

            VStack(spacing: 8) {
                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 8) {
                        TextField("Nereye? (adres veya yer)", text: $m.query)
                            .focused($focused)
                            .submitLabel(.go)
                            .onSubmit { focused = false; m.search(near: region) }
                            .padding(10)
                            .background(RoundedRectangle(cornerRadius: 12).fill(Color(hex: 0x111114)))
                            .overlay(RoundedRectangle(cornerRadius: 12).stroke(Color(hex: 0x2A2A30)))
                        Button {
                            if m.query.isEmpty { focused = true } else { focused = false; m.search(near: region) }
                        } label: {
                            Text(m.searching ? "…" : "ROTA").font(.caption.weight(.black))
                                .padding(.horizontal, 14).padding(.vertical, 12)
                                .background(RoundedRectangle(cornerRadius: 12).fill(K.orange))
                                .foregroundColor(.white)
                        }
                    }
                    if let d = m.destination {
                        HStack {
                            (Text("Hedef: ").foregroundColor(K.orange).bold() + Text(d.name ?? m.query))
                                .font(.caption).lineLimit(1)
                            Spacer()
                            if let r = m.route {
                                Text("\(Fmt.dist(r.distance)) · \(Int(r.expectedTravelTime / 60)) dk")
                                    .font(.caption.monospacedDigit()).foregroundColor(K.muted)
                            }
                            Button("Temizle") { m.clear() }.font(.caption.bold()).foregroundColor(K.muted)
                        }
                        Button { m.openInMaps() } label: {
                            Label("Apple Haritalar'da yol tarifi", systemImage: "arrow.triangle.turn.up.right.diamond.fill")
                                .font(.subheadline.bold()).frame(maxWidth: .infinity).padding(.vertical, 11)
                                .background(RoundedRectangle(cornerRadius: 12).fill(Color(hex: 0x16A34A)))
                                .foregroundColor(.white)
                        }
                    }
                    if let e = m.error { Text(e).font(.caption).foregroundColor(Color(hex: 0xFCA5A5)) }
                }
                .padding(12)
                .background(RoundedRectangle(cornerRadius: 18).fill(Color(hex: 0x0A0A0C).opacity(0.9)))
                .frame(maxWidth: 440)
                .padding(.horizontal, 12)
                .padding(.top, 12)

                Spacer()

                HStack(alignment: .bottom) {
                    Button { m.satellite.toggle() } label: {
                        Image(systemName: m.satellite ? "map" : "globe.europe.africa.fill")
                            .font(.system(size: 17, weight: .semibold)).frame(width: 44, height: 44)
                            .background(Circle().fill(Color(hex: 0x0A0A0C).opacity(0.9))).foregroundColor(.white)
                    }
                    Spacer()
                    LocateButton { m.recenterTick += 1 }
                }
                .padding(12)
            }
        }
        .preferredColorScheme(.dark)
    }
}

/// "Konumum" düğmesi (Panel haritası ve Sinyal sayfası ortak).
struct LocateButton: View {
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Label("Konumum", systemImage: "location.fill")
                .font(.caption.weight(.heavy))
                .padding(.horizontal, 12).padding(.vertical, 10)
                .background(Capsule().fill(Color(hex: 0x0A0A0C).opacity(0.9)))
                .overlay(Capsule().stroke(K.blue.opacity(0.5)))
                .foregroundColor(K.blue)
        }
    }
}

struct AppleMapView: UIViewRepresentable {
    @ObservedObject var model: AppleMapModel
    @Binding var region: MKCoordinateRegion?

    func makeCoordinator() -> Coord { Coord(self) }

    func makeUIView(context: Context) -> MKMapView {
        let map = MKMapView()
        map.delegate = context.coordinator
        map.showsUserLocation = true
        map.showsCompass = true
        map.showsScale = true
        map.overrideUserInterfaceStyle = .dark
        map.setUserTrackingMode(.follow, animated: false)
        return map
    }

    func updateUIView(_ map: MKMapView, context: Context) {
        let c = context.coordinator
        c.parent = self
        map.mapType = model.satellite ? .hybrid : .standard
        if c.recenter != model.recenterTick {
            c.recenter = model.recenterTick
            map.setUserTrackingMode(.followWithHeading, animated: true)
        }
        let routeId = model.route.map { ObjectIdentifier($0) }
        if c.routeId != routeId || c.destId != model.destination.map({ ObjectIdentifier($0) }) {
            c.routeId = routeId
            c.destId = model.destination.map { ObjectIdentifier($0) }
            map.removeOverlays(map.overlays)
            map.removeAnnotations(map.annotations.filter { !($0 is MKUserLocation) })
            if let r = model.route { map.addOverlay(r.polyline) }
            if let d = model.destination {
                let a = MKPointAnnotation()
                a.coordinate = d.placemark.coordinate
                a.title = d.name
                map.addAnnotation(a)
            }
        }
        if c.fit != model.fitTick {
            c.fit = model.fitTick
            if let r = model.route {
                map.setVisibleMapRect(r.polyline.boundingMapRect, edgePadding: UIEdgeInsets(top: 160, left: 40, bottom: 90, right: 40), animated: true)
            } else if let d = model.destination {
                map.setRegion(MKCoordinateRegion(center: d.placemark.coordinate, latitudinalMeters: 2000, longitudinalMeters: 2000), animated: true)
            }
        }
    }

    final class Coord: NSObject, MKMapViewDelegate {
        var parent: AppleMapView
        var recenter = 0
        var fit = 0
        var routeId: ObjectIdentifier?
        var destId: ObjectIdentifier?
        init(_ p: AppleMapView) { parent = p }

        func mapView(_ mapView: MKMapView, regionDidChangeAnimated animated: Bool) {
            let r = mapView.region
            DispatchQueue.main.async { self.parent.region = r }
        }

        func mapView(_ mapView: MKMapView, rendererFor overlay: MKOverlay) -> MKOverlayRenderer {
            let r = MKPolylineRenderer(overlay: overlay)
            r.strokeColor = UIColor(red: 0, green: 0.82, blue: 1, alpha: 0.95)
            r.lineWidth = 6
            return r
        }
    }
}
