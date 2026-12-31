import SwiftUI

/// The Explore tab: What's Around wand, voice control, where you are, the beacon, and what's announced as you move.
struct ExploreView: View {
    @ObservedObject private var s = Settings.shared
    @ObservedObject private var wand = WhatsAround.shared
    @ObservedObject private var explorer = LiveExplorer.shared
    @ObservedObject private var beacon = Beacon.shared
    @ObservedObject private var loc = LocationHub.shared
    @ObservedObject private var speaker = Speaker.shared
    @State private var places: [(Place, Double)]?
    @State private var placesNote = ""

    var body: some View {
        Page {
            // What's Around wand is the very first thing on the screen.
            SwitchRow(tr("What's Around wand"), wand.running) { on in s.whatsAround = on; if on { wand.start() } else { wand.stop() } }
            // Voice control, right under the wand: say "wake up", then a command.
            VoiceControlSwitch()
            if !wand.pointingAt.isEmpty { BodyText(wand.pointingAt, size: 18).accessibilityAddTraits(.updatesFrequently) }
            CalmText(read: { explorer.status }).padding(.vertical, 4)
            if let f = loc.fix, !Offline.shared.hasMapFor(f.pos) {
                BodyText(tr("There's no offline map for where you are yet."), size: 18)
                BigButton(tr("Get the offline map")) { AppNav.shared.tab = .HELP }
            }
            // The beacon: beeps that rise in pitch as you get closer.
            if let b = beacon.target {
                Heading(tr("Beacon on %1$s", b.name))
                CalmText(read: { beacon.status }, size: 17)
                BigButton(tr("Say where the beacon is")) { beacon.tell() }
                BigButton(tr("Stop beacon")) { beacon.stop() }
            }
            // Just arrived: a sighted helper for the last few feet.
            if VisualHelp.recentlyArrived() {
                ForEach(VisualHelp.offered(s.arrivalHelp), id: \.self) { h in BigButton(tr("Call %1$s", h.label)) { VisualHelp.open(h) } }
            }
            BigButton(tr("Where am I")) { Task { Speaker.shared.say(await explorer.whereAmI(), interrupt: true) } }
            // Travel mode: one button; each tap moves to the next mode and says it.
            BigButton(tr("Travel mode: %1$s", s.travelMode.label)) {
                let all = TravelModeSetting.allCases
                s.travelMode = all[(all.firstIndex(of: s.travelMode)! + 1) % all.count]
                Speaker.shared.say(tr("Travel mode: %1$s.", s.travelMode.label), interrupt: true)
            }
            BigButton(tr("Camera: crosswalk, door and traffic lights")) { AppNav.shared.camera = .CROSSWALK }
            BigButton(tr("Save this spot as a favorite")) {
                guard let f = loc.fix else { Speaker.shared.say(tr("No GPS position yet."), interrupt: true); return }
                let a = explorer.area
                let name = a?.address ?? explorer.street ?? tr("Saved spot")
                PlaceActions.addFavorite(Place(name: name, pos: f.pos, address: [a?.address, a?.city].compactMap { $0 }.joined(separator: ", "), kind: tr("Saved spot")))
            }
            BigButton(tr("Places nearby")) {
                Task {
                    do {
                        let list = try await explorer.nearbyPlaces()
                        places = list
                        placesNote = list.isEmpty ? tr("No places found nearby.") : tr("%1$s places nearby, nearest first.", list.count)
                    } catch { places = []; placesNote = error.localizedDescription.isEmpty ? tr("Couldn't get places.") : error.localizedDescription }
                    Speaker.shared.say(placesNote, interrupt: true)
                }
            }
            BigButton(tr("Report a map problem")) {
                if let here = loc.fix?.pos { AppNav.shared.report = ReportRequest(pos: here, heard: speaker.history.first) }
                else { Speaker.shared.say(tr("No GPS position yet."), interrupt: true) }
            }
            if let list = places {
                Heading(tr("Places nearby"))
                BodyText(placesNote)
                ForEach(list, id: \.0.id) { p, d in PlaceRow(listed: p, distance: d) }
            }
            Heading(tr("Announce while moving"))
            ForEach(LiveItem.allCases, id: \.self) { item in
                // When a switch is on, it shows the latest information.
                let value = s.isOn(item) ? liveValue(item) : nil
                SwitchRow(value.map { "\(item.label): \($0)" } ?? item.label, s.isOn(item)) { s.set(item, $0) }
            }
            Heading(tr("Recent announcements"))
            if speaker.history.isEmpty { BodyText(tr("Nothing announced yet.")) }
            ForEach(Array(speaker.history.prefix(15).enumerated()), id: \.offset) { _, h in BodyText(h).padding(.vertical, 2) }
        }
    }

