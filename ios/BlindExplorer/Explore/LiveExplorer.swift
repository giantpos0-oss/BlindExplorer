import Foundation
import Combine

/// The part of a postcode worth announcing while moving: all of a U.S. zip code, the first half of a U.K. postcode.
func postcodeArea(_ zip: String?) -> String? {
    guard let z = zip?.trimmingCharacters(in: .whitespaces).uppercased() else { return nil }
    return z.contains(where: \.isLetter) && z.contains(" ") ? String(z.split(separator: " ")[0]) : z
}

/// "zip code" for U.S. zip codes, "postcode" for ones with letters in them.
func zipWord(_ zip: String) -> String { zip.contains(where: \.isLetter) ? "postcode" : tr("zip code") }

private let streetWords: [String: String] = [
    "st": "street", "ave": "avenue", "av": "avenue", "rd": "road", "blvd": "boulevard", "dr": "drive",
    "ln": "lane", "pl": "place", "ct": "court", "pkwy": "parkway", "hwy": "highway", "ter": "terrace",
    "sq": "square", "cir": "circle", "n": "north", "s": "south", "e": "east", "w": "west",
    "first": "1", "second": "2", "third": "3", "fourth": "4", "fifth": "5", "sixth": "6",
    "seventh": "7", "eighth": "8", "ninth": "9", "tenth": "10",
    // Turkish: Atatürk Cad. and Atatürk Caddesi, 5. Sk. and 5. Sokak.
    "cad": "caddesi", "cd": "caddesi", "cadde": "caddesi", "sk": "sokak", "sok": "sokak", "sokağı": "sokak",
    "blv": "bulvarı", "bul": "bulvarı", "bulvar": "bulvarı",
]

/// Live exploration: as you move, announces the things you've switched on — country, state, city, zip code,
/// street, intersections you're approaching, places you pass and your direction.
@MainActor
final class LiveExplorer: ObservableObject {
    static let shared = LiveExplorer()
    private var s: Settings { Settings.shared }
    private var guidance: Guidance { Guidance.shared }
    private var maxAccuracy: Double { s.gpsAccuracy.meters }

    /// Where you are, for the "Where am I" button.
    @Published private(set) var area: AreaInfo?
    @Published private(set) var street: String?
    /// The last intersection, place and exit announced, shown on the Explore tab's switches.
    @Published private(set) var lastIntersection: String?
    @Published private(set) var lastPlace: String?
    @Published private(set) var lastExit: String?
    @Published private(set) var status = tr("Waiting for GPS")
    /// Recent announcements: everything said, kept by the speaker.
    var history: [String] { Speaker.shared.history }

    private var lastLookupAt: LatLon?, lastLookupTime = Date.distantPast
    private var lookupBusy = false, streetBusy = false, placesBusy = false
    private var announcedArea: AreaInfo?
    private var pendingStreet: String?, pendingStreetCount = 0, pendingStreetSince = Date.distantPast
    private var previousStreet: String?, streetChangedAt = Date.distantPast
    /// Names and highway numbers seen for the same road (TX 99 is West Grand Parkway South), by name.
    private var sameRoad: [String: Set<String>] = [:]
    private var announcedIntersections: [Int64: Date] = [:]
    private var announcedPlaces: [String: Date] = [:]
    private var lastPlacesAt: LatLon?
    private var noMapWarned = false
    private var startSummaryDone = false
    private var gpsWeak = true, preciseRun = 0
    private var gpsChangeSince: Date?, lastGpsSpoken: Date?
    private var lastCourse: Double?, lastCourseTime = Date.distantPast
    private var lastLookupInfo: AreaInfo?
    private var currentRefs = Set<String>()
    private var spokenAreas: [LiveItem: String] = [:]
    private struct AreaPending { let name: String; let since: Date; let where_: LatLon }
    private var areaPending: [LiveItem: AreaPending] = [:]
    private var recentAreas: [LiveItem: [String: Date]] = [:]
    private var lastStreetCheckAt: LatLon?, lastStreetCheckTime = Date.distantPast

    private func refsOf(_ w: Way) -> Set<String> { Set(w.ref.split(separator: ";").map { $0.trimmingCharacters(in: .whitespaces).uppercased() }.filter { !$0.isEmpty }) }
    private func rememberNames(_ w: Way) {
        let names = refsOf(w).union([w.name.uppercased()])
        for n in names { sameRoad[n, default: []].formUnion(names) }
    }
    private func recentNames(_ name: String) -> Set<String> { Set((sameRoad[name.uppercased()] ?? []).flatMap { sameRoad[$0] ?? [] }) }
    private func previousRefName(_ w: Way) -> String? { refsOf(w).isEmpty ? w.name.uppercased() : nil }

