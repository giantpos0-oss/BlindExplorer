import Foundation
import Combine

/// Turn-by-turn guidance on a route: each turn said as you near it, a fresh route if you go off it,
/// and arrival. A first port of the Android Guidance.
@MainActor
final class Guidance: ObservableObject {
    static let shared = Guidance()
    @Published private(set) var route: Route?
    @Published private(set) var destination: Place?
    @Published private(set) var status = ""
    private var walking = true
    private var next = 0
    private var warned = false
    private var sub: AnyCancellable?
    private var rerouting = false
    private var offSince: Date?
    private let speaker = Speaker.shared

    var active: Bool { route != nil }

    func start(to place: Place, walking: Bool) async {
        guard let f = await LocationHub.shared.current() else { speaker.say(tr("Waiting for GPS."), interrupt: true); return }
        speaker.say(tr("Planning the route."), interrupt: true)
        do {
            let course: Double? = f.course >= 0 && f.speed > 0.6 ? f.course : nil
            let r = try await Task.detached { try Router.shared.route(from: f.pos, to: place.pos, walking: walking, heading: course) }.value
            self.walking = walking; destination = place; route = r; next = 0; warned = false
            LocationHub.shared.start()
            sub = LocationHub.shared.$fix.compactMap { $0 }.sink { [weak self] f in self?.onFix(f) }
            status = tr("%1$s, %2$s.", place.name, Units.words(r.lengthMeters))
            speaker.say(status + " " + (r.maneuvers.first?.verbalBefore ?? ""), interrupt: true)
            if r.maneuvers.count > 1 { next = 1 }
        } catch {
            speaker.say(error.localizedDescription, interrupt: true)
        }
    }

    func stop(silent: Bool = false) {
        guard route != nil else { return }
        sub = nil; route = nil; destination = nil; status = ""
        LocationHub.shared.stop()
        if !silent { speaker.say(tr("Route deactivated."), interrupt: true) }
    }

    /// Distance along the route from p to the maneuver at [index], measured from the nearest route point.
    private func remaining(_ p: LatLon, _ r: Route, to index: Int) -> (Double, Double) {
        var best = 0, bestD = Double.greatestFiniteMagnitude
        for i in 0..<r.points.count { let d = Geo.distance(p, r.points[i]); if d < bestD { bestD = d; best = i } }
        var along = 0.0
        if best < index { for i in best..<index { along += Geo.distance(r.points[i], r.points[i + 1]) } }
        return (along + (best < index ? 0 : 0), bestD)
    }

    private func onFix(_ f: Fix) {
        guard let r = route, f.accuracy < 50, !rerouting else { return }
        guard let dest = destination else { return }
        if Geo.distance(f.pos, dest.pos) < (walking ? 15 : 40) {
            speaker.say(tr("%1$s Route deactivated.%2$s", tr("You have arrived at %1$s.", dest.name), ""), interrupt: true)
            stop(silent: true)
            return
        }
        guard next < r.maneuvers.count else { return }
        let m = r.maneuvers[next]
        let (dist, off) = remaining(f.pos, r, to: min(m.shapeIndex, r.points.count - 1))
        // Off the route for a while: a fresh route from here.
        if off > (walking ? 35 : 60) {
            if offSince == nil { offSince = Date() }
            if let t = offSince, Date().timeIntervalSince(t) > 8 { reroute(f) }
            return
        }
        offSince = nil
        let soon = walking ? 25.0 : max(60, f.speed * 8)
        let early = walking ? 80.0 : max(300, f.speed * 25)
        if !warned && dist < early && dist > soon { warned = true; speaker.say(tr("In %1$s, %2$s", Units.words(dist), m.verbalBefore)) }
        if dist <= soon {
            speaker.say(m.verbalBefore, interrupt: true)
            next += 1; warned = false
        }
    }

    private func reroute(_ f: Fix) {
        guard let dest = destination else { return }
        rerouting = true; offSince = nil
        speaker.say(tr("Off route. Planning a new route."), interrupt: true)
        let walking = self.walking
        Task {
            defer { rerouting = false }
            let course: Double? = f.course >= 0 && f.speed > 0.6 ? f.course : nil
            if let r = try? await Task.detached(operation: { try Router.shared.route(from: f.pos, to: dest.pos, walking: walking, heading: course) }).value {
                route = r; next = r.maneuvers.count > 1 ? 1 : 0; warned = false
                speaker.say(r.maneuvers.first?.verbalBefore ?? "")
            }
        }
    }
}
