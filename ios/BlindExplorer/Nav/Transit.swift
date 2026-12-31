import Foundation

/// A stop along a transit ride.
struct Stop { let name: String; let pos: LatLon }

/// One part of a transit trip: a walk, or a ride on one bus or train.
final class TransitLeg {
    let walking: Bool, from: Stop, to: Stop, instruction: String, lineName: String
    /// Stops the vehicle calls at between boarding and getting off.
    let between: [Stop]
    var boarded = false, stopsPassed = 0, warned = false
    init(walking: Bool, from: Stop, to: Stop, instruction: String, lineName: String = "", between: [Stop] = []) {
        self.walking = walking; self.from = from; self.to = to; self.instruction = instruction; self.lineName = lineName; self.between = between
    }
}

final class TransitTrip { let legs: [TransitLeg]; let summary: String; var index = 0
    init(legs: [TransitLeg], summary: String) { self.legs = legs; self.summary = summary } }

/// Public transit trips from Transitous (transitous.org), a free community service built on open timetables
/// (GTFS) and OpenStreetMap. Needs internet; walking parts are guided offline.
enum Transit {
    private static let base = "https://api.transitous.org/api"

    /// A trip by bus or train with walking at each end, as long as walkMinutes at most.
    static func plan(from: LatLon, to: LatLon, walkMinutes: Int = 15) async throws -> TransitTrip? {
        let walk = min(60, max(5, walkMinutes)) * 60
        let q = "fromPlace=\(from.lat),\(from.lon)&toPlace=\(to.lat),\(to.lon)&detailedTransfers=false&maxItineraries=3&maxPreTransitTime=\(walk)&maxPostTransitTime=\(walk)"
        let json: [String: Any]
        do { json = try await get("\(base)/v6/plan?\(q)") } catch is NotFound { json = try await get("\(base)/v5/plan?\(q)") }
        guard let its = json["itineraries"] as? [[String: Any]], !its.isEmpty else { return nil }
        // The first itinerary that actually uses transit; otherwise the first one (walking only).
        let chosen = its.first { ($0["legs"] as? [[String: Any]] ?? []).contains { ($0["mode"] as? String) != "WALK" } } ?? its[0]
        return parse(chosen)
    }

    private static func parse(_ itin: [String: Any]) -> TransitTrip {
        var out: [TransitLeg] = []
        for l in itin["legs"] as? [[String: Any]] ?? [] {
            let mode = l["mode"] as? String ?? ""
            let fromO = l["from"] as? [String: Any] ?? [:]
            let from = stop(fromO), to = stop(l["to"] as? [String: Any] ?? [:])
            if mode == "WALK" {
                let dist = (l["distance"] as? NSNumber).map { ", " + Units.words($0.doubleValue) } ?? ""
                out.append(TransitLeg(walking: true, from: from, to: to, instruction: tr("Walk to %1$s%2$s.", to.name, dist)))
            } else {
                let vehicle: String
                switch mode {
                case "BUS", "COACH": vehicle = "bus"
                case "TRAM": vehicle = "streetcar"
                case "SUBWAY", "METRO": vehicle = "subway"
                case "FERRY": vehicle = "ferry"
                case "RAIL", "REGIONAL_RAIL", "SUBURBAN", "REGIONAL_FAST_RAIL", "HIGHSPEED_RAIL", "LONG_DISTANCE", "NIGHT_RAIL": vehicle = "train"
                default: vehicle = "transit"
                }
                let short = [l["routeShortName"], l["displayName"], l["routeLongName"]].compactMap { $0 as? String }.first { !$0.isEmpty } ?? ""
                let lineName = "\(vehicle) \(short)".trimmingCharacters(in: .whitespaces)
                let headsign = l["headsign"] as? String ?? ""
                let between = (l["intermediateStops"] as? [[String: Any]] ?? []).map(stop)
                var text = tr("At %1$s, take the %2$s", from.name, lineName)
                if !headsign.isEmpty { text += " toward \(headsign)" }
                if let d = time(l["startTime"] as? String) { text += tr(", leaving at %1$s", d) }
                if let track = fromO["track"] as? String, !track.isEmpty { text += tr(" from track %1$s", track) }
                let rides = between.count + 1
                text += tr(". Ride %1$s and get off at %2$s.", rides == 1 ? tr("1 stop") : tr("%1$s stops", rides), to.name)
                out.append(TransitLeg(walking: false, from: from, to: to, instruction: text, lineName: lineName, between: between))
            }
        }
        let minutes = ((itin["duration"] as? NSNumber)?.intValue ?? 0) / 60
        let rides = out.filter { !$0.walking }.count
        let transfers = (itin["transfers"] as? NSNumber)?.intValue ?? 0
        var summary = "about " + (minutes >= 60 ? "\(minutes / 60) hours \(minutes % 60) minutes" : "\(minutes) minutes")
        summary += rides == 0 ? tr(", walking only.") : rides == 1 ? tr(", 1 ride.") : tr(", %1$s rides with %2$s transfers.", rides, transfers)
        if let t = time(itin["endTime"] as? String) { summary += tr(" Arriving at %1$s.", t) }
        return TransitTrip(legs: out, summary: summary)
    }

    private static func stop(_ o: [String: Any]) -> Stop {
        let name = (o["name"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? tr("the stop")
        return Stop(name: name, pos: LatLon((o["lat"] as? NSNumber)?.doubleValue ?? 0, (o["lon"] as? NSNumber)?.doubleValue ?? 0))
    }

    private static func time(_ iso: String?) -> String? {
        guard let iso else { return nil }
        let p = ISO8601DateFormatter(); p.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        guard let d = p.date(from: iso) ?? ISO8601DateFormatter().date(from: iso) else { return nil }
        let f = DateFormatter(); f.locale = Locale(identifier: "en_US"); f.dateFormat = "h:mm a"
        return f.string(from: d)
    }

    private struct NotFound: Error {}

    private static func get(_ url: String) async throws -> [String: Any] {
        var r = URLRequest(url: URL(string: url)!)
        r.timeoutInterval = 30
        // Transitous asks every app to identify itself with a way to reach the developer.
        r.setValue("BlindExplorer/\(AppInfo.version) (iOS; https://github.com/giantpos0-oss/BlindExplorer)", forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await URLSession.shared.data(for: r)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code == 404 { throw NotFound() }
        if !(200...299).contains(code) { throw RouteError(tr("The transit service didn't answer (error %1$s). Try again in a moment.", code)) }
        return (try JSONSerialization.jsonObject(with: data) as? [String: Any]) ?? [:]
    }
}
