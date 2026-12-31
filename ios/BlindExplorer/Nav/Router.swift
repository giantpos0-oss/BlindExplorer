import Foundation
import Valhalla
import ValhallaConfigModels

/// One instruction on a route: where on the route it happens and what to say.
struct Maneuver {
    var text: String
    /// Said before reaching the turn, e.g. "Turn left onto Main Street."
    var verbalBefore: String
    /// Said just after, e.g. "Continue for 500 feet."
    var verbalAfter: String
    var shapeIndex: Int
    var lengthMeters: Double
    var type: Int
    /// The street the maneuver puts you on, like Oak Avenue, or blank.
    var street: String = ""
    /// Other names of that street, like US 59.
    var otherStreets: [String] = []
    /// For a highway exit, from its signs: its number, like 12A, and where it goes, like NH 16, Portsmouth.
    var exitNumber: String = ""
    var exitToward: String = ""
}

struct Route {
    let points: [LatLon]
    let maneuvers: [Maneuver]
    let lengthMeters: Double
    let seconds: Double

    /// Valhalla's U-turn maneuvers.
    func uTurnWithin(_ meters: Double) -> Bool {
        var at = 0.0
        for m in maneuvers {
            if at > meters { return false }
            if m.type == 12 || m.type == 13 { return true }
            at += m.lengthMeters
        }
        return false
    }

    /// The same route with p in front of it, for a route that starts a little ahead of where you are.
    func startingFrom(_ p: LatLon) -> Route {
        Route(points: [p] + points,
              maneuvers: maneuvers.map { var m = $0; if m.shapeIndex != 0 { m.shapeIndex += 1 }; return m },
              lengthMeters: lengthMeters + Geo.distance(p, points.first ?? p), seconds: seconds)
    }
}

struct RouteError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

/// Offline routing with Valhalla, on the phone, using the downloaded maps' routing tiles: the same engine and
/// tiles as the Android app. Walking uses Valhalla's pedestrian costing; motorized uses auto.
final class Router {
    static let shared = Router()
    /// Up to two maps' routing at once: a trip from one map into the next uses both.
    private var engines: [(String, Valhalla)] = []
    private let lock = NSRecursiveLock()
    /// The border crossing the last trip across two maps used, tried first when rerouting the same trip.
    private var lastCrossing: (String, LatLon, LatLon)?

    private func engineFor(_ region: RegionDb) throws -> Valhalla {
        lock.lock(); defer { lock.unlock() }
        if let i = engines.firstIndex(where: { $0.0 == region.id }) { let e = engines.remove(at: i); engines.append(e); return e.1 }
        let tar = Offline.shared.mapsDir.appendingPathComponent("\(region.id).tar")
        guard FileManager.default.fileExists(atPath: tar.path) else {
            throw RouteError(tr("The routing part of the %1$s map is missing. Download the map again.", region.name))
        }
        while engines.count >= 2 { engines.removeFirst().1.close() }
        let e = try Valhalla(try ValhallaConfig(tileExtractTar: tar), configName: "valhalla-\(region.id).json")
        engines.append((region.id, e))
        return e
    }

    func close() { lock.lock(); engines.forEach { $0.1.close() }; engines.removeAll(); lastCrossing = nil; lock.unlock() }

    /// The two maps a trip goes between, or nil if it stays on one map.
    func mapsCrossed(_ from: LatLon, _ to: LatLon) -> (String, String)? {
        guard let here = Offline.shared.regionFor(from), let there = Offline.shared.regionFor(to) else { return nil }
        return here.id != there.id ? (here.name, there.name) : nil
    }

    private func raw(_ region: RegionDb, _ req: [String: Any]) throws -> String {
        let body = String(data: try JSONSerialization.data(withJSONObject: req), encoding: .utf8)!
        lock.lock(); defer { lock.unlock() }
        return try engineFor(region).route(rawRequest: body)
    }

    /// [preferOnline]: for a trip from one map into another, make it online first (most accurate) or offline
    /// first (joined at the border). Nil goes by the setting. Either way, the other is tried if the first fails.
    func route(from: LatLon, to: LatLon, walking: Bool, heading: Double? = nil, online: Bool = true,
               acrossMaps: Bool = true, preferOnline: Bool? = nil) async throws -> Route {
        try await Task.detached(priority: .userInitiated) { [self] in
            try routeNow(from: from, to: to, walking: walking, heading: heading, online: online, acrossMaps: acrossMaps, preferOnline: preferOnline)
        }.value
    }

