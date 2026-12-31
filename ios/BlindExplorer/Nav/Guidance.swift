import Foundation
import Combine

enum TravelMode: String, CaseIterable {
    case WARMER, PEDESTRIAN, MOTORIZED, TRANSIT
    var label: String {
        switch self {
        case .WARMER: return tr("Getting warmer")
        case .PEDESTRIAN: return tr("Pedestrian")
        case .MOTORIZED: return tr("Motorized")
        case .TRANSIT: return tr("Public transit")
        }
    }
}

private func lowerFirst(_ s: String) -> String {
    guard s.count > 1 else { return s }
    let a = s.first!, b = s[s.index(after: s.startIndex)]
    return a.isUppercase && !b.isUppercase ? a.lowercased() + s.dropFirst() : s
}

/// Follows you along a route and decides what to say, the way HumanWare's GPS does:
/// in a vehicle, "In 2 miles, turn left onto Main Street." and again at 1 mile; at 0.2 miles "Get ready to turn
/// left onto Main Street."; at the turn "Turn left onto Main Street."; walking, "In 200 feet, ..." then "Get
/// ready to ..." at about 100 feet, then the instruction about 5 seconds before the intersection; once the turn
/// has been made, "Continue for 2.3 miles. Then, turn right onto Oak Avenue."
@MainActor
final class RouteFollower {
    let route: Route
    private let walking: Bool
    private let say: (String) -> Void
    private let show: (String) -> Void
    private let onOffRoute: () -> Void
    private let onArrive: () -> Void
    private let streetOn: () -> Bool
    private let onStreet: (String) -> Bool
    private let pts: [LatLon]
    private let along: [Double]
    private let total: Double
    private var next = 1, seg = 0, proj = 0.0
    private var offCount = 0, offSince: Date?, wrongWayCount = 0
    private var arrived = false, turnSaid = false, readySaid = false
    private var headsUpSaid = Set<Double>()
    private var legLength = 0.0
    /// "Continue for ..." has been said for the stretch you're on (at the start it's part of the start announcement).
    private var continued = true
    private(set) var remainingMeters: Double
    private(set) var toNextMeters = 0.0
    private let metric: Bool
    private let headsUps: [Double]
    private let getReady: Double
    /// Which side the destination is on, from the route.
    let destinationSide: String?

    init(route: Route, walking: Bool, say: @escaping (String) -> Void, show: @escaping (String) -> Void,
         onOffRoute: @escaping () -> Void, onArrive: @escaping () -> Void, destination: LatLon? = nil,
         streetOn: @escaping () -> Bool = { false }, onStreet: @escaping (String) -> Bool = { _ in false }) {
        self.route = route; self.walking = walking; self.say = say; self.show = show
        self.onOffRoute = onOffRoute; self.onArrive = onArrive; self.streetOn = streetOn; self.onStreet = onStreet
        pts = route.points
        var a = [Double](repeating: 0, count: pts.count)
        for i in pts.indices.dropFirst() { a[i] = a[i - 1] + Geo.distance(pts[i - 1], pts[i]) }
        along = a
        total = a.last ?? 0
        remainingMeters = total
        metric = Settings.shared.units == .METERS
        headsUps = walking ? [60] : metric ? [3000, 1500] : [3218.7, 1609.3]
        getReady = walking ? 30 : metric ? 300 : 321.9
        destinationSide = destination.flatMap { RouteFollower.sideAtEnd(route.points, $0) } ?? route.maneuvers.last.flatMap {
            $0.type == 5 ? tr("on the right") : $0.type == 6 ? tr("on the left") : nil }
        legLength = maneuverAt(1)
    }

    private func maneuverAt(_ i: Int) -> Double {
        guard i < route.maneuvers.count, !along.isEmpty else { return total }
        return along[min(max(0, route.maneuvers[i].shapeIndex), pts.count - 1)]
    }
    private func isDestination(_ m: Maneuver) -> Bool { (4...6).contains(m.type) }

    /// The street of the stretch you're on now, and its other names.
    func currentStreets() -> [String] {
        let i = max(0, next - 1)
        guard i < route.maneuvers.count else { return [] }
        let m = route.maneuvers[i]
        return ([m.street] + m.otherStreets).filter { !$0.isEmpty }
    }

    static func sideAtEnd(_ pts: [LatLon], _ dest: LatLon) -> String? {
        guard pts.count >= 2, let end = pts.last else { return nil }
        var back = 0.0, i = pts.count - 1
        while i > 0 && back < 20 { back += Geo.distance(pts[i - 1], pts[i]); i -= 1 }
        let start = pts[i]
        if Geo.distance(start, end) < 3 { return nil }
        return sideOf(Geo.bearing(start, end), end, dest)
    }

