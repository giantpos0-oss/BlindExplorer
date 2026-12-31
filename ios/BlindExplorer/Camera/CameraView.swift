import SwiftUI
import AVFoundation
import CoreMotion
import Vision
#if canImport(onnxruntime)
import onnxruntime
#endif

enum CameraMode: String, CaseIterable {
    case CROSSWALK, DOOR, LIGHTS
    var label: String { self == .CROSSWALK ? tr("Crosswalk") : self == .DOOR ? tr("Find the door") : tr("Traffic lights") }
    var help: String {
        switch self {
        case .CROSSWALK: return tr("Stand at the curb. Hold the phone upright at chest height, screen toward you, and tip it down a little so the camera sees the crosswalk. BlindExplorer says which way and how many degrees to turn so you face along the crosswalk. Keep checking while you cross.")
        case .DOOR: return tr("Point the camera at doors, walls and signs and turn slowly. BlindExplorer reads house numbers and signs it sees, and says when it finds your destination's number or name, and which way it is.")
        case .LIGHTS: return tr("Point the camera across the street toward the corner. BlindExplorer says when it sees a traffic light and which way. It doesn't tell what color the light is: always cross using your own judgement, the sound of traffic, and the walk signal.")
        }
    }
}

/// The Camera screen: crosswalk alignment, finding the door, and spotting traffic lights.
struct CameraView: View {
    @State var mode: CameraMode
    @StateObject private var brain = CameraBrain()
    @State private var allowed = AVCaptureDevice.authorizationStatus(for: .video) == .authorized

    init(mode: CameraMode) { _mode = State(initialValue: mode) }

    var body: some View {
        Page {
            ForEach(CameraMode.allCases, id: \.self) { m in
                Button { mode = m; Speaker.shared.say(m.label, interrupt: true) } label: {
                    HStack {
                        Image(systemName: mode == m ? "largecircle.fill.circle" : "circle").accessibilityHidden(true)
                        Text(m.label).font(.system(size: 18)).padding(.leading, 12)
                        Spacer()
                    }.frame(minHeight: 56).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(mode == m ? [.isSelected] : [])
                .accessibilityValue(tr("Radio button"))
            }
            BodyText(mode.help).padding(.vertical, 8)
            BodyText(brain.status, size: 18).padding(.vertical, 8)
            if !allowed { BigButton(tr("Allow the camera")) { ask() } }
        }
        .onAppear {
            UIApplication.shared.isIdleTimerDisabled = true
            if allowed { brain.start(mode) } else { ask() }
        }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false; brain.stop() }
        .onChange(of: mode) { m in brain.mode = m }
    }

    private func ask() {
        AVCaptureDevice.requestAccess(for: .video) { ok in Task { @MainActor in allowed = ok; if ok { brain.start(mode) } } }
    }
}

