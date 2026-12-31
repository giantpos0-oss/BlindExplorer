import Foundation

private var storeUpdates: String { tr("This copy of BlindExplorer is updated by the App Store.") }

/// Carries out a spoken command and says what happened.
@MainActor
final class CommandRunner {
    private var s: Settings { Settings.shared }
    private var g: Guidance { Guidance.shared }
    private var explorer: LiveExplorer { LiveExplorer.shared }
    private func say(_ text: String) { Speaker.shared.say(text, interrupt: true) }
    private var here: LatLon? { LocationHub.shared.fix?.pos }

    private enum Intent { case go, find, beacon, door, open, call, phone }
    private struct Pending { let places: [Place]; let intent: Intent; let mode: String? }
    /// The place just found and offered: "yes", "go" or "beacon" uses it.
    private var offered: Place?
    /// Places offered as "did you mean", or a numbered list to choose from.
    private var pending: Pending?
    /// A place chosen, waiting for how to get there.
    private var awaitingMode: Place?

    func run(_ cmd: Command, text: String = "") async {
        // Just asked how to get there: "walking", "drive", "by bus" answers it.
        if let p = awaitingMode {
            awaitingMode = nil
            if let m = CommandParser.modeIn(CommandParser.clean(text)), text.split(whereSeparator: \.isWhitespace).count <= 6 { await go(p, m); return }
            if cmd == .no || cmd == .stopGuidance { say(tr("Okay.")); return }
        }
        switch cmd {
        case .sleep, .voiceOff, .nothing: break
        case .help: say(CommandRunner.help)
        case .whereAmI: say(await explorer.whereAmI())
        case .repeatIt: if g.active { g.repeatInstruction() } else { say(tr("No guidance running. Say where am I to hear where you are.")) }
        case .stopGuidance:
            if g.active { g.stop(); say(tr("Guidance stopped.")) } else if Beacon.shared.active { Beacon.shared.stop() } else { say(tr("Nothing to stop.")) }
        case .recalculate: g.recalculate()
        case .remaining: say(g.active ? tr("Remaining: %1$s.", Units.words(g.remaining)) : tr("No guidance running."))
        case .steps: say(!g.active ? tr("No guidance running.") : g.steps.isEmpty ? tr("No more instructions.") : g.steps.enumerated().map { "\($0.offset + 1). \($0.element)" }.joined(separator: " "))
        case .pause: if s.liveExploration { AppCore.shared.togglePause() } else { say(tr("Already paused.")) }
        case .resume: if !s.liveExploration { AppCore.shared.togglePause() } else { say(tr("Already on.")) }
        case .nearbyPlaces:
            let list = ((try? await explorer.nearbyPlaces()) ?? []).prefix(6)
            say(list.isEmpty ? tr("No places found nearby.") : list.map { "\($0.0.name), \(Units.words($0.1))" }.joined(separator: ". ") + ".")
        case .nearestIntersection: say(await explorer.nearestIntersection())
        case .checkUpdates: say(storeUpdates)
        case .updateMaps:
            say(tr("Checking for newer maps."))
            await Regions.shared.updateInstalled(unmetered: await MapUpdates.unmetered()) { say($0) }
        case .faster: setRate(s.speechRate + 0.5)
        case .slower: setRate(s.speechRate - 0.5)
        case .louder: setBoost(1)
        case .quieter: setBoost(-1)
        case .rate(let v): setRate(v)
        case .travelMode(let m):
            s.travelMode = m == "motorized" ? .MOTORIZED : m == "pedestrian" ? .PEDESTRIAN : .AUTOMATIC
            // While guided walking or driving, the route changes over too: "drive instead".
            let want: TravelMode? = m == "motorized" ? .MOTORIZED : m == "pedestrian" ? .PEDESTRIAN : nil
            if g.active, let dest = g.destination, let want, g.mode != want, g.mode == .PEDESTRIAN || g.mode == .MOTORIZED {
                say(tr("%1$s guidance to %2$s.", want.label, dest.name)); g.start(dest, want)
            } else { say(tr("Travel mode: %1$s.", s.travelMode.label)) }
        case .beacon(let t, let n): await beacon(t, n)
        case .beaconOff: if Beacon.shared.active { Beacon.shared.stop() } else { say(tr("No beacon on.")) }
        case .beaconWhere: Beacon.shared.tell()
        case .find(let t, let n): await find(t, n)
        case .contact(let what, let t, let n):
            guard let h = here else { say(tr("Your location isn't known yet. Wait for GPS and try again.")); return }
            let intent: Intent = what == "call" ? .call : what == "phone" ? .phone : .open
            if let p = await locate(t, n, h, intent, nil) { await tellContact(p, what) }
        case .yes:
            if let pend = pending, pend.places.count == 1 { pending = nil; await perform(pend.places[0], pend.intent, pend.mode) }
            else if let pend = pending { say(tr("Which one? Say the number, one to %1$s.", pend.places.count)) }
            else if let p = offered { offered = nil; await go(p, nil) }
            else { say(tr("Nothing to say yes to. What would you like?")) }
        case .no: offered = nil; pending = nil; say(tr("Okay."))
        case .choose(let n):
            if let pend = pending, n <= pend.places.count { pending = nil; await perform(pend.places[n - 1], pend.intent, pend.mode) }
            else { say(tr("There's no number %1$s to choose.", n)) }
        case .listenLonger(let longer):
            let all = ListenPause.allCases
            let i = min(all.count - 1, max(0, all.firstIndex(of: s.listenPause)! + (longer ? 1 : -1)))
            s.listenPause = all[i]
            say(tr("I'll wait %1$s for you to finish speaking.", all[i].label.lowercased()))
        case .place(let t): await place(t)
        case .wand(let on): s.whatsAround = on; if on { WhatsAround.shared.start() } else { WhatsAround.shared.stop() }
        case .saveSpot(let name): saveSpot(name)
        case .camera(let m):
            let mode: CameraMode = m == "door" ? .DOOR : m == "lights" ? .LIGHTS : .CROSSWALK
            AppNav.shared.camera = mode
            say(tr("Camera, %1$s. Open BlindExplorer on screen to use it.", mode.label))
        case .openTab(let t): openTab(t)
        case .navigate(let mode, let t, let n):
            guard let h = here else { say(tr("Your location isn't known yet. Wait for GPS and try again.")); return }
            say(tr("Looking for %1$s.", t))
            if let p = await locate(t, n, h, .go, mode) { await go(p, mode) }
        case .callHelp(let which): callHelp(which)
        case .findDoor(let t): await findDoor(t)
        case .other(let t): other(t)
        }
    }