    /// "on the right" or "on the left" of someone at from going travel, or "straight ahead", or nil.
    static func sideOf(_ travel: Double, _ from: LatLon, _ dest: LatLon) -> String? {
        if Geo.distance(from, dest) < 2.5 { return nil }
        let diff = Geo.angleDiff(travel, Geo.bearing(from, dest))
        if (20...160).contains(diff) { return tr("on the right") }
        if (-160 ... -20).contains(diff) { return tr("on the left") }
        if abs(diff) < 20 && Geo.distance(from, dest) > 5 { return tr("straight ahead") }
        return nil
    }

    /// The instruction in words, always in the same shape.
    private func words(_ m: Maneuver) -> String {
        if isDestination(m) { return tr("Arrive at your destination") + (destinationSide.map { ", \($0)" } ?? "") + "." }
        let s = m.street.trimmingCharacters(in: .whitespaces)
        let verb: String?
        switch m.type {
        case 9: verb = tr("Turn slightly right")
        case 10: verb = tr("Turn right")
        case 11: verb = tr("Turn sharp right")
        case 16: verb = tr("Turn slightly left")
        case 15: verb = tr("Turn left")
        case 14: verb = tr("Turn sharp left")
        case 8, 17, 22: verb = tr("Go straight")
        case 23: verb = tr("Keep right")
        case 24: verb = tr("Keep left")
        case 18: verb = tr("Take the ramp on the right")
        case 19: verb = tr("Take the ramp on the left")
        case 20: verb = m.exitNumber.isEmpty ? tr("Take the exit on the right") : tr("Take exit %1$s on the right", m.exitNumber)
        case 21: verb = m.exitNumber.isEmpty ? tr("Take the exit on the left") : tr("Take exit %1$s on the left", m.exitNumber)
        case 25: verb = tr("Merge")
        default: verb = nil
        }
        if let verb, !m.exitToward.isEmpty, (18...21).contains(m.type) {
            return s.isEmpty ? tr("%1$s toward %2$s.", verb, m.exitToward) : tr("%1$s onto %2$s, toward %3$s.", verb, s, m.exitToward)
        }
        if let verb, !s.isEmpty { return tr("%1$s onto %2$s.", verb, s) }
        let t = m.text.trimmingCharacters(in: .whitespaces)
        return t.hasSuffix(".") ? t : t + "."
    }

    func continueWords() -> String {
        guard next < route.maneuvers.count else { return "" }
        return tr("Continue for %1$s. Then, %2$s", Units.words(max(0, maneuverAt(next) - proj)), lowerFirst(words(route.maneuvers[next])))
    }

    func firstInstruction() -> String { route.maneuvers.first.map(words) ?? "" }

    func nextInstructionWords() -> String {
        guard next < route.maneuvers.count else { return "" }
        return tr("In %1$s, %2$s", Units.words(toNextMeters), lowerFirst(words(route.maneuvers[next])))
    }

    func remainingSteps() -> [String] {
        guard next < route.maneuvers.count else { return [] }
        return (next..<route.maneuvers.count).map { i in "\(Units.words(max(0, maneuverAt(i) - proj))): \(words(route.maneuvers[i]))" }
    }