    func onFix(_ fix: Fix) {
        if let c = fix.course { lastCourse = c; lastCourseTime = Date() }
        updateTravelMode(fix)
        let weak = fix.accuracy > maxAccuracy
        status = weak ? tr("GPS is weak, accurate to about %1$s", Units.words(fix.accuracy)) : tr("GPS good, accurate to about %1$s", Units.words(fix.accuracy))
        let now = Date()
        // Low-power fixes while you're still are rough by design: they don't change anything.
        if LocationHub.shared.lowPower { status = tr("Saving battery while you're still. GPS will be precise again as soon as you move."); return }
        preciseRun = fix.accuracy <= maxAccuracy ? preciseRun + 1 : 0
        // At start-up, the first 5 precise fixes in a row are enough; after that, changes must last.
        if gpsWeak && lastGpsSpoken == nil && gpsChangeSince == nil && preciseRun >= 5 { gpsWeak = false; preciseRun = 5 }
        let looksChanged = gpsWeak ? fix.accuracy <= maxAccuracy * 0.8 : weak
        if !looksChanged { gpsChangeSince = nil } else {
            if gpsChangeSince == nil { gpsChangeSince = now }
            if now.timeIntervalSince(gpsChangeSince!) > (gpsWeak ? 15 : 20) {
                gpsWeak.toggle(); gpsChangeSince = nil
                if s.liveExploration && s.announceGps && now.timeIntervalSince(lastGpsSpoken ?? .distantPast) > 180 {
                    lastGpsSpoken = now
                    say(gpsWeak ? tr("GPS signal weak. Street and place announcements paused.") : tr("GPS signal good again."))
                }
            }
        }
        if !s.liveExploration { return }
        if !Offline.shared.hasMapFor(fix.pos) {
            if !noMapWarned { noMapWarned = true; say(tr("There's no offline map for where you are. Download one in Settings and help, under Map manager.")) }
            return
        }
        noMapWarned = false
        checkArea(fix); checkStreets(fix); checkPlaces(fix)
    }

    private func say(_ text: String) { AppLog.i("Explore", "Announce: \(text)"); Speaker.shared.say(text) }
    private func on(_ item: LiveItem) -> Bool { s.isOn(item, guiding: guidance.active) }

    private nonisolated static func lookUp(_ fix: Fix) async -> AreaInfo? {
        let streets = await StreetMap.shared.around(fix.pos)
        return await Task.detached { Offline.shared.areaInfo(fix.pos, streetsHere: streets, course: fix.course) }.value
    }

    // Country, state, county, city, neighborhood, zip and address, from the offline map.
    private func checkArea(_ fix: Fix) {
        let now = Date()
        let moved = lastLookupAt.map { Geo.distance($0, fix.pos) } ?? .greatestFiniteMagnitude
        if lookupBusy { return }
        if moved < 30 && now.timeIntervalSince(lastLookupTime) < 120 && startSummaryDone { return }
        if now.timeIntervalSince(lastLookupTime) < 4 { return }
        lastLookupAt = fix.pos; lastLookupTime = now
        lookupBusy = true
        Task {
            defer { lookupBusy = false }
            guard let raw = await LiveExplorer.lookUp(fix) else { return }
            area = raw
            // When BlindExplorer starts, say where you are once, whatever the switches say.
            if !startSummaryDone && fix.accuracy <= 30 {
                startSummaryDone = true
                announcedArea = raw; lastLookupInfo = raw
                if raw.street != nil && street == nil { street = raw.street }
                if let v = raw.country { spokenAreas[.COUNTRY] = v }
                if let v = raw.state { spokenAreas[.STATE] = v }
                if let v = raw.county { spokenAreas[.COUNTY] = v }
                if let v = raw.city { spokenAreas[.CITY] = v }
                if let v = raw.neighborhood { spokenAreas[.NEIGHBORHOOD] = v }
                say([tr("Welcome to Blind Explorer."), raw.street.map { tr("On %1$s.", $0) }, raw.city.map { "\($0)." }, tr("GPS ready.")].compactMap { $0 }.joined(separator: " "))
                return
            }
            let old = announcedArea
            // A change only counts once two lookups in a row agree.
            let prev = lastLookupInfo
            lastLookupInfo = raw
            func steady(_ new: String?, _ before: String?, _ said: String?) -> String? { prev == nil || new == before ? new : said }
            let info = AreaInfo(country: steady(raw.country, prev?.country, old?.country), state: steady(raw.state, prev?.state, old?.state),
                                county: steady(raw.county, prev?.county, old?.county), city: steady(raw.city, prev?.city, old?.city),
                                neighborhood: steady(raw.neighborhood, prev?.neighborhood, old?.neighborhood), zip: steady(raw.zip, prev?.zip, old?.zip),
                                street: raw.street, address: steady(raw.address, prev?.address, old?.address), addressEstimated: raw.addressEstimated)
            area = info; announcedArea = info
            var parts: [String] = []
            let v = s.areaVerbosity
            let t = Date()
            @MainActor func changed(_ item: LiveItem, _ new: String?, _ detailed: String) {
                guard let new, !new.isEmpty, spokenAreas[item]?.caseInsensitiveCompare(new) != .orderedSame else { areaPending[item] = nil; return }
                // Where boundaries zigzag, a place is only announced once you've stayed in it a while.
                let p = areaPending[item]
                let pending = p.flatMap { $0.name.caseInsensitiveCompare(new) == .orderedSame ? $0 : nil } ?? { let n = AreaPending(name: new, since: t, where_: fix.pos); areaPending[item] = n; return n }()
                let (needMeters, needSec) = inVehicle() ? (500.0, 45.0) : (50.0, 20.0)
                if Geo.distance(pending.where_, fix.pos) < needMeters && t.timeIntervalSince(pending.since) < needSec { return }
                areaPending[item] = nil
                var recent = recentAreas[item] ?? [:]
                if let old = spokenAreas[item] { recent[old.lowercased()] = t }
                recentAreas[item] = recent
                spokenAreas[item] = new
                if let lastHere = recent[new.lowercased()], t.timeIntervalSince(lastHere) < 600 { return }
                if on(item) { parts.append(v == .DETAILED ? detailed : new) }
            }
            changed(.COUNTRY, info.country, tr("Entering %1$s", info.country ?? ""))
            let inUs = info.country == nil || info.country == "United States"
            changed(.STATE, info.state, inUs ? tr("Entering the state of %1$s", info.state ?? "") : tr("Entering %1$s", info.state ?? ""))
            changed(.COUNTY, info.county, tr("Entering %1$s", info.county ?? ""))
            changed(.CITY, info.city, tr("Entering %1$s", info.city ?? ""))
            changed(.NEIGHBORHOOD, info.neighborhood, tr("Neighborhood: %1$s", info.neighborhood ?? ""))
            // A U.K. postcode changes every few houses, so only its first part is announced.
            if on(.ZIP), let zipNow = postcodeArea(info.zip), !zipNow.isEmpty, zipNow != postcodeArea(old?.zip) {
                parts.append(v == .BRIEF ? spellZip(zipNow) : "\(zipWord(zipNow)) \(spellZip(zipNow))")
            }
            if on(.ADDRESS) && !gpsWeak, let a = info.address, !a.isEmpty, a != old?.address { parts.append(v == .BRIEF ? a : "near \(a)") }
            if !parts.isEmpty { say(parts.joined(separator: ", ")) }
        }
    }