    // ---- going places ----

    private func resolve(_ target: String, _ nearest: Bool, _ h: LatLon) async -> Place? {
        if target == "home" || target == "my home" { return favorite("home") ?? favorite(target) }
        if let f = favorite(target) { return f }
        if nearest || looksLikeKind(target), let p = await self.nearest(target, h) { return p }
        if let p = await bestMatch(target, h) { return p }
        if !nearest { return await self.nearest(target, h) }
        return nil
    }

    /// "1505 Lakeview Court": a house number and a street, looked up as an address, never as a business.
    private func isAddress(_ t: String) -> Bool { Rx("^\\d+[a-z]?\\s+\\S").contains(t.trimmingCharacters(in: .whitespaces)) }

    private func search(_ q: String, _ h: LatLon) async -> [Place] { (try? await Task.detached { try Offline.shared.search(q, near: h) }.value) ?? [] }
    private func pois(_ h: LatLon, _ r: Double) async -> [Place] { (try? await Task.detached { try Offline.shared.pois(h, radius: r) }.value) ?? [] }

    private func address(_ target: String, _ h: LatLon) async -> Place? {
        let found = await search(target, h)
        return found.first { $0.kind.hasPrefix(tr("Address")) } ?? found.first { $0.kind.hasPrefix(tr("Street")) }
    }

    private func locate(_ target: String, _ nearest: Bool, _ h: LatLon, _ intent: Intent, _ mode: String?) async -> Place? {
        if isAddress(target) {
            if let a = await address(target, h) { return a }
            // Not on your maps as said: looked up online, which also offers the map it's on when you don't have it.
            let r = try? await FindAnywhere.search(target, here: h)
            if let p = r?.places.first(where: { $0.kind.hasPrefix(tr("Address")) }) ?? r?.places.first { return p }
            say(r?.note ?? tr("I couldn't find the address %1$s. Try saying it again, with the street name clearly.", target)); return nil
        }
        if let p = await resolve(target, nearest, h) { return p }
        let c = await candidates(target, h)
        if c.isEmpty { say(tr("I couldn't find %1$s. Try saying it another way, or the street address.", target)); return nil }
        pending = Pending(places: c, intent: intent, mode: mode)
        if c.count == 1 { say(tr("I didn't find %1$s exactly. Did you mean %2$s? Say yes, or no.", target, await describe(c[0], h))) }
        else {
            var parts: [String] = []
            for (i, p) in c.enumerated() { parts.append("\(i + 1), \(await describe(p, h))") }
            say(tr("I didn't find %1$s exactly. Closest matches: ", target) + parts.joined(separator: ". ") + tr(". Which one? Say the number."))
        }
        return nil
    }