    func onFix(_ f: Fix) {
        if arrived || pts.count < 2 { return }
        var bestD = Double.greatestFiniteMagnitude, bestSeg = seg
        let from = max(0, seg - 5), to = min(pts.count - 2, seg + 80)
        if from <= to { for i in from...to { let d = Geo.distanceToSegment(f.pos, pts[i], pts[i + 1]); if d < bestD { bestD = d; bestSeg = i } } }
        // Lost track (a GPS jump or a long gap): look along the whole route.
        if bestD > 40 { for i in 0..<(pts.count - 1) { let d = Geo.distanceToSegment(f.pos, pts[i], pts[i + 1]); if d < bestD - 5 { bestD = d; bestSeg = i } } }
        seg = bestSeg
        proj = along[seg] + Geo.projectT(f.pos, pts[seg], pts[seg + 1]) * (along[seg + 1] - along[seg])
        remainingMeters = max(0, total - proj)

        // Off the route: clearly away from it for a while.
        let clock = Date()
        var parallel = false
        if !walking, let c = f.course {
            let a = abs(Geo.angleDiff(c, Geo.bearing(pts[bestSeg], pts[bestSeg + 1])))
            parallel = min(a, 180 - a) < 25
        }
        let offLimit = walking ? 20 + min(f.accuracy, 20) : 35 + min(f.accuracy, 25)
        if bestD > offLimit {
            if offSince == nil { offSince = clock }
            offCount += 1
            let away = clock.timeIntervalSince(offSince!)
            let gone = walking ? offCount >= 3 : parallel ? (bestD > 100 || (offCount >= 6 && away >= 15)) : (bestD > 80 || (offCount >= 3 && away >= 4))
            if gone { offCount = 0; offSince = nil; onOffRoute(); return }
        } else { offCount = 0; offSince = nil }
        // Going the wrong way along the route, like a missed turn followed by turning around.
        if let course = f.course, f.speed > (walking ? 0.8 : 3) {
            if abs(Geo.angleDiff(course, Geo.bearing(pts[seg], pts[seg + 1]))) > 120 {
                wrongWayCount += 1
                if wrongWayCount >= (walking ? 6 : 5) { wrongWayCount = 0; onOffRoute(); return }
            } else { wrongWayCount = 0 }
        }
        // Walking, the end of the route is only reached when you're right at it.
        if remainingMeters < (walking ? 4 : 30) && Geo.distance(f.pos, pts.last!) < (walking ? 10 : 50) { arrived = true; onArrive(); return }

        // Turns already behind you: don't announce them late, move on.
        let margin = walking ? 6.0 : 25.0
        while !turnSaid && next < route.maneuvers.count - 1 && proj > maneuverAt(next) + margin { next += 1; legLength = maneuverAt(next) - proj; continued = false }
        if !continued && !turnSaid { continued = true; say(continueWords()) }
        guard next < route.maneuvers.count else { return }
        let m = route.maneuvers[next]
        let mAt = maneuverAt(next)
        let toTurn = mAt - proj
        toNextMeters = max(0, toTurn)

        if turnSaid {
            if proj > mAt + (walking ? 4 : 10) { completeManeuver() }
            return
        }
        show(nextInstructionWords())
        let now = walking ? max(15, f.speed * 5) : max(30, f.speed * 3)
        if isDestination(m) {
            if toTurn <= getReady && !readySaid && legLength > getReady * 1.3 { readySaid = true; say(tr("Get ready to %1$s", lowerFirst(words(m)))) }
            else { headsUp(toTurn, m) }
        } else if toTurn <= now {
            turnSaid = true; say(words(m))
        } else if toTurn <= getReady && !readySaid && legLength > getReady * 1.3 {
            readySaid = true; say(tr("Get ready to %1$s", lowerFirst(words(m))))
        } else { headsUp(toTurn, m) }
    }

    private func headsUp(_ toTurn: Double, _ m: Maneuver) {
        if toTurn <= getReady * 1.5 { return }
        let due = headsUps.filter { !headsUpSaid.contains($0) && toTurn <= $0 && legLength > $0 * 1.15 }
        guard let d = due.min() else { return }
        headsUps.filter { $0 >= toTurn }.forEach { headsUpSaid.insert($0) }
        say(tr("In %1$s, %2$s", Units.words(d), lowerFirst(words(m))))
    }

    /// Once a turn is made: always "Continue for X. Then, <next instruction>."
    private func completeManeuver() {
        let onto = next < route.maneuvers.count ? route.maneuvers[next].street : ""
        next += 1
        turnSaid = false; readySaid = false; headsUpSaid.removeAll()
        let newStreet = !onto.isEmpty && onStreet(onto)
        let on = newStreet && streetOn() ? tr("On %1$s. ", onto) : ""
        if next >= route.maneuvers.count { if !on.isEmpty { say(on.trimmingCharacters(in: .whitespaces)) }; return }
        let d = max(0, maneuverAt(next) - proj)
        legLength = d; toNextMeters = d
        continued = true
        say(on + continueWords())
        show(nextInstructionWords())
    }
}

/// Turn-by-turn guidance, all on the phone. Walking and motorized routes come from Valhalla on the offline map
/// and are recalculated when you leave them. Public transit trips come from Transitous; the walks to and from
/// stops are guided offline, and rides announce your stops.
@MainActor
final class Guidance: ObservableObject {
    static let shared = Guidance()
    @Published private(set) var active = false
    @Published private(set) var mode: TravelMode?
    @Published private(set) var destination: Place?
    /// Where the last route ended, for finding the door once guidance has finished.
    var lastArrived: Place?
    @Published var current = ""
    @Published var status = ""
    @Published private(set) var steps: [String] = []
    @Published private(set) var remaining = 0.0
    @Published private(set) var traveled = 0.0
    private var lastTraveledAt: LatLon?