    private func spellZip(_ z: String) -> String { z.filter { $0 != " " }.map(String.init).joined(separator: " ") }

    /// Standing at a house: the street of that house's address, if it's one of the streets close by.
    private func preferHome(_ map: StreetArea, _ fix: Fix) async -> StreetArea.Candidate? {
        if inVehicle() || fix.speed > 1.5 || fix.accuracy > 25 { return nil }
        guard let home = await Task.detached(operation: { Offline.shared.addressStreetAt(fix.pos, maxMeters: 20) }).value else { return nil }
        return map.streetCandidates(fix.pos, course: fix.course).first { $0.way.name.caseInsensitiveCompare(home) == .orderedSame && $0.distance < 60 }
    }

    /// Which street you're on, judged fairly for how good GPS is right now.
    private func confidentStreet(_ map: StreetArea, _ fix: Fix) -> StreetArea.Candidate? {
        let acc = fix.accuracy
        if acc > 30 { return nil }
        let driving = inVehicle()
        let c = map.streetCandidates(fix.pos, course: fix.course).filter { cand in
            !(driving && fix.course != nil && fix.speed > 5 && (cand.turn ?? 0) > 30)
        }
        guard let best = c.first else { return nil }
        let reach = 20 + acc / 2
        // Being guided: the street the route has you on wins whenever it's close enough to be true.
        let route = guidance.routeStreets()
        if !route.isEmpty, let r = c.first(where: { cand in route.contains { $0.caseInsensitiveCompare(cand.way.name) == .orderedSame } && cand.distance < reach + 5 }) { return r }
        // Stay with the street you're already on unless another is clearly better.
        let stay = driving ? 15.0 : 6.0
        if let cur = c.first(where: { $0.way.name == street }), cur.distance < reach, cur.score - best.score < stay { return cur }
        let second = c.count > 1 ? c[1] : nil
        if acc <= maxAccuracy { return best.distance < reach ? best : nil }
        let margin = (second?.score ?? .greatestFiniteMagnitude) - best.score
        return best.distance < 25 + acc / 2 && margin >= acc * 0.5 ? best : nil
    }

