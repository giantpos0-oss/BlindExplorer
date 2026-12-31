import SwiftUI

@main
struct BlindExplorerApp: App {
    var body: some Scene {
        WindowGroup { RootView() }
    }
}

/// The tabs: Explore, Where to, and Settings and help. Places, Favorites and Map browsing follow as the
/// port goes on.
struct RootView: View {
    var body: some View {
        TabView {
            ExploreView().tabItem { Label(tr("Explore"), systemImage: "location.north.circle") }
            WhereToView().tabItem { Label(tr("Where to"), systemImage: "magnifyingglass") }
            SettingsHelpView().tabItem { Label(tr("Settings and help"), systemImage: "gearshape") }
        }
        .onAppear { LocationHub.shared.requestPermission() }
    }
}
