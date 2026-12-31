import Foundation
import SQLite3

/// A place: a business, landmark, address or search result.
struct Place: Identifiable, Hashable {
    var id: String { "\(name)|\(pos.lat)|\(pos.lon)" }
    let name: String
    let pos: LatLon
    var address: String = ""
    var kind: String = ""
}

/// Where a spot is: country down to street address, from the offline map.
struct AreaInfo {
    var country: String?, state: String?, county: String?, city: String?
    var neighborhood: String?, zip: String?, street: String?, address: String?
}

/// One downloaded region's street database, built by tools/build_region.py from OpenStreetMap: the same
/// file the Android app reads. Everything is looked up by ~1 km grid cells, so queries stay fast.
final class RegionDb {
    static let cell = 0.01
    let url: URL
    private var db: OpaquePointer?
    private(set) var meta: [String: String] = [:]
    var id: String { meta["id"] ?? url.deletingPathExtension().lastPathComponent }
    var name: String { meta["name"] ?? id }
    private var minLat = -90.0, minLon = -180.0, maxLat = 90.0, maxLon = 180.0
    var boxSize: Double { (maxLat - minLat) * (maxLon - minLon) }
    private let lock = NSLock()

    init(url: URL) throws {
        self.url = url
        guard sqlite3_open_v2(url.path, &db, SQLITE_OPEN_READONLY | SQLITE_OPEN_NOMUTEX, nil) == SQLITE_OK else {
            throw NSError(domain: "RegionDb", code: 1)
        }
        query("SELECT key, value FROM meta") { s in meta[text(s, 0)] = text(s, 1) }
        minLat = Double(meta["minlat"] ?? "") ?? -90; minLon = Double(meta["minlon"] ?? "") ?? -180
        maxLat = Double(meta["maxlat"] ?? "") ?? 90; maxLon = Double(meta["maxlon"] ?? "") ?? 180
    }

    deinit { sqlite3_close(db) }

    func covers(_ p: LatLon) -> Bool { (minLat...maxLat).contains(p.lat) && (minLon...maxLon).contains(p.lon) }

    // MARK: SQLite helpers

