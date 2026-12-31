import Foundation
import Combine

/// Live exploration: as you travel, says the street you turn onto and each intersection you come to,
/// with separate intersection settings for walking and for riding in a vehicle. A port of the core of
/// the Android LiveExplorer.
@MainActor
final class LiveExplorer: ObservableObject {
    static let shared = LiveExplorer()
    @Published private(set) var running = false
    @Published private(set) var street: String?
    @Published private(set) var vehicle = false

    private var sub: AnyCancellable?
    private var announcedIntersections: [Int64: Date] = [:]
    private var lastFast = Date.distantPast
    private var fastSince: Date?
    private var busy = false
    private let s = Settings.shared
    private let speaker = Speaker.shared

    func setRunning(_ on: Bool) {
        guard on != running else { return }
        running = on
        if on {
            LocationHub.shared.start()
            sub = LocationHub.shared.$fix.compactMap { $0 }.sink { [weak self] f in self?.onFix(f) }
            speaker.say(tr("Live exploration on."), interrupt: true)
        } else {
            sub = nil
            LocationHub.shared.stop()
            speaker.say(tr("Live exploration off."), interrupt: true)
        }
    }

    /// Pedestrian or motorized, from your speed: motorized after about 15 seconds above 24 km/h,
    /// back to pedestrian after two minutes without driving speed.
    private func updateTravelMode(_ f: Fix) {
        let now = Date()
        if f.speed > 6.7 {
            lastFast = now
            if fastSince == nil { fastSince = now }
            if !vehicle, let since = fastSince, now.timeIntervalSince(since) > 15 { vehicle = true; speaker.say(tr("Motorized mode.")) }
        } else {
            fastSince = nil
            if vehicle && f.speed < 3 && now.timeIntervalSince(lastFast) > 120 { vehicle = false; speaker.say(tr("Pedestrian mode.")) }
        }
    }

    private func onFix(_ f: Fix) {
        updateTravelMode(f)
        guard !busy, f.accuracy < 50 else { return }
        busy = true
        Task {
            defer { busy = false }
            guard let area = await StreetMap.shared.around(f.pos) else { return }
            let course: Double? = f.course >= 0 && f.speed > 0.6 ? f.course : nil
            let here = area.nearestStreet(f.pos, course: course).flatMap { $0.1 < 25 ? $0.0.name : nil }
            if let here, here != street {
                street = here
                if s.announceStreets { speaker.say(here) }
            }
            guard s.announceIntersections, let course else { return }
            announceAhead(area, f, course: course, here: here)
        }
    }

    /// The intersection ahead, said once, a little before you reach it: about 30 meters walking, or
    /// about 6 seconds out in a vehicle.
    private func announceAhead(_ map: StreetArea, _ f: Fix, course: Double, here: String?) {
        guard let ahead = map.nextIntersection(f.pos, heading: course, streetName: here) else { return }
        let i = ahead.intersection
        let lead = vehicle ? max(40, f.speed * 6.5) : 30
        guard ahead.distance <= lead else { return }
        if let t = announcedIntersections[i.node], Date().timeIntervalSince(t) < 120 { return }
        announcedIntersections[i.node] = Date()
        if announcedIntersections.count > 200 { announcedIntersections = announcedIntersections.filter { Date().timeIntervalSince($0.value) < 300 } }

        let style = vehicle ? s.vehicleIntersections : s.walkingIntersections
        let far = (vehicle ? s.vehicleIntersectionDistance : s.walkingIntersectionDistance)
            ? " " + Units.words(ahead.distance) + ", " + Geo.relativeWord(heading: course, target: Geo.bearing(f.pos, i.pos)) + "." : ""
        if style == .crossStreet {
            guard let cross = i.streets.first(where: { $0 != here }) else { return }
            speaker.say("\(cross).\(far)")
            return
        }
        let kind = ahead.legs >= 3 ? tr("%1$s-way intersection.", ahead.legs) : tr("Intersection.")
        if !vehicle { speaker.beep() }
        let text: String
        switch style {
        case .brief: text = "\(i.crossing(here))."
        case .normal: text = "\(kind) \(i.crossing(here))."
        default: text = "\(kind) \(aroundWords(map, i, course: course, here: here) ?? i.crossing(here) + ".")"
        }
        speaker.say(text + far)
    }

