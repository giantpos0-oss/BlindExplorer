import Foundation

/// What's Around wand: point the top of the phone in a direction to hear the places and intersections that
/// way. Everything comes from the offline map.
@MainActor
final class WhatsAround: ObservableObject {
    static let shared = WhatsAround()
    private struct Target { let key: String; let name: String; let pos: LatLon; let isPlace: Bool }
    @Published private(set) var running = false
    @Published private(set) var pointingAt = ""
    private var job: Task<Void, Never>?

    func start() {
        if job != nil { return }
        running = true
        LocationHub.shared.setLowPower(false)
        LocationHub.shared.startCompass()
        if !LocationHub.shared.compassAvailable { Speaker.shared.say(tr("This phone has no compass sensor, so What's Around wand can't tell where you're pointing.")) }
        else { Speaker.shared.say(tr("What's Around wand on. Point the top of your phone."), interrupt: true) }
        job = Task {
            var targets: [Target] = []
            var loadedAt: LatLon?
            var lastKey: String?
            var lastSpoke = Date.distantPast
            let s = Settings.shared
            while !Task.isCancelled {
                let fix = LocationHub.shared.fix
                let heading = LocationHub.shared.heading
                if let fix, loadedAt.map({ Geo.distance($0, fix.pos) > 40 }) ?? true {
                    loadedAt = fix.pos
                    let radius = Double(s.placesRadius)
                    var list: [Target] = []
                    do {
                        for p in try Offline.shared.pois(fix.pos, radius: radius + 50) {
                            let name = !p.kind.isEmpty && !p.name.localizedCaseInsensitiveContains(p.kind) ? "\(p.name), \(p.kind.lowercased())" : p.name
                            list.append(Target(key: p.placeId ?? p.name, name: name, pos: p.pos, isPlace: true))
                        }
                    } catch { Speaker.shared.say(error.localizedDescription.isEmpty ? tr("No offline map here.") : error.localizedDescription) }
                    if let a = await StreetMap.shared.around(fix.pos) {
                        for c in a.clusters { list.append(Target(key: "i\(c.node)", name: c.spoken(), pos: c.pos, isPlace: false)) }
                    }
                    targets = list
                }
                if let fix, let heading {
                    let radius = Double(s.placesRadius)
                    let hit = targets
                        .map { ($0, Geo.distance(fix.pos, $0.pos), Geo.bearing(fix.pos, $0.pos)) }
                        .filter { $0.1 >= 3 && $0.1 <= radius && abs(Geo.angleDiff(heading, $0.2)) < 15 }
                        // Places come first; an intersection only wins when no place is that way.
                        .min { score($0, heading) < score($1, heading) }
                    let now = Date()
                    if let hit, hit.0.key != lastKey, now.timeIntervalSince(lastSpoke) > 0.6 {
                        lastKey = hit.0.key; lastSpoke = now
                        let text = "\(hit.0.name), \(Units.words(hit.1))"
                        pointingAt = text
                        if s.vibrate { Speaker.shared.tick() }
                        Speaker.shared.say(text, interrupt: true)
                    } else if hit == nil, lastKey != nil, now.timeIntervalSince(lastSpoke) > 0.6 {
                        lastKey = nil
                        pointingAt = tr("Nothing in this direction")
                    }
                }
                try? await Task.sleep(nanoseconds: 150_000_000)
            }
        }
    }

    private func score(_ t: (Target, Double, Double), _ heading: Double) -> Double {
        abs(Geo.angleDiff(heading, t.2)) * 4 + t.1 / 10 + (t.0.isPlace ? 0 : 1000)
    }

    func stop() {
        job?.cancel(); job = nil
        if running { LocationHub.shared.stopCompass(); Speaker.shared.say(tr("What's Around wand off."), interrupt: true) }
        running = false
        pointingAt = ""
    }
}

/// A sound and the favorite's name when you come within about 10 meters of one of your favorites, with no
/// beacon or guidance needed. Each favorite alerts once, then again only after you've been at least 30 meters
/// away. Quiet while paused, with a poor GPS fix, and for the place guidance or the beacon is taking you to.
@MainActor
final class FavoriteAlerts {
    static let shared = FavoriteAlerts()
    private var near = Set<String>()

    func onFix(_ f: Fix) {
        let s = Settings.shared
        if !s.nearFavoriteAlert || !s.liveExploration || f.accuracy > 20 { return }
        let heading = Guidance.shared.destination?.pos
        let beaconTo = Beacon.shared.target?.pos
        for p in Favorites.shared.items {
            let key = "\(p.name)|\(p.pos.lat)|\(p.pos.lon)"
            let d = Geo.distance(f.pos, p.pos)
            if d > 30 { near.remove(key); continue }
            if d > 10 || near.contains(key) { continue }
            near.insert(key)
            if let h = heading, Geo.distance(h, p.pos) < 5 { continue }
            if let b = beaconTo, Geo.distance(b, p.pos) < 5 { continue }
            AppLog.i("Favorites", "Near \(p.name)")
            Task {
                await Beacon.shared.arrivalTune()
                Speaker.shared.say(tr("Near %1$s, %2$s.", p.name, Units.words(d)))
            }
        }
    }
}