    /// A trip from one map into another, waiting for the choice of an online or offline route.
    struct CrossMapQuestion { let fromMap: String; let toMap: String; let answer: (Bool) -> Void }
    @Published var crossMapQuestion: CrossMapQuestion?
    private var tripOnline: Bool?
    private var follower: RouteFollower?
    private var trip: TransitTrip?
    private var job: Task<Void, Never>?
    private var sub: AnyCancellable?
    private var rerouting = false
    private var simJob: Task<Void, Never>?
    private var lastFix: Fix?
    private var explorer: LiveExplorer { LiveExplorer.shared }
    private var s: Settings { Settings.shared }

    func routeStreets() -> [String] { active ? follower?.currentStreets() ?? [] : [] }
    var followingRoute: Bool { active && follower != nil && (mode == .PEDESTRIAN || mode == .MOTORIZED) && !rerouting }

    private func chooseCrossMap(_ from: LatLon, _ to: LatLon) async -> Bool? {
        guard let maps = await Task.detached(operation: { Router.shared.mapsCrossed(from, to) }).value else { return nil }
        switch s.crossMapRoutes {
        case .ONLINE: return true
        case .OFFLINE: return false
        case .ASK:
            // Started by voice with the screen off, say, nobody may see the question: offline after a minute.
            return await withCheckedContinuation { (cont: CheckedContinuation<Bool, Never>) in
                var done = false
                let finish: (Bool) -> Void = { v in if !done { done = true; cont.resume(returning: v) } }
                crossMapQuestion = CrossMapQuestion(fromMap: maps.0, toMap: maps.1, answer: { [weak self] v in self?.crossMapQuestion = nil; finish(v) })
                Task { [weak self] in
                    try? await Task.sleep(nanoseconds: 60_000_000_000)
                    if !done { self?.crossMapQuestion = nil; self?.say(tr("No choice made, so the route is made offline."), interrupt: true); finish(false) }
                }
            }
        }
    }

    /// While paused, guidance keeps following you and the screen keeps updating, but nothing is said.
    private func say(_ text: String, interrupt: Bool = false) {
        AppLog.i("Guidance", (interrupt ? "Say now: " : "Say: ") + text)
        if s.liveExploration { Speaker.shared.say(text, interrupt: interrupt) }
    }
    private func show(_ text: String) { current = text; refreshSteps() }

    private func refreshSteps() {
        let list = follower?.remainingSteps() ?? trip.map { t in t.legs.dropFirst(t.index).map(\.instruction) } ?? []
        if list != steps { steps = list }
    }

    func start(_ place: Place, _ travel: TravelMode) {
        AppNav.shared.doorTarget = nil
        stop(silent: true)
        LocationHub.shared.setLowPower(false)
        guard let here = LocationHub.shared.fix else { say(tr("Your location isn't known yet. Wait for GPS and try again."), interrupt: true); return }
        destination = place; mode = travel; active = true
        current = ""; steps = []
        traveled = 0; remaining = 0; lastTraveledAt = nil
        status = tr("Getting a %1$s route to %2$s.", travel.label.lowercased(), place.name)
        // Real GPS feeds guidance unless practice mode is moving you along the route.
        sub = LocationHub.shared.$fix.compactMap { $0 }.sink { [weak self] f in
            guard let self, self.simJob == nil, self.active, !self.starting else { return }
            self.onFix(f)
        }
        starting = true
        job = Task {
            do {
                switch travel {
                case .TRANSIT: try await startTransit(here.pos, place)
                case .WARMER: startWarmer(here, place)
                default: try await startRoute(here, place, walking: travel == .PEDESTRIAN)
                }
                starting = false
            } catch {
                starting = false
                status = error.localizedDescription.isEmpty ? tr("Couldn't start guidance.") : error.localizedDescription
                say(status, interrupt: true)
                stop(silent: true)
            }
        }
    }
    private var starting = false

    private func startRoute(_ here: Fix, _ place: Place, walking: Bool) async throws {
        lastApproachSaid = .greatestFiniteMagnitude; precisionWarned = false
        noteCourse(here)
        tripOnline = await chooseCrossMap(here.pos, place.pos)
        let route = try await routeAhead(here, place.pos, walking: walking)
        follow(route, walking: walking, onArrive: { [weak self] in if walking { self?.endOfWalkingRoute() } else { self?.arrive() } }, final: true)
        remaining = route.lengthMeters
        status = tr("Route length, %1$s, about %2$s.", Units.words(route.lengthMeters), minutes(route.seconds))
        // HumanWare style: "Motorized guidance. To. Corner Cafe. Route length, 4.3 miles. Head north on Main Street."
        say(tr("%1$s guidance. To. %2$s. Route length, %3$s. ", walking ? tr("Pedestrian") : tr("Motorized"), place.name, Units.words(route.lengthMeters)) +
            (follower.map { "\($0.firstInstruction()) \($0.continueWords())" } ?? ""), interrupt: true)
        if let f = follower { current = f.firstInstruction() }
        if s.simulate { simulate(route, walking: walking) }
    }