    private func routeNow(from: LatLon, to: LatLon, walking: Bool, heading: Double?, online: Bool, acrossMaps: Bool, preferOnline: Bool?) throws -> Route {
        let s = Settings.shared
        var start: [String: Any] = ["lat": from.lat, "lon": from.lon]
        if let h = heading { start["heading"] = ((Int(h) % 360) + 360) % 360; start["heading_tolerance"] = 45 }
        let costing = walking ? "pedestrian" : "auto"
        // Valhalla's own wording, used only where BlindExplorer has no wording of its own; it has no Arabic.
        let lang = ["es": "es-ES", "ja": "ja-JP", "de": "de-DE", "tr": "tr-TR"][I18n.language] ?? "en-US"
        let req: [String: Any] = [
            "locations": [start, ["lat": to.lat, "lon": to.lon]],
            "costing": costing,
            "costing_options": [costing: costingOptions(walking)],
            "units": s.units == .METERS ? "kilometers" : "miles",
            "directions_options": ["language": lang],
        ]
        guard let here = Offline.shared.regionFor(from) else {
            throw RouteError(tr("No offline map covers your location, so no route can be made. Download the map for this area in Settings and help."))
        }
        // Each map's routing only knows its own roads, so a trip from one map into another is made in two parts on
        // the phone, joined where a road crosses from one map into the other. Only if the maps don't meet is it made
        // online, by the same routing engine, when allowed.
        if let there = Offline.shared.regionFor(to), here.id != there.id {
            if !acrossMaps { throw RouteError(tr("Couldn't make a route.")) }
            let onlineFirst = online && (preferOnline ?? (s.crossMapRoutes == .ONLINE))
            if onlineFirst {
                if let r = try? onlineRoute(req) { return mapNames(try parse(r)) }
                if let r = acrossTwoMaps(here, there, from, to, heading, req) { return mapNames(r) }
                throw RouteError(tr("Couldn't make this route online, and the %1$s and %2$s maps don't meet along this trip to make it offline.", here.name, there.name))
            }
            if let r = acrossTwoMaps(here, there, from, to, heading, req) { return mapNames(r) }
            if !online { throw RouteError(tr("Couldn't make a route.")) }
            guard let r = try? onlineRoute(req) else {
                throw RouteError(tr("The %1$s and %2$s maps don't meet along this trip, so this route needs an internet connection. Downloading the maps in between may let it work offline.", here.name, there.name))
            }
            return mapNames(try parse(r))
        }
        let r: String
        do { r = try raw(here, req) } catch let e as RouteError { throw e } catch { throw RouteError(friendly("\(error)")) }
        return mapNames(try parse(r))
    }

    /// A trip from map a into map b, offline: joined at a road both maps have near the border. Tries a few
    /// crossings and keeps the quickest. Nil if the maps don't meet near this trip.
    private func acrossTwoMaps(_ a: RegionDb, _ b: RegionDb, _ from: LatLon, _ to: LatLon, _ heading: Double?, _ req: [String: Any]) -> Route? {
        let walking = (req["costing"] as? String) == "pedestrian"
        let key = "\(a.id)>\(b.id)"
        let remembered = lastCrossing.flatMap { $0.0 == key && Geo.distance($0.2, to) < 50 ? $0.1 : nil }
        let candidates = remembered.map { [$0] } ?? CrossMap.crossings(a, b, from, to, walking: walking)
        var best: Route?, bestAt: LatLon?
        func tryAt(_ q: LatLon) {
            guard let first = try? leg(a, from, q, heading, req) else { return }
            let pts = first.points
            let arriving = pts.count >= 2 ? Geo.bearing(pts[pts.count - 2], pts.last!) : nil
            guard let second = try? leg(b, q, to, arriving, req) else { return }
            let joined = join(first, second)
            if best == nil || joined.seconds < best!.seconds { best = joined; bestAt = q }
        }
        candidates.forEach(tryAt)
        // The crossing used last time may not suit any more: look again.
        if best == nil && remembered != nil { CrossMap.crossings(a, b, from, to, walking: walking).forEach(tryAt) }
        if let at = bestAt { lastCrossing = (key, at, to) }
        return best
    }

    private func leg(_ region: RegionDb, _ from: LatLon, _ to: LatLon, _ heading: Double?, _ req: [String: Any]) throws -> Route {
        var start: [String: Any] = ["lat": from.lat, "lon": from.lon]
        if let h = heading { start["heading"] = ((Int(h) % 360) + 360) % 360; start["heading_tolerance"] = 60 }
        var r = req
        r["locations"] = [start, ["lat": to.lat, "lon": to.lon]]
        return try parse(try raw(region, r))
    }