/// What happens to each camera picture, by mode, and what's said about it.
final class CameraBrain: NSObject, ObservableObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    @MainActor @Published var status = ""
    var mode: CameraMode = .CROSSWALK
    private let session = AVCaptureSession()
    private let queue = DispatchQueue(label: "camera")
    private let motion = CMMotionManager()
    /// The phone's "up", in Android's sensor axes (x right, y up, z out of the screen), in m/s².
    private var up: [Double] = [0, 9.8, 0]
    /// Focal length divided by the upright picture's width.
    private var focalPerWidth = 0.95
    private var lights: LightDetector?

    @MainActor func start(_ m: CameraMode) {
        mode = m
        if motion.isDeviceMotionAvailable {
            motion.deviceMotionUpdateInterval = 1.0 / 30
            motion.startDeviceMotionUpdates(to: .main) { [weak self] d, _ in
                guard let self, let g = d?.gravity else { return }
                // Smooth it a little, so walking doesn't shake the answer about.
                let v = [-g.x * 9.8, -g.y * 9.8, -g.z * 9.8]
                for i in 0..<3 { self.up[i] = self.up[i] * 0.8 + v[i] * 0.2 }
            }
        }
        queue.async { [self] in
            guard let cam = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back),
                  let input = try? AVCaptureDeviceInput(device: cam) else { show(tr("The camera couldn't start.")); return }
            session.beginConfiguration()
            session.sessionPreset = .vga640x480
            if session.canAddInput(input) { session.addInput(input) }
            let out = AVCaptureVideoDataOutput()
            out.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
            out.alwaysDiscardsLateVideoFrames = true
            out.setSampleBufferDelegate(self, queue: queue)
            if session.canAddOutput(out) { session.addOutput(out) }
            if let c = out.connection(with: .video), c.isVideoRotationAngleSupported(90) { c.videoRotationAngle = 90 }
            session.commitConfiguration()
            // Focal length from the field of view across the sensor's long side.
            let dims = CMVideoFormatDescriptionGetDimensions(cam.activeFormat.formatDescription)
            let long = Double(max(dims.width, dims.height)), short = Double(min(dims.width, dims.height))
            let fov = Double(cam.activeFormat.videoFieldOfView) * .pi / 180
            if fov > 0 { focalPerWidth = (long / short) / (2 * tan(fov / 2)) }
            session.startRunning()
        }
    }

    @MainActor func stop() {
        motion.stopDeviceMotionUpdates()
        queue.async { [self] in session.stopRunning(); lights = nil }
    }

    private func show(_ t: String) { Task { @MainActor in status = t } }
    private func say(_ t: String, beep: Bool = false) {
        Task { @MainActor in if beep { Speaker.shared.beep() }; Speaker.shared.say(t, interrupt: true); status = t }
    }

    func captureOutput(_ o: AVCaptureOutput, didOutput sb: CMSampleBuffer, from c: AVCaptureConnection) {
        guard let px = CMSampleBufferGetImageBuffer(sb) else { return }
        switch mode {
        case .CROSSWALK: crosswalk(px)
        case .LIGHTS: lightsFrame(px)
        case .DOOR: door(px)
        }
    }

    /// Which way something at x in the picture is: "ahead", "slightly left", "to the right".
    private func direction(_ x: Double, _ width: Double) -> String {
        let deg = atan((x - width / 2) / (focalPerWidth * width)) * 180 / .pi
        if abs(deg) < 6 { return tr("ahead") }
        if abs(deg) < 18 { return deg < 0 ? tr("slightly left") : tr("slightly right") }
        return deg < 0 ? tr("to the left") : tr("to the right")
    }

    // ---- crosswalk ----
    private var veers: [Double] = []
    private var lastSpoken = Date.distantPast, lastFound = Date.distantPast, tipSaid = Date.distantPast
    private var lostSaid = true

    private func crosswalk(_ px: CVPixelBuffer) {
        let now = Date()
        let width = Double(CVPixelBufferGetWidth(px))
        switch Crosswalk.measure(px, up: up, focal: focalPerWidth * width) {
        case .tipDown: if now.timeIntervalSince(tipSaid) > 4 { tipSaid = now; say(tr("Tip the phone down toward the crosswalk.")) }
        case .notFound:
            if !lostSaid && now.timeIntervalSince(lastFound) > 2 { lostSaid = true; veers.removeAll(); say(tr("No crosswalk in view.")) }
            else if lostSaid { show(tr("No crosswalk in view.")) }
        case .found(let veer):
            lastFound = now
            veers.append(veer); if veers.count > 5 { veers.removeFirst() }
            let v = veers.sorted()[veers.count / 2]
            let words = abs(v) < 4 ? tr("Straight.") : v < 0 ? tr("Turn left %1$s degrees.", Int(abs(v).rounded())) : tr("Turn right %1$s degrees.", Int(abs(v).rounded()))
            if lostSaid || now.timeIntervalSince(lastSpoken) > 1.5 {
                lastSpoken = now
                say(lostSaid ? tr("Crosswalk. %1$s", words) : words, beep: lostSaid)
                lostSaid = false
            } else { show(words) }
        }
    }

    // ---- traffic lights ----
    private var seen: [Bool] = []
    private var lightSaidAt = Date.distantPast, lightGoneAt = Date.distantPast
    private var lightShowing = false

    private func lightsFrame(_ px: CVPixelBuffer) {
        if lights == nil { lights = try? LightDetector() }
        guard let d = lights else { show(tr("The camera couldn't start.")); return }
        let boxes = d.find(px)
        let now = Date()
        seen.append(!boxes.isEmpty); if seen.count > 3 { seen.removeFirst() }
        // Only believe it when it's in two of the last three pictures.
        let present = seen.filter { $0 }.count >= 2
        if present, let first = boxes.first {
            let where_ = direction(first.cx, Double(CVPixelBufferGetWidth(px)))
            let words = boxes.count > 1 ? tr("%1$s traffic lights, nearest %2$s.", boxes.count, where_) : tr("Traffic light, %1$s.", where_)
            if !lightShowing || now.timeIntervalSince(lightSaidAt) > 8 { lightSaidAt = now; say(words, beep: !lightShowing) } else { show(words) }
            lightShowing = true; lightGoneAt = now
        } else if lightShowing && now.timeIntervalSince(lightGoneAt) > 3 { lightShowing = false; show(tr("No traffic light in view.")) }
        else if !lightShowing { show(tr("No traffic light in view.")) }
    }

    // ---- finding the door ----
    private var lastRead = Date.distantPast
    private var recent: [String: Date] = [:]
    private var foundSaidAt = Date.distantPast

    private func door(_ px: CVPixelBuffer) {
        let now = Date()
        if now.timeIntervalSince(lastRead) < 0.7 { return }
        lastRead = now
        // The phone's own text recognition reads house numbers and signs, on the phone.
        let req = VNRecognizeTextRequest()
        req.recognitionLevel = .fast
        req.usesLanguageCorrection = false
        try? VNImageRequestHandler(cvPixelBuffer: px, orientation: .up).perform([req])
        let width = Double(CVPixelBufferGetWidth(px))
        let lines: [(text: String, cx: Double, h: Double)] = (req.results ?? []).compactMap { o in
            guard let c = o.topCandidates(1).first, c.confidence > 0.5, !c.string.trimmingCharacters(in: .whitespaces).isEmpty else { return nil }
            return (c.string, Double(o.boundingBox.midX) * width, Double(o.boundingBox.height))
        }
        if lines.isEmpty { show(tr("No writing in view.")); return }
        let target = DispatchQueue.main.sync { MainActor.assumeIsolated { AppNav.shared.doorTarget ?? Guidance.shared.destination ?? Guidance.shared.lastArrived } }
        let number = target.flatMap { houseNumber($0.address) ?? houseNumber($0.name) }
        let nameWords = target.flatMap { houseNumber($0.name) == nil ? words($0.name) : nil } ?? []
        let match = lines.first { l in number.map { Rx("\\b\(NSRegularExpression.escapedPattern(for: $0))\\b").contains(l.text.lowercased()) || l.text.localizedCaseInsensitiveContains($0) } ?? false }
            ?? lines.first { l in !nameWords.isEmpty && words(l.text).filter { nameWords.contains($0) }.count * 2 >= max(1, nameWords.count) }
        if let m = match {
            if now.timeIntervalSince(foundSaidAt) > 2 {
                foundSaidAt = now
                let what = number.flatMap { m.text.localizedCaseInsensitiveContains($0) ? $0 : nil } ?? target?.name ?? m.text
                say(tr("%1$s found, %2$s.", what, direction(m.cx, width)), beep: true)
            }
            return
        }
        // Otherwise read what's there that hasn't just been said: numbers first, then the biggest writing.
        recent = recent.filter { now.timeIntervalSince($0.value) <= 10 }
        let fresh = lines.filter { recent[$0.text.lowercased()] == nil }
            .sorted { (houseNumber($0.text) != nil ? 1 : 0, $0.h) > (houseNumber($1.text) != nil ? 1 : 0, $1.h) }.prefix(2)
        if fresh.isEmpty { return }
        for l in fresh { recent[l.text.lowercased()] = now }
        say(fresh.map { "\($0.text.trimmingCharacters(in: .whitespaces)), \(direction($0.cx, width))." }.joined(separator: " "))
    }

    private func houseNumber(_ s: String) -> String? { Rx("^\\s*(\\d{1,6}[A-Za-z]?)\\b").find(s)?.groups[1] }
    private func words(_ s: String) -> Set<String> {
        Set(s.lowercased().components(separatedBy: CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyz0123456789'").inverted)
            .filter { $0.count > 2 && !["the", "and", "inc", "llc"].contains($0) })
    }
}