    /// The route ends on the nearest street or path; the destination itself may be a few steps further.
    private func endOfWalkingRoute() {
        guard let dest = destination, let f = lastFix else { arrive(); return }
        let d = Geo.distance(f.pos, dest.pos)
        if d <= s.arrivalDistance.meters { arrive(); return }
        follower = nil
        lastApproachSaid = d; lastApproachTime = Date()
        current = [dest.name, Units.words(d), explorer.direction(f, dest.pos)].filter { !$0.isEmpty }.joined(separator: ", ")
        say(tr("End of the route. %1$s. To find the door, use Camera on the Active route tab.", current), interrupt: true)
    }

    private var lastWalking = true
    private var lastRerouteAt = Date.distantPast
    private var lastFinal = true
    private var lastOnArrive: () -> Void = {}

    private func follow(_ route: Route, walking: Bool, onArrive: @escaping () -> Void, final: Bool? = nil) {
        let fin = final ?? lastFinal
        lastWalking = walking; lastOnArrive = onArrive; lastFinal = fin
        follower = RouteFollower(route: route, walking: walking,
            say: { [weak self] in self?.say($0) }, show: { [weak self] in self?.show($0) },
            onOffRoute: { [weak self] in self?.reroute(walking: walking, onArrive: onArrive) }, onArrive: onArrive,
            destination: fin ? destination?.pos : nil,
            streetOn: { Settings.shared.isOn(.STREET, guiding: true) },
            onStreet: { LiveExplorer.shared.takeStreet($0) })
        routeSide = follower?.destinationSide
        refreshSteps()
    }

    /// A new route from where you are, continuing the way you're going, so it doesn't tell you to make U-turns.
    private func reroute(walking: Bool, onArrive: @escaping () -> Void, manual: Bool = false) {
        if rerouting { return }
        let now = Date()
        if !manual && now.timeIntervalSince(lastRerouteAt) < 15 { return }
        lastRerouteAt = now
        guard let target = destination?.pos ?? follower?.route.points.last, let f = lastFix else { return }
        rerouting = true
        say(manual ? tr("Recalculating.") : tr("Off route. Recalculating."), interrupt: true)
        status = tr("Recalculating.")
        Task {
            defer { rerouting = false }
            do {
                let r = try await routeAhead(f, target, walking: walking)
                follow(r, walking: walking, onArrive: onArrive)
                remaining = r.lengthMeters
                status = tr("Route length, %1$s, about %2$s.", Units.words(r.lengthMeters), minutes(r.seconds))
                let first = follower?.firstInstruction() ?? ""
                current = first
                say(tr("New route. Route length, %1$s. %2$s %3$s", Units.words(r.lengthMeters), first, follower?.continueWords() ?? ""))
            } catch {
                status = error.localizedDescription.isEmpty ? tr("Couldn't recalculate.") : error.localizedDescription
                say(status, interrupt: true)
            }
        }
    }

    // The way you were last going, kept for a minute after you stop, so a new route still starts that way.
    private var lastCourse: Double?
    private var lastCourseAt = Date.distantPast
    private func noteCourse(_ f: Fix) {
        if let c = f.course, f.speed > (mode == .PEDESTRIAN ? 0.6 : 2) { lastCourse = c; lastCourseAt = Date() }
    }
    private func heading() -> Double? { Date().timeIntervalSince(lastCourseAt) < 60 ? lastCourse : nil }

    /// A route that starts the way you're already going. If Valhalla still wants a U-turn early on, try again from
    /// a little further ahead along your way.
    private func routeAhead(_ f: Fix, _ target: LatLon, walking: Bool) async throws -> Route {
        let h = heading()
        func fromHere(_ r: Route) -> Route { Geo.distance(f.pos, r.points.first ?? f.pos) > 10 ? r.startingFrom(f.pos) : r }
        let first = fromHere(try await Router.shared.route(from: f.pos, to: target, walking: walking, heading: h, preferOnline: tripOnline))
        guard let h else { return first }
        let near = walking ? 150.0 : 3000.0
        if !first.uTurnWithin(near) { return first }
        for ahead in walking ? [25.0, 60.0] : [150.0, 400.0, 900.0] {
            let start = Geo.move(f.pos, h, ahead)
            guard let r = try? await Router.shared.route(from: start, to: target, walking: walking, heading: h, preferOnline: tripOnline) else { continue }
            if !r.uTurnWithin(near) { return r.startingFrom(f.pos) }
        }
        return first
    }

