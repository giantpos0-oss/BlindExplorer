import SwiftUI

/// The Explore tab: Where am I, and live exploration on or off.
struct ExploreView: View {
    @ObservedObject private var live = LiveExplorer.shared
    @ObservedObject private var regions = Regions.shared

    var body: some View {
        NavigationStack {
            List {
                if regions.installedIds.isEmpty {
                    Text(tr("No maps downloaded yet. BlindExplorer needs the map for your area to work."))
                }
                Button(tr("Where am I")) { Task { await live.whereAmI() } }
                Toggle(tr("Live exploration"), isOn: Binding(get: { live.running }, set: { live.setRunning($0) }))
                if let st = live.street { Text(tr("On %1$s.", st)) }
                Text(live.vehicle ? tr("Motorized mode.") : tr("Pedestrian mode."))
            }
            .navigationTitle(tr("Explore"))
        }
    }
}