    /// Two routes as one: the first's arrival and the second's start, both at the border, go.
    private func join(_ first: Route, _ second: Route) -> Route {
        let arrive: Set<Int> = [4, 5, 6], depart: Set<Int> = [1, 2, 3]
        var head = first.maneuvers
        while head.count > 1 && arrive.contains(head.last!.type) { head.removeLast() }
        var tail = second.maneuvers
        if let f = tail.first, depart.contains(f.type), !head.isEmpty {
            head[head.count - 1].lengthMeters += f.lengthMeters
            tail.removeFirst()
        }
        let offset = first.points.count
        return Route(points: first.points + second.points,
                     maneuvers: head + tail.map { var m = $0; m.shapeIndex += offset; return m },
                     lengthMeters: first.lengthMeters + second.lengthMeters, seconds: first.seconds + second.seconds)
    }

    /// The same Valhalla routing, run by FOSSGIS on the OpenStreetMap servers, for a trip across two maps.
    private func onlineRoute(_ req: [String: Any]) throws -> String {
        var r = URLRequest(url: URL(string: "https://valhalla1.openstreetmap.de/route")!)
        r.httpMethod = "POST"; r.timeoutInterval = 20
        r.setValue("application/json", forHTTPHeaderField: "Content-Type")
        r.setValue("BlindExplorer/\(AppInfo.version) (iOS GPS for blind people; https://github.com/giantpos0-oss/BlindExplorer)", forHTTPHeaderField: "User-Agent")
        r.httpBody = try JSONSerialization.data(withJSONObject: req)
        let sem = DispatchSemaphore(value: 0)
        var out: Result<String, Error> = .failure(RouteError(tr("Couldn't make a route.")))
        URLSession.shared.dataTask(with: r) { data, resp, err in
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            let text = data.flatMap { String(data: $0, encoding: .utf8) } ?? ""
            if let err { out = .failure(err) }
            else if !(200...299).contains(code) { out = .failure(RouteError(self.friendly(text.isEmpty ? "HTTP \(code)" : text))) }
            else { out = .success(text) }
            sem.signal()
        }.resume()
        sem.wait()
        return try out.get()
    }

    /// The route settings, in Valhalla's terms.
    private func costingOptions(_ walking: Bool) -> [String: Any] {
        let s = Settings.shared
        var o: [String: Any] = [:]
        if s.routeType == .SHORTEST { o["shortest"] = true }
        if s.avoidFerries { o["use_ferry"] = 0.0 }
        if walking {
            if s.avoidStairs { o["step_penalty"] = 600 }
            if s.preferSidewalks { o["sidewalk_factor"] = 0.6; o["walkway_factor"] = 0.8 }
            if s.avoidAlleys { o["alley_factor"] = 5.0 }
            if s.preferLitStreets { o["use_lit"] = 1.0 }
        } else {
            if s.avoidHighways { o["use_highways"] = 0.0 }
            if s.avoidTolls { o["use_tolls"] = 0.0 }
        }
        return o
    }

    private func friendly(_ msg: String) -> String {
        if msg.localizedCaseInsensitiveContains("No path could be found") || msg.contains("442") { return tr("No route found between here and there.") }
        if msg.localizedCaseInsensitiveContains("No suitable edges") || msg.contains("171") { return tr("Couldn't find a street or path near the start or the destination.") }
        if msg.localizedCaseInsensitiveContains("exceeds") { return tr("That destination is too far for the offline map.") }
        return tr("Couldn't make a route: %1$s", msg)
    }