    /// Guidance has just put you on name: take it as the street you're on at once. True when it's a different street.
    func takeStreet(_ name: String) -> Bool {
        if name.caseInsensitiveCompare(street ?? "") == .orderedSame { return false }
        previousStreet = street; streetChangedAt = Date()
        street = name
        pendingStreet = nil; pendingStreetCount = 0
        AppLog.i("Explore", "Street from the route: \(name)")
        guard let pos = LocationHub.shared.fix?.pos else { return true }
        Task {
            guard let a = await StreetMap.shared.around(pos) else { return }
            let w = a.ways.filter { $0.name.caseInsensitiveCompare(name) == .orderedSame }.min { x, y in
                func d(_ w: Way) -> Double { w.nodes.compactMap { a.nodes[$0] }.map { Geo.distance(pos, $0) }.min() ?? .greatestFiniteMagnitude }
                return d(x) < d(y)
            }
            if let w, street == name { rememberNames(w); currentRefs = refsOf(w).union(previousRefName(w).map { [$0] } ?? []) }
        }
        return true
    }

    private func checkStreets(_ fix: Fix) {
        if streetBusy { return }
        let now = Date()
        let movedSince = lastStreetCheckAt.map { Geo.distance($0, fix.pos) } ?? .greatestFiniteMagnitude
        if movedSince < 3 && now.timeIntervalSince(lastStreetCheckTime) < 5 { return }
        lastStreetCheckAt = fix.pos; lastStreetCheckTime = now
        if !on(.STREET) && !on(.INTERSECTIONS) { return }
        streetBusy = true
        Task {
            defer { streetBusy = false }
            guard let map = await StreetMap.shared.around(fix.pos) else { return }
            let homeCand = await preferHome(map, fix)
            streetStep(map, fix, homeCand ?? confidentStreet(map, fix), now)
            // Highway exits coming up, at about half a mile and again just before.
            if on(.EXITS) && !gpsWeak { await announceExits(fix) }
            if on(.INTERSECTIONS) && !gpsWeak && fix.accuracy <= maxAccuracy, let course = fix.course { intersectionStep(map, fix, course) }
        }
    }

    private func streetStep(_ map: StreetArea, _ fix: Fix, _ near: StreetArea.Candidate?, _ now: Date) {
        // Another name for the road you're already on (the same highway number): not a new street.
        if let near, near.way.name != street,
           !refsOf(near.way).isDisjoint(with: currentRefs) || currentRefs.contains(near.way.name.uppercased()) ||
            (street.map { cur in recentNames(cur).contains { $0.caseInsensitiveCompare(near.way.name) == .orderedSame } } ?? false) {
            pendingStreet = nil; pendingStreetCount = 0
            return
        }
        guard let near else { return }
        let name = near.way.name
        if name == street { pendingStreet = nil; pendingStreetCount = 0; return }
        if name == pendingStreet { pendingStreetCount += 1 } else { pendingStreet = name; pendingStreetCount = 1; pendingStreetSince = now }
        let second = map.streetCandidates(fix.pos, course: fix.course).first { $0.way.name != name }
        let driving = inVehicle()
        let clear = !driving && fix.accuracy <= 15 && near.distance < 10 && fix.course != nil && (second == nil || second!.distance > near.distance * 2 + 6)
        let backAgain = name == previousStreet && now.timeIntervalSince(streetChangedAt) < 60
        let parallel = driving && second != nil && second!.distance < 40 && (second!.turn ?? 90) < 30
        let confirmed: Bool
        if clear { confirmed = pendingStreetCount >= 1 }
        else if !driving { confirmed = pendingStreetCount >= 2 }
        else if backAgain { confirmed = pendingStreetCount >= 6 && now.timeIntervalSince(pendingStreetSince) >= 15 }
        else if parallel { confirmed = pendingStreetCount >= 4 && now.timeIntervalSince(pendingStreetSince) >= 5 }
        else { confirmed = pendingStreetCount >= 2 }
        if !confirmed { return }
        previousStreet = street; streetChangedAt = now
        rememberNames(near.way)
        street = name
        currentRefs = refsOf(near.way).union(previousRefName(near.way).map { [$0] } ?? [])
        if on(.STREET) {
            switch s.streetVerbosity {
            case .BRIEF: say(name)
            case .NORMAL: say(tr("On %1$s", name))
            case .DETAILED: say(tr("On %1$s", name) + (streetKind(near.way.kind).map { ", \($0)" } ?? ""))
            }
        }
    }

