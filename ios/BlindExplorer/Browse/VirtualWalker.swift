import Foundation

/// Map browsing, the way HumanWare's Victor Reader Trek and StellarTrek do it: it starts facing north or east,
/// whichever way the street runs; forward walks to the next intersection and says its type and cross streets;
/// forward with points of interest also lists the places along that stretch; left and right scan the streets at
/// an intersection, with a beep at the last one; down turns around; Where am I says heading, nearest address and
/// nearest intersection; holding it lists nearby places; Record (double tap) saves where you are as a favorite.
@MainActor
final class VirtualWalker: ObservableObject {
    static let shared = VirtualWalker()
    @Published private(set) var position: LatLon?
    @Published private(set) var description = tr("Map browsing hasn't started.")

    private var area: StreetArea?
    private var node: Int64?
    private var way: Way?
    private var index = 0, dir = 1
    private var scan: [Option]?
    private var scanAt = 0
    private var placeList: [String]?
    private var placeItems: [Place] = []
    private var placeAt = 0
    var currentPlace: Place? { placeList != nil && placeAt >= 0 && placeAt < placeItems.count ? placeItems[placeAt] : nil }
    var listingPlaces: Bool { placeList != nil }
    private(set) var needsReload = false

    private func say(_ text: String) { description = text; Speaker.shared.say(text, interrupt: true) }

    /// Opening hours, calling or the website of the place you're on in a list: what is "hours", "call" or "website".
    func placeDetail(_ what: String) {
        guard let p = currentPlace else { say(tr("Swipe left or right to a point of interest first.")); return }
        switch what {
        case "hours": if Hours.parse(p.hours) != nil { AppNav.shared.hours = p } else { say(tr("I don't have opening hours for %1$s.", p.name)) }
        case "call": if !p.phone.isEmpty { PlaceActions.call(p) } else { say(tr("I don't have a phone number for %1$s.", p.name)) }
        default: if !p.website.isEmpty { PlaceActions.openWebsite(p) } else { say(tr("I don't have a website for %1$s.", p.name)) }
        }
    }

    /// Starts at the street spot nearest start (your current position, or a place you chose).
    func startAt(_ start: LatLon, label: String? = nil) async {
        say(tr("Loading streets."))
        guard let a = await StreetMap.shared.around(start, radius: 900) else { say(tr("There's no offline map here. Download one in Settings and help, under Map manager.")); return }
        area = a
        guard let n = a.nearestNode(start) else { say(tr("No streets found here.")); return }
        // Like the Trek: face north or east, whichever way the street runs.
        guard let best = directionsAt(n).min(by: { score($0) < score($1) }) else { return }
        face(best)
        scan = nil; placeList = nil
        say((label.map { tr("Browsing from %1$s. ", $0) } ?? "") + facingWords())
    }
    private func score(_ o: Option) -> Double { min(abs(Geo.angleDiff(0, o.bearing)), abs(Geo.angleDiff(90, o.bearing))) }

    private func face(_ o: Option) { way = o.way; index = o.index; dir = o.dir; node = o.node; position = area?.nodes[o.node] }

    /// "Main Street, heading north."
    private func facingWords() -> String { tr("%1$s, heading %2$s.", way?.name ?? "", Geo.compassWord(heading())) }

    private struct Option { let way: Way; let node: Int64; let index: Int; let dir: Int; let bearing: Double }

    /// Every way you can go from node n: each named street through it, in both directions, and through every
    /// other node of the same intersection.
    private func directionsAt(_ n: Int64) -> [Option] {
        guard let a = area else { return [] }
        var out: [Option] = []
        for m in a.clusterNodes(n) {
            for w in a.waysAt[m] ?? [] where !w.name.isEmpty {
                for (i, v) in w.nodes.enumerated() where v == m {
                    for d in [1, -1] { if let b = bearingAlong(w, i, d) { out.append(Option(way: w, node: m, index: i, dir: d, bearing: b)) } }
                }
            }
        }
        return out
    }

    /// The direction of a street from node i going d, measured about 20 meters along it.
    private func bearingAlong(_ w: Way, _ i: Int, _ d: Int) -> Double? {
        guard let a = area, let here = a.nodes[w.nodes[i]] else { return nil }
        var j = i, dist = 0.0, prev = here
        var far: LatLon?
        while true {
            let nj = j + d
            guard w.nodes.indices.contains(nj), let p = a.nodes[w.nodes[nj]] else { break }
            dist += Geo.distance(prev, p); prev = p; far = p; j = nj
            if dist >= 20 { break }
        }
        return far.map { Geo.bearing(here, $0) }
    }

    private func heading() -> Double { way.flatMap { bearingAlong($0, index, dir) } ?? 0 }

    private struct Step { let way: Way; let index: Int; let dir: Int; let node: Int64; let dist: Double; let path: [LatLon] }