    /// The Recalculate route button.
    func recalculate() {
        if !active { Speaker.shared.say(tr("No guidance running."), interrupt: true); return }
        if mode == .WARMER { Speaker.shared.say(tr("Getting warmer has no route to recalculate. %1$s", current), interrupt: true); return }
        if trip != nil && follower == nil { Speaker.shared.say(tr("Recalculating isn't available while riding transit."), interrupt: true); return }
        reroute(walking: lastWalking, onArrive: lastOnArrive, manual: true)
    }

    private func onFix(_ f: Fix) {
        lastFix = f
        if f.accuracy <= 30 {
            if let l = lastTraveledAt { let d = Geo.distance(l, f.pos); if d >= 1 && d <= 300 { traveled += d } }
            lastTraveledAt = f.pos
        }
        noteCourse(f)
        noteTrail(f)
        if mode == .WARMER { warmerFix(f); return }
        follower?.onFix(f)
        if let fo = follower { remaining = fo.remainingMeters; let w = fo.nextInstructionWords(); if !w.isEmpty { current = w } }
        if follower == nil, let d = destination { remaining = Geo.distance(f.pos, d.pos) }
        refreshSteps()
        if mode == .PEDESTRIAN && active { approach(f) }
        if let t = trip { onTransitFix(t, f) }
    }

    // ---- Getting warmer: no route, just how far the place is and which way ----
    private var warmerSaid = "", warmerSaidAt = Date.distantPast, warmerSaidDistance = 0.0

    private func startWarmer(_ here: Fix, _ place: Place) {
        lastFix = here
        lastWalking = true; routeSide = nil; follower = nil
        remaining = Geo.distance(here.pos, place.pos)
        current = warmerWords(here).map { "\($0)." } ?? "\(Units.words(remaining))."
        status = ""
        warmerSaid = current; warmerSaidAt = Date(); warmerSaidDistance = remaining
        say(tr("Getting warmer guidance. To. %1$s. %2$s", place.name, current), interrupt: true)
    }

    /// "20 feet at 6 o'clock", or "20 feet behind you", following the Directions setting.
    private func warmerWords(_ f: Fix) -> String? {
        guard let dest = destination else { return nil }
        let dist = Units.words(Geo.distance(f.pos, dest.pos))
        let dir = explorer.direction(f, dest.pos)
        if dir.isEmpty { return dist }
        return s.directionStyle == .CLOCK ? "\(dist) at \(dir)" : "\(dist) \(dir)"
    }

    private func warmerFix(_ f: Fix) {
        guard let dest = destination else { return }
        let d = Geo.distance(f.pos, dest.pos)
        remaining = d
        if d <= s.arrivalDistance.meters && f.accuracy <= max(s.gpsAccuracy.meters, s.arrivalDistance.meters) { arrive(); return }
        guard let words = warmerWords(f) else { return }
        current = "\(words)."
        let now = Date()
        let moved = abs(d - warmerSaidDistance) >= max(3, warmerSaidDistance * 0.1)
        let a = words.components(separatedBy: Units.words(d)).dropFirst().joined()
        let b = warmerSaid.components(separatedBy: Units.words(warmerSaidDistance)).dropFirst().joined()
        let turned = a != (b.hasSuffix(".") ? String(b.dropLast()) : b)
        if (now.timeIntervalSince(warmerSaidAt) >= 3 && (moved || turned)) || now.timeIntervalSince(warmerSaidAt) >= 15 {
            warmerSaid = current; warmerSaidAt = now; warmerSaidDistance = d
            say(current)
        }
    }

    // ---- The last few steps of a walk: straight to the destination, not just the end of the street ----
    private var lastApproachSaid = Double.greatestFiniteMagnitude
    private var lastApproachTime = Date.distantPast
    private var precisionWarned = false

    private func approach(_ f: Fix) {
        guard let dest = destination else { return }
        let d = Geo.distance(f.pos, dest.pos)
        if d > 45 && follower != nil { return }
        let precise = f.accuracy <= max(s.gpsAccuracy.meters, s.arrivalDistance.meters)
        if d <= s.arrivalDistance.meters && precise { arrive(); return }
        if !precise {
            if !precisionWarned {
                precisionWarned = true
                say(tr("Within about %1$s of %2$s, but GPS isn't precise enough here to say exactly where.", Units.words(d + f.accuracy), dest.name))
            }
            return
        }
        precisionWarned = false
        let now = Date()
        if d < lastApproachSaid * 0.8 && now.timeIntervalSince(lastApproachTime) > 3 {
            lastApproachSaid = d; lastApproachTime = now
            current = [dest.name, Units.words(d), explorer.direction(f, dest.pos)].filter { !$0.isEmpty }.joined(separator: ", ")
            say(current, interrupt: true)
        }
    }

