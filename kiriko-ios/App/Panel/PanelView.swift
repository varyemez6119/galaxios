import SwiftUI
import WebKit
import UniformTypeIdentifiers

/// Kiriko Panel: Android'deki uygulamanın web arayüzü (aynı dosyalar) iPhone'da WKWebView içinde.
/// Sensörler (yatış, GPS) tarayıcının kendi konum ve hareket izinleriyle çalışır.
struct PanelView: View {
    var body: some View {
        PanelWeb()
            .ignoresSafeArea(edges: .top)
            .background(Color.black)
            .onAppear { UIApplication.shared.isIdleTimerDisabled = true }
            .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
    }
}

/// Paket içindeki PanelWeb klasörünü kiriko://app/ adresinden sunar (mutlak /assets/... yolları çalışsın diye).
final class PanelSchemeHandler: NSObject, WKURLSchemeHandler {
    private let root = Bundle.main.resourceURL!.appendingPathComponent("PanelWeb")

    func webView(_ webView: WKWebView, start task: WKURLSchemeTask) {
        guard let url = task.request.url else { return }
        var path = url.path
        if path.isEmpty || path == "/" { path = "/index.html" }
        var file = root.appendingPathComponent(String(path.dropFirst()))
        if !FileManager.default.fileExists(atPath: file.path) {
            // Tek sayfa uygulaması: bilinmeyen yollar index.html'e
            file = root.appendingPathComponent("index.html")
        }
        do {
            let data = try Data(contentsOf: file)
            let mime = UTType(filenameExtension: file.pathExtension)?.preferredMIMEType ?? "application/octet-stream"
            let type: String
            switch file.pathExtension.lowercased() {
            case "js", "mjs": type = "text/javascript"
            case "css": type = "text/css"
            case "html": type = "text/html"
            case "svg": type = "image/svg+xml"
            case "webmanifest": type = "application/manifest+json"
            default: type = mime
            }
            let resp = HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1",
                                       headerFields: ["Content-Type": type, "Content-Length": "\(data.count)",
                                                      "Access-Control-Allow-Origin": "*"])!
            task.didReceive(resp)
            task.didReceive(data)
            task.didFinish()
        } catch {
            task.didFailWithError(error)
        }
    }

    func webView(_ webView: WKWebView, stop task: WKURLSchemeTask) {}
}

struct PanelWeb: UIViewRepresentable {
    func makeCoordinator() -> Coord { Coord() }

    func makeUIView(context: Context) -> WKWebView {
        let cfg = WKWebViewConfiguration()
        cfg.setURLSchemeHandler(PanelSchemeHandler(), forURLScheme: "kiriko")
        cfg.allowsInlineMediaPlayback = true
        cfg.mediaTypesRequiringUserActionForPlayback = []
        cfg.defaultWebpagePreferences.allowsContentJavaScript = true
        cfg.userContentController.add(context.coordinator, name: "kirikoMap")
        let web = WKWebView(frame: .zero, configuration: cfg)
        context.coordinator.web = web
        web.isOpaque = false
        web.backgroundColor = .black
        web.scrollView.backgroundColor = .black
        web.scrollView.contentInsetAdjustmentBehavior = .never
        web.scrollView.bounces = false
        web.uiDelegate = context.coordinator
        web.navigationDelegate = context.coordinator
        if #available(iOS 16.4, *) { web.isInspectable = true }
        web.load(URLRequest(url: URL(string: "kiriko://app/")!))
        return web
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    final class Coord: NSObject, WKUIDelegate, WKNavigationDelegate, WKScriptMessageHandler {
        weak var web: WKWebView?
        private var mapHost: UIHostingController<AppleMapPanel>?

        /// Web sayfasındaki harita kutusunun yerine Apple Haritalar görünümünü tam üstüne yerleştirir.
        func userContentController(_ uc: WKUserContentController, didReceive message: WKScriptMessage) {
            guard message.name == "kirikoMap", let d = message.body as? [String: Any], let web else { return }
            let visible = d["visible"] as? Bool ?? false
            if !visible {
                mapHost?.view.isHidden = true
                return
            }
            func num(_ k: String) -> CGFloat { CGFloat((d[k] as? NSNumber)?.doubleValue ?? 0) }
            let rect = CGRect(x: num("x"), y: num("y"), width: num("w"), height: num("h"))
            if mapHost == nil {
                let host = UIHostingController(rootView: AppleMapPanel())
                host.view.backgroundColor = .black
                host.view.clipsToBounds = true
                web.addSubview(host.view)
                mapHost = host
            }
            mapHost?.view.isHidden = false
            mapHost?.view.frame = rect
        }

        // Hareket/yönelim sensörü izni (yatış ve ufuk için)
        @available(iOS 15.0, *)
        func webView(_ webView: WKWebView, requestDeviceOrientationAndMotionPermissionFor origin: WKSecurityOrigin,
                     initiatedByFrame frame: WKFrameInfo, decisionHandler: @escaping (WKPermissionDecision) -> Void) {
            decisionHandler(.grant)
        }

        @available(iOS 15.0, *)
        func webView(_ webView: WKWebView, requestMediaCapturePermissionFor origin: WKSecurityOrigin,
                     initiatedByFrame frame: WKFrameInfo, type: WKMediaCaptureType,
                     decisionHandler: @escaping (WKPermissionDecision) -> Void) {
            decisionHandler(.prompt)
        }

        func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String,
                     initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping () -> Void) {
            present(UIAlertController(title: nil, message: message, preferredStyle: .alert), ok: completionHandler)
        }

        func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String,
                     initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (Bool) -> Void) {
            let a = UIAlertController(title: nil, message: message, preferredStyle: .alert)
            a.addAction(UIAlertAction(title: "Vazgeç", style: .cancel) { _ in completionHandler(false) })
            a.addAction(UIAlertAction(title: "Tamam", style: .default) { _ in completionHandler(true) })
            top()?.present(a, animated: true)
        }

        // Harita / yol tarifi gibi dış bağlantıları Safari ya da Haritalar'da aç
        func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                     decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard let url = action.request.url else { decisionHandler(.allow); return }
            if url.scheme == "kiriko" || url.scheme == "about" || url.scheme == "blob" || url.scheme == "data" {
                decisionHandler(.allow); return
            }
            if action.targetFrame == nil || action.navigationType == .linkActivated {
                UIApplication.shared.open(url)
                decisionHandler(.cancel); return
            }
            decisionHandler(.allow)
        }

        func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                     for action: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
            if let url = action.request.url { UIApplication.shared.open(url) }
            return nil
        }

        private func present(_ a: UIAlertController, ok: @escaping () -> Void) {
            a.addAction(UIAlertAction(title: "Tamam", style: .default) { _ in ok() })
            top()?.present(a, animated: true)
        }

        private func top() -> UIViewController? {
            var vc = UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first?.rootViewController
            while let p = vc?.presentedViewController { vc = p }
            return vc
        }
    }
}
