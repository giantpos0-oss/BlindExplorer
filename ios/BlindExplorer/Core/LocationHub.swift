import CoreLocation
import Combine

/// A location fix: where, how fast and which way.
struct Fix {
    let pos: LatLon
    let accuracy: Double
    /// Meters per second; negative when unknown.
    let speed: Double
    /// Compass course in degrees; negative when unknown.
    let course: Double
    let time: Date
}

/// The phone's location, kept running while live exploration or a route needs it, including in the
/// background, with iOS's blue location indicator showing.
@MainActor
final class LocationHub: NSObject, ObservableObject, CLLocationManagerDelegate {
    static let shared = LocationHub()
    private let manager = CLLocationManager()
    @Published private(set) var fix: Fix?
    @Published private(set) var authorized = false
    private var users = 0

    private override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBestForNavigation
        manager.activityType = .otherNavigation
        manager.pausesLocationUpdatesAutomatically = false
        authorized = [.authorizedWhenInUse, .authorizedAlways].contains(manager.authorizationStatus)
    }

    func requestPermission() { manager.requestWhenInUseAuthorization() }

    /// Starts location; each start needs a stop.
    func start() {
        users += 1
        if users == 1 {
            manager.allowsBackgroundLocationUpdates = true
            manager.showsBackgroundLocationIndicator = true
            manager.startUpdatingLocation()
        }
    }

    func stop() {
        users = max(0, users - 1)
        if users == 0 { manager.stopUpdatingLocation(); manager.allowsBackgroundLocationUpdates = false }
    }

    /// One fresh position, for Where am I.
    func current() async -> Fix? {
        if let f = fix, Date().timeIntervalSince(f.time) < 10 { return f }
        start(); defer { stop() }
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
        guard let l = locations.last, l.horizontalAccuracy >= 0 else { return }
        let f = Fix(pos: LatLon(l.coordinate), accuracy: l.horizontalAccuracy, speed: l.speed, course: l.course, time: l.timestamp)
        Task { @MainActor in self.fix = f }
    }
}
