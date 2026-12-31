import CoreLocation
import Combine

/// A GPS fix. [course] is the direction of travel when moving, or nil.
struct Fix {
    let pos: LatLon
    /// Meters.
    let accuracy: Double
    /// Meters per second, 0 when unknown.
    let speed: Double
    let course: Double?
    let time: Date
}

/// Smooths GPS positions: each new fix is blended with the running estimate, weighted by how accurate each
/// is, so one wild fix can't throw you across the street, while real movement still comes straight through.
struct PositionFilter {
    private var lat = 0.0, lon = 0.0, variance = -1.0
    private var lastTime = Date.distantPast

    mutating func reset() { variance = -1 }

    mutating func update(_ p: LatLon, accuracy: Double, speed: Double, time: Date) -> LatLon {
        let acc = max(1, accuracy)
        let dt = time.timeIntervalSince(lastTime)
        if variance < 0 || dt > 10 || dt < 0 { lat = p.lat; lon = p.lon; variance = acc * acc; lastTime = time; return p }
        if dt > 0 { let q = 2 + speed; variance += dt * q * q; lastTime = time }
        let k = variance / (variance + acc * acc)
        lat += k * (p.lat - lat); lon += k * (p.lon - lon)
        variance *= (1 - k)
        return LatLon(lat, lon)
    }
}

/// One shared stream of GPS fixes for the whole app, kept running while live exploration or a route needs
/// it, including in the background, with iOS's blue location indicator showing. Also the compass, for
/// What's Around wand: which way the top of the phone points.
@MainActor
final class LocationHub: NSObject, ObservableObject, CLLocationManagerDelegate {
    static let shared = LocationHub()
    private let manager = CLLocationManager()
    @Published private(set) var fix: Fix?
    @Published private(set) var authorized = false
    /// Which way the phone points, in compass degrees, while the compass is on.
    @Published private(set) var heading: Double?
    /// True while saving battery: you've been still a while, so fixes are rough and slow.
    private(set) var lowPower = false
    private var running = false
    private var filter = PositionFilter()
    private var compassUsers = 0
    var compassAvailable: Bool { CLLocationManager.headingAvailable() }

    private override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBestForNavigation
        manager.activityType = .otherNavigation
        manager.pausesLocationUpdatesAutomatically = false
        manager.headingFilter = 2
        authorized = [.authorizedWhenInUse, .authorizedAlways].contains(manager.authorizationStatus)
    }

    func requestPermission() { manager.requestWhenInUseAuthorization() }
    /// Background use, asked for once live exploration is running, so it keeps going with the screen off.
    func requestAlways() { manager.requestAlwaysAuthorization() }

    func start() {
        if running { return }
        running = true
        filter.reset()
        manager.allowsBackgroundLocationUpdates = true
        manager.showsBackgroundLocationIndicator = true
        request(precise: true)
        manager.startUpdatingLocation()
    }

    func stop() {
        if !running { return }
        AppLog.i("GPS", "GPS off")
        running = false
        manager.stopUpdatingLocation()
        manager.allowsBackgroundLocationUpdates = false
    }

    /// Switches between precise fixes and low-power fixes.
    func setLowPower(_ low: Bool) {
        if !running || low == lowPower { return }
        request(precise: !low)
    }

    private func request(precise: Bool) {
        AppLog.i("GPS", precise ? "Precise GPS on" : "Low-power GPS (still for 2 minutes)")
        lowPower = !precise
        manager.desiredAccuracy = precise ? kCLLocationAccuracyBestForNavigation : kCLLocationAccuracyHundredMeters
        manager.distanceFilter = precise ? kCLDistanceFilterNone : 20
    }

    func startCompass() { compassUsers += 1; if compassUsers == 1 { manager.startUpdatingHeading() } }
    func stopCompass() { compassUsers = max(0, compassUsers - 1); if compassUsers == 0 { manager.stopUpdatingHeading(); heading = nil } }

    /// One fresh position.
    func current() async -> Fix? {
        if let f = fix, Date().timeIntervalSince(f.time) < 10 { return f }
        let was = running
        start(); defer { if !was { stop() } }
        for _ in 0..<40 {
            try? await Task.sleep(nanoseconds: 250_000_000)
            if let f = fix, Date().timeIntervalSince(f.time) < 10 { return f }
        }
        return fix
    }

    nonisolated func locationManagerDidChangeAuthorization(_ m: CLLocationManager) {
        let ok = [.authorizedWhenInUse, .authorizedAlways].contains(m.authorizationStatus)
        Task { @MainActor in self.authorized = ok }
    }

    nonisolated func locationManager(_ m: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        Task { @MainActor in for l in locations { self.accept(l) } }
    }

    nonisolated func locationManager(_ m: CLLocationManager, didUpdateHeading h: CLHeading) {
        let v = h.trueHeading >= 0 ? h.trueHeading : h.magneticHeading
        Task { @MainActor in
            guard self.compassUsers > 0 else { return }
            if let prev = self.heading { self.heading = (prev + Geo.angleDiff(prev, v) * 0.25 + 360).truncatingRemainder(dividingBy: 360) }
            else { self.heading = v }
        }
    }

    private func accept(_ l: CLLocation) {
        guard l.horizontalAccuracy >= 0 else { return }
        let prev = fix
        if let p = prev, l.timestamp < p.time.addingTimeInterval(-2) { return }
        // A much worse fix arriving soon after a good one is ignored.
        if let p = prev, l.horizontalAccuracy > p.accuracy * 3, l.timestamp.timeIntervalSince(p.time) < 5 { return }
        let speed = max(0, l.speed)
        let pos = filter.update(LatLon(l.coordinate.latitude, l.coordinate.longitude), accuracy: l.horizontalAccuracy, speed: speed, time: l.timestamp)
        // The accuracy reported is the GPS's own, not the smoothed estimate.
        let course: Double? = (l.course >= 0 && speed > 0.6) ? l.course : (speed > 0.6 ? prev?.course : nil)
        fix = Fix(pos: pos, accuracy: l.horizontalAccuracy, speed: speed, course: course, time: l.timestamp)
    }
}