    private func intersectionStep(_ map: StreetArea, _ fix: Fix, _ course: Double) {
        let now = Date()
        let driving = inVehicle()
        let reach = driving ? max(60, fix.speed * 6.5) : s.intersectionDistance.meters + 8 + fix.speed * 2
        guard let ahead = map.clusters.map({ ($0, Geo.distance(fix.pos, $0.pos)) })
            .filter({ $0.1 >= 8 && $0.1 <= reach && abs(Geo.angleDiff(course, Geo.bearing(fix.pos, $0.0.pos))) < 30 })
            .min(by: { $0.1 < $1.1 }) else { return }
        if now.timeIntervalSince(announcedIntersections[ahead.0.node] ?? .distantPast) <= 180 { return }
        announcedIntersections[ahead.0.node] = now
        let (i, d) = ahead
        let dist = Units.words(d)
        let here = street
        let light = on(.TRAFFIC_LIGHTS) && signalAt(i.pos) ? tr(" Traffic light.") : ""
        let style = driving ? s.vehicleIntersections : s.intersectionVerbosity
        let level: Verbosity?
        switch style { case .CROSS_STREET: level = nil; case .BRIEF: level = .BRIEF; case .NORMAL: level = .NORMAL; case .DETAILED: level = .DETAILED }
        let far = (driving ? s.vehicleIntersectionDistance : s.walkingIntersectionDistance) ? " " + words(dist, direction(fix, i.pos)) + "." : ""
        guard let level else {
            // Cross street only: not the street you're on, nor the one the route has you on.
            let routeNow = guidance.routeStreets()
            guard let cross = i.streets.first(where: { st in st != here && !routeNow.contains { $0.caseInsensitiveCompare(st) == .orderedSame } }) else { return }
            lastIntersection = cross
            say("\(cross).\(light)\(far)")
            return
        }
        let legs = map.legs(i)
        let kind = legs >= 3 ? tr("%1$s-way intersection.", legs) : tr("Intersection.")
        let around = level == .DETAILED ? aroundWords(map, i, course, here) : nil
        lastIntersection = around ?? "\(i.crossing(here)), \(dist)"
        if !driving { Speaker.shared.beep() }
        let text: String
        switch level {
        case .BRIEF: text = "\(i.crossing(here))."
        case .NORMAL: text = "\(kind) \(i.crossing(here))."
        case .DETAILED: text = "\(kind) \(around ?? i.crossing(here) + ".")"
        }
        say(text + light + far)
    }

    /// "Main Street with Elm Street in front, and Oak Avenue on the left and right."
    private func aroundWords(_ map: StreetArea, _ i: Intersection, _ course: Double, _ here: String?) -> String? {
        let ways = map.waysOut(i, course: course).filter { $0.0.caseInsensitiveCompare(here ?? "\u{0}") != .orderedSame }
        if ways.isEmpty { return nil }
        var order: [String] = []
        var sectors: [String: [Int]] = [:]
        for (name, rel) in ways { if sectors[name] == nil { order.append(name) }; sectors[name, default: []].append(sector(rel)) }
        let parts = order.map { name -> String in
            let list = sectors[name]!
            let set = Set(list)
            if set == [2, 6] { return tr("%1$s on the left and right", name) }
            if set == [0, 4] { return tr("%1$s in front and behind", name) }
            var seen: [Int] = []
            for x in list where !seen.contains(x) { seen.append(x) }
            return joinList(seen.map { sectorWords($0, name) })
        }
        let list = joinList(parts)
        return here.map { tr("%1$s with %2$s.", $0, list) } ?? "\(list)."
    }

    /// 0 in front, then clockwise in eighths: 2 on the right, 4 behind, 6 on the left.
    private func sector(_ rel: Double) -> Int { ((Int((rel / 45).rounded()) % 8) + 8) % 8 }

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

    /// "A", "A and B", "A, B, and C", in the app's language.
    private func joinList(_ items: [String]) -> String {
        switch items.count {
        case 0: return ""
        case 1: return items[0]
        case 2: return tr("%1$s and %2$s", items[0], items[1])
        default: return tr("%1$s, and %2$s", items.dropLast().dropFirst().reduce(items[0]) { tr("%1$s, %2$s", $0, $1) }, items.last!)
        }
    }

    // ---- Walking or in a vehicle, from your speed ----
    private var vehicle = false
    private var fastSince: Date?, lastFast = Date.distantPast
    /// Feels for walking with the motion sensor; only listens while you're in a vehicle.
    let steps = StepWatch()

    private func updateTravelMode(_ fix: Fix) {
        let now = Date()
        if fix.speed > 6.7 {
            if fastSince == nil || now.timeIntervalSince(lastFast) > 60 { fastSince = now }
            lastFast = now
            let held = now.timeIntervalSince(fastSince!)
            if !vehicle && (held >= 20 || (fix.speed > 11 && held >= 5)) { switchTravelMode(true) }
        } else if vehicle && fix.speed < 3 && (now.timeIntervalSince(lastFast) > 120 || (now.timeIntervalSince(lastFast) > 30 && steps.walking())) {
            fastSince = nil
            switchTravelMode(false)
        }
    }

    private func switchTravelMode(_ toVehicle: Bool) {
        vehicle = toVehicle
        if toVehicle { steps.start() } else { steps.stop() }
        AppLog.i("Explore", toVehicle ? "Travel mode now motorized" : "Travel mode now pedestrian")
        if s.travelMode == .AUTOMATIC && !guidance.active { say(toVehicle ? tr("Motorized mode.") : tr("Pedestrian mode.")) }
    }

