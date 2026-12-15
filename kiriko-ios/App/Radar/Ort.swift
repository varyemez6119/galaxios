#if canImport(OrtC)
import Foundation
import OrtC

/// ONNX Runtime C API'si için küçük Swift sarmalayıcı (tek giriş, tek çıkış).
final class OrtModel {
    private let api: OrtApi
    private var env: OpaquePointer?
    private var session: OpaquePointer?
    private var memInfo: OpaquePointer?
    let inputName: String
    let outputName: String
    private(set) var accelerated = false

    private static func check(_ api: OrtApi, _ status: OpaquePointer?) throws {
        guard let s = status else { return }
        let msg = api.GetErrorMessage!(s).map { String(cString: $0) } ?? "ONNX Runtime hatası"
        api.ReleaseStatus!(s)
        throw NSError(domain: "ORT", code: 1, userInfo: [NSLocalizedDescriptionKey: msg])
    }

    init(path: String, coreML: Bool) throws {
        guard let base = OrtGetApiBase(), let apiPtr = base.pointee.GetApi(UInt32(ORT_API_VERSION)) else {
            throw NSError(domain: "ORT", code: 2, userInfo: [NSLocalizedDescriptionKey: "ONNX Runtime API sürümü uyumsuz"])
        }
        let api = apiPtr.pointee
        self.api = api
        var env: OpaquePointer?
        try Self.check(api, api.CreateEnv!(ORT_LOGGING_LEVEL_WARNING, "kiriko", &env))
        var opts: OpaquePointer?
        try Self.check(api, api.CreateSessionOptions!(&opts))
        defer { api.ReleaseSessionOptions!(opts) }
        try Self.check(api, api.SetIntraOpNumThreads!(opts, 4))
        try Self.check(api, api.SetSessionGraphOptimizationLevel!(opts, ORT_ENABLE_ALL))
        var acc = false
        if coreML, let append = api.SessionOptionsAppendExecutionProvider {
            let st = append(opts, "CoreML", nil, nil, 0)
            if st == nil { acc = true } else { api.ReleaseStatus!(st) }
        }
        var session: OpaquePointer?
        try Self.check(api, api.CreateSession!(env, path, opts, &session))
        var alloc: UnsafeMutablePointer<OrtAllocator>?
        try Self.check(api, api.GetAllocatorWithDefaultOptions!(&alloc))
        func name(_ input: Bool) throws -> String {
            var p: UnsafeMutablePointer<CChar>?
            if input { try Self.check(api, api.SessionGetInputName!(session, 0, alloc, &p)) }
            else { try Self.check(api, api.SessionGetOutputName!(session, 0, alloc, &p)) }
            defer { if let p { _ = api.AllocatorFree!(alloc, p) } }
            return p.map { String(cString: $0) } ?? (input ? "images" : "output0")
        }
        inputName = try name(true)
        outputName = try name(false)
        var mem: OpaquePointer?
        try Self.check(api, api.CreateCpuMemoryInfo!(OrtArenaAllocator, OrtMemTypeDefault, &mem))
        self.env = env
        self.session = session
        self.memInfo = mem
        accelerated = acc
    }

    deinit {
        if let memInfo { api.ReleaseMemoryInfo!(memInfo) }
        if let session { api.ReleaseSession!(session) }
        if let env { api.ReleaseEnv!(env) }
    }

    /// Girişi çalıştırır; çıkış verisini ve boyutlarını döndürür.
    func run(_ input: inout [Float], shape: [Int64]) throws -> (Data, [Int]) {
        var inValue: OpaquePointer?
        var shapeVar = shape
        try input.withUnsafeMutableBytes { buf in
            try shapeVar.withUnsafeMutableBufferPointer { sp in
                try Self.check(api, api.CreateTensorWithDataAsOrtValue!(memInfo, buf.baseAddress, buf.count, sp.baseAddress, sp.count,
                                                                       ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &inValue))
            }
        }
        defer { api.ReleaseValue!(inValue) }
        var outValue: OpaquePointer?
        let inName = strdup(inputName)!, outName = strdup(outputName)!
        defer { free(inName); free(outName) }
        var inNames: [UnsafePointer<CChar>?] = [UnsafePointer(inName)]
        var outNames: [UnsafePointer<CChar>?] = [UnsafePointer(outName)]
        var inputs: [OpaquePointer?] = [inValue]
        try Self.check(api, api.Run!(session, nil, &inNames, &inputs, 1, &outNames, 1, &outValue))
        defer { api.ReleaseValue!(outValue) }
        var info: OpaquePointer?
        try Self.check(api, api.GetTensorTypeAndShape!(outValue, &info))
        defer { api.ReleaseTensorTypeAndShapeInfo!(info) }
        var count = 0
        try Self.check(api, api.GetDimensionsCount!(info, &count))
        var dims = [Int64](repeating: 0, count: count)
        try Self.check(api, api.GetDimensions!(info, &dims, count))
        var raw: UnsafeMutableRawPointer?
        try Self.check(api, api.GetTensorMutableData!(outValue, &raw))
        let n = dims.reduce(1) { $0 * Int($1) }
        let data = raw.map { Data(bytes: $0, count: n * MemoryLayout<Float>.size) } ?? Data()
        return (data, dims.map { Int($0) })
    }
}
#endif
