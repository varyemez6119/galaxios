import SwiftUI
import MapKit

/// Konumu ve gidilen yolu gösteren harita (Android'deki osmdroid haritasının karşılığı).
struct TrackMap: UIViewRepresentable {
    var track: [CLLocationCoordinate2D]
    var follow: MKUserTrackingMode = .follow
    var interactive = true
    var dark = true

    func makeCoordinator() -> Coord { Coord() }

    func makeUIView(context: Context) -> MKMapView {
        let m = MKMapView()
        m.delegate = context.coordinator
        m.showsUserLocation = true
        m.showsCompass = interactive
        m.showsScale = interactive
        m.isUserInteractionEnabled = interactive
        m.pointOfInterestFilter = .excludingAll
        if dark { m.overrideUserInterfaceStyle = .dark }
        m.setUserTrackingMode(follow, animated: false)
        m.setCameraZoomRange(MKMapView.CameraZoomRange(minCenterCoordinateDistance: 150), animated: false)
        return m
    }

    func updateUIView(_ m: MKMapView, context: Context) {
        let c = context.coordinator
        if track.count != c.lastCount {
            c.lastCount = track.count
            m.removeOverlays(m.overlays)
            if track.count > 1 {
                m.addOverlay(MKPolyline(coordinates: track, count: track.count))
            }
        }
        // Kullanıcı haritayı kaydırınca takip kapanır; etkileşimsiz haritada hep takip et
        if !interactive && m.userTrackingMode != follow { m.setUserTrackingMode(follow, animated: true) }
    }

    final class Coord: NSObject, MKMapViewDelegate {
        var lastCount = -1
        func mapView(_ mapView: MKMapView, rendererFor overlay: MKOverlay) -> MKOverlayRenderer {
            let r = MKPolylineRenderer(overlay: overlay)
            r.strokeColor = UIColor(red: 1, green: 0.37, blue: 0.12, alpha: 0.95)
            r.lineWidth = 4
            r.lineCap = .round
            return r
        }
    }
}
