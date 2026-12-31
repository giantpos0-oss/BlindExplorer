import Foundation

/// A street or path from OpenStreetMap. [ref] is the road's numbers, like "US 59;I 69", where the map has them.
struct Way {
    let id: Int64
    let name: String
    let kind: String
    let nodes: [Int64]
    var ref: String = ""
}

/// A spot where two or more differently named streets meet.
struct Intersection {
    let node: Int64
    let pos: LatLon
    let streets: [String]

    /// "Main Street and Oak Avenue".
    func spoken() -> String {
        switch streets.count {
        case 0: return tr("Unnamed intersection")
        case 1: return streets[0]
        case 2: return "\(streets[0]) and \(streets[1])"
        default: return streets.dropLast().joined(separator: ", ") + " and " + streets.last!
        }
    }

    /// HumanWare style: "Main Street crossing Oak Avenue", with [from] (the street you're on) first.
    func crossing(_ from: String? = nil) -> String {
        guard let first = streets.first(where: { $0 == from }) ?? streets.first else { return tr("Unnamed intersection") }
        let others = streets.filter { $0 != first }
        switch others.count {
        case 0: return first
        case 1: return "\(first) crossing \(others[0])"
        default: return "\(first) crossing " + others.dropLast().joined(separator: ", ") + " and " + others.last!
        }
    }
}

/// Streets and intersections around a point, from the offline OpenStreetMap data
/// (© OpenStreetMap contributors, Open Database License). A port of the Android StreetArea.
final class StreetArea {
    static let pathKinds: Set<String> = ["footway", "path", "cycleway", "bridleway", "track", "steps", "pedestrian", "corridor"]

    let center: LatLon
    let radius: Double
    let ways: [Way]
    let nodes: [Int64: LatLon]
    let waysAt: [Int64: [Way]]
    let intersections: [Intersection]
    /// Intersections as a person would count them: junction points of a divided road merged into one.
    private(set) var clusters: [Intersection] = []
    private var clusterOfNode: [Int64: Int] = [:]

    init(center: LatLon, radius: Double, ways: [Way], nodes: [Int64: LatLon]) {
        self.center = center; self.radius = radius; self.ways = ways; self.nodes = nodes
        var at: [Int64: [Way]] = [:]
        for w in ways { for n in w.nodes { at[n, default: []].append(w) } }
        waysAt = at
        intersections = at.compactMap { node, ws in
            var names: [String] = []
            for w in ws where !w.name.isEmpty && !names.contains(w.name) { names.append(w.name) }
            guard names.count >= 2, let pos = nodes[node] else { return nil }
            return Intersection(node: node, pos: pos, streets: names)
        }
        var groups: [[Intersection]] = []
        for i in intersections {
            if let g = groups.firstIndex(where: { grp in grp.contains { o in Geo.distance(o.pos, i.pos) < 35 && o.streets.contains(where: i.streets.contains) } }) {
                groups[g].append(i); clusterOfNode[i.node] = g
            } else { groups.append([i]); clusterOfNode[i.node] = groups.count - 1 }
        }
        clusters = groups.map { grp in
            let lat = grp.map(\.pos.lat).reduce(0, +) / Double(grp.count)
            let lon = grp.map(\.pos.lon).reduce(0, +) / Double(grp.count)
            var names: [String] = []
            for s in grp.flatMap(\.streets) where !names.contains(s) { names.append(s) }
            return Intersection(node: grp[0].node, pos: LatLon(lat, lon), streets: names)
        }
    }

    func clusterIntersection(_ node: Int64) -> Intersection? { clusterOfNode[node].map { clusters[$0] } }
    private lazy var intersectionByNode: [Int64: Intersection] = Dictionary(intersections.map { ($0.node, $0) }, uniquingKeysWith: { a, _ in a })
    func intersectionAt(_ node: Int64) -> Intersection? { intersectionByNode[node] }
    func clusterOf(_ node: Int64) -> Int? { clusterOfNode[node] }
    /// Every node of the intersection node belongs to, or just node.
    func clusterNodes(_ node: Int64) -> [Int64] {
        guard let c = clusterOfNode[node] else { return [node] }
        let list = clusterOfNode.filter { $0.value == c }.map(\.key)
        return list.isEmpty ? [node] : list
    }
    /// The nearest node on any street to p: where map browsing starts.
    func nearestNode(_ p: LatLon, namedOnly: Bool = true) -> Int64? {
        waysAt.keys.filter { n in !namedOnly || (waysAt[n] ?? []).contains { !$0.name.isEmpty } }
            .min { (nodes[$0].map { Geo.distance(p, $0) } ?? .greatestFiniteMagnitude) < (nodes[$1].map { Geo.distance(p, $0) } ?? .greatestFiniteMagnitude) }
    }
    func covers(_ p: LatLon, margin: Double) -> Bool { Geo.distance(center, p) < radius - margin }

    /// A street near you: [score] is the distance with the walking-direction and path adjustments.
    struct Candidate { let way: Way; let score: Double; let distance: Double; var turn: Double? = nil }

    /// The best match for each differently named street near p, best first.
    func streetCandidates(_ p: LatLon, course: Double? = nil, within: Double = 80) -> [Candidate] {
        var best: [String: Candidate] = [:]
        for w in ways where !w.name.isEmpty {
            for i in 0..<max(0, w.nodes.count - 1) {
                guard let a = nodes[w.nodes[i]], let b = nodes[w.nodes[i + 1]] else { continue }
                let d = Geo.distanceToSegment(p, a, b)
                if d > within { continue }
                var score = d
                var turn: Double?
                // A footpath only wins when you're right on it; a real street nearby is almost always where you are.
                if StreetArea.pathKinds.contains(w.kind) && d > 6 { score += 12 }
                if let c = course, d < 40 {
                    let diff = abs(Geo.angleDiff(c, Geo.bearing(a, b)))
                    turn = min(diff, 180 - diff)
                    if turn! > 35 { score += 15 }
                }
                if best[w.name].map({ score < $0.score }) ?? true { best[w.name] = Candidate(way: w, score: score, distance: d, turn: turn) }
            }
        }
        return best.values.sorted { $0.score < $1.score }
    }

