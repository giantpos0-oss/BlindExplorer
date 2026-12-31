import SwiftUI

/// The five tabs across the bottom, left to right.
enum Tab: String, CaseIterable {
    case EXPLORE, BROWSE, ROUTES, FAVORITES, HELP
    var label: String {
        switch self {
        case .EXPLORE: return tr("Explore")
        case .BROWSE: return tr("Map browsing")
        case .ROUTES: return tr("Where to")
        case .FAVORITES: return tr("Favorites")
        case .HELP: return tr("Settings and help")
        }
    }
    var icon: String {
        switch self {
        case .EXPLORE: return "safari"
        case .BROWSE: return "map"
        case .ROUTES: return "arrow.triangle.turn.up.right.diamond"
        case .FAVORITES: return "star.fill"
        case .HELP: return "gearshape.fill"
        }
    }
}

/// The pages of the Settings and help tab.
enum SettingsPage: String, CaseIterable {
    case MAIN, SPEECH, ANNOUNCEMENTS, ROUTES, UNITS, ACCURACY, GESTURES, GLASSES, MAPS, REPORTS, UPDATES, VOICE, BACKUP, GUIDE, LICENSES
    var title: String {
        switch self {
        case .MAIN: return tr("Settings and help")
        case .SPEECH: return tr("Speech")
        case .ANNOUNCEMENTS: return tr("Announcements and verbosity")
        case .ROUTES: return tr("Routes")
        case .UNITS: return tr("Units and directions")
        case .ACCURACY: return tr("GPS accuracy and arrival")
        case .GESTURES: return tr("Shake and What's Around wand")
        case .GLASSES: return tr("Meta glasses")
        case .MAPS: return tr("Map manager")
        case .REPORTS: return tr("Map reports and fixes")
        case .UPDATES: return tr("Updates")
        case .VOICE: return tr("Voice control")
        case .BACKUP: return tr("Back up and restore")
        case .GUIDE: return tr("User guide")
        case .LICENSES: return tr("Open source licenses")
        }
    }
}

/// Everything a report starts with: where, which place, and what BlindExplorer said there.
struct ReportRequest: Identifiable { let id = UUID(); let pos: LatLon; var place: Place? = nil; var heard: String? = nil; var problem: Problem? = nil }

/// A favorite being named: adding a new one (saved only when you choose Save), or renaming one already saved.
struct FavoriteNaming: Identifiable { let id = UUID(); let place: Place; let adding: Bool }

/// Which tab is showing, the open settings page and option, and the dialogs over everything.
@MainActor
final class AppNav: ObservableObject {
    static let shared = AppNav()
    @Published var tab: Tab = .EXPLORE
    /// The page showing on the Settings and help tab.
    @Published var settingsPage: SettingsPage = .MAIN
    /// The single option open inside a settings page, by title, or nil.
    @Published var settingsOption: String?
    /// The option whose screen was last opened, so coming back puts VoiceOver on it again.
    var lastOption: String?
    /// A sub-screen of the Active route tab, by title, or nil.
    @Published var routePage: String?
    @Published var browseFrom: Place?
    @Published var report: ReportRequest?
    @Published var favoriteName: FavoriteNaming?
    @Published var hours: Place?
    /// When set, the Camera screen is open in this mode, over whichever tab you were on.
    @Published var camera: CameraMode?
    /// The place whose door, sign or house number the camera is looking for.
    var doorTarget: Place?

    var guiding: Bool { Guidance.shared.active }

    /// True when the current screen is a sub-screen with somewhere to go up to.
    var canGoUp: Bool {
        camera != nil || (tab == .HELP && (settingsPage != .MAIN || settingsOption != nil)) || (tab == .EXPLORE && guiding && routePage != nil)
    }

    func up() {
        if camera != nil { camera = nil; return }
        if tab == .EXPLORE { routePage = nil; return }
        if tab != .HELP { return }
        if settingsOption != nil { settingsOption = nil } else { settingsPage = .MAIN }
    }

    func openPage(_ p: SettingsPage) { settingsOption = nil; settingsPage = p }

    var title: String {
        if camera != nil { return tr("Camera") }
        if tab == .HELP { return settingsOption ?? settingsPage.title }
        if tab == .EXPLORE && guiding { return routePage ?? tr("Active route") }
        return tab.label
    }

    /// The label for a tab at the bottom: the first is Active route while guiding.
    func label(_ t: Tab) -> String { t == .EXPLORE && guiding ? tr("Active route") : t.label }

    /// Back to how BlindExplorer looks when it first opens.
    func reset() { tab = .EXPLORE; settingsPage = .MAIN; settingsOption = nil; routePage = nil; camera = nil }
}
