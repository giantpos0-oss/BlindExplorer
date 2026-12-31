import Foundation
import BackgroundTasks
import UserNotifications
import Network

/// Map updates, in the background: iOS lets BlindExplorer check every few hours for newer builds of the maps
/// you have, even when it's closed. On Wi-Fi, with Update maps automatically on, it downloads them;
/// otherwise, and in any case once they're done, a notification says so. Tap it for Map manager.
enum MapUpdates {
    static let taskId = "com.willwalsh.blindexplorer.map-updates"
    static let openMapsKey = "open_offline_maps"

    static func register() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: taskId, using: nil) { task in
            schedule()
            let work = Task { await check(); task.setTaskCompleted(success: true) }
            task.expirationHandler = { work.cancel() }
        }
    }

    static func schedule() {
        let req = BGAppRefreshTaskRequest(identifier: taskId)
        req.earliestBeginDate = Date(timeIntervalSinceNow: 6 * 3600)
        try? BGTaskScheduler.shared.submit(req)
    }

    static func notify(_ title: String, _ text: String) {
        let c = UNMutableNotificationContent()
        c.title = title; c.body = text; c.userInfo = [openMapsKey: true]
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "map-updates", content: c, trigger: nil))
    }

    /// Whether the phone is on Wi-Fi or another unmetered connection right now.
    static func unmetered() async -> Bool {
        await withCheckedContinuation { cont in
            let m = NWPathMonitor()
            m.pathUpdateHandler = { path in m.cancel(); cont.resume(returning: path.status == .satisfied && !path.isExpensive && !path.isConstrained) }
            m.start(queue: .global())
        }
    }

    /// Checks, and downloads on Wi-Fi when allowed.
    @MainActor static func check() async {
        let regions = Regions.shared
        await regions.loadCatalog()
        let newer = regions.catalog.filter { regions.hasUpdate($0) }
        if newer.isEmpty { return }
        let wifi = await unmetered()
        let names = newer.map(\.name).joined(separator: ", ")
        if !wifi || !Settings.shared.autoUpdateMaps {
            notify(tr("Map update ready: %1$s", names), tr("Newer maps are ready: %1$s. Tap to update them in Map manager", names) + (wifi ? "." : tr(", ideally on Wi-Fi.")))
            return
        }
        var done: [String] = [], failed: [String] = []
        for r in newer {
            do { try await regions.download(r); done.append(r.name); AppLog.i("Maps", "Updated \(r.name)") }
            catch { failed.append(r.name); AppLog.e("Maps", "Update failed: \(r.name)", error) }
        }
        if !done.isEmpty {
            notify(tr("Maps updated: %1$s", done.joined(separator: ", ")),
                   tr("Updated: %1$s.", done.joined(separator: ", ")) + (failed.isEmpty ? "" : tr(" Didn't update: %1$s; tap to try in Map manager.", failed.joined(separator: ", "))))
        } else if !failed.isEmpty {
            notify(tr("Map update didn't finish"), tr("Didn't update: %1$s. Tap to try in Map manager.", failed.joined(separator: ", ")))
        }
    }
}