/// Crosswalk alignment from the camera, like StellarTrek's: how many degrees the crosswalk runs to the left or
/// right of where the phone points. Every strong edge in the picture is projected onto the ground, using the
/// phone's tilt and the camera's focal length, so perspective doesn't fool it. A line-for-line port of Android's.
enum Crosswalk {
    enum Result { case found(Double), notFound, tipDown }
    static let W = 240, H = 320

    static func measure(_ px: CVPixelBuffer, up: [Double], focal: Double) -> Result {
        let n = (up[0] * up[0] + up[1] * up[1] + up[2] * up[2]).squareRoot()
        if n < 1 { return .notFound }
        let uz = [up[0] / n, -up[1] / n, -up[2] / n]
        if -uz[2] < 0.26 { return .tipDown }
        var yv = [0 - uz[2] * uz[0], 0 - uz[2] * uz[1], 1 - uz[2] * uz[2]]
        let l = (yv[0] * yv[0] + yv[1] * yv[1] + yv[2] * yv[2]).squareRoot(); for i in 0..<3 { yv[i] /= l }
        let xv = [yv[1] * uz[2] - yv[2] * uz[1], yv[2] * uz[0] - yv[0] * uz[2], yv[0] * uz[1] - yv[1] * uz[0]]
        guard var g = gray(px) else { return .notFound }
        let f = focal * Double(W) / Double(CVPixelBufferGetWidth(px))
        g = blur(blur(g))
        let cx = Double(W) / 2, cy = Double(H) / 2
        var bins = [Double](repeating: 0, count: 90)
        var total = 0.0, count = 0
        var psis: [Double] = [], ws: [Double] = []
        func ground(_ u: Double, _ v: Double) -> (Double, Double)? {
            let dx = (u - cx) / f, dy = (v - cy) / f
            let dz = dx * uz[0] + dy * uz[1] + uz[2]
            if dz > -0.02 { return nil }
            let t = -1 / dz
            let gx = t * (dx * xv[0] + dy * xv[1] + xv[2]), gy = t * (dx * yv[0] + dy * yv[1] + yv[2])
            return (gx * gx + gy * gy).squareRoot() * 1.4 < 7 ? (gx, gy) : nil
        }
        for y in Int(Double(H) * 0.2)..<(H - 1) {
            for x in 1..<(W - 1) {
                let i = y * W + x
                let gxv = Double((g[i - W + 1] + 2 * g[i + 1] + g[i + W + 1]) - (g[i - W - 1] + 2 * g[i - 1] + g[i + W - 1])) / 8
                let gyv = Double((g[i + W - 1] + 2 * g[i + W] + g[i + W + 1]) - (g[i - W - 1] + 2 * g[i - W] + g[i - W + 1])) / 8
                let m = (gxv * gxv + gyv * gyv).squareRoot()
                if m < 12 { continue }
                let tu = -gyv / m, tv = gxv / m
                guard let a = ground(Double(x) - 2 * tu, Double(y) - 2 * tv), let b = ground(Double(x) + 2 * tu, Double(y) + 2 * tv) else { continue }
                let phi = atan2(b.0 - a.0, b.1 - a.1) * 180 / .pi
                let psi = ((phi + 45).truncatingRemainder(dividingBy: 90) + 90).truncatingRemainder(dividingBy: 90) - 45
                bins[min(89, max(0, Int(psi + 45)))] += m
                psis.append(psi); ws.append(m)
                total += m; count += 1
            }
        }
        if count < 300 { return .notFound }
        var best = 0, bestV = -1.0
        for i in 0..<90 {
            var s = 0.0; for d in -2...2 { s += bins[(i + d + 90) % 90] }
            if s > bestV { bestV = s; best = i }
        }
        let peak = Double(best) - 45 + 0.5
        var near = 0.0, sum = 0.0
        for j in psis.indices {
            let d = ((psis[j] - peak + 45).truncatingRemainder(dividingBy: 90) + 90).truncatingRemainder(dividingBy: 90) - 45
            if abs(d) < 8 { near += ws[j]; sum += ws[j] * d }
        }
        let veer = peak + (near > 0 ? sum / near : 0)
        return near / total >= 0.55 && count >= 800 ? .found(veer) : .notFound
    }