    /// The latest value for one live exploration item, or nil if there isn't one yet.
    private func liveValue(_ item: LiveItem) -> String? {
        let a = explorer.area
        let v: String?
        switch item {
        case .COUNTRY: v = a?.country
        case .STATE: v = a?.state
        case .COUNTY: v = a?.county
        case .CITY: v = a?.city
        case .NEIGHBORHOOD: v = a?.neighborhood
        // Digits spaced out so it's read as a zip code, not a number.
        case .ZIP: v = a?.zip.map { $0.filter { $0 != " " }.map(String.init).joined(separator: " ") }
        case .STREET: v = explorer.street
        case .ADDRESS: v = a?.address
        case .INTERSECTIONS: v = explorer.lastIntersection
        case .PLACES: v = explorer.lastPlace
        case .TRAFFIC_LIGHTS: v = nil
        case .EXITS: v = explorer.lastExit
        }
        return v?.isEmpty == true ? nil : v
    }
}

/// The first tab while guidance is running: where you're going, the next instruction and the distances, all
/// updating as you move, and every guidance control in one place.
struct ActiveRouteView: View {
    @ObservedObject private var g = Guidance.shared
    @ObservedObject private var nav = AppNav.shared
    @ObservedObject private var s = Settings.shared
    @ObservedObject private var beacon = Beacon.shared
    @State private var dest: Place?
    static var stepsTitle: String { tr("Step-by-step directions") }
    static var announceTitle: String { tr("Announcements while guiding") }

    var body: some View {
        Page {
            switch nav.routePage {
            case ActiveRouteView.stepsTitle:
                if g.steps.isEmpty { BodyText(tr("No more instructions."), size: 17) }
                ForEach(Array(g.steps.enumerated()), id: \.offset) { i, step in BodyText("\(i + 1). \(step)", size: 18).padding(.vertical, 6) }
            case ActiveRouteView.announceTitle:
                BodyText(tr("What's announced while you're being guided, in every travel mode. The Explore tab's switches are used when you're not being guided."))
                ForEach(LiveItem.allCases, id: \.self) { item in SwitchRow(item.label, s.isOn(item, guiding: true)) { s.set(item, $0, guiding: true) } }
            default: main
            }
        }
        .task(id: g.destination?.id) {
            if let d = g.destination { dest = await Task.detached { Offline.shared.withContact(d) }.value }
        }
    }

    @ViewBuilder private var main: some View {
        let destActions: [(String, () -> Void)] = dest.map { d in
            var l: [(String, () -> Void)] = []
            if Hours.parse(d.hours) != nil { l.append((tr("Opening hours"), { AppNav.shared.hours = d })) }
            if !d.phone.isEmpty { l.append((tr("Call %1$s", d.phone), { PlaceActions.call(d) })) }
            if !d.website.isEmpty { l.append((tr("Open website"), { PlaceActions.openWebsite(d) })) }
            return l
        } ?? []
        let open = dest.flatMap { Hours.status($0.hours) }
        BodyText(tr("%1$s guidance. To. %2$s.", g.mode?.label ?? "", g.destination?.name ?? "") + (open.map { " \($0)." } ?? ""), size: 19)
            .padding(.top, 8)
            .accessibilityActions { ForEach(destActions.indices, id: \.self) { i in Button(destActions[i].0) { destActions[i].1() } } }
        ForEach(destActions.indices, id: \.self) { i in BigButton(destActions[i].0) { destActions[i].1() } }
        CalmText(read: { g.current.isEmpty ? "" : tr("Next: %1$s", g.current) }, size: 19).padding(.vertical, 4)
        CalmText(read: { tr("Remaining: %1$s.", Units.words(g.remaining)) }, size: 17)
        CalmText(read: { tr("Traveled: %1$s.", Units.words(g.traveled)) }, size: 17)
        CalmText(read: { g.status }).padding(.vertical, 4)
        BigButton(tr("Repeat instruction")) { g.repeatInstruction() }
        BigButton(tr("Where am I")) { Task { Speaker.shared.say(await LiveExplorer.shared.whereAmI(), interrupt: true) } }
        BigButton(tr("Recalculate route")) { g.recalculate() }
        // Near the end, the camera opens ready to find the door; otherwise on crosswalks.
        BigButton(tr("Camera")) { AppNav.shared.camera = g.remaining < 100 ? .DOOR : .CROSSWALK }
        ForEach(VisualHelp.offered(s.arrivalHelp), id: \.self) { h in BigButton(tr("Call %1$s", h.label)) { VisualHelp.open(h) } }
        if let d = g.destination {
            if beacon.target == nil { BigButton(tr("Beacon on destination")) { beacon.start(d) } }
            else { BigButton(tr("Stop beacon")) { beacon.stop() } }
        }
        BigButton(ActiveRouteView.stepsTitle) { nav.routePage = ActiveRouteView.stepsTitle }
        BigButton(ActiveRouteView.announceTitle) { nav.routePage = ActiveRouteView.announceTitle }
        BigButton(tr("Report a route problem")) {
            if let p = LocationHub.shared.fix?.pos { AppNav.shared.report = ReportRequest(pos: p, heard: g.current, problem: .ROUTE) }
        }
        BigButton(tr("Stop guidance")) { g.stop() }
    }
}