    /// Walks along the current street to the next intersection or dead end.
    private func walkAhead() -> Step? {
        guard let a = area, var w = way else { return nil }
        var i = index, d = dir, dist = 0.0
        var path: [LatLon] = []
        if let p = a.nodes[w.nodes[i]] { path.append(p) }
        let here = a.clusterOf(w.nodes[index])
        var moved = false
        for _ in 0..<5000 {
            let ni = i + d
            if !w.nodes.indices.contains(ni) {
                let n = w.nodes[i]
                guard let cont = (a.waysAt[n] ?? []).first(where: { $0.id != w.id && $0.name == w.name }), let ci = cont.nodes.firstIndex(of: n) else {
                    return moved ? Step(way: w, index: i, dir: d, node: n, dist: dist, path: path) : nil
                }
                w = cont; i = ci; d = ci == 0 ? 1 : -1
                if !w.nodes.indices.contains(i + d) { return moved ? Step(way: w, index: i, dir: d, node: n, dist: dist, path: path) : nil }
                continue
            }
            if let p1 = a.nodes[w.nodes[i]], let p2 = a.nodes[w.nodes[ni]] { dist += Geo.distance(p1, p2); path.append(p2) }
            i = ni; moved = true
            let n = w.nodes[i]
            if a.intersectionAt(n) != nil && (here == nil || a.clusterOf(n) != here) { return Step(way: w, index: i, dir: d, node: n, dist: dist, path: path) }
        }
        return nil
    }

    /// "4-way intersection. Oak Avenue."
    private func arrivalWords(_ n: Int64, _ street: String) -> String {
        guard let a = area else { return "" }
        guard let inter = a.clusterIntersection(n) else { return tr("Dead end.") }
        let legs = a.legs(inter)
        let cross = inter.streets.filter { $0 != street }
        let crossWords: String
        switch cross.count {
        case 0: crossWords = street
        case 1: crossWords = cross[0]
        default: crossWords = cross.dropLast().joined(separator: ", ") + " and " + cross.last!
        }
        return (legs >= 3 ? tr("%1$s-way intersection. ", legs) : tr("Intersection. ")) + "\(crossWords)."
    }

    /// Forward to the next intersection.
    func forward() {
        placeList = nil; scan = nil
        guard let step = go() else { return }
        say(arrivalWords(step.node, step.way.name))
    }

    /// Forward, then the places along the stretch just walked.
    func forwardWithPlaces() async {
        placeList = nil; scan = nil
        guard let step = go() else { return }
        let arrived = arrivalWords(step.node, step.way.name)
        let pts = step.path
        guard !pts.isEmpty else { say(arrived); return }
        let mid = pts[pts.count / 2]
        let radius = (pts.map { Geo.distance(mid, $0) }.max() ?? 0) + 40
        let all = (try? await Task.detached { try Offline.shared.pois(mid, radius: radius) }.value) ?? []
        let places = all.filter { p in zip(pts, pts.dropFirst()).contains { Geo.distanceToSegment(p.pos, $0, $1) < 40 } }
        if places.isEmpty { say(tr("%1$s No points of interest on this segment.", arrived)); return }
        placeItems = places
        placeList = places.map { p in [p.name, p.address.isEmpty ? nil : p.address, Hours.status(p.hours)].compactMap { $0 }.joined(separator: ", ") }
        placeAt = -1
        say(arrived + " " + (places.count == 1 ? tr("1 point of interest on this segment. Swipe left or right to hear it, down to go back to the map.")
            : tr("%1$s points of interest on this segment. Swipe left or right to hear them, down to go back to the map.", places.count)))
    }

    private func go() -> Step? {
        guard let a = area else { say(tr("Map browsing hasn't started.")); return nil }
        guard let step = walkAhead() else { say(tr("Dead end. Swipe down to turn around.")); return nil }
        way = step.way; index = step.index; dir = step.dir; node = step.node
        position = a.nodes[step.node]
        if let p = position, !a.covers(p, margin: 250) { needsReload = true }
        return step
    }

    /// Turn around.
    func turnAround() {
        if placeList != nil { placeList = nil; say(tr("Back to the map. %1$s", facingWords())); return }
        scan = nil
        guard way != nil else { say(tr("Map browsing hasn't started.")); return }
        dir = -dir
        say(facingWords())
    }

