import Foundation

/// What kind of map problem someone is reporting.
enum Problem: String, CaseIterable, Identifiable {
    case PLACE_MISSING, PLACE_WRONG, PLACE_NAME, STREET_NAME, INTERSECTION, ADDRESS, PATH, ROUTE, OTHER
    var id: String { rawValue }
    var label: String {
        switch self {
        case .PLACE_MISSING: return tr("A place is missing")
        case .PLACE_WRONG: return tr("A place is in the wrong spot, closed or gone")
        case .PLACE_NAME: return tr("A place's name or type is wrong")
        case .STREET_NAME: return tr("A street name is wrong")
        case .INTERSECTION: return tr("An intersection is wrong or missing")
        case .ADDRESS: return tr("An address, city or zip code is wrong")
        case .PATH: return tr("A sidewalk, crossing or path is wrong or missing")
        case .ROUTE: return tr("The route was wrong or unsafe")
        case .OTHER: return tr("Something else")
        }
    }
}

/// One report. Kept on the phone until OpenStreetMap accepts it.
struct Report: Identifiable, Equatable {
    var id: Double { created }
    let problem: Problem
    let pos: LatLon
    let details: String
    let placeName: String?
    let placeKey: String?
    /// What BlindExplorer said or showed here, so a mapper knows what the person heard.
    let heard: String?
    var created: Double = Date().timeIntervalSince1970 * 1000
    var noteId: Int64? = nil

    func toJson() -> [String: Any] {
        ["problem": problem.rawValue, "lat": pos.lat, "lon": pos.lon, "details": details, "placeName": placeName ?? "",
         "placeKey": placeKey ?? "", "heard": heard ?? "", "created": created, "noteId": noteId ?? 0]
    }

    static func fromJson(_ o: [String: Any]) -> Report? {
        guard let p = Problem(rawValue: o["problem"] as? String ?? ""), let lat = o["lat"] as? Double, let lon = o["lon"] as? Double else { return nil }
        func s(_ k: String) -> String? { let v = o[k] as? String ?? ""; return v.isEmpty ? nil : v }
        let note = (o["noteId"] as? NSNumber)?.int64Value ?? 0
        return Report(problem: p, pos: LatLon(lat, lon), details: o["details"] as? String ?? "", placeName: s("placeName"),
                      placeKey: s("placeKey"), heard: s("heard"), created: (o["created"] as? NSNumber)?.doubleValue ?? 0, noteId: note > 0 ? note : nil)
    }
}

/// A small JSON list kept in the phone's settings, as Android keeps it in shared preferences.
enum JsonStore {
    static func load(_ key: String) -> [[String: Any]] {
        guard let s = UserDefaults.standard.string(forKey: key), let d = s.data(using: .utf8),
              let arr = try? JSONSerialization.jsonObject(with: d) as? [[String: Any]] else { return [] }
        return arr
    }
    static func save(_ key: String, _ arr: [[String: Any]]) {
        if let d = try? JSONSerialization.data(withJSONObject: arr), let s = String(data: d, encoding: .utf8) { UserDefaults.standard.set(s, forKey: key) }
    }
}

/// Map problem reports. Each becomes a public OpenStreetMap note at the spot, which local volunteer mappers
/// see and fix; the fix reaches BlindExplorer with the next monthly map update. Reports made without internet,
/// or that OpenStreetMap doesn't accept yet, wait and are retried.
@MainActor
final class Reports: ObservableObject {
    static let shared = Reports()
    @Published var items: [Report] = []

    private init() { items = JsonStore.load("reports.list").compactMap(Report.fromJson) }
    private func save() { JsonStore.save("reports.list", items.suffix(200).map { $0.toJson() }) }

    var waiting: Int { items.filter { $0.noteId == nil }.count }

    /// Saves the report and tries to send it. Returns true if OpenStreetMap accepted it now.
    func submit(_ r: Report) async -> Bool { items.append(r); save(); return await send(r) }

    /// Sends every report still waiting. Returns how many went through.
    func sendWaiting() async -> Int {
        var n = 0
        for r in items where r.noteId == nil { if await send(r) { n += 1 } }
        return n
    }

    private func send(_ r: Report) async -> Bool {
        var req = URLRequest(url: URL(string: "https://api.openstreetmap.org/api/0.6/notes.json")!)
        req.httpMethod = "POST"
        req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        req.setValue("BlindExplorer/\(AppInfo.version) (iOS GPS for blind people)", forHTTPHeaderField: "User-Agent")
        var allowed = CharacterSet.alphanumerics; allowed.insert(charactersIn: "-._~")
        let text = Reports.noteText(r).addingPercentEncoding(withAllowedCharacters: allowed) ?? ""
        req.httpBody = "lat=\(r.pos.lat)&lon=\(r.pos.lon)&text=\(text)".data(using: .utf8)
        guard let (data, resp) = try? await URLSession.shared.data(for: req), let h = resp as? HTTPURLResponse, (200...299).contains(h.statusCode),
              let o = try? JSONSerialization.jsonObject(with: data) as? [String: Any], let props = o["properties"] as? [String: Any],
              let id = (props["id"] as? NSNumber)?.int64Value else { return false }
        if let i = items.firstIndex(where: { $0.created == r.created }) { items[i].noteId = id }
        save()
        return true
    }