    /// Each turn's street named as the offline map names it, the same name live exploration says.
    private func mapNames(_ route: Route) -> Route {
        let pts = route.points
        func norm(_ s: String) -> String {
            tidyStreet(s).lowercased().replacingOccurrences(of: "[^a-z0-9 ]", with: "", options: .regularExpression)
                .replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression).trimmingCharacters(in: .whitespaces)
        }
        let fixed = route.maneuvers.map { m -> Maneuver in
            let names = ([m.street] + m.otherStreets).filter { !$0.isEmpty }
            if names.isEmpty || pts.isEmpty { return m }
            // A point about 20 meters into the new street, and the way it runs there.
            var i = min(max(0, m.shapeIndex), pts.count - 1), walked = 0.0
            while i < pts.count - 1 && walked < 20 { walked += Geo.distance(pts[i], pts[i + 1]); i += 1 }
            let at = pts[i], prev = pts[max(0, i - 1)]
            let bearing: Double? = Geo.distance(prev, at) > 1 ? Geo.bearing(prev, at) : nil
            guard let area = Offline.shared.regionFor(at)?.streetArea(at, radius: 80) else { return m }
            let wanted = Set(names.map(norm))
            guard let match = area.streetCandidates(at, course: bearing).first(where: { c in
                c.distance < 25 && (wanted.contains(norm(c.way.name)) || c.way.ref.split(separator: ";").map { norm(String($0)) }.contains { !$0.isEmpty && wanted.contains($0) })
            }) else { return m }
            let mapName = match.way.name
            if mapName.caseInsensitiveCompare(m.street) == .orderedSame { return m }
            var n = m
            n.street = mapName
            n.otherStreets = names.filter { $0.caseInsensitiveCompare(mapName) != .orderedSame }
            if !m.street.isEmpty {
                n.text = m.text.replacingOccurrences(of: m.street, with: mapName)
                n.verbalBefore = m.verbalBefore.replacingOccurrences(of: m.street, with: mapName)
            }
            return n
        }
        return Route(points: route.points, maneuvers: fixed, lengthMeters: route.lengthMeters, seconds: route.seconds)
    }

    private func parse(_ raw: String) throws -> Route {
        guard let o = try JSONSerialization.jsonObject(with: Data(raw.utf8)) as? [String: Any],
              let trip = o["trip"] as? [String: Any], let legs = trip["legs"] as? [[String: Any]] else {
            throw RouteError(tr("Couldn't make a route."))
        }
        let unit = (trip["units"] as? String) == "kilometers" ? 1000.0 : 1609.344
        var points: [LatLon] = []
        var maneuvers: [Maneuver] = []
        for leg in legs {
            let offset = points.count
            points += Router.decodePolyline6(leg["shape"] as? String ?? "")
            for m in leg["maneuvers"] as? [[String: Any]] ?? [] {
                let type = (m["type"] as? NSNumber)?.intValue ?? 0
                // "Main Street becomes Oak Avenue" is only a name change, not a turn.
                if type == 7 && !maneuvers.isEmpty { continue }
                let text = m["instruction"] as? String ?? ""
                let pre = m["verbal_pre_transition_instruction"] as? String ?? ""
                let names = m["street_names"] as? [String] ?? []
                let sign = m["sign"] as? [String: Any]
                func signText(_ k: String) -> [String] { (sign?[k] as? [[String: Any]] ?? []).compactMap { $0["text"] as? String }.filter { !$0.isEmpty } }
                var toward: [String] = []
                for t in signText("exit_branch_elements") + signText("exit_toward_elements") where !toward.contains(t) { toward.append(t) }
                maneuvers.append(Maneuver(
                    text: text, verbalBefore: pre.isEmpty ? text : pre,
                    verbalAfter: m["verbal_post_transition_instruction"] as? String ?? "",
                    shapeIndex: offset + ((m["begin_shape_index"] as? NSNumber)?.intValue ?? 0),
                    lengthMeters: ((m["length"] as? NSNumber)?.doubleValue ?? 0) * unit, type: type,
                    street: names.first ?? "", otherStreets: Array(names.dropFirst()),
                    exitNumber: signText("exit_number_elements").first ?? "",
                    exitToward: toward.prefix(3).joined(separator: ", ")))
            }
        }
        let summary = trip["summary"] as? [String: Any] ?? [:]
        return Route(points: points, maneuvers: maneuvers, lengthMeters: ((summary["length"] as? NSNumber)?.doubleValue ?? 0) * unit,
                     seconds: (summary["time"] as? NSNumber)?.doubleValue ?? 0)
    }

    /// Valhalla's shape encoding: Google polyline format with six decimal places.
    static func decodePolyline6(_ s: String) -> [LatLon] {
        var out: [LatLon] = []
        let bytes = Array(s.utf8)
        var i = 0, lat: Int64 = 0, lon: Int64 = 0
        while i < bytes.count {
            for k in 0..<2 {
                var shift: Int64 = 0, result: Int64 = 0
                while i < bytes.count {
                    let b = Int64(bytes[i]) - 63; i += 1
                    result |= (b & 0x1f) << shift
                    shift += 5
                    if b < 0x20 { break }
                }
                let d = (result & 1) != 0 ? ~(result >> 1) : (result >> 1)
                if k == 0 { lat += d } else { lon += d }
            }
            out.append(LatLon(Double(lat) / 1e6, Double(lon) / 1e6))
        }
        return out
    }
}