    /// True when announcements should be the in-vehicle kind.
    func inVehicle() -> Bool {
        switch s.travelMode { case .PEDESTRIAN: return false; case .MOTORIZED: return true; case .AUTOMATIC: break }
        if guidance.active {
            switch guidance.mode { case .MOTORIZED: return true; case .PEDESTRIAN, .WARMER: return false; default: break }
        }
        return vehicle
    }

    private func words(_ parts: String...) -> String { parts.filter { !$0.isEmpty }.joined(separator: ", ") }

    private func streetKind(_ highway: String) -> String? {
        switch highway {
        case "motorway", "trunk": return "highway"
        case "primary", "secondary": return tr("major road")
        case "tertiary": return tr("through street")
        case "residential", "living_street", "unclassified": return tr("residential street")
        case "service": return tr("service road")
        case "pedestrian": return tr("pedestrian street")
        case "footway", "path": return "footpath"
        case "cycleway": return tr("bike path")
        case "steps": return "stairs"
        default: return nil
        }
    }

    // Places you pass: businesses and landmarks close by, from the offline map.
    private func checkPlaces(_ fix: Fix) {
        if !on(.PLACES) || placesBusy || gpsWeak || fix.accuracy > maxAccuracy { return }
        if let last = lastPlacesAt, Geo.distance(last, fix.pos) < 10 { return }
        lastPlacesAt = fix.pos
        placesBusy = true
        Task {
            defer { placesBusy = false }
            guard let places = try? await Task.detached(operation: { try Offline.shared.pois(fix.pos, radius: 60) }).value else { return }
            let now = Date()
            var close = places.map { ($0, Geo.distance(fix.pos, $0.pos)) }.filter { $0.1 < Double(s.passRadius) }.sorted { $0.1 < $1.1 }
            if s.placesOnStreetOnly, let mine = street ?? area?.street {
                let goal = guidance.active ? guidance.destination : nil
                let map = await StreetMap.shared.around(fix.pos)
                close = close.filter { p, _ in (goal.map { Geo.distance($0.pos, p.pos) < 30 } ?? false) || sameStreet(placeStreet(p, map), mine) }
            }
            for (p, d) in close.prefix(2) {
                let key = p.placeId ?? p.name
                if now.timeIntervalSince(announcedPlaces[key] ?? .distantPast) < 900 { continue }
                announcedPlaces[key] = now
                let dist = Units.words(d)
                lastPlace = words(p.name, dist)
                switch s.placeVerbosity {
                case .BRIEF: say(p.name)
                case .NORMAL: say(words(p.name, direction(fix, p.pos), dist))
                case .DETAILED: say(words(p.name, p.kind, direction(fix, p.pos), dist))
                }
            }
        }
    }

    /// The street a place is on: from its address, else the named street nearest to it.
    private func placeStreet(_ p: Place, _ map: StreetArea?) -> String? {
        var w = (p.address.split(separator: ",").first.map(String.init) ?? "").split(whereSeparator: \.isWhitespace).map(String.init)
        if w.first?.contains(where: \.isNumber) == true { w.removeFirst() }
        if w.count > 1 && w.last!.contains(where: \.isNumber) { w.removeLast() }
        let st = w.joined(separator: " ")
        return st.isEmpty ? map?.nearestStreet(p.pos)?.0.name : st
    }

    private func sameStreet(_ a: String?, _ b: String) -> Bool { a.map { streetKey($0) == streetKey(b) } ?? false }

    /// West 4th St and W 4th Street come out the same, and Leopoldstr. and Leopoldstraße.
    private func streetKey(_ name: String) -> String {
        name.lowercased().replacingOccurrences(of: "[.,']", with: "", options: .regularExpression)
            .split(whereSeparator: \.isWhitespace).map { w -> String in
                let w = String(w)
                if let r = streetWords[w] { return r }
                return w.replacingOccurrences(of: "^(\\d+)(st|nd|rd|th)$", with: "$1", options: .regularExpression)
                    .replacingOccurrences(of: "(?<=.)(str|strasse)$", with: "straße", options: .regularExpression)
            }.joined(separator: " ")
    }

    /// Direction to target in the chosen style. Clock directions need a direction of travel or the compass.
    func direction(_ fix: Fix?, _ target: LatLon, facing: Double? = nil) -> String {
        guard let from = fix?.pos else { return "" }
        let b = Geo.bearing(from, target)
        let recent = Date().timeIntervalSince(lastCourseTime) < 120 ? lastCourse : nil
        guard let heading = facing ?? fix?.course ?? LocationHub.shared.heading ?? recent else { return "" }
        return s.directionStyle == .CLOCK ? Geo.clockWord(heading: heading, target: b) : Geo.relativeWord(heading: heading, target: b)
    }

