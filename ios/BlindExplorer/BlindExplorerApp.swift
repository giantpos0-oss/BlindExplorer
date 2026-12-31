import SwiftUI

@main
struct BlindExplorerApp: App {
    var body: some Scene {
        WindowGroup { RootView() }
    }
}

/// The tabs: Explore, and Settings and help. Where to, Places, Favorites and Map browsing follow as the
/// port goes on.
struct RootView: View {
    var body: some View {
        TabView {
            ExploreView().tabItem { Label(tr("Explore"), systemImage: "location.north.circle") }
            SettingsHelpView().tabItem { Label(tr("Settings and help"), systemImage: "gearshape") }
        }
        .onAppear { LocationHub.shared.requestPermission() }
    }
}
