import SwiftUI

/// With no maps downloaded, BlindExplorer finds where you are as soon as it starts and asks whether to download
/// the map for there. Asked once each time BlindExplorer starts, until a map is downloaded.
@MainActor
final class FirstMap: ObservableObject {
    static let shared = FirstMap()
    struct Offer { let map: RegionInfo; var question: String? = nil; var done: String? = nil }
    @Published var offer: Offer?
    private var checked = false

    /// The smallest published map around p: boxes overlap near borders.
    static func mapFor(_ catalog: [RegionInfo], _ p: LatLon) -> RegionInfo? {
        catalog.filter { $0.covers(p) }.min { ($0.maxLat - $0.minLat) * ($0.maxLon - $0.minLon) < ($1.maxLat - $1.minLat) * ($1.maxLon - $1.minLon) }
    }

    func check() async {
        if checked { return }
        checked = true
        let r = Regions.shared
        if !Offline.shared.installed.isEmpty || !r.progress.isEmpty { return }
        // A first GPS fix can take a while indoors; give it two minutes.
        var here: LatLon?
        for _ in 0..<240 { if let f = LocationHub.shared.fix { here = f.pos; break }; try? await Task.sleep(nanoseconds: 500_000_000) }
        guard let here else { return }
        if r.catalog.isEmpty { await r.loadCatalog() }
        if r.catalog.isEmpty || !Offline.shared.installed.isEmpty || !r.progress.isEmpty { return }
        if let map = FirstMap.mapFor(r.catalog, here) { offer = Offer(map: map) }
        else { Speaker.shared.say(tr("There's no map for your current location yet. You can see every map in Settings and help, Map manager."), interrupt: true) }
    }

    func accept(_ o: Offer) {
        offer = nil
        Speaker.shared.say(tr("Downloading the %1$s map. You can keep using BlindExplorer.", o.map.name), interrupt: true)
        Task {
            do { try await Regions.shared.download(o.map); Speaker.shared.say(o.done ?? tr("The %1$s map is ready.", o.map.name), interrupt: true) }
            catch { Speaker.shared.say(tr("The %1$s map didn't download: %2$s", o.map.name, error.localizedDescription), interrupt: true) }
        }
    }
}

/// Search your downloaded maps, and when they find nothing, look the address or place up online: then it's found
/// on your maps in the map's own words, or, when it's on a map you haven't downloaded, you're asked whether to
/// download that map.
@MainActor
enum FindAnywhere {
    struct Result { let places: [Place]; let note: String? }

    static func search(_ q: String, here: LatLon?, onLookingOnline: () -> Void = {}) async throws -> Result {
        let list = (try? await Task.detached { try Offline.shared.search(q, near: here) }.value) ?? []
        if !list.isEmpty { return Result(places: list, note: nil) }
        onLookingOnline()
        guard let found = await OnlineLookup.find(q, near: here) else { return Result(places: [], note: nil) }
        if Offline.shared.regionFor(found.pos) != nil {
            let joined = [found.number, found.street].compactMap { $0 }.joined(separator: " ")
            let words = joined.isEmpty ? found.label : joined
            let again = ((try? await Task.detached { try Offline.shared.search(words, near: found.pos) }.value) ?? []).filter { Geo.distance(found.pos, $0.pos) < 2000 }
            return Result(places: again.isEmpty ? [Place(name: found.label, pos: found.pos, address: found.label, kind: tr("Address"))] : again, note: nil)
        }
        let r = Regions.shared
        if r.catalog.isEmpty { await r.loadCatalog() }
        guard let map = FirstMap.mapFor(r.catalog, found.pos) else { return Result(places: [], note: tr("%1$s isn't on any BlindExplorer map yet.", found.label)) }
        if r.progress[map.id] == nil {
            FirstMap.shared.offer = FirstMap.Offer(map: map,
                question: tr("%1$s is on the %2$s map, which you haven't downloaded. Do you want to download it? It's %3$s.", found.label, map.name, Regions.sizeWords(map.totalSize)),
                done: tr("The %1$s map is ready. Search again to find %2$s.", map.name, found.label))
        }
        return Result(places: [], note: tr("%1$s is on the %2$s map, which you haven't downloaded.", found.label, map.name))
    }
}

/// Search results stay while you move between tabs.
@MainActor
final class RouteSearch: ObservableObject {
    static let shared = RouteSearch()
    @Published var query = ""
    @Published var results: [Place] = []
    @Published var note = ""
    @Published var searching = false
}

/// The Where to tab: an address or place name, Clear text beside it, Search, then the results.
struct WhereToView: View {
    @ObservedObject private var rs = RouteSearch.shared
    @ObservedObject private var loc = LocationHub.shared
    @FocusState private var focused: Bool