    /// The named street you're most likely on, and how far away it is.
    func nearestStreet(_ p: LatLon, course: Double? = nil) -> (Way, Double)? {
        streetCandidates(p, course: course).first.map { ($0.way, $0.distance) }
    }

    /// The next intersection along a street, how far, and how many ways it has.
    struct Ahead { let intersection: Intersection; let distance: Double; let legs: Int }

    /// The next intersection along [streetName] from p, going the way you're heading.
    func nextIntersection(_ p: LatLon, heading: Double?, streetName: String?) -> Ahead? {
        var bw: Way?; var bi = 0; var bd = Double.greatestFiniteMagnitude
        for w in ways where !w.name.isEmpty && (streetName == nil || w.name == streetName) {
            for i in 0..<max(0, w.nodes.count - 1) {
                guard let a = nodes[w.nodes[i]], let b = nodes[w.nodes[i + 1]] else { continue }
                let d = Geo.distanceToSegment(p, a, b)
                if d < bd { bd = d; bw = w; bi = i }
            }
        }
        guard let way = bw, bd <= 60, let a = nodes[way.nodes[bi]], let b = nodes[way.nodes[bi + 1]] else { return nil }
        let t = Geo.projectT(p, a, b)
        let here = LatLon(a.lat + t * (b.lat - a.lat), a.lon + t * (b.lon - a.lon))

        func walk(_ dir: Int) -> (Intersection, Double)? {
            var w = way, step = dir, idx = dir > 0 ? bi + 1 : bi
            var prev = here, dist = 0.0
            for _ in 0..<5000 {
                let node = w.nodes[idx]
                guard let pos = nodes[node] else { return nil }
                dist += Geo.distance(prev, pos); prev = pos
                if let inter = clusterIntersection(node), dist > 8 { return (inter, dist) }
                var next = idx + step
                if !w.nodes.indices.contains(next) {
                    // The street carries on as another piece with the same name.
                    guard let cont = waysAt[node]?.first(where: { $0.id != w.id && $0.name == w.name }),
                          let ci = cont.nodes.firstIndex(of: node) else { return nil }
                    step = ci == 0 ? 1 : -1
                    w = cont
                    next = ci + step
                    if !w.nodes.indices.contains(next) { return nil }
                }
                idx = next
            }
            return nil
        }
        let fwd = walk(1), back = walk(-1)
        let pick: (Intersection, Double)?
        if fwd == nil { pick = back } else if back == nil { pick = fwd }
        else if let h = heading { pick = abs(Geo.angleDiff(h, Geo.bearing(here, b))) <= 90 ? fwd : back }
        else { pick = fwd!.1 <= back!.1 ? fwd : back }
        guard let p2 = pick else { return nil }
        return Ahead(intersection: p2.0, distance: p2.1, legs: legs(p2.0))
    }

    /// How many ways lead out of an intersection: ways leaving in nearly the same direction count once.
    func legs(_ i: Intersection) -> Int { groupedLegs(i).count }

    /// The ways out of an intersection for someone going [course], clockwise from straight ahead:
    /// each with its street name and its angle from ahead (-180 to 180, positive to the right).
    func waysOut(_ i: Intersection, course: Double) -> [(String, Double)] {
        groupedLegs(i).map { g -> (String, Double) in
            var counts: [String: Int] = [:]
            for l in g { counts[l.1, default: 0] += 1 }
            let name = counts.max { $0.value < $1.value }!.key
            return (name, Geo.angleDiff(course, g[0].0))
        }.sorted { ($0.1 + 360).truncatingRemainder(dividingBy: 360) < ($1.1 + 360).truncatingRemainder(dividingBy: 360) }
    }

    private func groupedLegs(_ i: Intersection) -> [[(Double, String)]] {
        var groups: [[(Double, String)]] = []
        for leg in legBearings(i).sorted(by: { $0.0 < $1.0 }) {
            if let g = groups.firstIndex(where: { grp in grp.contains { o in
                abs(Geo.angleDiff(o.0, leg.0)) < (o.1.caseInsensitiveCompare(leg.1) == .orderedSame ? 35 : 20) } }) {
                groups[g].append(leg)
            } else { groups.append([leg]) }
        }
        return groups
    }

    /// Each named way out of an intersection: its bearing, about 30 meters out, and its name.
    private func legBearings(_ i: Intersection) -> [(Double, String)] {
        guard let idx = clusterOfNode[i.node] else { return [] }
        let members = Set(clusterOfNode.filter { $0.value == idx }.keys)
        var out: [(Double, String)] = []
        for n in members {
            for w in waysAt[n] ?? [] where !w.name.isEmpty {
                for (k, id) in w.nodes.enumerated() where id == n {
                    for d in [-1, 1] {
                        var j = k + d
                        var far: LatLon?
                        while w.nodes.indices.contains(j) {
                            let nid = w.nodes[j]
                            if let p = nodes[nid], !members.contains(nid) { far = p; if Geo.distance(i.pos, p) >= 30 { break } }
                            j += d
                        }
                        guard let p = far, Geo.distance(i.pos, p) >= 5 else { continue }
                        out.append((Geo.bearing(i.pos, p), w.name))
                    }
                }
            }
        }
        return out
    }
}