    /// The next intersection along your street, HumanWare style.
    func nextIntersectionWords(_ fix: Fix, heading: Double? = nil) async -> String? {
        guard let map = await StreetMap.shared.around(fix.pos) else { return nil }
        let h = heading ?? fix.course ?? (Date().timeIntervalSince(lastCourseTime) < 120 ? lastCourse : nil)
        let streetName = street ?? area?.street
        guard let n = map.nextIntersection(fix.pos, heading: h, streetName: streetName) else { return nil }
        let ways = n.legs >= 3 ? tr("%1$s ways, ", n.legs) : ""
        let light = on(.TRAFFIC_LIGHTS) && signalAt(n.intersection.pos) ? tr(" Traffic light.") : ""
        return tr("Next intersection in %1$s. %2$s%3$s.%4$s", Units.words(n.distance), ways, n.intersection.crossing(streetName), light)
    }

    // ---- Highway exits ----
    private var exitCache: [RegionDb.Exit] = []
    private var exitCacheAt: LatLon?
    private var exitFar: [LatLon: Date] = [:], exitNear: [LatLon: Date] = [:]

    private func exitWords(_ e: RegionDb.Exit) -> String {
        let head = e.number.isEmpty ? e.name : tr("Exit %1$s", e.number)
        let rest = !e.destination.isEmpty ? e.destination : (!e.number.isEmpty ? e.name : "")
        return [head, rest].filter { !$0.isEmpty }.joined(separator: ", ")
    }

    private func announceExits(_ fix: Fix) async {
        guard let course = fix.course, fix.speed >= 13, inVehicle() else { return }
        if exitCacheAt.map({ Geo.distance($0, fix.pos) > 400 }) ?? true {
            exitCache = await Task.detached { Offline.shared.regionFor(fix.pos)?.exits(fix.pos, meters: 2000) ?? [] }.value
            exitCacheAt = fix.pos
        }
        let now = Date()
        let near = max(150, fix.speed * 6.5)
        guard let (e, d) = exitCache.map({ ($0, Geo.distance(fix.pos, $0.pos)) })
            .filter({ $0.1 >= 30 && $0.1 <= 1300 && abs(Geo.angleDiff(course, Geo.bearing(fix.pos, $0.0.pos))) < 20 && abs(Geo.angleDiff(course, $0.0.bearing)) < 70 })
            .min(by: { $0.1 < $1.1 }) else { return }
        if d <= near {
            if now.timeIntervalSince(exitNear[e.pos] ?? .distantPast) < 600 { return }
            exitNear[e.pos] = now; exitFar[e.pos] = now
            lastExit = exitWords(e)
            say(exitWords(e) + ".")
        } else if d <= 1000 {
            if now.timeIntervalSince(exitFar[e.pos] ?? .distantPast) < 600 { return }
            exitFar[e.pos] = now
            lastExit = tr("%1$s, %2$s", exitWords(e), Units.words(d))
            say(tr("%1$s, in %2$s.", exitWords(e), Units.words(d)))
        }
    }

    private func signalAt(_ p: LatLon) -> Bool { Offline.shared.regionFor(p)?.hasSignal(p, meters: 30) ?? false }

    /// Where am I, exactly as HumanWare says it. During route guidance it's the route version instead.
    func whereAmI() async -> String {
        AppLog.i("Explore", "Where am I asked")
        if guidance.active { return await guidance.whereAmIOnRoute() }
        guard let fix = LocationHub.shared.fix else { return tr("No GPS position yet.") }
        var parts: [String] = []
        var heading = fix.course ?? LocationHub.shared.heading
        if heading == nil && LocationHub.shared.compassAvailable {
            LocationHub.shared.startCompass()
            try? await Task.sleep(nanoseconds: 700_000_000)
            heading = LocationHub.shared.heading
            LocationHub.shared.stopCompass()
        }
        heading = heading ?? (Date().timeIntervalSince(lastCourseTime) < 120 ? lastCourse : nil)
        if let h = heading { parts.append(tr("Heading %1$s.", Geo.compassWord(h))) }
        let level = s.whereAmIVerbosity
        parts += await placeWords(fix, withCity: level != .BRIEF, details: level == .DETAILED)
        if level != .BRIEF, let n = await nextIntersectionWords(fix, heading: heading) { parts.append(n) }
        if let g = gpsWords(fix, level) { parts.append(g) }
        return parts.isEmpty ? tr("Looking up where you are.") : parts.joined(separator: " ")
    }

    /// "Near 1200 Main Street, Springfield." and, in detail, the neighborhood, zip code, county and state.
    func placeWords(_ fix: Fix, withCity: Bool, details: Bool) async -> [String] {
        var a = area
        if a == nil { a = await LiveExplorer.lookUp(fix) }
        let place = a?.address ?? street ?? a?.street
        let city = withCity ? a?.city : nil
        var out: [String] = []
        if let place { out.append(tr("Near %1$s", place) + (city.map { ", \($0)" } ?? "") + ".") }
        else if let city { out.append(tr("Near %1$s.", city)) }
        if details, let a {
            let more = [a.neighborhood != a.city ? a.neighborhood : nil, a.zip, a.county, a.state].compactMap { $0 }
            if !more.isEmpty { out.append(more.joined(separator: ", ") + ".") }
        }
        return out
    }

