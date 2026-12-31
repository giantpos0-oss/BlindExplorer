import Foundation
import SQLite3

/// A place: a business, landmark, address, favorite or search result.
struct Place: Identifiable, Hashable, Codable {
    var id: String { placeId ?? "\(name)|\(pos.lat)|\(pos.lon)" }
    var name: String
    var pos: LatLon
    var address: String = ""
    var kind: String = ""
    var placeId: String? = nil
    /// Phone number, website and opening hours (OpenStreetMap's opening_hours form), when the map has them.
    var phone: String = ""
    var website: String = ""
    var hours: String = ""
    var hasContact: Bool { !phone.isEmpty || !website.isEmpty || !hours.isEmpty }

    func toJson() -> [String: Any] {
        ["name": name, "lat": pos.lat, "lon": pos.lon, "address": address, "kind": kind, "placeId": placeId ?? "",
         "phone": phone, "website": website, "hours": hours]
    }

    static func fromJson(_ o: [String: Any]) -> Place? {
        guard let name = o["name"] as? String, let lat = (o["lat"] as? NSNumber)?.doubleValue, let lon = (o["lon"] as? NSNumber)?.doubleValue else { return nil }
        let pid = o["placeId"] as? String ?? ""
        return Place(name: name, pos: LatLon(lat, lon), address: o["address"] as? String ?? "", kind: o["kind"] as? String ?? "",
                     placeId: pid.isEmpty ? nil : pid, phone: o["phone"] as? String ?? "", website: o["website"] as? String ?? "",
                     hours: o["hours"] as? String ?? "")
    }
}

/// Where a spot is: country down to street address, from the offline map.
struct AreaInfo {
    var country: String?, state: String?, county: String?, city: String?
    var neighborhood: String?, zip: String?, street: String?, address: String?
    /// True when [address] is estimated from the street's house number ranges, not a mapped house.
    var addressEstimated = false
}

/// One downloaded region's street database, built by tools/build_region.py from OpenStreetMap: the same
/// file the Android app reads. Everything is looked up by ~1 km grid cells, so queries stay fast even for a
/// whole state. A line-for-line port of the Android RegionDb.
final class RegionDb {
    static let cell = 0.01
    let url: URL
    private var db: OpaquePointer?
    private(set) var meta: [String: String] = [:]
    var id: String { meta["id"] ?? url.deletingPathExtension().lastPathComponent }
    var name: String { meta["name"] ?? id }
    private var minLat = -90.0, minLon = -180.0, maxLat = 90.0, maxLon = 180.0
    var boxSize: Double { (maxLat - minLat) * (maxLon - minLon) }
    private let lock = NSRecursiveLock()

    init(url: URL) throws {
        self.url = url
        guard sqlite3_open_v2(url.path, &db, SQLITE_OPEN_READONLY | SQLITE_OPEN_FULLMUTEX, nil) == SQLITE_OK else {
            throw NSError(domain: "RegionDb", code: 1)
        }
        query("SELECT key, value FROM meta") { s in meta[text(s, 0)] = text(s, 1) }
        minLat = Double(meta["minlat"] ?? "") ?? -90; minLon = Double(meta["minlon"] ?? "") ?? -180
        maxLat = Double(meta["maxlat"] ?? "") ?? 90; maxLon = Double(meta["maxlon"] ?? "") ?? 180
    }

    deinit { sqlite3_close(db) }

    func covers(_ p: LatLon) -> Bool { (minLat...maxLat).contains(p.lat) && (minLon...maxLon).contains(p.lon) }

    // MARK: SQLite helpers

