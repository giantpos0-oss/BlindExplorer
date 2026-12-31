import CoreMotion
import Foundation

/// The phone's motion sensor, shared by the shake detector and the step watcher.
@MainActor
final class Motion {
    static let shared = Motion()
    private let mm = CMMotionManager()
    private var users: [String: (Double) -> Void] = [:]

    /// Listens to the acceleration, in g, under [key]; stop with the same key.
    func listen(_ key: String, interval: Double = 0.02, _ f: @escaping (Double) -> Void) {
        users[key] = f
        guard mm.isAccelerometerAvailable, !mm.isAccelerometerActive else { return }
        mm.accelerometerUpdateInterval = interval
        mm.startAccelerometerUpdates(to: .main) { [weak self] d, _ in
            guard let a = d?.acceleration else { return }
            let g = (a.x * a.x + a.y * a.y + a.z * a.z).squareRoot()
            Task { @MainActor in self?.users.values.forEach { $0(g) } }
        }
    }

    func stop(_ key: String) {
        users[key] = nil
        if users.isEmpty { mm.stopAccelerometerUpdates() }
    }
}

/// Notices walking from the motion sensor, so BlindExplorer can tell you've got off a bus and started walking
/// without waiting two minutes. It counts the bounce of each step: a rise in acceleration well above gravity,
/// then a fall, between a third of a second and a second and a half after the last one.
@MainActor
final class StepWatch {
    private var times: [Date] = []
    private var listening = false
    private var gravity = 1.0, bounce = 0.0, high = false
    private var lastStep = Date.distantPast

    func start() {
        if listening { return }
        listening = true
        Motion.shared.listen("steps") { [weak self] g in self?.sample(g) }
    }

    func stop() {
        if !listening { return }
        Motion.shared.stop("steps"); listening = false; times.removeAll()
    }

    /// Steady walking: at least 18 steps in the last 20 seconds, and some in the last 5.
    func walking() -> Bool {
        start()
        let now = Date()
        times.removeAll { now.timeIntervalSince($0) > 20 }
        guard times.count >= 18, let last = times.last, now.timeIntervalSince(last) < 5 else { return false }
        // A steady stride: most gaps between steps close to the typical one.
        let gaps = zip(times, times.dropFirst()).map { $1.timeIntervalSince($0) }.sorted()
        let mid = gaps[gaps.count / 2]
        return Double(gaps.filter { abs($0 - mid) < mid * 0.35 }.count) >= Double(gaps.count) * 0.6
    }

    private func sample(_ g: Double) {
        // In g: Android's 1.2 m/s² is about 0.12 g, and 0.2 m/s² about 0.02 g.
        gravity += (g - gravity) * 0.02
        bounce += ((g - gravity) - bounce) * 0.3
        let now = Date()
        if !high && bounce > 0.12 {
            high = true
            let gap = now.timeIntervalSince(lastStep)
            if gap >= 0.33 && gap <= 1.5 { times.append(now); if times.count > 200 { times.removeFirst() } }
            if gap >= 0.33 { lastStep = now }
        } else if high && bounce < 0.02 { high = false }
    }
}

/// Notices a deliberate shake of the phone: two hard jolts within about half a second. Walking, running
/// and a phone bouncing in a pocket stay well under the threshold.
@MainActor
final class ShakeDetector {
    private let threshold: () -> Double
    private let onShake: () -> Void
    /// Called when the phone starts moving, like someone walking with it, so precise GPS can wake up.
    private let onMotion: () -> Void
    private var smoothed = 1.0, movingScore = 0.0
    private var firstJolt: Date?, lastShake = Date.distantPast
    private var running = false

    init(threshold: @escaping () -> Double, onShake: @escaping () -> Void, onMotion: @escaping () -> Void = {}) {
        self.threshold = threshold; self.onShake = onShake; self.onMotion = onMotion
    }

    func start() { if running { return }; running = true; Motion.shared.listen("shake", interval: 0.06) { [weak self] g in self?.sample(g) } }
    func stop() { if !running { return }; running = false; Motion.shared.stop("shake") }

    private func sample(_ g: Double) {
        smoothed += (g - smoothed) * 0.1
        movingScore = movingScore * 0.95 + (abs(g - smoothed) > 0.08 ? 1 : 0)
        if movingScore > 8 { movingScore = 0; onMotion() }
        if g < threshold() { return }
        let now = Date()
        if now.timeIntervalSince(lastShake) < 2.5 { return }
        if let f = firstJolt, now.timeIntervalSince(f) <= 0.7 {
            if now.timeIntervalSince(f) > 0.12 { firstJolt = nil; lastShake = now; onShake() }
        } else { firstJolt = now }
    }
}
