import Foundation

struct NoMapForHere: LocalizedError {
    var errorDescription: String? { tr("No offline map covers this spot. Download the map for this area in Settings and help, under Map manager.") }
}

/// BlindExplorer's offline map: every downloaded region, opened once and kept open. All lookups run off
/// the main thread. A port of the Android Offline object.
final class Offline {
    static let shared = Offline()
    private var regions: [RegionDb] = []
    private var picked: [Int64: RegionDb?] = [:]
    private let lock = NSLock()

    let mapsDir: URL = {
        let d = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("maps")
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        // Maps are large and can be downloaded again: keep them out of iCloud backups.
        var u = d; var v = URLResourceValues(); v.isExcludedFromBackup = true; try? u.setResourceValues(v)
        return d
    }()

    private init() { reload() }

    func reload() {
        lock.lock(); defer { lock.unlock() }
        regions = ((try? FileManager.default.contentsOfDirectory(at: mapsDir, includingPropertiesForKeys: nil)) ?? [])
            .filter { $0.pathExtension == "db" }
            .compactMap { try? RegionDb(url: $0) }
        picked.removeAll()
    }

    func close(_ id: String) {
        lock.lock(); defer { lock.unlock() }
        regions.removeAll { $0.id == id }
        picked.removeAll()
    }

    var installed: [RegionDb] { lock.lock(); defer { lock.unlock() }; return regions }

    /// [place] with its phone number, website and opening hours from the offline map, if it doesn't carry them.
    func withContact(_ place: Place) -> Place {
        if place.hasContact { return place }
        guard let found = regionFor(place.pos)?.lookup(place) else { return place }
        var p = place; p.phone = found.phone; p.website = found.website; p.hours = found.hours
        return p
    }

    /// The downloaded region that has streets at p. Map boxes overlap, so of the regions whose box contains
    /// p, the one whose nearest street is closest wins, the smallest box on a tie; if none has a street within
    /// 400 m, the smallest box with streets within a kilometre, then the smallest box.
    func regionFor(_ p: LatLon) -> RegionDb? {
        let covering = installed.filter { $0.covers(p) }.sorted { $0.boxSize < $1.boxSize }
        if covering.count <= 1 { return covering.first }
        let key = Int64(floor(p.lat * 500)) * 1_000_000 + Int64(floor(p.lon * 500))
        lock.lock(); if let r = picked[key] { lock.unlock(); return r }; lock.unlock()
        let near = covering.map { ($0, $0.nearestStreetMeters(p, maxMeters: 400)) }
        var r: RegionDb?
        if let best = near.filter({ $0.1 != nil }).min(by: { $0.1! < $1.1! }) {
            r = near.first { $0.1 != nil && $0.1! <= best.1! + 10 }?.0
        }
        r = r ?? covering.first { $0.hasStreetsNear(p, meters: 1000) } ?? covering.first
        lock.lock(); if picked.count > 5000 { picked.removeAll() }; picked[key] = r; lock.unlock()
        return r
    }

    func hasMapFor(_ p: LatLon) -> Bool { regionFor(p) != nil }

    func streets(_ p: LatLon, radius: Double) -> StreetArea? {
        guard let area = regionFor(p)?.streetArea(p, radius: radius) else { return nil }
        let c = Corrections.shared
        if !c.hasStreetRenames { return area }
        // Street names you corrected on your phone take effect straight away.
        let ways = area.ways.map { w -> Way in
            let at = w.nodes.lazy.compactMap { area.nodes[$0] }.first ?? p
            return Way(id: w.id, name: c.streetName(w.name, near: at), kind: w.kind, nodes: w.nodes, ref: w.ref)
        }
        return StreetArea(center: area.center, radius: area.radius, ways: ways, nodes: area.nodes)
    }

    func pois(_ p: LatLon, radius: Double) throws -> [Place] {
        guard let r = regionFor(p) else { throw NoMapForHere() }
        return Corrections.shared.applyToPlaces(r.pois(p, radius: radius), center: p, radius: radius)
    }