    private func describe(_ p: Place, _ h: LatLon) async -> String {
        [p.name, (!p.kind.isEmpty && !p.name.localizedCaseInsensitiveContains(p.kind) && p.kind != tr("Address")) ? p.kind.lowercased() : nil, await far(p, h)]
            .compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", ")
    }

    /// The real distance by road or on foot, as guidance would go; the straight line if there's no route.
    private func far(_ p: Place, _ h: LatLon) async -> String {
        RoadDistance.words(await RoadDistance.shared.of(p, from: h, car: RoadDistance.driving()), Geo.distance(h, p.pos)) ?? ""
    }

    private func perform(_ p: Place, _ intent: Intent, _ mode: String?) async {
        switch intent {
        case .go: await go(p, mode)
        case .find: await tellAbout(p)
        case .beacon: Beacon.shared.start(p)
        case .door: openDoorCamera(p)
        case .open: await tellContact(p, "open")
        case .call: await tellContact(p, "call")
        case .phone: await tellContact(p, "phone")
        }
    }

    /// Whether p is open, its phone number, or calling it, from the offline map.
    private func tellContact(_ p0: Place, _ what: String) async {
        let p = await Task.detached { Offline.shared.withContact(p0) }.value
        offered = p
        let where_ = here != nil ? await far(p, here!) : ""
        let who = [p.name, where_].filter { !$0.isEmpty }.joined(separator: ", ")
        switch what {
        case "call": if !p.phone.isEmpty { PlaceActions.call(p) } else { say(tr("I don't have a phone number for %1$s.", who)) }
        case "phone": say(!p.phone.isEmpty ? tr("%1$s's phone number is %2$s.", who, p.phone) : tr("I don't have a phone number for %1$s.", who))
        default:
            if let st = Hours.status(p.hours) { say(tr("%1$s: %2$s.", who, st)) }
            else { say(tr("I don't have opening hours for %1$s.", who) + (p.phone.isEmpty ? "" : " " + tr("Its phone number is %1$s.", p.phone))) }
        }
    }

    /// Words often said after a name that aren't part of it: "La Cocina Mexican restaurant".
    private let generic: Set<String> = ["restaurant", "restaurants", "cafe", "store", "shop", "place", "bar", "diner", "eatery", "location",
        "branch", "the", "a", "mexican", "italian", "chinese", "japanese", "thai", "indian", "vietnamese", "american", "korean",
        "greek", "tex", "mex", "seafood", "food", "kitchen", "near", "me", "nearby", "please", "here", "one", "on", "in"]

    /// Up to three places whose names are close to what was heard, best match first, then nearest; within 25 miles.
    private func candidates(_ what: String, _ h: LatLon) async -> [Place] {
        let words = plain(what).split(separator: " ").map(String.init)
        var variants: [String] = []
        var w = words
        while !w.isEmpty {
            variants.append(w.joined())
            if w.count == 1 || !generic.contains(w.last!) { break }
            w.removeLast()
        }
        let hints = words.filter { generic.contains($0) && $0.count > 3 }
        if variants.isEmpty || variants.allSatisfy({ $0.count < 4 }) { return [] }
        func allowed(_ q: String) -> Int { q.count >= 12 ? 3 : q.count >= 7 ? 2 : 1 }
        func bigrams(_ s: String) -> Set<String> { let a = Array(s); return a.count < 2 ? [] : Set((0..<(a.count - 1)).map { String(a[$0...$0 + 1]) }) }
        let vb = variants.map(bigrams)
        for r in [8000.0, 40000.0] {
            let all = await pois(h, r)
            var found: [(Place, Double, Int)] = []
            for (i, p) in all.enumerated() {
                let n = plain(p.name).replacingOccurrences(of: " ", with: "")
                if n.count < 3 { continue }
                let nb = bigrams(n)
                var best = Double.greatestFiniteMagnitude
                for (k, q) in variants.enumerated() {
                    if q.count < 4 || abs(n.count - q.count) > allowed(q) + 12 { continue }
                    if nb.intersection(vb[k]).count * 2 < min(vb[k].count, nb.count) { continue }
                    var score = Double(CommandParser.distance(q, n))
                    for len in (q.count - 1)...(q.count + 2) where len >= 1 && len < n.count { score = min(score, Double(CommandParser.distance(q, String(n.prefix(len)))) + 1) }
                    if score <= Double(allowed(q)) { best = min(best, score) }
                }
                if best == .greatestFiniteMagnitude { continue }
                if hints.contains(where: { p.kind.lowercased().contains($0) }) { best -= 0.5 }
                found.append((p, best, i))
            }
            if !found.isEmpty {
                var seen = Set<String>()
                return found.sorted { ($0.1, $0.2) < ($1.1, $1.2) }.filter { seen.insert(plain($0.0.name)).inserted }.prefix(3).map(\.0)
            }
        }
        return []
    }

    /// Words alone, like "McDonald's" or "gas station": a place only if one is clearly meant.
    private func place(_ text: String) async {
        guard let h = here else { say(tr("Sorry, I didn't get that. I heard: %1$s.", text)); return }
        var p = favorite(text)
        if p == nil, looksLikeKind(text) { p = await nearest(text, h) }
        if p == nil { p = await exactNearby(text, h) }
        if p == nil, isAddress(text) {
            p = await address(text, h)
            if p == nil { say(tr("I couldn't find the address %1$s. Try saying it again, with the street name clearly.", text)); return }
        }
        if p == nil {
            let c = await candidates(text, h)
            if c.isEmpty { say(tr("Sorry, I didn't get that. I heard: %1$s. Say what can I say for a list.", text)); return }
            pending = Pending(places: c, intent: .go, mode: nil)
            if c.count == 1 { say(tr("Did you mean %1$s? Say yes, or no.", await describe(c[0], h))) }
            else {
                var parts: [String] = []
                for (i, x) in c.enumerated() { parts.append("\(i + 1), \(await describe(x, h))") }
                say(tr("Did you mean: ") + parts.joined(separator: ". ") + tr(". Say the number."))
            }
            return
        }
        await go(p!, nil)
    }

    /// A place named exactly that within 25 miles, nearest first.
    private func exactNearby(_ what: String, _ h: LatLon) async -> Place? {
        let name = plain(what)
        if name.count < 3 { return nil }
        for r in [1500.0, 8000.0, 40000.0] { if let p = await pois(h, r).first(where: { plain($0.name) == name }) { return p } }
        return nil
    }

    private func find(_ target: String, _ nearest: Bool) async {
        guard let h = here else { say(tr("Your location isn't known yet. Wait for GPS and try again.")); return }
        if let p = await locate(target, nearest, h, .find, nil) { await tellAbout(p) }
    }

    private func tellAbout(_ p: Place) async {
        guard let f = LocationHub.shared.fix else { say(tr("Your location isn't known yet.")); return }
        offered = p
        let dir = explorer.direction(f, p.pos)
        let st = Hours.status(await Task.detached { Offline.shared.withContact(p) }.value.hours)
        let parts: [String?] = [p.name, !p.address.isEmpty && p.address != p.name ? p.address : nil, await far(p, f.pos), dir.isEmpty ? nil : dir, st]
        say(parts.compactMap { $0 }.joined(separator: ", ") + tr(". Say go for directions, or beacon."))
    }

    private func beacon(_ target: String?, _ nearest: Bool) async {
        var p: Place?
        if let target {
            guard let h = here else { say(tr("Your location isn't known yet.")); return }
            p = await locate(target, nearest, h, .beacon, nil)
            if p == nil { return }
        } else { p = g.destination ?? offered }
        guard let p else { say(target == nil ? tr("Beacon on what? Say beacon on, and a place.") : tr("Your location isn't known yet.")); return }
        offered = nil
        Beacon.shared.start(p)
    }

    private func go(_ place: Place, _ wanted: String?) async {
        guard let h = here else { say(tr("Your location isn't known yet. Wait for GPS and try again.")); return }
        // How to get there wasn't said: ask.
        guard let wanted else {
            awaitingMode = place
            say(tr("%1$s, %2$s in a straight line. Walking, driving, public transit, or getting warmer?", place.name, Units.words(Geo.distance(h, place.pos))))
            return
        }
        let mode: TravelMode
        switch wanted {
        case "warmer": mode = .WARMER
        case "transit": mode = .TRANSIT
        case "motorized": mode = .MOTORIZED
        case "pedestrian": mode = .PEDESTRIAN
        default: mode = s.travelMode == .MOTORIZED || explorer.inVehicle() ? .MOTORIZED : .PEDESTRIAN
        }
        say(tr("%1$s guidance to %2$s%3$s.", mode.label, place.name, !place.address.isEmpty && place.address != place.name ? ", \(place.address)" : ""))
        AppNav.shared.routePage = nil
        AppNav.shared.tab = .EXPLORE
        g.start(place, mode)
    }

    private func favorite(_ name: String) -> Place? {
        let n = name.lowercased().removingPrefix("my ").trimmingCharacters(in: .whitespaces)
        let items = Favorites.shared.items
        return items.first { $0.name.lowercased() == n } ?? items.first { n.count >= 3 && $0.name.lowercased().contains(n) }
    }

    /// Words for kinds of place, and the kinds of place in the map that they mean.
    private let kinds: [String: [String]] = [
        "gas station": ["fuel", "gas station", "gas"], "gas": ["fuel", "gas station"],
        "restaurant": ["restaurant", "fast food"], "fast food": ["fast food"],
        "coffee": ["cafe", "coffee"], "coffee shop": ["cafe", "coffee"], "cafe": ["cafe", "coffee"],
        "pharmacy": ["pharmacy", "chemist", "drugstore"], "drugstore": ["pharmacy", "drugstore"],
        "grocery store": ["supermarket", "grocery"], "grocery": ["supermarket", "grocery"], "supermarket": ["supermarket", "grocery"],
        "atm": ["atm"], "bank": ["bank"], "hospital": ["hospital"], "doctor": ["doctor", "clinic"],
        "bus stop": ["bus stop", "transit stop"], "park": ["park"], "library": ["library"], "post office": ["post office"],
        "hotel": ["hotel", "motel", "lodging"], "bar": ["bar", "pub"], "pizza": ["pizza"], "school": ["school"],
        "church": ["church", "place of worship"], "gym": ["gym", "fitness"], "dentist": ["dentist", "dental"],
        "hardware store": ["hardware"], "convenience store": ["convenience"], "car wash": ["car wash"],
        "restroom": ["toilets", "restroom"], "bathroom": ["toilets", "restroom"], "parking": ["parking"],
    ]

    private func looksLikeKind(_ t: String) -> Bool { kinds[t.lowercased()] != nil || kinds[t.lowercased().removingSuffix("s")] != nil }

    /// Letters and digits only: "McDonald's" and "mcdonalds" are the same.
    private func plain(_ s: String) -> String {
        Rx("\\s+").replace(Rx("[^a-z0-9 ]").replace(s.lowercased(), ""), " ").trimmingCharacters(in: .whitespaces)
    }

    /// From a search: a place named exactly that, nearest first; then a name starting with it; then anything else.
    private func bestMatch(_ what: String, _ h: LatLon) async -> Place? {
        let found = await search(what, h)
        if found.isEmpty { return nil }
        let w = plain(what)
        return found.first { plain($0.name) == w } ?? found.first { plain($0.name).hasPrefix(w) } ?? found.first
    }

    /// The nearest place of that kind, or with that name, looking farther and farther out.
    private func nearest(_ what: String, _ h: LatLon) async -> Place? {
        let lw = what.lowercased().trimmingCharacters(in: .whitespaces)
        let w = kinds[lw.removingSuffix("s")] != nil ? lw.removingSuffix("s") : lw
        let k = kinds[w] ?? kinds[lw]
        let name = plain(w)
        for r in [400.0, 1500.0, 5000.0, 15000.0, 40000.0] {
            let all = await pois(h, r)
            let hit: Place?
            if let k { hit = all.first { p in let pk = p.kind.lowercased(), pn = p.name.lowercased(); return k.contains { pk.contains($0) || pn.contains($0) } } }
            else { hit = all.first { plain($0.name) == name } }
            if let hit { return hit }
        }
        if k == nil, let p = await pois(h, 40000).first(where: { plain($0.name).hasPrefix(name) }) { return p }
        return await bestMatch(what, h)
    }

    /// "Help me find the door": the camera reads signs and house numbers, and says when it sees this place's.
    private func findDoor(_ target: String?) async {
        var p: Place?
        if let target {
            guard let h = here else { say(tr("Your location isn't known yet.")); return }
            p = await locate(target, false, h, .door, nil)
            if p == nil { return }
        } else { p = AppNav.shared.doorTarget ?? g.destination ?? g.lastArrived ?? offered }
        guard let p else { say(tr("Which place? Say, for example, I'm looking for Pulido's, help me find the door.")); return }
        openDoorCamera(p)
    }

    private func openDoorCamera(_ p: Place) {
        AppNav.shared.doorTarget = p
        let number = Rx("^\\s*(\\d{1,6}[A-Za-z]?)\\b").find(p.address.isEmpty ? p.name : p.address)?.groups[1]
        let business = !Rx("^\\s*\\d").contains(p.name) && p.kind != tr("Address") && p.kind != tr("Saved spot")
        let what: String
        if business, let number { what = tr("the %1$s sign or the number %2$s", p.name, number) }
        else if business { what = tr("the %1$s sign", p.name) }
        else if let number { what = tr("house number %1$s", number) }
        else { what = p.name }
        AppNav.shared.camera = .DOOR
        say(tr("Finding the door. The camera is looking for %1$s. Hold the phone up, point it at doors, walls and signs, and turn slowly. BlindExplorer must be open on screen.", what))
    }

    private func callHelp(_ which: String?) {
        let wanted: ArrivalHelp?
        switch which {
        case "aira": wanted = .AIRA
        case "be my eyes": wanted = .BE_MY_EYES
        default: wanted = s.arrivalHelp.pkg != nil ? s.arrivalHelp : VisualHelp.installedApps().first
        }
        guard let wanted else { say(tr("Neither Aira nor Be My Eyes is installed on this phone.")); return }
        if !VisualHelp.installed(wanted) { say(tr("%1$s isn't installed on this phone.", wanted.label)); return }
        say(tr("Opening %1$s.", wanted.label))
        VisualHelp.open(wanted)
    }

    // ---- everything else ----

    private func saveSpot(_ name: String?) {
        guard let f = LocationHub.shared.fix else { say(tr("No GPS position yet.")); return }
        let a = explorer.area
        let n = name.map { $0.prefix(1).uppercased() + $0.dropFirst() } ?? a?.address ?? explorer.street ?? tr("Saved spot")
        let place = Place(name: n, pos: f.pos, address: [a?.address, a?.city].compactMap { $0 }.joined(separator: ", "), kind: tr("Saved spot"))
        say(Favorites.shared.add(place) ? tr("Saved %1$s to favorites.", n) : tr("%1$s is already in your favorites.", n))
    }

    private func openTab(_ t: String) {
        let nav = AppNav.shared
        switch t {
        case "explore", "active route": nav.tab = .EXPLORE
        case "map browsing", "browse": nav.tab = .BROWSE
        case "go to", "where to": nav.tab = .ROUTES
        case "favorites", "favourites": nav.tab = .FAVORITES
        case "updates": say(storeUpdates)
        case "offline maps": nav.tab = .HELP; nav.settingsPage = .MAPS
        default: nav.tab = .HELP; nav.settingsPage = .MAIN
        }
        nav.settingsOption = nil
        if t != "updates" { say("\(nav.title).") }
    }

    private func setRate(_ v: Double) {
        s.speechRate = (min(8, max(0.5, v)) * 2).rounded() / 2
        say(tr("Speech rate %1$s.", String(s.speechRate).removingSuffix(".0")))
    }

    private func setBoost(_ step: Int) {
        let all = VoiceBoost.allCases
        let i = min(all.count - 1, max(0, all.firstIndex(of: s.voiceBoost)! + step))
        s.voiceBoost = all[i]
        say(step > 0 && i == all.count - 1 ? tr("Voice boost %1$s. That's as loud as I go; turn up your media volume for more.", all[i].label.lowercased())
            : tr("Voice boost %1$s.", all[i].label.lowercased()))
    }

    static let liveWords: [(LiveItem, [String])] = [
        (.COUNTRY, ["country"]), (.STATE, ["state", "province"]), (.COUNTY, ["county"]),
        (.CITY, ["city", "cities", "town"]), (.NEIGHBORHOOD, ["neighborhoods?", "neighbourhoods?"]),
        (.ZIP, ["zip( codes?)?", "postal codes?", "postcodes?"]), (.STREET, ["street names?", "streets"]),
        (.ADDRESS, ["address(es)?", "house numbers?"]), (.TRAFFIC_LIGHTS, ["traffic lights?", "stop ?lights?", "signals"]),
        (.INTERSECTIONS, ["intersections?", "cross streets?"]), (.PLACES, ["places", "points? of interest", "businesses"]),
    ]

    /// Settings by name: "turn off street names", "use clock face directions", "set street verbosity to brief".
    private func other(_ t: String) {
        func has(_ w: String...) -> Bool { w.contains { Rx("\\b\($0)\\b").contains(t) } }
        func hasAny(_ w: [String]) -> Bool { w.contains { Rx("\\b\($0)\\b").contains(t) } }
        if !CommandParser.settingAction.contains(t) && !has("verbosity", "ducking", "boost", "pitch", "louder", "quieter", "higher", "lower", "faster", "slower") {
            say(tr("Sorry, I didn't get that. I heard: %1$s. Say what can I say for a list.", t)); return
        }
        let off = has("off", "disable", "stop announcing", "do not announce", "dont announce", "don't announce", "hide", "mute")
        let on = !off && has("on", "enable", "announce", "start announcing", "show", "unmute")
        let guiding = has("while guiding", "during guidance", "while guided", "when guided", "on routes?", "while navigating")

        if has("parakeet", "parrot ?keet") { VoiceControl.shared.setEngine(.PARAKEET); say(tr("Speech recognition: Parakeet.")); return }
        if has("phone'?s? (speech )?recogni\\w*", "phone speech") { VoiceControl.shared.setEngine(.PHONE); say(tr("Speech recognition: your phone's.")); return }

        if let item = CommandRunner.liveWords.first(where: { hasAny($0.1) })?.0, on || off {
            s.set(item, !off, guiding: guiding)
            say("\(item.label) \(off ? "off" : "on")\(guiding ? " while guiding" : "").")
            return
        }

        func flag(_ name: String, _ words: [String], _ setter: (Bool) -> Void) -> Bool {
            if !hasAny(words) { return false }
            let value: Bool
            if has("don't avoid", "dont avoid", "do not avoid", "stop avoiding", "allow") { value = false }
            else if has("avoid", "prefer") { value = true }
            else if off { value = false } else if on { value = true } else { return false }
            setter(value); say("\(name) \(value ? "on" : "off")."); return true
        }
        if flag("Avoid highways", ["highways?", "freeways?", "motorways?"], { s.avoidHighways = $0 }) { return }
        if flag("Avoid tolls", ["tolls?", "toll roads?"], { s.avoidTolls = $0 }) { return }
        if flag("Avoid ferries", ["ferry", "ferries"], { s.avoidFerries = $0 }) { return }
        if flag("Avoid stairs", ["stairs", "steps"], { s.avoidStairs = $0 }) { return }
        if flag("Prefer sidewalks", ["sidewalks?"], { s.preferSidewalks = $0 }) { return }
        if flag("Avoid alleys", ["alleys?", "alleyways?"], { s.avoidAlleys = $0 }) { return }
        if flag("Prefer lit streets", ["lit streets?", "street ?lights?"], { s.preferLitStreets = $0 }) { return }
        if flag("Vibration", ["vibrat\\w*"], { s.vibrate = $0 }) { return }
        if flag("Shake for where am I", ["shake", "shaking"], { s.shakeWhereAmI = $0 }) { return }
        if flag("GPS signal announcements", ["gps (signal )?announcements?", "gps signal"], { s.announceGps = $0 }) { return }
        if flag("Practice mode", ["practice mode", "simulat\\w*"], { s.simulate = $0 }) { return }

        func choose<T>(_ name: String, _ words: [String], _ options: [(T, [String])], _ setter: (T) -> Void, _ label: (T) -> String) -> Bool {
            if !hasAny(words) { return false }
            guard let pick = options.first(where: { hasAny($0.1) })?.0 else {
                say("Which \(name)? \(options.map { label($0.0) }.joined(separator: ", ")).") ; return true
            }
            setter(pick); say("\(name): \(label(pick))."); return true
        }
        let verb: [(Verbosity, [String])] = [(.BRIEF, ["brief", "short", "less"]), (.NORMAL, ["normal", "medium", "default"]), (.DETAILED, ["detailed", "detail", "full", "more", "verbose"])]
        if has("where am i") && choose("Where am I", ["where am i"], verb, { s.whereAmIVerbosity = $0 }, { $0.label }) { return }
        if has("verbosity", "detail", "brief", "detailed") {
            if choose("Street verbosity", ["streets?"], verb, { s.streetVerbosity = $0 }, { $0.label }) { return }
            if choose("Intersection verbosity", ["intersections?"], verb, { s.intersectionVerbosity = IntersectionStyle(rawValue: $0.rawValue)! }, { $0.label }) { return }
            if choose("Places verbosity", ["places?"], verb, { s.placeVerbosity = $0 }, { $0.label }) { return }
            if choose("Area verbosity", ["areas?", "city", "cities", "county", "state", "zip"], verb, { s.areaVerbosity = $0 }, { $0.label }) { return }
        }
        if choose("Directions", ["clock", "relative", "directions?", "left and right"], [(DirectionStyle.CLOCK, ["clock"]), (.RELATIVE, ["relative", "left and right", "ahead", "left right"])],
                  { s.directionStyle = $0 }, { $0 == .CLOCK ? tr("clock face") : tr("left, right, ahead and behind") }) { return }
        if choose("Units", ["units?", "feet", "yards", "meters", "metres", "metric", "imperial"],
                  [(UnitsSetting.FEET, ["feet", "imperial", "miles"]), (.YARDS, ["yards"]), (.METERS_MILES, ["meters and miles", "metres and miles"]), (.METERS, ["meters", "metres", "metric", "kilometers"])],
                  { s.units = $0 }, { $0.label }) { return }
        if choose("Route type", ["route type", "fastest", "shortest", "quickest"], [(RouteType.FASTEST, ["fastest", "quickest"]), (.SHORTEST, ["shortest"])], { s.routeType = $0 }, { $0.label }) { return }
        if choose("Audio ducking", ["duck\\w*"], [(AudioDucking.OFF, ["off", "no", "disable"]), (.LIGHT, ["light", "low"]), (.MEDIUM, ["medium"]), (.STRONG, ["strong", "high", "heavy"])],
                  { s.audioDucking = $0; Speaker.shared.applyAudio() }, { $0.label }) { return }
        if choose("Voice boost", ["voice boost", "boost"], [(VoiceBoost.OFF, ["off", "no"]), (.LIGHT, ["light", "low"]), (.MEDIUM, ["medium"]), (.STRONG, ["strong", "high", "max\\w*"])],
                  { s.voiceBoost = $0 }, { $0.label }) { return }
        if choose("Shake strength", ["shake strength", "shake sensitivity"], [(ShakeStrength.LIGHT, ["light", "easy"]), (.MEDIUM, ["medium"]), (.FIRM, ["firm", "hard", "strong"])],
                  { s.shakeStrength = $0 }, { $0.label }) { return }
        if choose("GPS accuracy", ["gps accuracy", "accuracy"], [(GpsAccuracy.TIGHT, ["tight", "most accurate", "high"]), (.MEDIUM, ["medium"]), (.LOOSE, ["loose", "low", "more places"])],
                  { s.gpsAccuracy = $0 }, { $0.label }) { return }
        if choose("Arrival distance", ["arrival( distance)?", "arrive"], [(ArrivalDistance.CLOSE, ["close", "short", "15"]), (.NORMAL, ["normal", "30"]), (.WIDE, ["wide", "far", "50"])],
                  { s.arrivalDistance = $0 }, { $0.label }) { return }
        if choose("Announce intersections ahead", ["intersections? (ahead|early|distance)", "announce intersections"],
                  [(AnnounceDistance.CLOSE, ["close", "50"]), (.NORMAL, ["normal", "100"]), (.EARLY, ["early", "150"]), (.VERY_EARLY, ["very early", "200"])],
                  { s.intersectionDistance = $0 }, { $0.label }) { return }
        if has("pitch") {
            s.speechPitch = min(2, max(0.5, s.speechPitch + (has("higher", "up", "raise") ? 0.1 : -0.1)))
            say(tr("Pitch %1$s.", String(format: "%.1f", s.speechPitch))); return
        }
        say(tr("Sorry, I didn't get that. I heard: %1$s. Say what can I say for a list.", t))
    }

    static var help: String { tr("Talk naturally, in as few words as you like. For example: McDonald's. Nearest gas station. Drive home. Where's the closest pharmacy, then go. where am I. Get me driving directions to the nearest gas station. Walking directions to 1200 Main Street. Getting warmer to Starbucks. Take me home. Repeat. How far. List the directions. Recalculate. Stop navigation. Switch to motorized, pedestrian or automatic. Pause, or mute. Resume, or unmute. What's around me. Nearest intersection. Is Walgreens open. Call the nearest pharmacy. What's the phone number for Joe's Diner. I'm looking for Pulido's, help me find the door. Turn the wand on or off. Beacon on the nearest bus stop. Beacon off. Where's the beacon. Save this spot as home. Call Aira, or call Be My Eyes. Turn off street names. Turn on traffic lights while guiding. Speak faster or slower. Speech rate 3. Louder or quieter. Audio ducking strong. Use clock face directions. Use meters. Avoid highways. Street verbosity detailed. Open the camera to find the door. Go to settings. Check for updates. Go to sleep when you're done, or stop listening to turn voice control off.") }
}
