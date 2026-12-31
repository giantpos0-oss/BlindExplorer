import SwiftUI
import UserNotifications

@main
struct BlindExplorerApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var delegate
    var body: some Scene { WindowGroup { RootView() } }
}

final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(_ app: UIApplication, didFinishLaunchingWithOptions o: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        AppLog.start()
        MapUpdates.register()
        MapUpdates.schedule()
        UNUserNotificationCenter.current().delegate = self
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }
        return true
    }

    /// A notification was tapped: map updates open Map manager; arrival help opens Aira or Be My Eyes.
    func userNotificationCenter(_ c: UNUserNotificationCenter, didReceive r: UNNotificationResponse) async {
        let info = r.notification.request.content.userInfo
        await MainActor.run {
            if info[MapUpdates.openMapsKey] as? Bool == true {
                AppNav.shared.tab = .HELP; AppNav.shared.settingsOption = nil; AppNav.shared.settingsPage = .MAPS
            }
            if let s = info["open_url"] as? String, let u = URL(string: s) { UIApplication.shared.open(u) }
        }
    }

    func userNotificationCenter(_ c: UNUserNotificationCenter, willPresent n: UNNotification) async -> UNNotificationPresentationOptions { [.banner, .sound] }
}

/// The whole app: a bar at the top with Navigate up, the screen's title and Pause; the five tabs at the bottom;
/// and the dialogs that can come up over any tab.
struct RootView: View {
    @ObservedObject private var nav = AppNav.shared
    @ObservedObject private var loc = LocationHub.shared
    @ObservedObject private var guidance = Guidance.shared
    @ObservedObject private var s = Settings.shared
    @ObservedObject private var firstMap = FirstMap.shared
    @Environment(\.colorScheme) private var scheme
    @Environment(\.scenePhase) private var phase

    var body: some View {
        let c = Palette(dark: scheme == .dark)
        Group {
            if loc.authorized { app(c) } else { permission(c) }
        }
        .environment(\.palette, c)
        .tint(c.primary)
        .onAppear {
            nav.reset()
            if loc.authorized { AppCore.shared.start() } else { loc.requestPermission() }
        }
        .onChange(of: loc.authorized) { ok in if ok { AppCore.shared.start(); loc.requestAlways() } }
        .onChange(of: phase) { p in if p == .active && loc.authorized { AppCore.shared.start() } }
    }

    private func permission(_ c: Palette) -> some View {
        VStack(alignment: .leading) {
            Text(tr("BlindExplorer needs your location to tell you where you are and guide you.")).font(.system(size: 20))
            BigButton(tr("Allow location")) {
                if CLAuthorizationStatusDenied() { if let u = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(u) } }
                else { loc.requestPermission() }
            }
            Spacer()
        }
        .padding(24).background(c.background).foregroundStyle(c.onBackground)
    }

    private func topBar(_ c: Palette) -> some View {
        HStack {
            if nav.canGoUp {
                Button { nav.up() } label: { Image(systemName: "chevron.backward").font(.title2) }
                    .accessibilityLabel(tr("Navigate up")).frame(minWidth: 44, minHeight: 44)
            }
            Text(nav.title).font(.system(size: 22, weight: .bold)).accessibilityAddTraits(.isHeader).lineLimit(2)
            Spacer()
            Button { AppCore.shared.togglePause() } label: {
                Text(s.liveExploration ? tr("Pause") : tr("Resume")).font(.system(size: 18, weight: .bold))
                    .padding(.horizontal, 14).padding(.vertical, 8)
                    .overlay(Capsule().stroke(c.primary, lineWidth: 2))
            }
            .buttonStyle(.plain)
        }
        .padding(.horizontal, 12).padding(.vertical, 6)
        .background(c.surface)
    }

    @ViewBuilder private func content(_ t: Tab) -> some View {
        if nav.camera != nil { CameraView(mode: nav.camera!) }
        else {
            switch t {
            case .EXPLORE: if guidance.active { ActiveRouteView() } else { ExploreView() }
            case .BROWSE: BrowseView()
            case .ROUTES: WhereToView()
            case .FAVORITES: FavoritesView()
            case .HELP: SettingsHelpView()
            }
        }
    }

    private func app(_ c: Palette) -> some View {
        VStack(spacing: 0) {
            topBar(c)
            TabView(selection: $nav.tab) {
                ForEach(Tab.allCases, id: \.self) { t in
                    content(t)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(c.background)
                        .tabItem { Label(nav.label(t), systemImage: t.icon) }
                        .tag(t)
                }
            }
        }
        .background(c.background)
        .foregroundStyle(c.onBackground)
        .sheet(item: $nav.report) { ReportSheet(req: $0) }
        .sheet(item: $nav.favoriteName) { FavoriteNameSheet(naming: $0) }
        .sheet(item: Binding(get: { nav.hours.map { HoursItem(place: $0) } }, set: { if $0 == nil { nav.hours = nil } })) { HoursSheet(place: $0.place) }
        .alert(firstMap.offer?.question == nil ? tr("No map yet") : tr("Download a map?"), isPresented: Binding(get: { firstMap.offer != nil }, set: { if !$0 { firstMap.offer = nil } }), presenting: firstMap.offer) { o in
            Button(tr("Yes")) { firstMap.accept(o) }
            Button(tr("No"), role: .cancel) { firstMap.offer = nil; Speaker.shared.say(tr("You can download maps any time in Settings and help, Map manager."), interrupt: true) }
        } message: { o in
            Text(o.question ?? tr("Do you want to download the map for your current location, %1$s? It's %2$s.", o.map.name, Regions.sizeWords(o.map.totalSize)))
        }
        .alert(tr("Route across two maps"), isPresented: Binding(get: { guidance.crossMapQuestion != nil }, set: { if !$0, let q = guidance.crossMapQuestion { q.answer(false) } }), presenting: guidance.crossMapQuestion) { q in
            Button(tr("Online")) { q.answer(true) }
            Button(tr("Offline"), role: .cancel) { q.answer(false) }
        } message: { q in
            Text(tr("This trip goes from the %1$s map into the %2$s map. An online route is the most accurate. An offline route needs no internet; it joins the two maps where a road crosses between them.", q.fromMap, q.toMap))
        }
        .task { await firstMap.check() }
    }
}

private struct HoursItem: Identifiable { let place: Place; var id: String { place.id } }

import CoreLocation
private func CLAuthorizationStatusDenied() -> Bool { CLLocationManager().authorizationStatus == .denied }
