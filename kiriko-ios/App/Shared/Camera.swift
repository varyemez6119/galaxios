import AVFoundation
import SwiftUI
import UIKit

/// Arka kamera oturumu. HUD sadece önizleme kullanır, AI Radar kareleri de analiz eder.
final class CameraFeed: NSObject, ObservableObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    let session = AVCaptureSession()
    @Published var authorized = AVCaptureDevice.authorizationStatus(for: .video) == .authorized
    @Published var denied = false
    @Published var running = false
    @Published var zoom: CGFloat = 1

    /// Analiz edilecek kare geldiğinde (arka planda) çağrılır. Kareler dikey yönde gelir.
    var onFrame: ((CVPixelBuffer) -> Void)?

    private let queue = DispatchQueue(label: "camera.session")
    private let videoQueue = DispatchQueue(label: "camera.frames", qos: .userInitiated)
    private var configured = false
    private var device: AVCaptureDevice?
    private let wantsFrames: Bool

    init(frames: Bool) {
        wantsFrames = frames
        super.init()
    }

    func start() {
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            authorized = true
            queue.async { self.configure(); self.session.startRunning(); DispatchQueue.main.async { self.running = true } }
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { ok in
                DispatchQueue.main.async {
                    self.authorized = ok
                    self.denied = !ok
                    if ok { self.start() }
                }
            }
        default:
            denied = true
        }
    }

    func stop() {
        queue.async {
            if self.session.isRunning { self.session.stopRunning() }
            DispatchQueue.main.async { self.running = false }
        }
    }

    func setZoom(_ z: CGFloat) {
        queue.async {
            guard let d = self.device else { return }
            let v = max(d.minAvailableVideoZoomFactor, min(z, min(d.maxAvailableVideoZoomFactor, 10)))
            do { try d.lockForConfiguration(); d.videoZoomFactor = v; d.unlockForConfiguration() } catch {}
            DispatchQueue.main.async { self.zoom = v }
        }
    }

    private func configure() {
        guard !configured else { return }
        configured = true
        session.beginConfiguration()
        session.sessionPreset = wantsFrames ? .hd1280x720 : .high
        let d = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back)
        device = d
        if let d, let input = try? AVCaptureDeviceInput(device: d), session.canAddInput(input) {
            session.addInput(input)
        }
        if wantsFrames {
            let out = AVCaptureVideoDataOutput()
            out.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
            out.alwaysDiscardsLateVideoFrames = true
            out.setSampleBufferDelegate(self, queue: videoQueue)
            if session.canAddOutput(out) {
                session.addOutput(out)
                if let c = out.connection(with: .video) {
                    if #available(iOS 17.0, *) {
                        if c.isVideoRotationAngleSupported(90) { c.videoRotationAngle = 90 }
                    } else if c.isVideoOrientationSupported {
                        c.videoOrientation = .portrait
                    }
                }
            }
        }
        session.commitConfiguration()
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard let pb = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        onFrame?(pb)
    }
}

/// Kamera önizlemesi (ekranı doldurur).
struct CameraPreview: UIViewRepresentable {
    let session: AVCaptureSession

    final class PreviewView: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var preview: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }

        override func layoutSubviews() {
            super.layoutSubviews()
            guard let c = preview.connection else { return }
            let o = window?.windowScene?.interfaceOrientation ?? .portrait
            let angle: CGFloat
            switch o {
            case .landscapeLeft: angle = 180
            case .landscapeRight: angle = 0
            case .portraitUpsideDown: angle = 270
            default: angle = 90
            }
            if #available(iOS 17.0, *) {
                if c.isVideoRotationAngleSupported(angle) { c.videoRotationAngle = angle }
            } else if c.isVideoOrientationSupported {
                switch o {
                case .landscapeLeft: c.videoOrientation = .landscapeLeft
                case .landscapeRight: c.videoOrientation = .landscapeRight
                case .portraitUpsideDown: c.videoOrientation = .portraitUpsideDown
                default: c.videoOrientation = .portrait
                }
            }
        }
    }

    func makeUIView(context: Context) -> PreviewView {
        let v = PreviewView()
        v.preview.session = session
        v.preview.videoGravity = .resizeAspectFill
        v.backgroundColor = .black
        return v
    }

    func updateUIView(_ uiView: PreviewView, context: Context) {
        uiView.setNeedsLayout()
    }
}
