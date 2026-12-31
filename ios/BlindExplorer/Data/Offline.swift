import Foundation

/// BlindExplorer's offline map: every downloaded region, opened once and kept open.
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

    var installed: [RegionDb] { lock.lock(); defer { lock.unlock() }; return regions }

    /// The downloaded region with streets at p. Of the maps whose box contains p, the one whose nearest
    /// street is closest wins; else the smallest box with streets within a kilometre; else the smallest box.
    func regionFor(_ p: LatLon) -> RegionDb? {
        let covering = installed.filter { $0.covers(p) }.sorted { $0.boxSize < $1.boxSize }
        if covering.count <= 1 { return covering.first }
        let key = Int64(floor(p.lat * 500)) * 1_000_000 + Int64(floor(p.lon * 500))
        lock.lock(); if let r = picked[key] { lock.unlock(); return r }; lock.unlock()
        let near = covering.map { ($0, $0.nearestStreetMeters(p, maxMeters: 400)) }
        let r = near.filter { $0.1 != nil }.min { $0.1! < $1.1! }?.0
            ?? covering.first { $0.hasStreetsNear(p, meters: 1000) } ?? covering.first
        lock.lock(); if picked.count > 5000 { picked.removeAll() }; picked[key] = r; lock.unlock()
        return r
    }

    /// Searches every downloaded map, the one you're in first, nearest first.
    func search(_ q: String, near: LatLon?) -> [Place] {
        let here = near.flatMap { regionFor($0) }
        let ordered = (here.map { [$0] } ?? []) + installed.filter { $0 !== here }
        var all = ordered.flatMap { $0.search(q, near: near) }
        if let n = near { all.sort { Geo.distance(n, $0.pos) < Geo.distance(n, $1.pos) } }
        return Array(all.prefix(50))
    }

    func streets(_ p: LatLon, radius: Double) -> StreetArea? { regionFor(p)?.streetArea(p, radius: radius) }

    /// Where p is, from boundaries, the nearest address and the nearest street.
    func areaInfo(_ p: LatLon, course: Double? = nil) -> AreaInfo? {
        guard let r = regionFor(p) else { return nil }
        let areas = r.areasAt(p)
        let street = r.streetArea(p, radius: 150).nearestStreet(p, course: course).flatMap { $0.1 < 30 ? $0.0.name : nil }
        let addr = r.nearestAddress(p, maxMeters: 50, street: street)
        return AreaInfo(country: areas["country"], state: areas["state"], county: areas["county"],
                        city: areas["city"] ?? addr?.1 ?? areas["cdp"], neighborhood: areas["neighborhood"] ?? areas["cdp"],
                        zip: areas["zip"] ?? addr?.2, street: street, address: addr?.0)
    }
}

/// Street areas from the offline map, kept while you're in them.
actor StreetMap {
    static let shared = StreetMap()
    private var cache: [StreetArea] = []

    func around(_ p: LatLon, radius: Double = 600) -> StreetArea? {
        if let a = cache.first(where: { $0.covers(p, margin: 150) && $0.radius >= radius - 1 }) { return a }
        guard let area = Offline.shared.streets(p, radius: radius) else { return nil }
        cache.insert(area, at: 0)
        if cache.count > 6 { cache.removeLast() }
        return area
    }

    func clear() { cache.removeAll() }
}
