import Foundation
import Combine

/// The app's language and translations: the same i18n/*.json files the Android app uses, so both apps always say
/// the same thing. English is the key; a missing translation falls back to English. The language follows the
/// phone's, unless one is chosen in Settings and help, under Language.
enum I18n {
    /// The languages BlindExplorer speaks: code to its own name for itself.
    static let languages: [(String, String)] = [("en", "English"), ("es", "Español"), ("ar", "العربية"), ("ja", "日本語"), ("de", "Deutsch"), ("tr", "Türkçe")]
    static var supported: [String] { languages.map(\.0) }

    /// The language chosen in Settings, or "" for the phone's.
    static var chosen: String { UserDefaults.standard.string(forKey: "language") ?? "" }

    private static func pick() -> String {
        if supported.contains(chosen) { return chosen }
        let phone = Locale.preferredLanguages.first.map { String($0.prefix(2)) } ?? "en"
        return supported.contains(phone) ? phone : "en"
    }

    /// The language in use: en, es, ar, ja, de or tr.
    private(set) static var language: String = pick()
    private static var table: [String: String] = load(language)
    /// Bumped when the language changes, so every screen is drawn again in the new one.
    static let changed = PassthroughSubject<Void, Never>()

    private static func load(_ code: String) -> [String: String] {
        guard code != "en", let url = Bundle.main.url(forResource: code, withExtension: "json", subdirectory: "i18n"),
              let data = try? Data(contentsOf: url),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: String] else { return [:] }
        return obj
    }

    /// Chooses the app's language ("" for the phone's), straight away.
    static func choose(_ code: String) {
        UserDefaults.standard.set(code, forKey: "language")
        language = pick()
        table = load(language)
        changed.send()
    }

    /// A help document in the app's language: user-guide.md, or user-guide.es.md.
    static func doc(_ name: String) -> String { language == "en" ? "\(name).md" : "\(name).\(language).md" }

    static func translate(_ english: String) -> String { table[english] ?? english }
}

/// english in the app's language.
func tr(_ english: String) -> String { I18n.translate(english) }

/// english, a format with %1$s, %2$s ..., in the app's language, filled in with args.
func tr(_ english: String, _ args: CVarArg...) -> String {
    var out = I18n.translate(english)
    for (i, a) in args.enumerated() {
        out = out.replacingOccurrences(of: "%\(i + 1)$s", with: "\(a)")
        out = out.replacingOccurrences(of: "%\(i + 1)$d", with: "\(a)")
    }
    return out
}