/// Where two neighboring maps meet, for routing from one into the other offline. A road that crosses from one
/// map's area into the next is kept whole in both maps, so near the border both have the same points.
enum CrossMap {
    private static let major: Set<String> = ["motorway", "trunk", "primary", "secondary", "tertiary"]
    private static let big: Set<String> = ["motorway", "trunk", "primary"]

    /// Points on roads both maps have, near where the trip crosses from a into b: the most direct first.
    static func crossings(_ a: RegionDb, _ b: RegionDb, _ from: LatLon, _ to: LatLon, walking: Bool) -> [LatLon] {
        guard let border = borderPoint(a, from, to) else { return [] }
        let tries: [(Double, Set<String>?)] = walking ? [(3_000, nil), (10_000, major)] : [(25_000, major), (75_000, big)]
        for (radius, kinds) in tries {
            let dLat = radius / 110_540, dLon = radius / (111_320 * max(0.01, cos(border.lat * .pi / 180)))
            let inB = Set(b.streetPointsInBox(minLat: border.lat - dLat, minLon: border.lon - dLon, maxLat: border.lat + dLat, maxLon: border.lon + dLon, kinds: kinds))
            if inB.isEmpty { continue }
            var seen = Set<Int64>()
            let shared = a.streetPointsInBox(minLat: border.lat - dLat, minLon: border.lon - dLon, maxLat: border.lat + dLat, maxLon: border.lon + dLon, kinds: kinds)
                .filter { inB.contains($0) && seen.insert($0).inserted }.map(unpack)
            if shared.isEmpty { continue }
            // The ones that add least to the trip, at least 5 km apart so they're different crossings.
            var picked: [LatLon] = []
            for q in shared.sorted(by: { Geo.distance(from, $0) + Geo.distance($0, to) < Geo.distance(from, $1) + Geo.distance($1, to) }) {
                if !picked.contains(where: { Geo.distance($0, q) < 5_000 }) { picked.append(q) }
                if picked.count == 4 { break }
            }
            return picked
        }
        return []
    }

    /// Where the straight line from from to to leaves map a.
    private static func borderPoint(_ a: RegionDb, _ from: LatLon, _ to: LatLon) -> LatLon? {
        func at(_ f: Double) -> LatLon { LatLon(from.lat + (to.lat - from.lat) * f, from.lon + (to.lon - from.lon) * f) }
        func onA(_ f: Double) -> Bool { Offline.shared.regionFor(at(f))?.id == a.id }
        if !onA(0) { return nil }
        var lo = 0.0, hi = 1.0
        for _ in 0..<16 { let mid = (lo + hi) / 2; if onA(mid) { lo = mid } else { hi = mid } }
        return at((lo + hi) / 2)
    }

    private static func unpack(_ k: Int64) -> LatLon { LatLon(Double(Int32(truncatingIfNeeded: k >> 32)) / 1e6, Double(Int32(truncatingIfNeeded: k)) / 1e6) }
}

/// How far a place really is: along the roads by car, or along paths on foot, from the offline routes. One at
/// a time, and remembered for a while.
actor RoadDistance {
    static let shared = RoadDistance()
    private struct Entry { let meters: Double?; let from: LatLon; let at: Date }
    private var cache: [String: Entry] = [:]

    /// Whether distances are by car: your travel mode, or in Automatic, whether you're in a vehicle now.
    @MainActor static func driving() -> Bool {
        switch Settings.shared.travelMode {
        case .MOTORIZED: return true
        case .PEDESTRIAN: return false
        case .AUTOMATIC: return LiveExplorer.shared.inVehicle()
        }
    }

    /// The route distance to p in meters, or nil if there's no route (or no position yet).
    func of(_ p: Place, from here: LatLon, car: Bool) async -> Double? {
        if Geo.distance(here, p.pos) > 400_000 { return nil }
        let key = "\(car ? "c" : "w"):\(p.name):\(String(format: "%.5f:%.5f", p.pos.lat, p.pos.lon))"
        if let e = cache[key], Geo.distance(e.from, here) < 200, Date().timeIntervalSince(e.at) < 600 { return e.meters }
        let meters = try? await Router.shared.route(from: here, to: p.pos, walking: !car, online: false, acrossMaps: false).lengthMeters
        cache[key] = Entry(meters: meters, from: here, at: Date())
        if cache.count > 500 { cache.removeAll() }
        return meters
    }

    /// "12 miles by road", "1.2 miles walking", or the straight line while it isn't known.
    @MainActor static func words(_ road: Double?, _ straight: Double?) -> String? {
        if let road { return Units.words(road) + (driving() ? tr(" by road") : " walking") }
        if let straight { return Units.words(straight) + tr(" in a straight line") }
        return nil
    }
}