    private var routeSide: String?

    /// "You have arrived at your destination, on the left. Route deactivated."
    private func arrive() {
        let dest = destination
        lastArrived = dest
        let here = lastFix?.pos ?? trail.last
        let moving = travelBearing(lastWalking ? 6 : 20)
        var side: String?
        if let here, let dest, let moving { side = RouteFollower.sideOf(moving, here, dest.pos) }
        side = side ?? routeSide
        status = tr("You have arrived at your destination") + (side.map { ", \($0)" } ?? "") + "."
        // Aira or Be My Eyes for the last few feet, walking or driving.
        let help = s.arrivalHelp
        let apps = mode == .TRANSIT ? [] : VisualHelp.offered(help)
        let offer = !apps.isEmpty
        // Opening by itself only when one app is chosen; Ask each time leaves the choice to you.
        let open = offer && help.pkg != nil && s.arrivalHelpOpen
        let extra: String
        if open { extra = tr(" Opening %1$s.", help.label) }
        else if apps.count >= 2 { extra = tr(" For help with the last few feet, say call %1$s or call %2$s, or tap either Call button on the Explore tab.", apps[0].label, apps[1].label) }
        else if offer { extra = tr(" For help with the last few feet, say call %1$s, or tap Call %2$s on the Explore tab.", apps[0].label, apps[0].label) }
        else { extra = "" }
        say(tr("%1$s Route deactivated.%2$s", status, extra), interrupt: true)
        stop(silent: true)
        if offer { VisualHelp.arrivedAt = Date() }
        if open { VisualHelp.open(help) }
    }

    // The last few dozen meters you've moved, for the direction you were really going.
    private var trail: [LatLon] = []
    private func noteTrail(_ f: Fix) {
        if f.accuracy > 25 { return }
        if trail.last.map({ Geo.distance($0, f.pos) >= 2 }) ?? true { trail.append(f.pos); if trail.count > 60 { trail.removeFirst() } }
    }
    private func travelBearing(_ min: Double) -> Double? {
        guard let cur = trail.last else { return nil }
        for p in trail.reversed() where Geo.distance(p, cur) >= min { return Geo.bearing(p, cur) }
        return nil
    }

    // ---- Public transit ----
    private func startTransit(_ from: LatLon, _ place: Place) async throws {
        guard let t = try await Transit.plan(from: from, to: place.pos, walkMinutes: s.transitWalkMinutes), !t.legs.isEmpty else {
            throw RouteError(tr("No public transit trip found to %1$s.", place.name))
        }
        trip = t
        status = tr("Transit trip to %1$s: %2$s", place.name, t.summary)
        say(tr("Public transit guidance. To. %1$s. %2$s", place.name, t.summary), interrupt: true)
        await startLeg(t)
    }

    private func startLeg(_ t: TransitTrip) async {
        guard t.index < t.legs.count else { return }
        let leg = t.legs[t.index]
        follower = nil
        show(leg.instruction)
        say(leg.instruction)
        if leg.walking {
            // Walk to the stop with offline walking guidance when the map allows; otherwise straight-line hints.
            let here = lastFix?.pos ?? LocationHub.shared.fix?.pos ?? leg.from.pos
            if let r = try? await Router.shared.route(from: here, to: leg.to.pos, walking: true, heading: lastFix?.course) {
                follow(r, walking: true, onArrive: { [weak self] in self?.advanceLeg() }, final: false)
                current = follower?.firstInstruction() ?? ""
                if s.simulate { simulate(r, walking: true) }
            }
        }
        refreshSteps()
    }

    private var advancing = false
    private func advanceLeg() {
        if advancing { return }
        advancing = true
        guard let t = trip else { return }
        t.index += 1
        Task {
            if t.index >= t.legs.count { arrive() } else { await startLeg(t) }
            advancing = false
        }
    }