    /// Left and right: in a list of places, the previous or next place; otherwise, scan the streets here.
    func turn(left: Bool) {
        if let list = placeList {
            placeAt = left ? (placeAt <= 0 ? list.count - 1 : placeAt - 1) : (placeAt + 1) % list.count
            if (left && placeAt == 0) || (!left && placeAt == list.count - 1) { Speaker.shared.beep() }
            say(list[placeAt]); return
        }
        guard let n = node, let w = way else { say(tr("Map browsing hasn't started.")); return }
        let list: [Option]
        if let sc = scan { list = sc } else {
            let h = heading()
            var distinct: [Option] = []
            for o in directionsAt(n).sorted(by: { rel($0.bearing, h) < rel($1.bearing, h) }) {
                if !distinct.contains(where: { $0.way.name == o.way.name && abs(Geo.angleDiff($0.bearing, o.bearing)) < 35 }) { distinct.append(o) }
            }
            if let fi = distinct.firstIndex(where: { $0.way.name == w.name && abs(Geo.angleDiff($0.bearing, h)) < 35 }) {
                if fi > 0 { let f = distinct.remove(at: fi); distinct.insert(f, at: 0) }
            } else { distinct.insert(Option(way: w, node: n, index: index, dir: dir, bearing: h), at: 0) }
            scanAt = 0
            scan = distinct; list = distinct
        }
        if list.count < 2 { say(tr("No other streets here. %1$s", facingWords())); return }
        scanAt = left ? (scanAt - 1 + list.count) % list.count : (scanAt + 1) % list.count
        if (left && scanAt == 1) || (!left && scanAt == list.count - 1) { Speaker.shared.beep() }
        face(list[scanAt])
        say(facingWords())
    }
    private func rel(_ b: Double, _ h: Double) -> Double { ((b - h).truncatingRemainder(dividingBy: 360) + 360).truncatingRemainder(dividingBy: 360) }

    /// Where am I: heading, nearest address, nearest intersection.
    func describe() async {
        guard let w = way else { say(tr("Map browsing hasn't started.")); return }
        guard let p = position, let a = area else { return }
        var parts = [tr("Heading %1$s.", Geo.compassWord(heading()))]
        let name = w.name
        let addr = await Task.detached { Offline.shared.regionFor(p)?.nearestAddress(p, maxMeters: 60, street: name) }.value
        parts.append(tr("Near %1$s", addr?.0 ?? w.name) + (addr?.1.map { ", \($0)" } ?? "") + ".")
        if let i = a.clusters.min(by: { Geo.distance(p, $0.pos) < Geo.distance(p, $1.pos) }) {
            let d = Geo.distance(p, i.pos)
            parts.append(d < 10 ? tr("At %1$s.", i.crossing(w.name)) : tr("Nearest intersection, %1$s, %2$s.", i.crossing(w.name), Units.words(d)))
        }
        say(parts.joined(separator: " "))
    }

    /// Holding Where am I: the places around you, nearest first, to go through with left and right.
    func nearbyPlaces() async {
        guard let p = position else { say(tr("Map browsing hasn't started.")); return }
        let r = max(100, Double(Settings.shared.placesRadius))
        let places = (try? await Task.detached { try Offline.shared.pois(p, radius: r) }.value) ?? []
        if places.isEmpty { say(tr("No points of interest nearby.")); return }
        let h = heading()
        placeItems = places
        placeList = places.map { pl in
            [pl.name, Units.words(Geo.distance(p, pl.pos)), sideWord(Geo.angleDiff(h, Geo.bearing(p, pl.pos))), Hours.status(pl.hours)].compactMap { $0 }.joined(separator: ", ")
        }
        placeAt = -1; scan = nil
        say(places.count == 1 ? tr("1 point of interest nearby. Swipe left or right to hear it, down to go back to the map.")
            : tr("%1$s points of interest nearby, nearest first. Swipe left or right to hear them, down to go back to the map.", places.count))
    }

    /// Record: saves the spot you've browsed to as a favorite.
    func saveHere() async {
        guard let p = position else { say(tr("Map browsing hasn't started.")); return }
        guard let w = way else { return }
        let inter = node.flatMap { area?.clusterIntersection($0) }.flatMap { Geo.distance(p, $0.pos) < 10 ? $0 : nil }
        let name = w.name
        let addr = inter == nil ? await Task.detached { Offline.shared.regionFor(p)?.nearestAddress(p, maxMeters: 30, street: name)?.0 }.value : nil
        PlaceActions.addFavorite(Place(name: inter?.crossing(w.name) ?? addr ?? w.name, pos: p))
    }

    private func sideWord(_ d: Double) -> String {
        if abs(d) <= 20 { return tr("ahead") }
        if abs(d) >= 160 { return tr("behind you") }
        return d < 0 ? tr("to the left") : tr("to the right")
    }

    func reloadAround() async {
        guard let p = position else { return }
        needsReload = false
        guard let a = await StreetMap.shared.around(p, radius: 900), let oldWay = way, let n = node else { return }
        let h = heading()
        area = a
        let at = a.waysAt[n] ?? []
        if let fresh = at.first(where: { $0.name == oldWay.name }) ?? at.first, let i = fresh.nodes.firstIndex(of: n) {
            way = fresh; index = i
            if i + 1 < fresh.nodes.count, let here = a.nodes[n], let nx = a.nodes[fresh.nodes[i + 1]], abs(Geo.angleDiff(h, Geo.bearing(here, nx))) < 90 { dir = 1 } else { dir = -1 }
        }
    }
}
