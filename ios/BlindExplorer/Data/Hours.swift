import Foundation

/// Opening hours, in OpenStreetMap's opening_hours form, read the same way as the map builder and the
/// Android app: 24/7; rules separated by ";" or by "," before new days; days like Mo-Fr or Sa,Su; times like
/// 08:00-17:00, several separated by ",", past midnight like 22:00-02:00; "off". Public holiday rules are
/// skipped. Anything else isn't read, so nothing is ever said for certain that might be wrong.
enum Hours {
    private static let days = ["Mo", "Tu", "We", "Th", "Fr", "Sa", "Su"]
    private static let day = "(?:Mo|Tu|We|Th|Fr|Sa|Su|PH|SH)"
    private static let daysRe = try! NSRegularExpression(pattern: "^(\(day)(?:\\s*-\\s*\(day))?(?:\\s*,\\s*\(day)(?:\\s*-\\s*\(day))?)*)(?:\\s+|$|(?=\\d))(.*)$")
    private static let timeRe = try! NSRegularExpression(pattern: #"^(\d{1,2}):(\d{2})\s*-\s*(\d{1,2}):(\d{2})$"#)
    private static let splitRe = try! NSRegularExpression(pattern: "(?:(?<=\\d)|(?<=off)|(?<=closed)),\\s*(?=\(day)\\b)")
    private static let exceptionRe = try! NSRegularExpression(pattern: #"^(?:(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\b[^;]*|(?:Mo|Tu|We|Th|Fr|Sa|Su)\[[\d,\-]+\])\s+(?:off|closed)$"#, options: .caseInsensitive)

    /// One week: for each day from Monday, the open times as minutes from midnight (end past 1440 runs into the next day).
    struct Week {
        let days: [[ClosedRange<Int>]]
        var alwaysOpen: Bool { days.allSatisfy { d in d.contains { $0.lowerBound <= 0 && $0.upperBound >= 1440 } } }
    }

    private static func groups(_ re: NSRegularExpression, _ s: String) -> [String]? {
        guard let m = re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)), m.range.length == (s as NSString).length else { return nil }
        return (0..<m.numberOfRanges).map { Range(m.range(at: $0), in: s).map { String(s[$0]) } ?? "" }
    }

    private static func dayList(_ spec: String) -> ([Int], Bool)? {
        var out: [Int] = []; var holiday = false
        for part in spec.replacingOccurrences(of: " ", with: "").split(separator: ",").map(String.init) {
            if part.contains("-") {
                let ab = part.split(separator: "-").map(String.init)
                guard ab.count == 2, let i = days.firstIndex(of: ab[0]), let j = days.firstIndex(of: ab[1]) else { return nil }
                var k = i
                while true { out.append(k); if k == j { break }; k = (k + 1) % 7 }
            } else if let i = days.firstIndex(of: part) { out.append(i) } else { holiday = true }
        }
        return (out, holiday)
    }

    private static func times(_ spec: String) -> [ClosedRange<Int>]? {
        let s = spec.trimmingCharacters(in: .whitespaces).lowercased()
        if s == "off" || s == "closed" { return [] }
        if s == "" || s == "open" { return [0...1440] }
        var out: [ClosedRange<Int>] = []
        for t in s.split(separator: ",") {
            guard let g = groups(timeRe, t.trimmingCharacters(in: .whitespaces)) else { return nil }
            let v = g.dropFirst().compactMap { Int($0) }
            guard v.count == 4, v[0] <= 24, v[2] <= 48, v[1] <= 59, v[3] <= 59 else { return nil }
            let start = v[0] * 60 + v[1]
            var end = v[2] * 60 + v[3]
            if start >= 1440 { return nil }
            if end <= start { end += 1440 }
            if end - start > 1440 { return nil }
            out.append(start...end)
        }
        return out
    }

    static func parse(_ value: String?) -> Week? {
        guard var v = value?.trimmingCharacters(in: .whitespaces), !v.isEmpty else { return nil }
        v = v.replacingOccurrences(of: "–", with: "-").replacingOccurrences(of: "—", with: "-").replacingOccurrences(of: "\u{00a0}", with: " ")
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
        if v == "24/7" || v == "Mo-Su 00:00-24:00" || v == "00:00-24:00" { return Week(days: Array(repeating: [0...1440], count: 7)) }
        if v.contains("||") || v.contains("\"") || v.contains("+") { return nil }
        var week = Array(repeating: [ClosedRange<Int>](), count: 7)
        var seen = false
        var rules: [String] = []
        for part in v.split(separator: ";").map(String.init) {
            let ns = part as NSString
            var last = 0
            for m in splitRe.matches(in: part, range: NSRange(location: 0, length: ns.length)) {
                rules.append(ns.substring(with: NSRange(location: last, length: m.range.location - last)))
                last = m.range.location + m.range.length
            }
            rules.append(ns.substring(from: last))
        }
        for raw in rules {
            let rule = raw.trimmingCharacters(in: .whitespaces)
            if rule.isEmpty { continue }
            if groups(exceptionRe, rule) != nil { continue }
            let list: [Int]; let rest: String
            if let g = groups(daysRe, rule) {
                guard let (d, holiday) = dayList(g[1]) else { return nil }
                if d.isEmpty { if holiday { continue } else { return nil } }
                list = d; rest = g[2]
            } else if rule.range(of: #"^\d{1,2}:\d{2}"#, options: .regularExpression) != nil || ["off", "closed"].contains(rule.lowercased()) {
                list = Array(0...6); rest = rule
            } else { return nil }
            guard let t = times(rest) else { return nil }
            for d in list { week[d] = t }
            seen = true
        }
        if !seen || week.allSatisfy({ $0.isEmpty }) { return nil }
        return Week(days: week)
    }

