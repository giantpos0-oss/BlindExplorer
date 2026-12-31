import UIKit
import UserNotifications

/// Aira and Be My Eyes: a sighted person on a video call, for the last few feet to the door. BlindExplorer opens
/// the app; you start the call there. Neither app lets other apps start a call.
@MainActor
enum VisualHelp {
    /// When guidance last said you'd arrived; the Call button stays on the Explore tab for 10 minutes.
    static var arrivedAt = Date.distantPast
    static func recentlyArrived() -> Bool { Date().timeIntervalSince(arrivedAt) < 600 }

    private static func url(_ h: ArrivalHelp) -> URL? { h.pkg.flatMap { URL(string: "\($0)://") } }

    static func installed(_ h: ArrivalHelp) -> Bool { url(h).map { UIApplication.shared.canOpenURL($0) } ?? false }
    static func installedApps() -> [ArrivalHelp] { ArrivalHelp.allCases.filter(installed) }

    /// The apps to offer for a setting: with Ask each time, every one installed; otherwise the one chosen, if installed.
    static func offered(_ h: ArrivalHelp) -> [ArrivalHelp] {
        switch h {
        case .OFF: return []
        case .ASK: return installedApps()
        default: return installed(h) ? [h] : []
        }
    }

    /// Opens the app. When BlindExplorer isn't on screen, iOS doesn't allow that, so a notification is posted
    /// instead: tap it to open the app.
    @discardableResult static func open(_ h: ArrivalHelp) -> Bool {
        guard let u = url(h) else { return false }
        if UIApplication.shared.applicationState == .active { UIApplication.shared.open(u); return true }
        let c = UNMutableNotificationContent()
        c.title = tr("Call %1$s", h.label)
        c.body = tr("Tap to open %1$s for help with the last few feet.", h.label)
        c.userInfo = ["open_url": u.absoluteString]
        c.interruptionLevel = .timeSensitive
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "arrival_help", content: c, trigger: nil))
        return false
    }
}