    /// Searches every downloaded map, nearest to [near] first, so a place in the next state turns up too.
    /// "Home Depot in Newington", "Home Depot, Newington NH" or "Home Depot near Portsmouth" searches in that town.
    func search(_ query: String, near: LatLon?) throws -> [Place] {
        let list = installed
        if list.isEmpty { throw NoMapForHere() }
        let q = Offline.tidyQuery(query.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression))
        if let r = inTown(q, list) { return r }
        if let r = trailingTown(q, list) { return r }
        let here = near.flatMap { regionFor($0) }
        let ordered = (here.map { [$0] } ?? []) + list.filter { $0 !== here }
        let found = ordered.flatMap { $0.search(q, near: near) } + Corrections.shared.searchAdded(q)
        var result = Corrections.shared.applyToPlaces(found, center: nil, radius: 0)
        if let n = near { result.sort { Geo.distance(n, $0.pos) < Geo.distance(n, $1.pos) } }
        var seen = Set<String>()
        result = Array(result.filter { seen.insert($0.placeId ?? "\($0.name)|\($0.pos)").inserted }.prefix(50))
        if !result.isEmpty { return result }
        // Just a town, like "Portsmouth New Hampshire": its middle.
        if let t = townPlace(q, list) { return [t] }
        return result
    }

    private static let usStates = ["alabama", "alaska", "arizona", "arkansas", "california", "colorado", "connecticut", "delaware",
        "florida", "georgia", "hawaii", "idaho", "illinois", "indiana", "iowa", "kansas", "kentucky", "louisiana", "maine", "maryland",
        "massachusetts", "michigan", "minnesota", "mississippi", "missouri", "montana", "nebraska", "nevada", "new hampshire",
        "new jersey", "new mexico", "new york", "north carolina", "north dakota", "ohio", "oklahoma", "oregon", "pennsylvania",
        "rhode island", "south carolina", "south dakota", "tennessee", "texas", "utah", "vermont", "virginia", "washington",
        "west virginia", "wisconsin", "wyoming", "district of columbia", "puerto rico", "england", "scotland", "wales"]
    private static let usStateCodes: Set<String> = ["al", "ak", "az", "ar", "ca", "co", "ct", "de", "dc", "fl", "ga", "hi", "id", "il", "in", "ia", "ks",
        "ky", "la", "me", "md", "ma", "mi", "mn", "ms", "mo", "mt", "ne", "nv", "nh", "nj", "nm", "ny", "nc", "nd", "oh", "ok", "or",
        "pa", "ri", "sc", "sd", "tn", "tx", "ut", "vt", "va", "wa", "wv", "wi", "wy", "pr"]
    private static let stateWords = #"\s*,?\s+(?:"# + usStates.joined(separator: "|") + ")$"

    /// Without a trailing zip code, state or country, like 03903, Maine, NH or USA, and stray commas.
    static func tidyQuery(_ query: String) -> String {
        func trimEnd(_ s: String) -> String { s.trimmingCharacters(in: CharacterSet(charactersIn: ",. ")) }
        var q = trimEnd(query.trimmingCharacters(in: .whitespaces))
        for _ in 0..<4 {
            let before = q
            q = q.replacingOccurrences(of: #"[,\s]+\d{5}(?:-\d{4})?$"#, with: "", options: .regularExpression)
            q = q.replacingOccurrences(of: #"[,\s]+(?:usa|u\.s\.a\.?|united states|us|uk|united kingdom)$"#, with: "", options: [.regularExpression, .caseInsensitive])
            q = q.replacingOccurrences(of: stateWords, with: "", options: [.regularExpression, .caseInsensitive])
            // A two-letter state code only counts after a comma or in capitals, so "Main Dr" stays a street.
            if let r = q.range(of: #"[,\s]+([A-Za-z]{2})$"#, options: .regularExpression) {
                let code = String(q[r].suffix(2))
                if usStateCodes.contains(code.lowercased()) && q.count > 4 && (q[r].contains(",") || code == code.uppercased()) { q = String(q[..<r.lowerBound]) }
            }
            q = trimEnd(q)
            if q == before { return q }
        }
        return q
    }

    /// The places matching [what] in the town with bounds [b], nearest its middle first.
    private func searchIn(_ what: String, _ b: [Double], _ list: [RegionDb]) -> [Place] {
        let center = LatLon((b[0] + b[2]) / 2, (b[1] + b[3]) / 2)
        let pad = 0.03
        var found: [Place] = []
        for r in list {
            for p in r.search(what, near: center) {
                let la = p.pos.lat, lo = p.pos.lon
                if la >= b[0] - pad && la <= b[2] + pad && lo >= b[1] - pad && lo <= b[3] + pad { found.append(p) }
            }
        }
        let fixed = Corrections.shared.applyToPlaces(found, center: nil, radius: 0)
        let sorted = fixed.sorted { (x: Place, y: Place) -> Bool in Geo.distance(center, x.pos) < Geo.distance(center, y.pos) }
        var seen = Set<String>()
        var out: [Place] = []
        for p in sorted where seen.insert(p.placeId ?? "\(p.name)|\(p.pos.lat)|\(p.pos.lon)").inserted { out.append(p); if out.count == 50 { break } }
        return out
    }

    private func boundsOf(_ town: String, _ list: [RegionDb]) -> [Double]? { list.lazy.compactMap { $0.townBounds(town) }.first }

    /// "X in Town", "X near Town" or "X, Town": the place searched for in that town, if a map has the town.
    private func inTown(_ query: String, _ list: [RegionDb]) -> [Place]? {
        guard let re = try? NSRegularExpression(pattern: #"^(.+?)(?:\s*,\s*|\s+(?:in|near|at)\s+)(.+)$"#, options: .caseInsensitive),
              let m = re.firstMatch(in: query, range: NSRange(query.startIndex..., in: query)),
              let r1 = Range(m.range(at: 1), in: query), let r2 = Range(m.range(at: 2), in: query) else { return nil }
        let what = query[r1].trimmingCharacters(in: .whitespaces)
        let town = Offline.tidyQuery(String(query[r2]))
        guard !what.isEmpty, !town.isEmpty, let b = boundsOf(town, list) else { return nil }
        let r = searchIn(what, b, list)
        return r.isEmpty ? nil : r
    }

    /// "Home Depot Newington" or "12 Elm Street Kittery": the last one to three words, if a map has a town by that name.
    private func trailingTown(_ query: String, _ list: [RegionDb]) -> [Place]? {
        let words = query.split(whereSeparator: \.isWhitespace).map(String.init)
        for k in stride(from: 3, through: 1, by: -1) {
            if words.count <= k { continue }
            let what = words.dropLast(k).joined(separator: " ")
            if what.allSatisfy(\.isNumber) { continue }
            guard let b = boundsOf(words.suffix(k).joined(separator: " "), list) else { continue }
            let found = searchIn(what, b, list)
            if !found.isEmpty { return found }
        }
        return nil
    }

    /// A town on its own, as a place at its middle.
    private func townPlace(_ query: String, _ list: [RegionDb]) -> Place? {
        guard let b = boundsOf(query, list) else { return nil }
        return Place(name: query.split(separator: " ").map { $0.prefix(1).uppercased() + $0.dropFirst() }.joined(separator: " "),
                     pos: LatLon((b[0] + b[2]) / 2, (b[1] + b[3]) / 2), address: "", kind: tr("City or town"))
    }

    /// The street of the house you're standing at, if there's one within [maxMeters].
    func addressStreetAt(_ p: LatLon, maxMeters: Double) -> String? { regionFor(p)?.nearestAddressStreet(p, maxMeters: maxMeters) }

    /// Where p is, from boundaries, the nearest address and the nearest street.
    func areaInfo(_ p: LatLon, streetsHere: StreetArea? = nil, course: Double? = nil) -> AreaInfo? {
        guard let r = regionFor(p) else { return nil }
        let areas = r.areasAt(p)
        let area = streetsHere ?? r.streetArea(p, radius: 150)
        // Standing still at a house: the street that house is on, if it's close by, over a nearer back street.
        let homeStreet: String? = {
            guard course == nil, let h = r.nearestAddressStreet(p, maxMeters: 20) else { return nil }
            return area.streetCandidates(p, course: course).contains { $0.way.name.caseInsensitiveCompare(h) == .orderedSame && $0.distance < 60 } ? h : nil
        }()
        let street = homeStreet ?? area.nearestStreet(p, course: course).flatMap { $0.1 < 30 ? $0.0.name : nil }
        // A mapped house close by wins; otherwise the house number is worked out from the street's ranges.
        let addr = r.nearestAddress(p, maxMeters: 50, street: street)
        let est = addr == nil ? r.estimateAddress(p, street: street) : nil
        let zip = areas["zip"] ?? addr?.2 ?? est?.zip
        return AreaInfo(country: areas["country"], state: areas["state"], county: areas["county"],
                        // Outside any city's limits, the city your mail goes to.
                        city: areas["city"] ?? zip.flatMap { r.mailingCity($0) } ?? addr?.1 ?? areas["cdp"],
                        neighborhood: areas["neighborhood"] ?? areas["cdp"], zip: zip, street: street,
                        address: addr?.0 ?? est.map { r.house(String($0.number), $0.street) }, addressEstimated: addr == nil && est != nil)
    }
}

/// Street areas from the offline map, kept while you're in them.
actor StreetMap {
    static let shared = StreetMap()
    private var cache: [StreetArea] = []

    /// The cached area covering p, or loads one. Nil when no downloaded map covers p.
    func around(_ p: LatLon, radius: Double = 600) -> StreetArea? {
        if let a = cache.first(where: { $0.covers(p, margin: 150) && $0.radius >= radius - 1 }) { return a }
        guard let area = Offline.shared.streets(p, radius: radius) else { return nil }
        cache.insert(area, at: 0)
        if cache.count > 6 { cache.removeLast() }
        return area
    }

    /// Forget cached streets, after maps are added or removed.
    func clear() { cache.removeAll() }
}
