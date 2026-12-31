import Foundation

/// Where an address or place is, looked up online, for when nothing on your downloaded maps matches. It uses
/// Photon, an OpenStreetMap search run by Komoot: only the words you typed (and roughly where you are, so
/// nearby matches come first) are sent, and only when your maps found nothing.
enum OnlineLookup {
    struct Found { let label: String; let pos: LatLon; let street: String?; let number: String?; let city: String? }

    static func find(_ query: String, near: LatLon?) async -> Found? {
        var c = URLComponents(string: "https://photon.komoot.io/api/")!
        c.queryItems = [URLQueryItem(name: "q", value: query), URLQueryItem(name: "limit", value: "1"), URLQueryItem(name: "lang", value: "en")]
        if let n = near {
            c.queryItems! += [URLQueryItem(name: "lat", value: String(format: "%.3f", n.lat)), URLQueryItem(name: "lon", value: String(format: "%.3f", n.lon))]
        }
        var req = URLRequest(url: c.url!, timeoutInterval: 8)
        req.setValue("BlindExplorer/\(AppInfo.version) (iOS GPS for blind people; https://github.com/giantpos0-oss/BlindExplorer)", forHTTPHeaderField: "User-Agent")
        guard let (data, _) = try? await URLSession.shared.data(for: req),
              let o = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let f = (o["features"] as? [[String: Any]])?.first,
              let xy = (f["geometry"] as? [String: Any])?["coordinates"] as? [Double], xy.count == 2,
              let p = f["properties"] as? [String: Any] else { return nil }
        func s(_ k: String) -> String? { let v = p[k] as? String ?? ""; return v.isEmpty ? nil : v }
        let number = s("housenumber")
        let street = s("street") ?? (number == nil ? nil : s("name"))
        let city = s("city") ?? s("town") ?? s("village") ?? s("county")
        let first: String?
        if let n = number, let st = street { first = "\(n) \(st)" } else { first = s("name") ?? street }
        guard let f1 = first else { return nil }
        let label = [f1, city == f1 ? nil : city, s("state")].compactMap { $0 }.joined(separator: ", ")
        return Found(label: label, pos: LatLon(xy[1], xy[0]), street: street, number: number, city: city)
    }
}

/// The app's version, for User-Agent headers and the Help tab.
enum AppInfo {
    static var version: String { Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0.0" }
    static var build: String { Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "1" }
}
