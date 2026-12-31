import SwiftUI

/// Map manager: your maps first, with Delete and Update, then every other map by country, each country
/// one button that expands to its maps, with Download all for a country with several.
struct MapManagerView: View {
    @ObservedObject private var regions = Regions.shared
    @State private var open: Set<String> = []
    private let speaker = Speaker.shared

    var body: some View {
        List {
            if !regions.status.isEmpty { Text(regions.status) }
            Button(regions.catalog.isEmpty ? tr("Check for maps") : tr("Check for map updates")) { Task { await regions.loadCatalog() } }

            let mine = regions.catalog.filter { regions.isInstalled($0.id) }
            if mine.isEmpty { Text(tr("No maps downloaded yet. BlindExplorer needs the map for your area to work.")) }
            ForEach(mine) { r in
                if let p = regions.progress[r.id] { Text(tr("Updating %1$s map, %2$s percent", r.name, Int(p * 100))) }
                Button(tr("Delete %1$s map", r.name)) {
                    Task { await regions.delete(r.id); speaker.say(tr("Deleted the %1$s map.", r.name), interrupt: true) }
                }
            }

            let others = Dictionary(grouping: regions.catalog.filter { !regions.isInstalled($0.id) }) { $0.group.isEmpty ? tr("Other maps") : $0.group }
            ForEach(others.keys.sorted(), id: \.self) { country in
                let maps = others[country]!.sorted { $0.name < $1.name }
                let expanded = open.contains(country)
                let n = maps.count == 1 ? tr("1 map") : tr("%1$s maps", maps.count)
                Button(expanded ? tr("Collapse %1$s", country) : tr("Expand %1$s, %2$s%3$s", country, n, "")) {
                    if expanded { open.remove(country) } else { open.insert(country) }
                    speaker.say(expanded ? "\(country) collapsed." : tr("%1$s expanded, %2$s.", country, n), interrupt: true)
                }
                if expanded {
                    let waiting = maps.filter { regions.progress[$0.id] == nil }
                    if maps.count > 1 && waiting.count > 1 {
                        Button(tr("Download all %1$s maps for %2$s, %3$s", waiting.count, country, Regions.sizeWords(waiting.reduce(0) { $0 + $1.totalSize }))) {
                            speaker.say(tr("Downloading %1$s maps for %2$s. You can keep using BlindExplorer.", waiting.count, country), interrupt: true)
                            for r in waiting { start(r, announce: false) }
                        }
                    }
                    ForEach(maps) { r in
                        if let p = regions.progress[r.id] {
                            Text(tr("Downloading %1$s, %2$s percent", r.name, Int(p * 100)))
                        } else {
                            Button(tr("Download %1$s map, %2$s", r.name, Regions.sizeWords(r.totalSize))) { start(r, announce: true) }
                        }
                    }
                }
            }
        }
        .navigationTitle(tr("Map manager"))
        .task { await regions.loadCatalog() }
    }

    private func start(_ r: RegionInfo, announce: Bool) {
        if announce { speaker.say(tr("Downloading the %1$s map. You can keep using BlindExplorer.", r.name), interrupt: true) }
        Task {
            do { try await regions.download(r); speaker.say(tr("The %1$s map is ready.", r.name)) }
            catch { speaker.say(tr("The %1$s map didn't download: %2$s", r.name, error.localizedDescription)) }
        }
    }
}