    /// The note mappers read. Plain words, no links (OpenStreetMap is strict with anonymous notes).
    static func noteText(_ r: Report) -> String {
        var s = r.problem.label + "."
        if !r.details.trimmingCharacters(in: .whitespaces).isEmpty { s += "\n\n" + r.details.trimmingCharacters(in: .whitespaces) }
        if let p = r.placeName {
            s += "\n\nPlace: " + p
            if let k = r.placeKey, k.hasPrefix("osm:") { s += " (OSM \(k.dropFirst(4)))" }
        }
        if let h = r.heard, !h.isEmpty { s += tr("\n\nThe app said: ") + String(h.prefix(300)) }
        s += tr("\n\nReported by a blind person using BlindExplorer, a GPS app for blind people that uses OpenStreetMap ")
        s += tr("to announce streets, intersections and places. Accurate data here helps them travel safely. #BlindExplorer")
        return s
    }

    static func noteLink(_ r: Report) -> String? { r.noteId.map { "https://www.openstreetmap.org/note/\($0)" } }
}

/// A fix someone made on their own phone, used straight away, before the map itself is corrected.
struct MapCorrection: Identifiable, Equatable {
    enum Kind: String { case HIDE_PLACE, RENAME_PLACE, ADD_PLACE, RENAME_STREET }
    var id: Double { created }
    let type: Kind
    let name: String
    let newName: String
    let pos: LatLon
    let placeKey: String?
    var created: Double = Date().timeIntervalSince1970 * 1000

    func spoken() -> String {
        switch type {
        case .HIDE_PLACE: return tr("Hid %1$s", name)
        case .RENAME_PLACE: return tr("Renamed %1$s to %2$s", name, newName)
        case .ADD_PLACE: return tr("Added %1$s", newName)
        case .RENAME_STREET: return tr("Renamed street %1$s to %2$s", name, newName)
        }
    }

    func toJson() -> [String: Any] {
        ["type": type.rawValue, "name": name, "newName": newName, "lat": pos.lat, "lon": pos.lon, "placeKey": placeKey ?? "", "created": created]
    }

    static func fromJson(_ o: [String: Any]) -> MapCorrection? {
        guard let t = Kind(rawValue: o["type"] as? String ?? ""), let lat = o["lat"] as? Double, let lon = o["lon"] as? Double else { return nil }
        let k = o["placeKey"] as? String ?? ""
        return MapCorrection(type: t, name: o["name"] as? String ?? "", newName: o["newName"] as? String ?? "", pos: LatLon(lat, lon),
                             placeKey: k.isEmpty ? nil : k, created: (o["created"] as? NSNumber)?.doubleValue ?? 0)
    }
}

/// Corrections you made: hidden, renamed and added places, and renamed streets.
final class Corrections: ObservableObject {
    static let shared = Corrections()
    @Published private(set) var items: [MapCorrection] = []
    private let lock = NSLock()

    private init() { items = JsonStore.load("corrections.list").compactMap(MapCorrection.fromJson) }

    func add(_ c: MapCorrection) { items.append(c); save() }
    func remove(_ c: MapCorrection) { items.removeAll { $0 == c }; save() }
    private func save() { JsonStore.save("corrections.list", items.map { $0.toJson() }) }

    private func matches(_ c: MapCorrection, _ p: Place) -> Bool {
        (c.placeKey != nil && c.placeKey == p.placeId) || (c.name.caseInsensitiveCompare(p.name) == .orderedSame && Geo.distance(c.pos, p.pos) < 60)
    }

    /// Applies hidden, renamed and added places to a list of places around [center].
    func applyToPlaces(_ list: [Place], center: LatLon?, radius: Double) -> [Place] {
        let items = self.items
        if items.isEmpty { return list }
        var out: [Place] = []
        for p in list {
            if items.contains(where: { $0.type == .HIDE_PLACE && matches($0, p) }) { continue }
            if let rename = items.last(where: { $0.type == .RENAME_PLACE && matches($0, p) }) { var q = p; q.name = rename.newName; out.append(q) }
            else { out.append(p) }
        }
        if let c = center {
            for it in items where it.type == .ADD_PLACE && Geo.distance(c, it.pos) <= radius {
                out.append(Place(name: it.newName, pos: it.pos, address: "", kind: tr("Added by you"), placeId: "mine:\(Int64(it.created))"))
            }
            out.sort { Geo.distance(c, $0.pos) < Geo.distance(c, $1.pos) }
        }
        return out
    }

    /// Places you added whose name matches a search.
    func searchAdded(_ query: String) -> [Place] {
        let q = query.trimmingCharacters(in: .whitespaces)
        return items.filter { $0.type == .ADD_PLACE && $0.newName.localizedCaseInsensitiveContains(q) }
            .map { Place(name: $0.newName, pos: $0.pos, address: "", kind: tr("Added by you"), placeId: "mine:\(Int64($0.created))") }
    }

    var hasStreetRenames: Bool { items.contains { $0.type == .RENAME_STREET } }

    /// A street's name with any rename you made nearby.
    func streetName(_ name: String, near: LatLon) -> String {
        items.last { $0.type == .RENAME_STREET && $0.name.caseInsensitiveCompare(name) == .orderedSame && Geo.distance($0.pos, near) < 2000 }?.newName ?? name
    }
}
