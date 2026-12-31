import Foundation
import UIKit
import AVFoundation

/// BlindExplorer's one log, for every part of the app: speech, voice control, GPS, maps, guidance and crashes.
/// Lines go to a small file that survives restarts, so a problem can be sent after it happens.
/// Nothing in it leaves the phone unless you share it yourself.
enum AppLog {
    private static let queue = DispatchQueue(label: "AppLog")
    private static let maxBytes = 400_000
    private static var dir: URL {
        let d = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("logs")
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }
    private static let clock: DateFormatter = { let f = DateFormatter(); f.dateFormat = "MM-dd HH:mm:ss.SSS"; f.locale = Locale(identifier: "en_US_POSIX"); return f }()

    static func start() {
        NSSetUncaughtExceptionHandler { e in
            AppLog.write("CRASH", "\(e.name.rawValue): \(e.reason ?? "") \(e.callStackSymbols.joined(separator: "\n"))", now: true)
        }
        i("App", "Started \(AppInfo.version) (iOS)")
    }

    static func i(_ tag: String, _ msg: String) { write(tag, msg) }
    static func e(_ tag: String, _ msg: String, _ error: Error? = nil) { write(tag, "ERROR \(msg)" + (error.map { ": \($0)" } ?? "")) }

    private static func write(_ tag: String, _ msg: String, now: Bool = false) {
        let line = "\(clock.string(from: Date())) [\(tag)] \(msg)\n"
        let job = {
            let f = dir.appendingPathComponent("app.log"), old = dir.appendingPathComponent("app.1.log")
            if let size = (try? FileManager.default.attributesOfItem(atPath: f.path))?[.size] as? Int, size > maxBytes {
                try? FileManager.default.removeItem(at: old); try? FileManager.default.moveItem(at: f, to: old)
            }
            if let h = try? FileHandle(forWritingTo: f) { h.seekToEndOfFile(); h.write(Data(line.utf8)); try? h.close() }
            else { try? Data(line.utf8).write(to: f) }
        }
        if now { job() } else { queue.async(execute: job) }
    }

    /// Everything worth sending in one text: the phone, the app, and its log.
    @MainActor static func report() -> String {
        let s = Settings.shared
        let d = UIDevice.current
        var head = "BlindExplorer \(AppInfo.version) (\(AppInfo.build), iOS)\n"
        head += "Phone: \(d.model), \(d.systemName) \(d.systemVersion)\n"
        head += "VoiceOver on: \(UIAccessibility.isVoiceOverRunning)\n"
        head += "Speech voice: \(s.speechVoice.isEmpty ? "default" : s.speechVoice)\n"
        head += "Live exploration: \(s.liveExploration), voice control: \(s.voiceControl), audio ducking: \(s.audioDucking.rawValue)\n"
        head += "Time: \(Date())\n"
        queue.sync {}
        let log = ["app.1.log", "app.log"].compactMap { try? String(contentsOf: dir.appendingPathComponent($0), encoding: .utf8) }.joined()
        return head + "\n=== BlindExplorer log ===\n" + log
    }

    /// The report as a text file, ready for the share menu.
    @MainActor static func reportFile() -> URL {
        let f = FileManager.default.temporaryDirectory.appendingPathComponent("BlindExplorer-logs.txt")
        try? report().write(to: f, atomically: true, encoding: .utf8)
        return f
    }

    /// Copies the report, for pasting into a message.
    @MainActor static func copy() { UIPasteboard.general.string = String(report().suffix(200_000)) }

    static func clear() { queue.async { for n in ["app.log", "app.1.log"] { try? FileManager.default.removeItem(at: dir.appendingPathComponent(n)) } } }
}