    /// "Main Street with Elm Street in front, and Oak Avenue on the left and right.": the street you're on,
    /// then each other way out and where it goes, clockwise from in front, like HumanWare's Trek.
    private func aroundWords(_ map: StreetArea, _ i: Intersection, course: Double, here: String?) -> String? {
        let ways = map.waysOut(i, course: course).filter { $0.0.caseInsensitiveCompare(here ?? "") != .orderedSame }
        guard !ways.isEmpty else { return nil }
        var order: [String] = []
        var sectors: [String: [Int]] = [:]
        for (name, rel) in ways {
            if sectors[name] == nil { order.append(name) }
            sectors[name, default: []].append(((Int((rel / 45).rounded()) % 8) + 8) % 8)
        }
        let parts = order.map { name -> String in
            let set = Set(sectors[name]!)
            if set == [2, 6] { return tr("%1$s on the left and right", name) }
            if set == [0, 4] { return tr("%1$s in front and behind", name) }
            var seen: [Int] = []
            for x in sectors[name]! where !seen.contains(x) { seen.append(x) }
            return joinList(seen.map { sectorWords($0, name) })
        }
        let list = joinList(parts)
        return here.map { tr("%1$s with %2$s.", $0, list) } ?? "\(list)."
    }

    private func sectorWords(_ sector: Int, _ name: String) -> String {
        switch sector {
        case 0: return tr("%1$s in front", name)
        case 1: return tr("%1$s ahead on the right", name)
        case 2: return tr("%1$s on the right", name)
        case 3: return tr("%1$s behind on the right", name)
        case 4: return tr("%1$s behind", name)
        case 5: return tr("%1$s behind on the left", name)
        case 6: return tr("%1$s on the left", name)
        default: return tr("%1$s ahead on the left", name)
        }
    }

    private func joinList(_ items: [String]) -> String {
        switch items.count {
        case 0: return ""
        case 1: return items[0]
        case 2: return tr("%1$s and %2$s", items[0], items[1])
        default: return tr("%1$s, and %2$s", items.dropLast().reduce("") { $0.isEmpty ? $1 : tr("%1$s, %2$s", $0, $1) }, items.last!)
        }
    }

    /// Where am I: the street and nearest address, the next intersection, and the town.
    func whereAmI() async {
        guard LocationHub.shared.authorized else { speaker.say(tr("BlindExplorer needs location permission."), interrupt: true); return }
        guard let f = await LocationHub.shared.current() else { speaker.say(tr("Waiting for GPS."), interrupt: true); return }
        let course: Double? = f.course >= 0 && f.speed > 0.6 ? f.course : nil
        guard let info = await Task.detached(operation: { Offline.shared.areaInfo(f.pos, course: course) }).value else {
            speaker.say(tr("No offline map covers this spot. Download the map for this area in Settings and help, under Map manager."), interrupt: true)
            return
        }
        var parts: [String] = []
        if let a = info.address { parts.append(tr("Near %1$s.", a)) } else if let st = info.street { parts.append(tr("On %1$s.", st)) }
        if let area = await StreetMap.shared.around(f.pos), let ahead = area.nextIntersection(f.pos, heading: course, streetName: info.street) {
            parts.append(tr("Next intersection in %1$s: %2$s.", Units.words(ahead.distance), ahead.intersection.crossing(info.street)))
        }
        let town = [info.city, info.state].compactMap { $0 }.joined(separator: ", ")
        if !town.isEmpty { parts.append(town + ".") }
        speaker.say(parts.joined(separator: " "), interrupt: true)
    }
}