    private func query(_ sql: String, _ bind: [Any] = [], row: (OpaquePointer) -> Void) {
        lock.lock(); defer { lock.unlock() }
        var s: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &s, nil) == SQLITE_OK, let st = s else { return }
        defer { sqlite3_finalize(st) }
        for (i, v) in bind.enumerated() {
            if let d = v as? Double { sqlite3_bind_double(st, Int32(i + 1), d) }
            else if let t = v as? String { sqlite3_bind_text(st, Int32(i + 1), t, -1, unsafeBitCast(-1, to: sqlite3_destructor_type.self)) }
        }
        while sqlite3_step(st) == SQLITE_ROW { row(st) }
    }

    private func text(_ s: OpaquePointer, _ i: Int32) -> String {
        sqlite3_column_text(s, i).map { String(cString: $0) } ?? ""
    }

    private func blob(_ s: OpaquePointer, _ i: Int32) -> Data {
        guard let p = sqlite3_column_blob(s, i) else { return Data() }
        return Data(bytes: p, count: Int(sqlite3_column_bytes(s, i)))
    }

    private lazy var columnsOfStreets: Set<String> = {
        var out = Set<String>()
        query("PRAGMA table_info(streets)") { s in out.insert(text(s, 1)) }
        return out
    }()

    // MARK: Cells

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

    func hasStreetsNear(_ p: LatLon, meters: Double) -> Bool {
        var found = false
        query("SELECT 1 FROM street_cells WHERE cell IN (\(cellList(p, meters))) LIMIT 1") { _ in found = true }
        return found
    }

    /// Streets around p. Junction nodes keep their shared id (0 and up) so streets connect;
    /// other nodes get a unique negative id. Points are packed as little-endian int32 triples:
    /// latitude and longitude in millionths of a degree, then the junction id or -1.
    func streetArea(_ p: LatLon, radius: Double) -> StreetArea {
        var ways: [Way] = []
        var nodes: [Int64: LatLon] = [:]
        var synthetic: Int64 = -1
        let ref = columnsOfStreets.contains("ref") ? "s.ref" : "''"
        query("SELECT s.id, s.name, s.kind, s.geom, \(ref) FROM streets s WHERE s.id IN (SELECT DISTINCT street FROM street_cells WHERE cell IN (\(cellList(p, radius))))") { s in
            let g = blob(s, 3)
            var ids: [Int64] = []
            ids.reserveCapacity(g.count / 12)
            g.withUnsafeBytes { raw in
                var off = 0
                while off + 12 <= raw.count {
                    let lat = Int32(littleEndian: raw.loadUnaligned(fromByteOffset: off, as: Int32.self))
                    let lon = Int32(littleEndian: raw.loadUnaligned(fromByteOffset: off + 4, as: Int32.self))
                    let j = Int32(littleEndian: raw.loadUnaligned(fromByteOffset: off + 8, as: Int32.self))
                    let id: Int64
                    if j >= 0 { id = Int64(j) } else { id = synthetic; synthetic -= 1 }
                    nodes[id] = LatLon(Double(lat) / 1e6, Double(lon) / 1e6)
                    ids.append(id)
                    off += 12
                }
            }
            ways.append(Way(id: sqlite3_column_int64(s, 0), name: text(s, 1), kind: text(s, 2), nodes: ids, ref: text(s, 4)))
        }
        return StreetArea(center: p, radius: radius, ways: ways, nodes: nodes)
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

    // MARK: Areas and addresses

    /// The smallest boundary of each level (country, state, county, city, ...) that p is inside.
    func areasAt(_ p: LatLon) -> [String: String] {
        var found: [String: (String, Double)] = [:]
        query("SELECT level, name, minlat, minlon, maxlat, maxlon, geom FROM areas WHERE minlat <= ? AND maxlat >= ? AND minlon <= ? AND maxlon >= ?",
              [p.lat, p.lat, p.lon, p.lon]) { s in
            guard inside(p, blob(s, 6)) else { return }
            let level = text(s, 0)
            let size = (sqlite3_column_double(s, 4) - sqlite3_column_double(s, 2)) * (sqlite3_column_double(s, 5) - sqlite3_column_double(s, 3))
            if found[level].map({ size < $0.1 }) ?? true { found[level] = (text(s, 1), size) }
        }
        return found.mapValues { $0.0 }
    }

    /// Even-odd point-in-polygon over every ring of the packed geometry.
    private func inside(_ p: LatLon, _ g: Data) -> Bool {
        var result = false
        g.withUnsafeBytes { raw in
            var off = 0
            func int() -> Int32 { defer { off += 4 }; return Int32(littleEndian: raw.loadUnaligned(fromByteOffset: off, as: Int32.self)) }
            guard raw.count >= 4 else { return }
            let rings = int()
            for _ in 0..<max(0, rings) {
                guard off + 4 <= raw.count else { return }
                let n = int()
                if n == 0 { continue }
                guard off + Int(n) * 8 <= raw.count else { return }
                var py = Double(int()) / 1e6, px = Double(int()) / 1e6
                for _ in 1..<Int(n) {
                    let cy = Double(int()) / 1e6, cx = Double(int()) / 1e6
                    if (cy > p.lat) != (py > p.lat) && p.lon < (px - cx) * (p.lat - cy) / (py - cy) + cx { result.toggle() }
                    py = cy; px = cx
                }
            }
        }
        return result
    }

    /// The nearest mapped house within maxMeters: its address, city and postcode. A house on [street] wins.
    func nearestAddress(_ p: LatLon, maxMeters: Double = 50, street: String? = nil) -> (String, String?, String?)? {
        var best: (String, String?, String?)?
        var bestD = maxMeters
        let numberAfter = id.hasPrefix("de-") || id.hasPrefix("tr-")
        query("SELECT number, street, city, postcode, lat, lon FROM addresses WHERE cell IN (\(cellList(p, maxMeters)))") { s in
            var d = Geo.distance(p, LatLon(sqlite3_column_double(s, 4), sqlite3_column_double(s, 5)))
            let st = text(s, 1)
            if let street, st.caseInsensitiveCompare(street) != .orderedSame { d += 25 }
            if d < bestD {
                bestD = d
                let num = text(s, 0)
                let city = text(s, 2), zip = text(s, 3)
                best = (numberAfter ? "\(st) \(num)" : "\(num) \(st)", city.isEmpty ? nil : city, zip.isEmpty ? nil : zip)
            }
        }
        return best
    }

    // MARK: Search

    /// "123 Main St" finds the house; anything else matches place names and kinds. Nearest to [near] first.
    func search(_ query: String, near: LatLon?) -> [Place] {
        let q = query.trimmingCharacters(in: .whitespaces)
        var out: [Place] = []
        let numberAfter = id.hasPrefix("de-") || id.hasPrefix("tr-")
        func house(_ n: String, _ st: String) -> String { numberAfter ? "\(st) \(n)" : "\(n) \(st)" }
        if q.range(of: #"^\d+[A-Za-z]?\s+.+$"#, options: .regularExpression) != nil {
            let parts = q.split(separator: " ", maxSplits: 1).map(String.init)
            let street = parts[1].components(separatedBy: ",")[0].trimmingCharacters(in: .whitespaces)
            self.query("SELECT number, street, city, postcode, lat, lon FROM addresses WHERE number = ? AND street LIKE ? LIMIT 50",
                       [parts[0], streetPattern(street)]) { s in
                let line = [house(text(s, 0), text(s, 1)), text(s, 2), text(s, 3)].filter { !$0.isEmpty }.joined(separator: ", ")
                out.append(Place(name: house(text(s, 0), text(s, 1)), pos: LatLon(sqlite3_column_double(s, 4), sqlite3_column_double(s, 5)),
                                 address: line, kind: tr("Address")))
            }
        }
        let like = "%" + q.replacingOccurrences(of: "%", with: "").replacingOccurrences(of: "'", with: "") + "%"
        var order = ""
        if let n = near {
            let k = pow(cos(n.lat * .pi / 180), 2)
            order = " ORDER BY (lat - \(n.lat)) * (lat - \(n.lat)) + (lon - \(n.lon)) * (lon - \(n.lon)) * \(k)"
        }
        let plain = "REPLACE(name, char(39), '')"
        self.query("SELECT name, kind, lat, lon, address FROM pois WHERE \(plain) LIKE ? OR kind LIKE ?\(order) LIMIT 200", [like, like]) { s in
            out.append(Place(name: text(s, 0), pos: LatLon(sqlite3_column_double(s, 2), sqlite3_column_double(s, 3)), address: text(s, 4), kind: text(s, 1)))
        }
        if let n = near { out.sort { Geo.distance(n, $0.pos) < Geo.distance(n, $1.pos) } }
        var seen = Set<String>()
        return Array(out.filter { seen.insert($0.id).inserted }.prefix(50))
    }

    /// "Main St" matches Main Street, "Oak Ave" Oak Avenue, and so on.
    private func streetPattern(_ s: String) -> String {
        s.lowercased().split(separator: " ").map { w -> String in
            switch w.trimmingCharacters(in: CharacterSet(charactersIn: ".")) {
            case "st", "street": return "st%"
            case "ave", "av", "avenue": return "av%"
            case "rd", "road": return "r%d"
            case "dr", "drive": return "dr%"
            case "ln", "lane": return "l%n%"
            case "blvd", "boulevard": return "b%l%v%d"
            case "ct", "court": return "c%t"
            default: return String(w)
            }
        }.joined(separator: " ") + "%"
    }
}