    /// The picture as grey levels, W x H.
    private static func gray(_ px: CVPixelBuffer) -> [Float]? {
        CVPixelBufferLockBaseAddress(px, .readOnly); defer { CVPixelBufferUnlockBaseAddress(px, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(px) else { return nil }
        let w = CVPixelBufferGetWidth(px), h = CVPixelBufferGetHeight(px), row = CVPixelBufferGetBytesPerRow(px)
        let p = base.assumingMemoryBound(to: UInt8.self)
        var out = [Float](repeating: 0, count: W * H)
        for y in 0..<H {
            let sy = y * h / H
            for x in 0..<W {
                let sx = x * w / W, o = sy * row + sx * 4
                out[y * W + x] = 0.114 * Float(p[o]) + 0.587 * Float(p[o + 1]) + 0.299 * Float(p[o + 2])
            }
        }
        return out
    }

    private static func blur(_ s: [Float]) -> [Float] {
        var o = [Float](repeating: 0, count: s.count)
        for y in 0..<H { for x in 0..<W {
            var t: Float = 0, c: Float = 0
            for dy in -1...1 { for dx in -1...1 { let xx = x + dx, yy = y + dy; if xx >= 0 && xx < W && yy >= 0 && yy < H { t += s[yy * W + xx]; c += 1 } } }
            o[y * W + x] = t / c
        } }
        return o
    }
}

/// Spots traffic lights in the camera picture with YOLOX-Nano (Apache 2.0, trained on the COCO photos), on the
/// phone, with ONNX Runtime, as on Android. It only says a traffic light is there and where, never what color it
/// shows: that would be far too risky to trust.
final class LightDetector {
    struct Box { let cx, cy, w, h, score: Double }
    private let size = 416
    private let grid: [(Int, Int, Int)]
    #if canImport(onnxruntime)
    private let api: UnsafePointer<OrtApi>
    private var env: OpaquePointer?
    private var session: OpaquePointer?
    private var inputName = "images", outputName = "output"

    private func check(_ s: OpaquePointer?) throws {
        guard let s else { return }
        let msg = api.pointee.GetErrorMessage(s).map { String(cString: $0) } ?? "ONNX Runtime"
        api.pointee.ReleaseStatus(s)
        throw RouteError(msg)
    }
    #endif

    init() throws {
        var g: [(Int, Int, Int)] = []
        for stride in [8, 16, 32] { let n = 416 / stride; for y in 0..<n { for x in 0..<n { g.append((x, y, stride)) } } }
        grid = g
        #if canImport(onnxruntime)
        guard let base = OrtGetApiBase(), let a = base.pointee.GetApi(UInt32(ORT_API_VERSION)) else { throw RouteError("ONNX Runtime") }
        api = a
        guard let path = Bundle.main.path(forResource: "yolox_nano", ofType: "onnx") else { throw RouteError("model") }
        try check(api.pointee.CreateEnv(ORT_LOGGING_LEVEL_WARNING, "BlindExplorer", &env))
        var opts: OpaquePointer?
        try check(api.pointee.CreateSessionOptions(&opts))
        _ = api.pointee.SetIntraOpNumThreads(opts, 2)
        try check(api.pointee.CreateSession(env, path, opts, &session))
        api.pointee.ReleaseSessionOptions(opts)
        var alloc: UnsafeMutablePointer<OrtAllocator>?
        try check(api.pointee.GetAllocatorWithDefaultOptions(&alloc))
        var name: UnsafeMutablePointer<CChar>?
        if api.pointee.SessionGetInputName(session, 0, alloc, &name) == nil, let n = name { inputName = String(cString: n) }
        if api.pointee.SessionGetOutputName(session, 0, alloc, &name) == nil, let n = name { outputName = String(cString: n) }
        #else
        throw RouteError("ONNX Runtime")
        #endif
    }

    deinit {
        #if canImport(onnxruntime)
        if let session { api.pointee.ReleaseSession(session) }
        if let env { api.pointee.ReleaseEnv(env) }
        #endif
    }

    /// Traffic lights in the picture, in its own pixels, most certain first.
    func find(_ px: CVPixelBuffer, minScore: Double = 0.35) -> [Box] {
        CVPixelBufferLockBaseAddress(px, .readOnly); defer { CVPixelBufferUnlockBaseAddress(px, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(px) else { return [] }
        let w = CVPixelBufferGetWidth(px), h = CVPixelBufferGetHeight(px), row = CVPixelBufferGetBytesPerRow(px)
        let p = base.assumingMemoryBound(to: UInt8.self)
        // Letterbox to 416 x 416 with grey, as YOLOX was trained; channels blue, green, red.
        let r = min(Double(size) / Double(w), Double(size) / Double(h))
        let nw = Int(Double(w) * r), nh = Int(Double(h) * r)
        let plane = size * size
        var data = [Float](repeating: 114, count: 3 * plane)
        for y in 0..<nh { let sy = min(h - 1, Int(Double(y) / r)); for x in 0..<nw {
            let sx = min(w - 1, Int(Double(x) / r)), o = sy * row + sx * 4, i = y * size + x
            data[i] = Float(p[o]); data[plane + i] = Float(p[o + 1]); data[2 * plane + i] = Float(p[o + 2])
        } }
        let floats = run(&data)
        let cols = 85
        var found: [Box] = []
        for i in 0..<min(grid.count, floats.count / cols) {
            let o = i * cols
            let score = Double(floats[o + 4] * floats[o + 5 + 9])
            if score < minScore { continue }
            let (gx, gy, s) = grid[i]
            let cx = (Double(floats[o]) + Double(gx)) * Double(s) / r, cy = (Double(floats[o + 1]) + Double(gy)) * Double(s) / r
            let bw = exp(Double(floats[o + 2])) * Double(s) / r, bh = exp(Double(floats[o + 3])) * Double(s) / r
            found.append(Box(cx: cx, cy: cy, w: bw, h: bh, score: score))
        }
        // Keep the best box where several overlap.
        var kept: [Box] = []
        for b in found.sorted(by: { $0.score > $1.score }) where !kept.contains(where: { overlap($0, b) > 0.45 }) { kept.append(b) }
        return kept
    }

    private func run(_ data: inout [Float]) -> [Float] {
        #if canImport(onnxruntime)
        var mem: OpaquePointer?
        guard api.pointee.CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &mem) == nil else { return [] }
        defer { api.pointee.ReleaseMemoryInfo(mem) }
        var shape: [Int64] = [1, 3, Int64(size), Int64(size)]
        var input: OpaquePointer?
        let ok = data.withUnsafeMutableBytes { buf in
            api.pointee.CreateTensorWithDataAsOrtValue(mem, buf.baseAddress, buf.count, &shape, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &input) == nil
        }
        guard ok, let input else { return [] }
        defer { api.pointee.ReleaseValue(input) }
        var output: OpaquePointer?
        let status: OpaquePointer? = inputName.withCString { inName in
            outputName.withCString { outName in
                var ins: [UnsafePointer<CChar>?] = [inName]
                var outs: [UnsafePointer<CChar>?] = [outName]
                var inputs: [OpaquePointer?] = [input]
                return api.pointee.Run(session, nil, &ins, &inputs, 1, &outs, 1, &output)
            }
        }
        guard status == nil, let output else { if let status { api.pointee.ReleaseStatus(status) }; return [] }
        defer { api.pointee.ReleaseValue(output) }
        var info: OpaquePointer?
        var count = 0
        if api.pointee.GetTensorTypeAndShape(output, &info) == nil {
            _ = api.pointee.GetTensorShapeElementCount(info, &count)
            api.pointee.ReleaseTensorTypeAndShapeInfo(info)
        }
        var raw: UnsafeMutableRawPointer?
        guard api.pointee.GetTensorMutableData(output, &raw) == nil, let raw, count > 0 else { return [] }
        return Array(UnsafeBufferPointer(start: raw.assumingMemoryBound(to: Float.self), count: count))
        #else
        return []
        #endif
    }

    private func overlap(_ a: Box, _ b: Box) -> Double {
        let x1 = max(a.cx - a.w / 2, b.cx - b.w / 2), x2 = min(a.cx + a.w / 2, b.cx + b.w / 2)
        let y1 = max(a.cy - a.h / 2, b.cy - b.h / 2), y2 = min(a.cy + a.h / 2, b.cy + b.h / 2)
        let i = max(0, x2 - x1) * max(0, y2 - y1)
        return i / (a.w * a.h + b.w * b.h - i)
    }
}

/// Settings and help, Meta glasses.
struct GlassesSection: View {
    var body: some View {
        Heading(tr("Meta glasses"))
        BodyText(tr("With Ray-Ban Meta, Oakley Meta or Meta Ray-Ban Display glasses: BlindExplorer's voice already plays through your glasses like any Bluetooth headset, and voice control can listen through their microphone: in Voice control, set Microphone to A headset's, when one is connected."), size: 16)
    }
}