    /// Open times across two weeks from Monday, as minutes, joined where one runs straight into the next.
    private static func spans(_ w: Week) -> [ClosedRange<Int>] {
        var all: [ClosedRange<Int>] = []
        for rep in 0...1 { for (d, list) in w.days.enumerated() { for r in list {
            let base = rep * 10080 + d * 1440
            all.append((base + r.lowerBound)...(base + r.upperBound))
        } } }
        all.sort { $0.lowerBound < $1.lowerBound }
        var out: [ClosedRange<Int>] = []
        for r in all {
            if let last = out.last, r.lowerBound <= last.upperBound { out[out.count - 1] = last.lowerBound...max(last.upperBound, r.upperBound) }
            else { out.append(r) }
        }
        return out
    }

    static func timeWords(_ minutes: Int) -> String {
        var c = DateComponents(); c.hour = (minutes / 60) % 24; c.minute = minutes % 60
        let date = Calendar.current.date(from: c) ?? Date()
        let f = DateFormatter()
        f.locale = Locale(identifier: I18n.language)
        if I18n.language == "en" { f.dateFormat = c.minute == 0 ? "h a" : "h:mm a" } else { f.timeStyle = .short }
        return f.string(from: date)
    }

    private static func dayName(_ d: Int) -> String {
        let f = DateFormatter(); f.locale = Locale(identifier: I18n.language)
        // Monday is index 0 here; weekdaySymbols starts on Sunday.
        return f.weekdaySymbols[(d % 7 + 1) % 7]
    }

    /// Whether it's open now and until when, like "Open now, closes at 9 PM", or nil when the hours aren't known.
    static func status(_ value: String?, now: Date = Date()) -> String? {
        guard let w = parse(value) else { return nil }
        if w.alwaysOpen { return tr("Open 24 hours") }
        let cal = Calendar.current
        let today = (cal.component(.weekday, from: now) + 5) % 7
        let m = today * 1440 + cal.component(.hour, from: now) * 60 + cal.component(.minute, from: now) + 10080
        let sp = spans(w)
        let open = sp.first { (m >= $0.lowerBound && m < $0.upperBound) } ?? sp.first { (m - 10080) >= $0.lowerBound && (m - 10080) < $0.upperBound }
        if let o = open {
            let end = (m >= o.lowerBound && m < o.upperBound) ? o.upperBound : o.upperBound + 10080
            let dd = end / 1440 - m / 1440
            let at = timeWords(end % 1440)
            if end - m > 6 * 1440 { return tr("Open 24 hours") }
            if dd == 0 || (end % 1440 == 0 && dd == 1) { return tr("Open now, closes at %1$s", at) }
            if dd == 1 { return tr("Open now, closes tomorrow at %1$s", at) }
            return tr("Open now, closes %1$s at %2$s", dayName(end / 1440), at)
        }
        guard let next = (sp.map(\.lowerBound) + sp.map { $0.lowerBound + 10080 }).filter({ $0 > m }).min() else { return tr("Closed") }
        let dd = next / 1440 - m / 1440
        let at = timeWords(next % 1440)
        switch dd {
        case 0: return tr("Closed, opens at %1$s", at)
        case 1: return tr("Closed, opens tomorrow at %1$s", at)
        default: return tr("Closed, opens %1$s at %2$s", dayName(next / 1440), at)
        }
    }

    /// Every day's hours, one line each, like "Monday: 8 AM to 9 PM".
    static func week(_ value: String?) -> [String]? {
        guard let w = parse(value) else { return nil }
        return w.days.enumerated().map { d, list in
            let name = dayName(d)
            if list.isEmpty { return tr("%1$s: closed", name) }
            if list.contains(where: { $0.lowerBound <= 0 && $0.upperBound >= 1440 }) { return tr("%1$s: open 24 hours", name) }
            return tr("%1$s: %2$s", name, list.map { tr("%1$s to %2$s", timeWords($0.lowerBound), timeWords($0.upperBound % 1440)) }.joined(separator: ", "))
        }
    }
}