    private func search() {
        let q = rs.query.trimmingCharacters(in: .whitespaces)
        if q.isEmpty { return }
        focused = false
        rs.searching = true
        rs.note = tr("Searching.")
        Task {
            do {
                let r = try await FindAnywhere.search(q, here: loc.fix?.pos) { rs.note = tr("Nothing on your maps. Looking it up online.") }
                rs.results = r.places
                rs.note = r.note ?? (r.places.isEmpty ? tr("Nothing found for %1$s.", q) : tr("%1$s results.", r.places.count))
            } catch { rs.note = error.localizedDescription.isEmpty ? tr("Search didn't work.") : error.localizedDescription }
            rs.searching = false
            Speaker.shared.say(rs.note, interrupt: true)
        }
    }

    var body: some View {
        Page {
            Heading(tr("Where to?"))
            HStack {
                TextField(tr("Address or place name"), text: $rs.query)
                    .submitLabel(.search).onSubmit(search).focused($focused)
                    .font(.system(size: 18)).padding(12)
                    .overlay(RoundedRectangle(cornerRadius: 8).stroke(.secondary))
                // Empties the search field and the results, and puts you back in the field to type again.
                Button(tr("Clear text")) {
                    rs.query = ""; rs.results = []; rs.note = ""
                    focused = true
                    Speaker.shared.say(tr("Search cleared."), interrupt: true)
                }
                .buttonStyle(.borderedProminent).frame(minHeight: 56)
            }
            BigButton(rs.searching ? tr("Searching") : tr("Search")) { search() }
            if !rs.note.isEmpty { BodyText(rs.note) }
            ForEach(rs.results) { p in PlaceRow(listed: p, distance: loc.fix.map { Geo.distance($0.pos, p.pos) }) }
        }
    }
}

/// The Favorites tab: save where you are, then your favorites, nearest first.
struct FavoritesView: View {
    @ObservedObject private var favs = Favorites.shared
    @ObservedObject private var loc = LocationHub.shared
    @State private var order: [Place] = []
    @AccessibilityFocusState private var focusedName: String?

    var body: some View {
        Page {
            BigButton(tr("Save my current location")) {
                guard let fix = loc.fix else { Speaker.shared.say(tr("No GPS position yet."), interrupt: true); return }
                Task {
                    let info = await Task.detached { Offline.shared.areaInfo(fix.pos) }.value
                    let name = info?.address ?? info?.street ?? tr("Saved spot %1$s", favs.items.count + 1)
                    PlaceActions.addFavorite(Place(name: name, pos: fix.pos, address: info?.address ?? "", kind: tr("Saved location")))
                }
            }
            Heading(tr("Favorites"))
            if favs.items.isEmpty { BodyText(tr("No favorites yet. Add places from search results, places nearby, or save where you are.")) }
            // Nearest first, in the order they were when the tab opened (or the list changed), so the list doesn't
            // reshuffle under VoiceOver as you walk; the distances themselves keep up.
            ForEach(order) { p in
                PlaceRow(listed: p, distance: loc.fix.map { Geo.distance($0.pos, p.pos) }, inFavorites: true)
                    .accessibilityFocused($focusedName, equals: p.id)
            }
        }
        .onAppear(perform: sort)
        .onChange(of: favs.items.map(\.id)) { _ in sort() }
        .onReceive(Timer.publish(every: 1, on: .main, in: .common).autoconnect()) { _ in countdown() }
    }

    private func sort() {
        let start = loc.fix?.pos
        order = favs.items.sorted { a, b in (start.map { Geo.distance($0, a.pos) } ?? 0) < (start.map { Geo.distance($0, b.pos) } ?? 0) }
    }

    // Like BlindSquare: while VoiceOver stays on a favorite, its distance is spoken as it changes, counting down.
    @State private var lastKey: String?
    @State private var lastD = 0.0
    @State private var lastAt = Date.distantPast
    @State private var arrivedKey: String?
    private func countdown() {
        guard Settings.shared.favoriteCountdown, UIAccessibility.isVoiceOverRunning,
              let key = focusedName, let p = order.first(where: { $0.id == key }), let f = loc.fix else { lastKey = nil; return }
        let d = Geo.distance(f.pos, p.pos)
        let now = Date()
        if key != lastKey { lastKey = key; lastD = d; lastAt = now; return }
        if d <= 10 { if arrivedKey != key { arrivedKey = key; Speaker.shared.say(tr("At %1$s.", p.name)); lastD = d; lastAt = now }; return }
        if d > 20 { arrivedKey = nil }
        let step = d < 50 ? 3.0 : d < 200 ? 10.0 : d < 1000 ? 50.0 : 200.0
        if abs(d - lastD) >= step && now.timeIntervalSince(lastAt) >= 3 { Speaker.shared.say(Units.words(d)); lastD = d; lastAt = now }
    }
}
