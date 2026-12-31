import Foundation
import Valhalla
import ValhallaConfigModels

/// One instruction on a route: where on the route it happens and what to say.
struct Maneuver {
    let text: String
    /// Said before reaching the turn, e.g. "Turn left onto Main Street."
    let verbalBefore: String
    /// Said just after, e.g. "Continue for 500 feet."
    let verbalAfter: String
    let shapeIndex: Int
    let lengthMeters: Double
    let type: Int
    let street: String
}

struct Route {
    let points: [LatLon]
    let maneuvers: [Maneuver]
    let lengthMeters: Double
    let seconds: Double
}

/// Offline routing with Valhalla, on the phone, using the downloaded maps' routing tiles: the same engine
/// and tiles as the Android app. Walking uses Valhalla's pedestrian costing; motorized uses auto.
final class Router {
    static let shared = Router()
    private var engines: [String: Valhalla] = [:]
    private let lock = NSLock()

    private func engine(for region: RegionDb) throws -> Valhalla {
        if let e = engines[region.id] { return e }
        let tar = Offline.shared.mapsDir.appendingPathComponent("\(region.id).tar")
        guard FileManager.default.fileExists(atPath: tar.path) else {
            throw RouteError(tr("The routing part of the %1$s map is missing. Download the map again.", region.name))
        }
        let e = try Valhalla(try ValhallaConfig(tileExtractTar: tar), configName: "valhalla-\(region.id).json")
        if engines.count >= 2, let old = engines.keys.first { engines[old]?.close(); engines[old] = nil }
        engines[region.id] = e
        return e
    }

    func route(from: LatLon, to: LatLon, walking: Bool, heading: Double? = nil) throws -> Route {
        guard let region = Offline.shared.regionFor(from) else {
            throw RouteError(tr("No offline map covers this spot. Download the map for this area in Settings and help, under Map manager."))
        }
        var start: [String: Any] = ["lat": from.lat, "lon": from.lon]
        if let h = heading { start["heading"] = ((Int(h) % 360) + 360) % 360; start["heading_tolerance"] = 45 }
        let costing = walking ? "pedestrian" : "auto"
        let lang: String = ["es": "es-ES", "ja": "ja-JP", "de": "de-DE", "tr": "tr-TR"][I18n.language] ?? "en-US"
        let req: [String: Any] = [
            "locations": [start, ["lat": to.lat, "lon": to.lon]],
            "costing": costing,
            "units": Settings.shared.metric ? "kilometers" : "miles",
            "directions_options": ["language": lang],
        ]
        let body = String(data: try JSONSerialization.data(withJSONObject: req), encoding: .utf8)!
        lock.lock(); defer { lock.unlock() }
        let raw: String
        do { raw = try engine(for: region).route(rawRequest: body) } catch { throw RouteError(friendly("\(error)")) }
        return try parse(raw)
    }

    private func friendly(_ msg: String) -> String {
        if msg.localizedCaseInsensitiveContains("No path could be found") || msg.contains("442") { return tr("No route found between here and there.") }
        if msg.localizedCaseInsensitiveContains("No suitable edges") || msg.contains("171") { return tr("Couldn't find a street or path near the start or the destination.") }
        return tr("Couldn't make a route.")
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
                let type = m["type"] as? Int ?? 0
                // "Main Street becomes Oak Avenue" is only a name change, not a turn.
                if type == 7 && !maneuvers.isEmpty { continue }
                let text = m["instruction"] as? String ?? ""
                let pre = m["verbal_pre_transition_instruction"] as? String ?? ""
                maneuvers.append(Maneuver(text: text, verbalBefore: pre.isEmpty ? text : pre,
                                          verbalAfter: m["verbal_post_transition_instruction"] as? String ?? "",
                                          shapeIndex: offset + (m["begin_shape_index"] as? Int ?? 0),
                                          lengthMeters: (m["length"] as? Double ?? 0) * unit, type: type,
                                          street: (m["street_names"] as? [String])?.first ?? ""))
            }
        }
        let summary = trip["summary"] as? [String: Any] ?? [:]
        return Route(points: points, maneuvers: maneuvers, lengthMeters: (summary["length"] as? Double ?? 0) * unit,
                     seconds: summary["time"] as? Double ?? 0)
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

struct RouteError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}
