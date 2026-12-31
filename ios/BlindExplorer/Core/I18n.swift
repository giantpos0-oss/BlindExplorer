import Foundation

/// The app's language and translations: the same i18n/*.json files the Android app uses, so both apps
/// always say the same thing. English is the key; a missing translation falls back to English.
enum I18n {
    static let supported = ["en", "es", "ar", "ja", "de", "tr"]

    /// The language in use: the one chosen in Settings, else the phone's, if BlindExplorer has it.
    static var language: String = {
        if let chosen = UserDefaults.standard.string(forKey: "language"), supported.contains(chosen) { return chosen }
        let phone = Locale.preferredLanguages.first.map { String($0.prefix(2)) } ?? "en"
        return supported.contains(phone) ? phone : "en"
    }()

    private static let table: [String: String] = {
        guard language != "en",
              let url = Bundle.main.url(forResource: language, withExtension: "json", subdirectory: "i18n"),
              let data = try? Data(contentsOf: url),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: String] else { return [:] }
        return obj
    }()

    static func translate(_ english: String) -> String { table[english] ?? english }
}

/// [english] in the app's language.
func tr(_ english: String) -> String { I18n.translate(english) }

/// [english], a format with %1$s, %2$s ..., in the app's language, filled in with [args].
/// Android's %1$s placeholders become Swift's %1$@, and every value is passed as text.
func tr(_ english: String, _ args: CVarArg...) -> String {
    func fill(_ format: String) -> String {
        var out = format
        for (i, a) in args.enumerated() {
            out = out.replacingOccurrences(of: "%\(i + 1)$s", with: "\(a)")
            out = out.replacingOccurrences(of: "%\(i + 1)$d", with: "\(a)")
        }
        return out
    }
    return fill(I18n.translate(english))
}