    private func onTransitFix(_ t: TransitTrip, _ f: Fix) {
        guard t.index < t.legs.count else { return }
        let leg = t.legs[t.index]
        if leg.walking {
            if follower == nil {
                let d = Geo.distance(f.pos, leg.to.pos)
                current = [leg.to.name, Units.words(d), explorer.direction(f, leg.to.pos)].filter { !$0.isEmpty }.joined(separator: ", ")
                if d < 20 { advanceLeg() }
            }
            return
        }
        if !leg.boarded && Geo.distance(f.pos, leg.from.pos) > 150 {
            leg.boarded = true
            say(tr("Riding the %1$s. I'll tell you as you pass each stop.", leg.lineName))
        }
        if !leg.boarded { return }
        while leg.stopsPassed < leg.between.count && Geo.distance(f.pos, leg.between[leg.stopsPassed].pos) < 60 {
            let st = leg.between[leg.stopsPassed]
            leg.stopsPassed += 1
            let left = leg.between.count - leg.stopsPassed + 1
            say(left == 1 ? tr("%1$s. Your stop, %2$s, is next.", st.name, leg.to.name) : tr("%1$s. %2$s stops to go.", st.name, left))
            current = tr("%1$s stops to %2$s", left, leg.to.name)
        }
        let toEnd = Geo.distance(f.pos, leg.to.pos)
        if !leg.warned && toEnd < 400 { leg.warned = true; say(tr("Get ready, %1$s is coming up.", leg.to.name)) }
        if toEnd < 60 && !advancing { say(tr("Get off now at %1$s.", leg.to.name), interrupt: true); advanceLeg() }
    }

    // ---- Practice mode ----
    private func simulate(_ route: Route, walking: Bool) {
        simJob?.cancel()
        simJob = Task {
            let speed = walking ? 1.4 : 12.0
            let pts = route.points
            guard var pos = pts.first else { return }
            var i = 0
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            while !Task.isCancelled && i < pts.count - 1 {
                var step = speed
                while step > 0 && i < pts.count - 1 {
                    let d = Geo.distance(pos, pts[i + 1])
                    if d <= step { pos = pts[i + 1]; step -= d; i += 1 }
                    else { pos = Geo.move(pos, Geo.bearing(pos, pts[i + 1]), step); step = 0 }
                }
                let course: Double? = i < pts.count - 1 ? Geo.bearing(pos, pts[i + 1]) : nil
                if active { onFix(Fix(pos: pos, accuracy: 5, speed: speed, course: course, time: Date())) }
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
    }

    /// Repeat the current instruction. Speaks even while paused, because you asked.
    func repeatInstruction() {
        let w = follower?.nextInstructionWords() ?? ""
        let text = !w.isEmpty ? w : !current.isEmpty ? current : status
        Speaker.shared.say(text.isEmpty ? tr("No guidance running.") : text, interrupt: true)
    }

    /// Where am I during guidance, HumanWare style.
    func whereAmIOnRoute() async -> String {
        let level = s.whereAmIVerbosity
        let f = LocationHub.shared.fix
        if mode == .WARMER {
            var parts = [tr("Getting warmer.")]
            if let d = destination { parts.append(tr("To. %1$s.", d.name)) }
            if let f, let w = warmerWords(f) { parts.append("\(w).") }
            if let f, level == .DETAILED { parts += await explorer.placeWords(f, withCity: true, details: true) }
            if let f, let g = explorer.gpsWords(f, level) { parts.append(g) }
            return parts.joined(separator: " ")
        }
        var parts = [tr("On route.")]
        if let d = destination { parts.append(tr("To. %1$s.", d.name)) }
        if level != .BRIEF { parts.append(tr("Traveled: %1$s.", Units.words(traveled))) }
        parts.append(tr("Remaining: %1$s.", Units.words(remaining)))
        if let f, level == .DETAILED { parts += await explorer.placeWords(f, withCity: true, details: true) }
        if let f, level != .BRIEF, let n = await explorer.nextIntersectionWords(f) { parts.append(n) }
        let w = follower?.nextInstructionWords() ?? ""
        let nextWords = !w.isEmpty ? w : current
        if !nextWords.isEmpty { let t = nextWords.trimmingCharacters(in: .whitespaces); parts.append(t.hasSuffix(".") ? t : t + ".") }
        if let f, let g = explorer.gpsWords(f, level) { parts.append(g) }
        return parts.joined(separator: " ")
    }

    func stop(silent: Bool = false) {
        let was = active
        active = false
        job?.cancel(); job = nil
        simJob?.cancel(); simJob = nil
        sub = nil
        follower = nil; trip = nil; tripOnline = nil
        if let q = crossMapQuestion { crossMapQuestion = nil; q.answer(false) }
        if was && !silent { Speaker.shared.say(tr("Guidance stopped."), interrupt: true) }
    }

    private func minutes(_ s: Double) -> String {
        let m = max(1, Int(s / 60))
        return m >= 60 ? tr("%1$s hours %2$s minutes", m / 60, m % 60) : tr("%1$s minutes", m)
    }
}