    func query(_ sql: String, _ bind: [Any] = [], row: (OpaquePointer) -> Void) {
        lock.lock(); defer { lock.unlock() }
        var s: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &s, nil) == SQLITE_OK, let st = s else { return }
        defer { sqlite3_finalize(st) }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        for (i, v) in bind.enumerated() {
            if let d = v as? Double { sqlite3_bind_double(st, Int32(i + 1), d) }
            else if let n = v as? Int { sqlite3_bind_int64(st, Int32(i + 1), Int64(n)) }
            else if let t = v as? String { sqlite3_bind_text(st, Int32(i + 1), t, -1, transient) }
        }
        while sqlite3_step(st) == SQLITE_ROW { row(st) }
    }

    func text(_ s: OpaquePointer, _ i: Int32) -> String { sqlite3_column_text(s, i).map { String(cString: $0) } ?? "" }
    func optText(_ s: OpaquePointer, _ i: Int32) -> String? { sqlite3_column_type(s, i) == SQLITE_NULL ? nil : text(s, i) }
    func optInt(_ s: OpaquePointer, _ i: Int32) -> Int? { sqlite3_column_type(s, i) == SQLITE_NULL ? nil : Int(sqlite3_column_int64(s, i)) }
    func dbl(_ s: OpaquePointer, _ i: Int32) -> Double { sqlite3_column_double(s, i) }
    func blob(_ s: OpaquePointer, _ i: Int32) -> Data {
        guard let p = sqlite3_column_blob(s, i) else { return Data() }
        return Data(bytes: p, count: Int(sqlite3_column_bytes(s, i)))
    }

    private func columns(_ table: String) -> Set<String> {
        var out = Set<String>()
        query("PRAGMA table_info(\(table))") { s in out.insert(text(s, 1)) }
        return out
    }
    private func hasTable(_ name: String) -> Bool {
        var f = false
        query("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", [name]) { _ in f = true }
        return f
    }
    private lazy var hasRef = columns("streets").contains("ref")
    private lazy var hasContact = columns("pois").contains("hours")
    private lazy var hasRanges = hasTable("ranges")
    private lazy var hasSignals = hasTable("signals")
    private lazy var hasZipCity = hasTable("zip_city")
    private lazy var hasExits = hasTable("exits")

    /// Little-endian int32 values from a packed geometry blob.
    static func ints(_ d: Data) -> [Int32] {
        d.withUnsafeBytes { raw in
            (0..<(raw.count / 4)).map { Int32(littleEndian: raw.loadUnaligned(fromByteOffset: $0 * 4, as: Int32.self)) }
        }
    }

    // MARK: Cells

    static func cellOf(_ lat: Double, _ lon: Double) -> Int64 { Int64((lat + 90) / cell) * 100000 + Int64((lon + 180) / cell) }

    /// Every cell within [meters] of p.
    static func cellsAround(_ p: LatLon, meters: Double) -> [Int64] {
        let dLat = meters / 110_540.0
        let dLon = meters / (111_320.0 * max(0.01, cos(p.lat * .pi / 180)))
        let latLo = Int64((p.lat - dLat + 90) / cell), latHi = Int64((p.lat + dLat + 90) / cell)
        let lonLo = Int64((p.lon - dLon + 180) / cell), lonHi = Int64((p.lon + dLon + 180) / cell)
        var out: [Int64] = []
        for a in latLo...latHi { for o in lonLo...lonHi { out.append(a * 100000 + o) } }
        return out
    }

    private func cellList(_ p: LatLon, _ meters: Double) -> String {
        RegionDb.cellsAround(p, meters: meters).map(String.init).joined(separator: ",")
    }

    // MARK: Streets

    /// Whether this map has any street within [meters] of p.
    func hasStreetsNear(_ p: LatLon, meters: Double) -> Bool {
        var found = false
        query("SELECT 1 FROM street_cells WHERE cell IN (\(cellList(p, meters))) LIMIT 1") { _ in found = true }
        return found
    }

    /// How far the nearest street in this map is from p, if there's one within maxMeters.
    func nearestStreetMeters(_ p: LatLon, maxMeters: Double) -> Double? {
        guard hasStreetsNear(p, meters: maxMeters) else { return nil }
        let a = streetArea(p, radius: maxMeters)
        var best = Double.greatestFiniteMagnitude
        for w in a.ways {
            let pts = w.nodes.compactMap { a.nodes[$0] }
            if pts.count == 1 { best = min(best, Geo.distance(p, pts[0])) }
            for i in 0..<max(0, pts.count - 1) { best = min(best, Geo.distanceToSegment(p, pts[i], pts[i + 1])) }
        }
        return best <= maxMeters ? best : nil
    }

    /// Every point of the streets of these [kinds] (all named streets when nil) with any part in the box,
    /// packed as latitude and longitude in millionths of a degree: the same point has the same value in every
    /// map, so two maps share a road where their points match.
    func streetPointsInBox(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double, kinds: Set<String>?) -> [Int64] {
        let latLo = Int64((minLat + 90) / RegionDb.cell), latHi = Int64((maxLat + 90) / RegionDb.cell)
        let lonLo = Int64((minLon + 180) / RegionDb.cell), lonHi = Int64((maxLon + 180) / RegionDb.cell)
        let rows = (latLo...latHi).map { "cell BETWEEN \($0 * 100000 + lonLo) AND \($0 * 100000 + lonHi)" }.joined(separator: " OR ")
        let kindFilter = kinds.map { k in " AND s.kind IN (" + k.map { "'\($0)'" }.joined(separator: ",") + ")" } ?? ""
        var out: [Int64] = []
        query("SELECT s.geom FROM streets s WHERE s.id IN (SELECT DISTINCT street FROM street_cells WHERE \(rows))\(kindFilter)") { s in
            let v = RegionDb.ints(blob(s, 0))
            var i = 0
            while i + 2 < v.count { out.append((Int64(v[i]) << 32) | (Int64(v[i + 1]) & 0xffffffff)); i += 3 }
        }
        return out
    }

    /// Streets around p. Junction nodes keep their shared id (0 and up) so streets connect;
    /// other nodes get a unique negative id.
    func streetArea(_ p: LatLon, radius: Double) -> StreetArea {
        var ways: [Way] = []
        var nodes: [Int64: LatLon] = [:]
        var synthetic: Int64 = -1
        query("SELECT s.id, s.name, s.kind, s.geom, \(hasRef ? "s.ref" : "''") FROM streets s WHERE s.id IN (SELECT DISTINCT street FROM street_cells WHERE cell IN (\(cellList(p, radius))))") { s in
            let v = RegionDb.ints(blob(s, 3))
            var ids: [Int64] = []
            ids.reserveCapacity(v.count / 3)
            var i = 0
            while i + 2 < v.count {
                let id: Int64
                if v[i + 2] >= 0 { id = Int64(v[i + 2]) } else { id = synthetic; synthetic -= 1 }
                nodes[id] = LatLon(Double(v[i]) / 1e6, Double(v[i + 1]) / 1e6)
                ids.append(id)
                i += 3
            }
            ways.append(Way(id: sqlite3_column_int64(s, 0), name: text(s, 1), kind: text(s, 2), nodes: ids, ref: text(s, 4)))
        }
        return StreetArea(center: p, radius: radius, ways: ways, nodes: nodes)
    }

    /// Whether the map has a traffic light within [meters] of p. Maps built before December 2026 have none.
    func hasSignal(_ p: LatLon, meters: Double = 30) -> Bool {
        guard hasSignals else { return false }
        var found = false
        query("SELECT lat, lon FROM signals WHERE cell IN (\(cellList(p, meters)))") { s in
            if Geo.distance(p, LatLon(dbl(s, 0), dbl(s, 1))) <= meters { found = true }
        }
        return found
    }

    /// A highway exit: its number, name and where it goes, and the way its ramp leaves.
    struct Exit { let pos: LatLon; let number: String; let name: String; let destination: String; let bearing: Double }

    /// Highway exits within [meters] of p: maps built from late December 2026 on have them.
    func exits(_ p: LatLon, meters: Double) -> [Exit] {
        guard hasExits else { return [] }
        var out: [Exit] = []
        query("SELECT lat, lon, number, name, destination, bearing FROM exits WHERE cell IN (\(cellList(p, meters)))") { s in
            let pos = LatLon(dbl(s, 0), dbl(s, 1))
            if Geo.distance(p, pos) <= meters { out.append(Exit(pos: pos, number: text(s, 2), name: text(s, 3), destination: text(s, 4), bearing: dbl(s, 5))) }
        }
        return out
    }

    // MARK: Places

    private var poiCols: String { "id, name, kind, lat, lon, address, osm" + (hasContact ? ", phone, website, hours" : "") }

    /// In Germany and Turkey the house number comes after the street, like Leopoldstraße 12.
    var numberAfterStreet: Bool { id.hasPrefix("de-") || id.hasPrefix("tr-") }

    /// A house address the local way: 1200 Main Street, or Leopoldstraße 12 in Germany.
    func house(_ number: String, _ street: String) -> String { numberAfterStreet ? "\(street) \(number)" : "\(number) \(street)" }

    /// A place's address the local way, whichever order the map has it in.
    private func localAddress(_ a: String?) -> String {
        let s = (a ?? "").trimmingCharacters(in: .whitespaces)
        guard numberAfterStreet, let re = try? NSRegularExpression(pattern: #"^(\d+[A-Za-z]?(?:-\d+[A-Za-z]?)?)\s+([^,]+)(.*)$"#),
              let m = re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) else { return s }
        func g(_ i: Int) -> String { Range(m.range(at: i), in: s).map { String(s[$0]) } ?? "" }
        return "\(g(2).trimmingCharacters(in: .whitespaces)) \(g(1))\(g(3))"
    }

    private func placeAt(_ s: OpaquePointer) -> Place {
        Place(name: text(s, 1), pos: LatLon(dbl(s, 3), dbl(s, 4)), address: localAddress(optText(s, 5)), kind: text(s, 2),
              placeId: placeKey(optText(s, 6), sqlite3_column_int64(s, 0)),
              phone: hasContact ? text(s, 7) : "", website: hasContact ? text(s, 8) : "", hours: hasContact ? text(s, 9) : "")
    }

    /// Named places within [radius] meters, nearest first.
    func pois(_ p: LatLon, radius: Double) -> [Place] {
        var out: [(Place, Double)] = []
        query("SELECT \(poiCols) FROM pois WHERE cell IN (\(cellList(p, radius)))") { s in
            let place = placeAt(s)
            let d = Geo.distance(p, place.pos)
            if d <= radius { out.append((place, d)) }
        }
        return out.sorted { $0.1 < $1.1 }.map(\.0)
    }

    /// The map's own record for [place] (the same name within about 80 meters), for its phone, website and hours.
    func lookup(_ place: Place) -> Place? {
        guard hasContact else { return nil }
        let key = RegionDb.lettersAndDigits(place.name)
        if key.isEmpty { return nil }
        var best: Place?; var bestD = 80.0
        query("SELECT \(poiCols) FROM pois WHERE cell IN (\(cellList(place.pos, 80)))") { s in
            let p = placeAt(s)
            let d = Geo.distance(place.pos, p.pos)
            if d < bestD && RegionDb.lettersAndDigits(p.name) == key { best = p; bestD = d }
        }
        return best
    }

    static func lettersAndDigits(_ s: String) -> String { String(s.lowercased().unicodeScalars.filter { CharacterSet.alphanumerics.contains($0) }.map(Character.init)) }

    /// "osm:node/123" when the map knows the OpenStreetMap object, so reports can point at it.
    private func placeKey(_ osm: String?, _ rowId: Int64) -> String { (osm ?? "").isEmpty ? "treker:\(id):\(rowId)" : "osm:\(osm!)" }

    // MARK: Addresses

    /// The nearest house address within maxMeters. An address on the street you're on wins over a slightly
    /// closer one around the corner. Returns the address, its city and its zip code.
    func nearestAddress(_ p: LatLon, maxMeters: Double = 50, street: String? = nil) -> (String, String?, String?)? {
        var best: (String, String?, String?)?
        var bestD = maxMeters
        query("SELECT number, street, city, postcode, lat, lon FROM addresses WHERE cell IN (\(cellList(p, maxMeters)))") { s in
            var d = Geo.distance(p, LatLon(dbl(s, 4), dbl(s, 5)))
            // A house on the street you're on wins over a closer one on the next street, like across a back fence.
            if let street, tidyStreet(text(s, 1)).caseInsensitiveCompare(street) != .orderedSame { d += 25 }
            if d < bestD {
                bestD = d
                let city = text(s, 2), zip = text(s, 3)
                best = (house(text(s, 0), tidyStreet(text(s, 1))), city.isEmpty ? nil : city, zip.isEmpty ? nil : zip)
            }
        }
        return best
    }

    /// The street of the nearest mapped house within maxMeters, with no preference for any street.
    func nearestAddressStreet(_ p: LatLon, maxMeters: Double) -> String? {
        var best: String?; var bestD = maxMeters
        query("SELECT street, lat, lon FROM addresses WHERE cell IN (\(cellList(p, maxMeters)))") { s in
            let d = Geo.distance(p, LatLon(dbl(s, 1), dbl(s, 2)))
            if d < bestD { bestD = d; best = tidyStreet(text(s, 0)) }
        }
        return best
    }

    /// The city a zip code's mail goes to, for places outside any city's limits.
    func mailingCity(_ zip: String) -> String? {
        guard hasZipCity else { return nil }
        var c: String?
        query("SELECT city FROM zip_city WHERE zip = ?", [String(zip.prefix(5))]) { s in c = text(s, 0) }
        return c
    }

    /// A house number worked out from the Census address ranges: the number, street and zip code.
    struct Estimate { let number: Int; let street: String; let zip: String? }

    private static func points(_ d: Data) -> [LatLon] {
        let v = ints(d)
        return stride(from: 0, to: v.count - 1, by: 2).map { LatLon(Double(v[$0]) / 1e6, Double(v[$0 + 1]) / 1e6) }
    }

    /// Your house number, estimated from where you are along the street and which side of it you're on,
    /// using the Census Bureau's house number ranges. A range on [street] wins over a slightly closer one.
    func estimateAddress(_ p: LatLon, street: String?, maxMeters: Double = 60) -> Estimate? {
        guard hasRanges else { return nil }
        var best: Estimate?; var bestScore = Double.greatestFiniteMagnitude
        query("SELECT street, lfrom, lto, rfrom, rto, zipl, zipr, geom FROM ranges WHERE id IN (SELECT DISTINCT range FROM range_cells WHERE cell IN (\(cellList(p, maxMeters))))") { s in
            let pts = RegionDb.points(blob(s, 7))
            guard pts.count >= 2 else { return }
            var lengths: [Double] = []
            for i in 0..<(pts.count - 1) { lengths.append(Geo.distance(pts[i], pts[i + 1])) }
            let total: Double = lengths.reduce(0, +)
            var segBest = -1, dBest = Double.greatestFiniteMagnitude
            for i in 0..<(pts.count - 1) { let d = Geo.distanceToSegment(p, pts[i], pts[i + 1]); if d < dBest { dBest = d; segBest = i } }
            guard dBest <= maxMeters, total > 0, let name = optText(s, 0) else { return }
            let onStreet: Bool = street.map { name.caseInsensitiveCompare($0) == .orderedSame } ?? false
            let score: Double = dBest - (onStreet ? 25.0 : 0.0)
            guard score < bestScore else { return }
            let a = pts[segBest], bb = pts[segBest + 1]
            let t = Geo.projectT(p, a, bb)
            let before: Double = lengths.prefix(segBest).reduce(0, +)
            let along: Double = (before + t * lengths[segBest]) / total
            // Which side: left or right of the line's direction (flat-earth cross product).
            let k = cos(p.lat * .pi / 180)
            let c1: Double = (bb.lon - a.lon) * k * (p.lat - a.lat)
            let c2: Double = (bb.lat - a.lat) * (p.lon - a.lon) * k
            let left = c1 - c2 > 0
            var from = optInt(s, left ? 1 : 3), to = optInt(s, left ? 2 : 4)
            if from == nil || to == nil { from = optInt(s, left ? 3 : 1); to = optInt(s, left ? 4 : 2) }
            guard let f = from, let tt = to else { return }
            let exact: Double = Double(f) + along * Double(tt - f)
            var n = Int(exact.rounded())
            if (n - f) % 2 != 0 { n += tt >= f ? 1 : -1 } // same odd or even as that side
            let zip = text(s, left ? 5 : 6)
            bestScore = score
            best = Estimate(number: n, street: name, zip: zip.isEmpty ? nil : zip)
        }
        return best
    }

    // MARK: Areas

    /// The bounds (south, west, north, east) of a city, town, neighborhood or county called [name], the
    /// smallest if there are several, for searches like "Home Depot in Newington".
    func townBounds(_ name: String) -> [Double]? {
        let n = name.trimmingCharacters(in: .whitespaces)
        guard n.count >= 3 else { return nil }
        var best: [Double]?; var bestSize = Double.greatestFiniteMagnitude
        let skip: Set<String> = ["country", "state", "zip"]
        query("SELECT level, minlat, minlon, maxlat, maxlon FROM areas WHERE name = ? COLLATE NOCASE OR name LIKE ? COLLATE NOCASE", [n, "\(n) %"]) { s in
            if skip.contains(text(s, 0)) { return }
            let b = [dbl(s, 1), dbl(s, 2), dbl(s, 3), dbl(s, 4)]
            let size = (b[2] - b[0]) * (b[3] - b[1])
            if size < bestSize { best = b; bestSize = size }
        }
        let key = RegionDb.townKey(n)
        if best == nil && n.count >= 4 {
            // Spelled a little differently, like Elliot or Elliott for Eliot.
            query("SELECT level, name, minlat, minlon, maxlat, maxlon FROM areas WHERE name LIKE ? COLLATE NOCASE", [String(n.prefix(1)) + "%"]) { s in
                if skip.contains(text(s, 0)) || RegionDb.townKey(text(s, 1)) != key { return }
                let b = [dbl(s, 2), dbl(s, 3), dbl(s, 4), dbl(s, 5)]
                let size = (b[2] - b[0]) * (b[3] - b[1])
                if size < bestSize { best = b; bestSize = size }
            }
        }
        guard hasZipCity, key.count >= 3 else { return best }
        // The zip codes whose mail goes to the town.
        var zips: [String] = []
        query("SELECT zip, city FROM zip_city WHERE city LIKE ? COLLATE NOCASE", [String(n.prefix(1)) + "%"]) { s in
            if RegionDb.townKey(text(s, 1)) == key { zips.append(text(s, 0)) }
        }
        guard !zips.isEmpty else { return best }
        query("SELECT MIN(minlat), MIN(minlon), MAX(maxlat), MAX(maxlon) FROM areas WHERE level = 'zip' AND name IN (\(zips.map { _ in "?" }.joined(separator: ",")))", zips) { s in
            guard sqlite3_column_type(s, 0) != SQLITE_NULL else { return }
            let z = [dbl(s, 0), dbl(s, 1), dbl(s, 2), dbl(s, 3)]
            if let b = best { best = [min(b[0], z[0]), min(b[1], z[1]), max(b[2], z[2]), max(b[3], z[3])] } else { best = z }
        }
        return best
    }

    static func townKey(_ s: String) -> String {
        collapseDoubles(String(s.lowercased().filter(\.isLetter)))
    }

    static func collapseDoubles(_ s: String) -> String {
        var out = ""
        for ch in s where out.last != ch { out.append(ch) }
        return out
    }

    /// Country, state, county, city, neighborhood and zip areas containing p, smallest wins per level.
    func areasAt(_ p: LatLon) -> [String: String] {
        var found: [String: (String, Double)] = [:]
        query("SELECT level, name, minlat, minlon, maxlat, maxlon, geom FROM areas WHERE minlat <= ? AND maxlat >= ? AND minlon <= ? AND maxlon >= ?",
              [p.lat, p.lat, p.lon, p.lon]) { s in
            guard RegionDb.inside(p, blob(s, 6)) else { return }
            let level = text(s, 0)
            let size = (dbl(s, 4) - dbl(s, 2)) * (dbl(s, 5) - dbl(s, 3))
            if found[level].map({ size < $0.1 }) ?? true { found[level] = (text(s, 1), size) }
        }
        return found.mapValues(\.0)
    }

    /// Even-odd point-in-polygon over every ring of the packed geometry.
    static func inside(_ p: LatLon, _ g: Data) -> Bool {
        let v = ints(g)
        guard !v.isEmpty else { return false }
        var result = false, i = 1
        for _ in 0..<max(0, Int(v[0])) {
            guard i < v.count else { break }
            let n = Int(v[i]); i += 1
            if n == 0 { continue }
            guard i + n * 2 <= v.count else { break }
            var py = Double(v[i]) / 1e6, px = Double(v[i + 1]) / 1e6; i += 2
            for _ in 1..<n {
                let cy = Double(v[i]) / 1e6, cx = Double(v[i + 1]) / 1e6; i += 2
                if (cy > p.lat) != (py > p.lat) && p.lon < (px - cx) * (p.lat - cy) / (py - cy) + cx { result.toggle() }
                py = cy; px = cx
            }
        }
        return result
    }

    // MARK: Search

    /// Search by name, address or street. "123 Main St" finds the house; "Main Street" the street;
    /// anything else matches place names. Nearest to [near] first.
    func search(_ query: String, near: LatLon?) -> [Place] {
        let q = query.trimmingCharacters(in: .whitespaces)
        var out: [Place] = []
        func regex(_ pattern: String) -> [String]? {
            guard let re = try? NSRegularExpression(pattern: pattern), let m = re.firstMatch(in: q, range: NSRange(q.startIndex..., in: q)) else { return nil }
            return (0..<m.numberOfRanges).map { Range(m.range(at: $0), in: q).map { String(q[$0]) } ?? "" }
        }
        // 123 Main St, or the German way, Leopoldstraße 12.
        let number = regex(#"^(\d+[A-Za-z]?)\s+(.+)$"#)
        let after = number == nil && numberAfterStreet ? regex(#"^([^,\d][^,]*?)\s+(\d+[A-Za-z]?)\s*(,.*)?$"#) : nil
        func addAddresses(_ sql: String, _ args: [Any]) {
            self.query(sql, args) { s in
                let h = house(text(s, 0), text(s, 1))
                let line = [h, text(s, 2), text(s, 3)].filter { !$0.isEmpty }.joined(separator: ", ")
                out.append(Place(name: h, pos: LatLon(dbl(s, 4), dbl(s, 5)), address: line, kind: tr("Address")))
            }
        }
        if number != nil || after != nil {
            let num = number?[1] ?? after![2]
            let streetPart = (number?[2] ?? after![1]).components(separatedBy: ",")[0].trimmingCharacters(in: .whitespaces)
            let pattern = streetPattern(streetPart)
            addAddresses("SELECT number, street, city, postcode, lat, lon FROM addresses WHERE number = ? AND street LIKE ? LIMIT 50", [num, pattern])
            let digits = Int(num.filter(\.isNumber))
            // No mapped house, or none near where we're looking: estimate it from the Census ranges.
            let noneNear = near != nil && !out.contains { Geo.distance(near!, $0.pos) < 15000 }
            if (out.isEmpty || noneNear), let d = digits { out += rangeAddresses(d, pattern, near: near) }
            if out.isEmpty {
                // Spelled a little differently: the house on the closest-sounding streets.
                for name in soundAlikeStreets(streetPart) {
                    addAddresses("SELECT number, street, city, postcode, lat, lon FROM addresses WHERE number = ? AND street = ? LIMIT 20", [num, name])
                    if !out.contains(where: { $0.name.hasSuffix(name) }), let d = digits { out += rangeAddresses(d, name, near: near) }
                }
            }
            if out.isEmpty {
                // No exact house: offer the street itself.
                for var st in streets(pattern, limit: 10) { st.kind = tr("Street, house %1$s not found", num); out.append(st) }
            }
        }
        // Apostrophes, periods and dashes don't matter: "mcdonalds" finds McDonald's.
        let cleaned = q.replacingOccurrences(of: "%", with: "").replacingOccurrences(of: "_", with: "\\_")
            .replacingOccurrences(of: #"['’.\-]"#, with: "", options: .regularExpression)
        let like = "%\(cleaned)%"
        let plain = "REPLACE(REPLACE(REPLACE(REPLACE(name, '''', ''), '’', ''), '.', ''), '-', '')"
        var order = ""
        if let n = near {
            let k = pow(cos(n.lat * .pi / 180), 2)
            order = " ORDER BY (lat - \(n.lat)) * (lat - \(n.lat)) + (lon - \(n.lon)) * (lon - \(n.lon)) * \(k)"
        }
        self.query("SELECT \(poiCols) FROM pois WHERE \(plain) LIKE ? ESCAPE '\\' OR kind LIKE ? ESCAPE '\\'\(order) LIMIT 400", [like, like]) { s in
            out.append(placeAt(s))
        }
        if number == nil {
            out += streets(streetPattern(q), limit: 10)
            if out.isEmpty { for name in soundAlikeStreets(q) { out += streets(name, limit: 1) } }
        }
        if let n = near { out.sort { Geo.distance(n, $0.pos) < Geo.distance(n, $1.pos) } }
        var seen = Set<String>()
        return Array(out.filter { seen.insert($0.id).inserted }.prefix(50))
    }

    /// Where house [number] on a street matching [pattern] is, from the Census house number ranges.
    private func rangeAddresses(_ number: Int, _ pattern: String, near: LatLon? = nil) -> [Place] {
        guard hasRanges else { return [] }
        var out: [Place] = []
        let n = String(number)
        query("SELECT street, lfrom, lto, rfrom, rto, zipl, zipr, geom FROM ranges WHERE street LIKE ? AND ((MIN(lfrom, lto) <= ? AND MAX(lfrom, lto) >= ?) OR (MIN(rfrom, rto) <= ? AND MAX(rfrom, rto) >= ?)) LIMIT 500",
              [pattern, n, n, n, n]) { s in
            let pts = RegionDb.points(blob(s, 7))
            guard pts.count >= 2 else { return }
            let left: Bool = {
                guard let a = optInt(s, 1), let b = optInt(s, 2) else { return false }
                return (min(a, b)...max(a, b)).contains(number)
            }()
            guard let from = optInt(s, left ? 1 : 3), let to = optInt(s, left ? 2 : 4), let street = optText(s, 0) else { return }
            let t = to == from ? 0.5 : min(1, max(0, Double(number - from) / Double(to - from)))
            let pos = RegionDb.pointAlong(pts, t)
            let zipText = text(s, left ? 5 : 6)
            let zip: String? = zipText.isEmpty ? nil : zipText
            let line = [house(n, street), zip.flatMap { mailingCity($0) }, zip].compactMap { $0 }.joined(separator: ", ")
            out.append(Place(name: house(n, street), pos: pos, address: line, kind: tr("Address")))
        }
        var seen = Set<String>()
        let unique = out.filter { seen.insert("\($0.name)|\(Int($0.pos.lat * 200))|\(Int($0.pos.lon * 200))").inserted }
        return Array(unique.sorted { a, b in near.map { Geo.distance($0, a.pos) < Geo.distance($0, b.pos) } ?? false }.prefix(40))
    }

    static func pointAlong(_ pts: [LatLon], _ t: Double) -> LatLon {
        let lengths = (0..<(pts.count - 1)).map { Geo.distance(pts[$0], pts[$0 + 1]) }
        var want = lengths.reduce(0, +) * t
        for i in lengths.indices {
            if want <= lengths[i] || i == lengths.count - 1 {
                let f = lengths[i] > 0 ? min(1, max(0, want / lengths[i])) : 0
                return LatLon(pts[i].lat + (pts[i + 1].lat - pts[i].lat) * f, pts[i].lon + (pts[i + 1].lon - pts[i].lon) * f)
            }
            want -= lengths[i]
        }
        return pts.last!
    }

    /// "Main St" also matches "Main Street": common abbreviations become wildcards.
    func streetPattern(_ s: String) -> String {
        s.lowercased().split(whereSeparator: \.isWhitespace).map { w -> String in
            switch w.trimmingCharacters(in: CharacterSet(charactersIn: ".")) {
            case "st", "street": return "st%"
            case "ave", "av", "avenue": return "av%"
            case "rd", "road": return "r%d"
            case "dr", "drive": return "dr%"
            case "blvd", "boulevard": return "b%l%v%d"
            case "ln", "lane": return "l%n%"
            case "ct", "court": return "c%t"
            case "pl", "place": return "pl%"
            case "hwy", "highway": return "h%w%y"
            case "n", "north": return "n%"
            case "s", "south": return "s%"
            case "e", "east": return "e%"
            case "w", "west": return "w%"
            default: return String(w)
            }
        }.joined(separator: " ") + "%"
    }

    static let streetTypes: Set<String> = ["st", "street", "ave", "av", "avenue", "rd", "road", "dr", "drive", "blvd", "boulevard", "ln", "lane",
        "ct", "court", "pl", "place", "hwy", "highway", "way", "cir", "circle", "trl", "trail", "pkwy", "parkway", "ter", "terrace", "loop"]

    /// Street names that sound like [typed], for names people have only heard: Ashly for Ashley. Closest first, at most three.
    func soundAlikeStreets(_ typed: String) -> [String] {
        let words = typed.lowercased().components(separatedBy: CharacterSet(charactersIn: " ,")).filter { !$0.isEmpty }
        guard !words.isEmpty else { return [] }
        let last = words.last!.trimmingCharacters(in: CharacterSet(charactersIn: "."))
        let type: String? = RegionDb.streetTypes.contains(last) ? last : nil
        let core = (type != nil ? Array(words.dropLast()) : words).joined(separator: " ")
        let key = soundKey(core)
        guard key.count >= 3 else { return [] }
        var pattern = String(core.prefix(1)) + "%"
        if let t = type { pattern += " " + streetPattern(t).trimmingCharacters(in: CharacterSet(charactersIn: "%")) + "%" }
        var seen: [String: Int] = [:]
        query("SELECT DISTINCT name FROM streets WHERE name LIKE ? LIMIT 20000", [pattern]) { s in
            let name = text(s, 0)
            let nw = name.lowercased().split(separator: " ").map(String.init)
            let nameCore = (type != nil && nw.count > 1 ? Array(nw.dropLast()) : nw).joined(separator: " ")
            let d = editDistance(key, soundKey(nameCore))
            if d <= (key.count <= 5 ? 1 : 2) { seen[name] = d }
        }
        return seen.sorted { $0.value < $1.value }.prefix(3).map(\.key)
    }

    private func streets(_ pattern: String, limit: Int) -> [Place] {
        var out: [Place] = []
        query("SELECT name, geom FROM streets WHERE name LIKE ? GROUP BY name LIMIT ?", [pattern, limit]) { s in
            let v = RegionDb.ints(blob(s, 1))
            let n = v.count / 3
            guard n > 0 else { return }
            let i = (n / 2) * 3
            out.append(Place(name: text(s, 0), pos: LatLon(Double(v[i]) / 1e6, Double(v[i + 1]) / 1e6), address: "", kind: tr("Street")))
        }
        return out
    }
}

private let keepCaps: Set<String> = ["FM", "RM", "CR", "SH", "US", "IH", "NE", "NW", "SE", "SW", "II", "III", "IV", "PR", "SR"]

/// Address files sometimes shout ("MAIN Street"); a screen reader would spell that out, so say it normally.
func tidyStreet(_ name: String) -> String {
    let words = name.trimmingCharacters(in: .whitespaces).split(whereSeparator: \.isWhitespace).map(String.init)
    let shouting = words.filter { w in w.count > 1 && w.contains(where: \.isLetter) && w == w.uppercased() }.count
    if shouting * 2 < words.count { return name }
    return words.map { w in
        (w.contains(where: \.isNumber) || keepCaps.contains(w.uppercased())) ? w : w.lowercased().capitalized
    }.joined(separator: " ")
}

/// How a name sounds, roughly: letters only, doubled letters once, and endings that sound the same made the same.
func soundKey(_ s: String) -> String {
    var k = String(s.lowercased().filter { $0.isLetter || $0 == " " }).replacingOccurrences(of: "ph", with: "f").replacingOccurrences(of: "ck", with: "k")
    k = k.split(separator: " ").map { $0.replacingOccurrences(of: "(ey|ie|ee|i)$", with: "y", options: .regularExpression) }.joined(separator: " ")
    return RegionDb.collapseDoubles(k)
}

/// Letters to change, add or remove to turn a into b.
func editDistance(_ a: String, _ b: String) -> Int {
    let a = Array(a), b = Array(b)
    if abs(a.count - b.count) > 2 { return 99 }
    var prev = Array(0...b.count)
    for i in 1...max(1, a.count) where !a.isEmpty {
        var cur = [Int](repeating: 0, count: b.count + 1); cur[0] = i
        for j in stride(from: 1, through: b.count, by: 1) {
            cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (a[i - 1] == b[j - 1] ? 0 : 1))
        }
        prev = cur
    }
    return prev[b.count]
}
