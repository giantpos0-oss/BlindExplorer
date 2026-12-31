import Foundation
import CoreLocation

/// A point on the earth.
struct LatLon: Hashable, Codable {
    var lat: Double
    var lon: Double
    init(_ lat: Double, _ lon: Double) { self.lat = lat; self.lon = lon }
    init(_ c: CLLocationCoordinate2D) { lat = c.latitude; lon = c.longitude }
}

enum Geo {
    private static let R = 6_371_000.0
    private static func rad(_ d: Double) -> Double { d * .pi / 180 }
    private static func deg(_ r: Double) -> Double { r * 180 / .pi }

    /// Distance in meters.
    static func distance(_ a: LatLon, _ b: LatLon) -> Double {
        let dLat = rad(b.lat - a.lat), dLon = rad(b.lon - a.lon)
        let h = pow(sin(dLat / 2), 2) + cos(rad(a.lat)) * cos(rad(b.lat)) * pow(sin(dLon / 2), 2)
        return 2 * R * atan2(sqrt(h), sqrt(1 - h))
    }

    /// Compass bearing from a to b, 0 to 360 degrees, 0 = north.
    static func bearing(_ a: LatLon, _ b: LatLon) -> Double {
        let p1 = rad(a.lat), p2 = rad(b.lat), dl = rad(b.lon - a.lon)
        let y = sin(dl) * cos(p2)
        let x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (deg(atan2(y, x)) + 360).truncatingRemainder(dividingBy: 360)
    }

    /// Smallest signed angle from a to b, -180 to 180.
    static func angleDiff(_ a: Double, _ b: Double) -> Double {
        var d = (b - a).truncatingRemainder(dividingBy: 360)
        if d > 180 { d -= 360 }
        if d < -180 { d += 360 }
        return d
    }

    private static let compass8 = ["north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest"]

    static func compassWord(_ bearing: Double) -> String {
        let b = (bearing.truncatingRemainder(dividingBy: 360) + 360).truncatingRemainder(dividingBy: 360)
        return tr(compass8[Int((b / 45).rounded()) % 8])
    }

    /// Where [target] is relative to the way you're facing, in plain words, as on Android.
    static func relativeWord(heading: Double, target: Double) -> String {
        let d = angleDiff(heading, target), left = d < 0, a = abs(d)
        switch a {
        case ...15: return tr("ahead")
        case ...60: return left ? tr("ahead and slightly to the left") : tr("ahead and slightly to the right")
        case ...120: return left ? tr("to the left") : tr("to the right")
        case ...165: return left ? tr("behind you to the left") : tr("behind you to the right")
        default: return tr("behind you")
        }
    }

    /// How far along the segment a-b the point nearest p is, from 0 to 1.
    static func projectT(_ p: LatLon, _ a: LatLon, _ b: LatLon) -> Double {
        let k = cos(rad(p.lat)) * 111_320.0
        let ax = (a.lon - p.lon) * k, ay = (a.lat - p.lat) * 110_540.0
        let bx = (b.lon - p.lon) * k, by = (b.lat - p.lat) * 110_540.0
        let dx = bx - ax, dy = by - ay, len2 = dx * dx + dy * dy
        return len2 == 0 ? 0 : min(1, max(0, -(ax * dx + ay * dy) / len2))
    }

    /// Distance from p to the segment a-b, in meters (flat-earth, fine at street scale).
    static func distanceToSegment(_ p: LatLon, _ a: LatLon, _ b: LatLon) -> Double {
        let k = cos(rad(p.lat)) * 111_320.0
        let ax = (a.lon - p.lon) * k, ay = (a.lat - p.lat) * 110_540.0
        let bx = (b.lon - p.lon) * k, by = (b.lat - p.lat) * 110_540.0
        let dx = bx - ax, dy = by - ay, len2 = dx * dx + dy * dy
        let t = len2 == 0 ? 0 : min(1, max(0, -(ax * dx + ay * dy) / len2))
        let x = ax + t * dx, y = ay + t * dy
        return sqrt(x * x + y * y)
    }
}

extension Geo {
    /// The point [meters] from [from] along [bearingDeg].
    static func move(_ from: LatLon, _ bearingDeg: Double, _ meters: Double) -> LatLon {
        let d = meters / 6_371_000.0, b = bearingDeg * .pi / 180
        let p1 = from.lat * .pi / 180, l1 = from.lon * .pi / 180
        let p2 = asin(sin(p1) * cos(d) + cos(p1) * sin(d) * cos(b))
        let l2 = l1 + atan2(sin(b) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
        return LatLon(p2 * 180 / .pi, l2 * 180 / .pi)
    }

    /// "2 o'clock" style direction of [target] relative to facing [heading].
    static func clockWord(heading: Double, target: Double) -> String {
        let rel = ((target - heading).truncatingRemainder(dividingBy: 360) + 360).truncatingRemainder(dividingBy: 360)
        var h = Int((rel / 30).rounded()) % 12
        if h == 0 { h = 12 }
        return tr("%1$s o'clock", h)
    }

    /// Distance in words: feet and miles, yards and miles, or meters and kilometers.
    static func distanceWords(_ meters: Double, _ units: UnitsSetting) -> String {
        func nice(_ v: Double) -> Int { v < 20 ? Int(v.rounded()) : v < 100 ? Int((v / 5).rounded()) * 5 : Int((v / 10).rounded()) * 10 }
        switch units {
        case .METERS:
            if meters < 1000 { return tr("%1$s meters", nice(meters)) }
            let tenths = Int((meters / 100).rounded())
            if tenths == 10 { return tr("1 kilometer") }
            return tenths % 10 == 0 ? tr("%1$s kilometers", tenths / 10) : tr("%1$s.%2$s kilometers", tenths / 10, tenths % 10)
        case .METERS_MILES:
            if meters < 800 { return tr("%1$s meters", nice(meters)) }
        case .YARDS:
            let yards = meters * 1.09361
            if yards < 1000 { return tr("%1$s yards", nice(yards)) }
        case .FEET:
            let feet = meters * 3.28084
            if feet < 1000 { return tr("%1$s feet", nice(feet)) }
        }
        let miles = meters / 1609.344
        // "0.2 miles", "1 mile", "1.5 miles", "12 miles".
        if miles >= 10 { return tr("%1$s miles", Int(miles.rounded())) }
        let tenths = Int((miles * 10).rounded())
        if tenths == 10 { return tr("1 mile") }
        return tenths % 10 == 0 ? tr("%1$s miles", tenths / 10) : tr("%1$s.%2$s miles", tenths / 10, tenths % 10)
    }
}

/// Distances as chosen in Settings.
enum Units {
    static func words(_ meters: Double) -> String { Geo.distanceWords(meters, Settings.shared.units) }
}