    /// How good GPS is: always said in detail, otherwise only when it's rough.
    func gpsWords(_ fix: Fix, _ level: Verbosity) -> String? {
        if fix.accuracy > maxAccuracy { return tr("GPS is only accurate to about %1$s.", Units.words(fix.accuracy)) }
        if level == .DETAILED { return tr("GPS accurate to about %1$s.", Units.words(fix.accuracy)) }
        return nil
    }

    /// The nearest intersection.
    func nearestIntersection() async -> String {
        guard let fix = LocationHub.shared.fix else { return tr("No GPS position yet.") }
        guard let map = await StreetMap.shared.around(fix.pos) else { return tr("There's no offline map for where you are.") }
        guard let i = map.clusters.min(by: { Geo.distance(fix.pos, $0.pos) < Geo.distance(fix.pos, $1.pos) }) else { return tr("No intersections nearby.") }
        return words(i.spoken(), direction(fix, i.pos), Units.words(Geo.distance(fix.pos, i.pos)))
    }

    /// Places around you, nearest first, for the list on the Explore tab.
    func nearbyPlaces() async throws -> [(Place, Double)] {
        guard let fix = LocationHub.shared.fix else { return [] }
        let r = max(100, Double(s.placesRadius))
        return try await Task.detached { try Offline.shared.pois(fix.pos, radius: r) }.value.map { ($0, Geo.distance(fix.pos, $0.pos)) }
    }
}

/// Everything that lives as long as the app: live exploration in the background, shake for Where am I,
/// saving battery while you're still, and pause.
@MainActor
final class AppCore: ObservableObject {
    static let shared = AppCore()
    private var sub: AnyCancellable?
    private var shake: ShakeDetector?
    private var lastMotion = Date()
    private var stillTask: Task<Void, Never>?
    private var started = false
    private var lastToggle = Date.distantPast

    /// Live exploration is always available: started as soon as there's permission.
    func start() {
        if started { return }
        started = true
        // Pause lasts until you resume or BlindExplorer restarts; it's never left on by accident.
        Settings.shared.liveExploration = true
        let loc = LocationHub.shared
        loc.start()
        sub = loc.$fix.compactMap { $0 }.sink { f in LiveExplorer.shared.onFix(f); FavoriteAlerts.shared.onFix(f) }
        // Shake the phone to hear where you are, even with the screen off or in another app.
        shake = ShakeDetector(threshold: { Settings.shared.shakeStrength.g }, onShake: {
            let s = Settings.shared
            AppLog.i("Explore", s.liveExploration ? "Shake" : "Shake ignored: paused")
            if s.liveExploration && s.shakeWhereAmI {
                if s.vibrate { Speaker.shared.tick(60) }
                Task { Speaker.shared.say(await LiveExplorer.shared.whereAmI(), interrupt: true) }
            }
        }, onMotion: { [weak self] in self?.lastMotion = Date(); LocationHub.shared.setLowPower(false) })
        shake?.start()
        // Save battery while you're still: after 2 minutes without moving, GPS drops to low power until you move.
        stillTask = Task { [weak self] in
            var anchor: LatLon?
            var stillSince = Date()
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 10_000_000_000)
                guard let self, let f = LocationHub.shared.fix else { continue }
                let now = Date()
                if anchor.map({ Geo.distance($0, f.pos) > 15 }) ?? true || f.speed > 0.7 || now.timeIntervalSince(self.lastMotion) < 15 { anchor = f.pos; stillSince = now }
                let busy = Guidance.shared.active || WhatsAround.shared.running
                LocationHub.shared.setLowPower(!busy && now.timeIntervalSince(stillSince) > 120)
            }
        }
        if Settings.shared.voiceControl { VoiceControl.shared.start(announce: false) }
        // Reports made without internet go out the next time BlindExplorer starts.
        if Reports.shared.waiting > 0 { Task { _ = await Reports.shared.sendWaiting() } }
    }

    /// Pause or resume live exploration and route guidance together.
    func togglePause() {
        let now = Date()
        if now.timeIntervalSince(lastToggle) < 1 { AppLog.i("Pause", "Ignored a second press within a second"); return }
        lastToggle = now
        let s = Settings.shared
        AppLog.i("Pause", s.liveExploration ? "Pausing" : "Resuming")
        s.liveExploration.toggle()
        if !s.liveExploration { Speaker.shared.stop(); Speaker.shared.say(tr("Paused."), interrupt: true) }
        else {
            Speaker.shared.say(tr("Resumed."), interrupt: true)
            if Guidance.shared.active { Guidance.shared.repeatInstruction() }
        }
        objectWillChange.send()
    }
}
