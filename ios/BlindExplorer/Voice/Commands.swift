import Foundation

/// Regular expressions as the Android code uses them: find with groups, whole match, contains.
struct Rx {
    let re: NSRegularExpression
    init(_ p: String) { re = try! NSRegularExpression(pattern: p) }
    struct Match { let groups: [String]; let range: Range<String.Index>; let groupRanges: [Range<String.Index>?] }
    func find(_ s: String, from: String.Index? = nil) -> Match? {
        let start = from ?? s.startIndex
        guard let m = re.firstMatch(in: s, range: NSRange(start..<s.endIndex, in: s)), let r = Range(m.range, in: s) else { return nil }
        let rs = (0..<m.numberOfRanges).map { Range(m.range(at: $0), in: s) }
        return Match(groups: rs.map { $0.map { String(s[$0]) } ?? "" }, range: r, groupRanges: rs)
    }
    func contains(_ s: String) -> Bool { find(s) != nil }
    func matches(_ s: String) -> Bool { guard let m = find(s) else { return false }; return m.range == s.startIndex..<s.endIndex && fullMatch(s) }
    private func fullMatch(_ s: String) -> Bool {
        let anchored = try! NSRegularExpression(pattern: "^(?:\(re.pattern))$")
        return anchored.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) != nil
    }
    func replace(_ s: String, _ with: String) -> String { re.stringByReplacingMatches(in: s, range: NSRange(s.startIndex..., in: s), withTemplate: with) }
}

extension String {
    func removingSuffix(_ x: String) -> String { hasSuffix(x) ? String(dropLast(x.count)) : self }
    func removingPrefix(_ x: String) -> String { hasPrefix(x) ? String(dropFirst(x.count)) : self }
    var isDigits: Bool { !isEmpty && allSatisfy(\.isNumber) }
}

/// What a spoken command means. The parser is deliberately forgiving: it looks for the words that matter and
/// ignores the rest, so "get me driving directions to the nearest gas station", "drive to the closest gas
/// station" and "take me to a gas station by car" all mean the same thing.
enum Command: Equatable {
    case sleep, voiceOff, help, whereAmI, repeatIt, stopGuidance, recalculate, remaining, steps, pause, resume
    case nearbyPlaces, nearestIntersection, checkUpdates, updateMaps, faster, slower, louder, quieter
    /// mode: "warmer", "pedestrian", "motorized" or "transit", or nil to use the travel mode.
    case navigate(mode: String?, target: String, nearest: Bool)
    case travelMode(String)
    case wand(Bool)
    case saveSpot(String?)
    case camera(String)
    case openTab(String)
    case rate(Double)
    case callHelp(String?)
    case beacon(String?, nearest: Bool)
    case beaconOff, beaconWhere
    case find(String, nearest: Bool)
    case contact(what: String, target: String, nearest: Bool)
    case yes, no, nothing
    case listenLonger(Bool)
    case findDoor(String?)
    case choose(Int)
    case place(String)
    case other(String)

    var isOtherOrPlace: Bool { if case .other = self { return true }; if case .place = self { return true }; return false }
}

enum CommandParser {
    /// Questions about a place's hours or phone number, and calling it.
    static func contact(_ t: String) -> Command? {
        func target(_ raw: String) -> (String, Bool)? {
            var w = raw.trimmingCharacters(in: .whitespaces)
            for x in [" please", " right now", " now", " today", " tonight", " tomorrow"] { w = w.removingSuffix(x) }
            w = w.trimmingCharacters(in: .whitespaces)
            var nearest = false
            w = Rx("^(?:the|a|an|my)\\s+").replace(w, "")
            if let m = Rx("^(?:nearest|closest)\\s+").find(w) { nearest = true; w = String(w[m.range.upperBound...]) }
            w = Rx("\\s+(?:near me|nearby|around here|close by)$").replace(w, "").trimmingCharacters(in: .whitespaces)
            if w.isEmpty || ["it", "that", "this", "there", "this place", "that place", "they", "you", "me", "home"].contains(w) { return nil }
            return (w, nearest || !Rx("\\d").contains(w))
        }
        let open = [
            Rx("^(?:is|are)\\s+(.+?)\\s+(?:still\\s+)?open(?:\\s+(?:now|right now|today|yet))?$"),
            Rx("^(?:when|what time)\\s+(?:does|do|is|will)\\s+(.+?)\\s+(?:open|close|closing|opening)(?:\\s+(?:today|tonight|tomorrow))?$"),
            Rx("^(?:what are|what is|tell me|give me|read|show me)?\\s*(?:the\\s+)?(?:opening\\s+)?hours\\s+(?:of|for|at)\\s+(.+)$"),
            Rx("^(?:what are\\s+)?(.+?)(?:'s|s')?\\s+(?:opening\\s+)?hours$"),
        ]
        for r in open { if let m = r.find(t), let (w, n) = target(m.groups[1]) { return .contact(what: "open", target: w, nearest: n) } }
        if let m = Rx("^(?:what is|tell me|give me|read|find|look up|what's)?\\s*(?:the\\s+)?(?:phone\\s+number|number|phone)\\s+(?:of|for|at)\\s+(.+)$").find(t), let (w, n) = target(m.groups[1]) {
            return .contact(what: "phone", target: w, nearest: n)
        }
        if let m = Rx("^(?:what is\\s+)?(.+?)(?:'s|s')?\\s+phone\\s+number$").find(t), let (w, n) = target(m.groups[1]) { return .contact(what: "phone", target: w, nearest: n) }
        if let m = Rx("^(?:please\\s+)?(?:call|dial|phone|ring)\\s+(?:up\\s+)?(.+)$").find(t) {
            let w = m.groups[1]
            if !Rx("^(?:an?\\s+)?(?:aira|ira|ayra|aria|be my eyes|agent|volunteer|for help|help|911|9 1 1)\\b").contains(w), let (x, n) = target(w) {
                return .contact(what: "call", target: x, nearest: n)
            }
        }
        return nil
    }

    private static let modeWords: [(String, [String])] = [
        ("warmer", ["getting warmer", "warmer"]),
        ("transit", ["public transit", "public transportation", "transit", "bus", "train", "subway"]),
        ("motorized", ["driving", "drive", "by car", "car", "motorized", "vehicle"]),
        ("pedestrian", ["walking", "walk", "on foot", "pedestrian"]),
    ]
    private static let numbers: [String: Double] = ["one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6, "seven": 7, "eight": 8, "half": 0.5, "normal": 1]

    static func normalize(_ raw: String) -> String {
        var t = raw.lowercased().replacingOccurrences(of: "’", with: "'").replacingOccurrences(of: "what's", with: "what is")
            .replacingOccurrences(of: "where's", with: "where is").replacingOccurrences(of: "i'm", with: "i am")
        t = Rx("(\\d),(\\d{3})").replace(t, "$1$2")
        t = Rx("[^a-z0-9' ]").replace(t, " ")
        t = Rx("\\s+").replace(t, " ").trimmingCharacters(in: .whitespaces)
        return houseNumbers(t)
    }

    private static let units: [String: Int] = ["zero": 0, "oh": 0, "o": 0, "one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6, "seven": 7, "eight": 8, "nine": 9]
    private static let teens: [String: Int] = ["ten": 10, "eleven": 11, "twelve": 12, "thirteen": 13, "fourteen": 14, "fifteen": 15, "sixteen": 16, "seventeen": 17, "eighteen": 18, "nineteen": 19]
    private static let tens: [String: Int] = ["twenty": 20, "thirty": 30, "forty": 40, "fifty": 50, "sixty": 60, "seventy": 70, "eighty": 80, "ninety": 90]

    /// House numbers said in words become digits, the way people say them: "fifteen oh five Lakeview Court" is 1505.
    static func houseNumbers(_ t: String) -> String {
        var w = t.split(separator: " ").map(String.init)
        var i = 0
        func isNum(_ x: String) -> Bool { units[x] != nil || teens[x] != nil || tens[x] != nil || x == "hundred" || x == "thousand" || x.isDigits }
        while i < w.count {
            let afterRoad = i > 0 && ["fm", "hwy", "highway", "route", "interstate", "road", "sr", "cr", "us"].contains(w[i - 1])
            let atStart = i == 0 || ["to", "at", "is", "address"].contains(w[i - 1]) || afterRoad
            if !atStart || !isNum(w[i]) || ["o", "oh"].contains(w[i]) { i += 1; continue }
            var j = i
            while j < w.count && isNum(w[j]) { j += 1 }
            if (j >= w.count && !afterRoad) || j - i < 1 || (j - i == 1 && !w[i].contains(where: \.isNumber) && teens[w[i]] == nil && tens[w[i]] == nil) { i = j; continue }
            if let digits = spokenNumber(Array(w[i..<j])) { w.removeSubrange(i..<j); w.insert(digits, at: i); i += 1 } else { i = j }
        }
        return w.joined(separator: " ")
    }

    private static func spokenNumber(_ run: [String]) -> String? {
        if run.allSatisfy(\.isDigits) { return run.joined() }
        if run.contains(where: { $0.contains(where: \.isNumber) }) { return nil }
        if run.contains("hundred") || run.contains("thousand") {
            var total = 0, cur = 0
            for x in run {
                if let u = units[x] { cur += u } else if let u = teens[x] { cur += u } else if let u = tens[x] { cur += u }
                else if x == "hundred" { cur = max(cur, 1) * 100 } else if x == "thousand" { total += max(cur, 1) * 1000; cur = 0 }
            }
            return String(total + cur)
        }
        var out = "", k = 0
        while k < run.count {
            let x = run[k]
            if let tv = tens[x] {
                if k + 1 < run.count, let u = units[run[k + 1]], u > 0, !["o", "oh"].contains(run[k + 1]) { out += String(tv + u); k += 2 } else { out += String(tv); k += 1 }
            } else if let tv = teens[x] { out += String(tv); k += 1 }
            else if ["oh", "o"].contains(x), k + 1 < run.count, let u = units[run[k + 1]] { out += "0\(u)"; k += 2 }
            else if let u = units[x] { out += String(u); k += 1 }
            else { return nil }
        }
        return out.isEmpty ? nil : out
    }

    private static let fillers = Rx("\\b(um+|uh+|uhm+|er+m?|ah+|hmm+|mm+|you know|i mean|okay so|so um)\\b")
    private static let polite = Rx("^(?:(?:hey|ok|okay|so|and|alright|all right|now|then|blind ?explorer|computer)\\s+)*(?:(?:please|can you|could you|would you|will you|i want to|i want|i'd like to|id like to|i would like to|i need to|i need|i wanna|let's|lets|help me|go ahead and|just)\\s+)*")

    /// Cleans up speech: fillers out, and stutters and repeats collapsed.
    static func clean(_ raw: String) -> String {
        var t = Rx("\\s+").replace(fillers.replace(normalize(raw), " "), " ").trimmingCharacters(in: .whitespaces)
        let words = t.split(separator: " ").map(String.init)
        var out: [String] = []
        for (i, w) in words.enumerated() {
            let next = i + 1 < words.count ? words[i + 1] : nil
            let digits = w.isDigits
            if !digits && out.last == w { continue }
            if !digits, let n = next, w.count < n.count, n.hasPrefix(w), !["a", "i", "an", "to", "on", "in", "at", "go", "me", "my", "the", "no"].contains(w) { continue }
            out.append(w)
        }
        var pairs: [String] = []
        var i = 0
        while i < out.count {
            if i + 3 < out.count && out[i] == out[i + 2] && out[i + 1] == out[i + 3] && !out[i].isDigits { i += 2; continue }
            pairs.append(out[i]); i += 1
        }
        t = pairs.joined(separator: " ")
        let stripped = polite.replace(t, "").trimmingCharacters(in: .whitespaces)
        return stripped.isEmpty ? t : stripped
    }

    static func parse(_ raw: String) -> Command {
        let t = clean(raw)
        if t.isEmpty { return .other(t) }
        func has(_ re: String...) -> Bool { re.contains { Rx("\\b(?:\($0))\\b").contains(t) } }
        func whole(_ re: String...) -> Bool { re.contains { Rx("^(?:please )?(?:\($0))(?: please)?$").contains(t) } }

        if whole("go to sleep", "goodnight", "good night", "sleep", "go back to sleep", "that is all", "thats all", "i am done", "done", "never mind", "nevermind") { return .sleep }
        if has("(turn off|stop|disable|switch off) voice control", "stop listening") { return .voiceOff }
        if whole("help", "what can i say", "what can you do", "commands", "list commands", "voice commands") { return .help }

        // Aira and Be My Eyes. Speech recognition often hears Aira as Ira, Ayra or Aria.
        let aira = "aira|ira|ayra|aria|air a|ayira"
        let bme = "be my eyes|bee my eyes|b my eyes|be my eye|be my ice"
        if has("(call|open|start|launch|connect (me )?(to|with)|get|use|dial|phone|ring)( up)?( an?)? (\(aira)|\(bme))( agent| volunteer)?",
               "call (a|an) (volunteer|agent)", "call (for )?(visual )?help", "call (the )?helper") {
            return .callHelp(has(aira, "agent") ? "aira" : has(bme, "volunteer") ? "be my eyes" : nil)
        }
        if whole(aira, bme) { return .callHelp(has(aira) ? "aira" : "be my eyes") }

        if whole("yes", "yeah", "yep", "yup", "sure", "ok go", "okay go", "go", "go there", "take me there", "let's go", "lets go", "start",
                 "start it", "do it", "yes please", "yes go", "correct", "that one", "go ahead") { return .yes }
        if let m = Rx("^(?:number |option |the |it's |its )?(one|1|first|two|2|second|three|3|third|four|4|fourth|five|5|fifth)(?: one)?$").find(t) {
            switch m.groups[1] {
            case "one", "1", "first": return .choose(1)
            case "two", "2", "second": return .choose(2)
            case "three", "3", "third": return .choose(3)
            case "four", "4", "fourth": return .choose(4)
            default: return .choose(5)
            }
        }
        if whole("no", "nope", "no thanks", "not that one", "wrong", "cancel that") { return .no }
        if whole("what", "huh", "what did you say") { return .repeatIt }
        if whole("thanks", "thank you", "wake up", "i am here", "hello", "hi", "thank you very much", "ok", "okay", "cool", "great", "got it", "alright", "all right", "good") { return .nothing }
        if has("(listen|wait) (longer|more|a bit longer|longer for me)", "give me more time", "i (talk|speak) slow(ly)?", "slow speaker") { return .listenLonger(true) }
        if has("(listen|wait) (less|shorter|less long)", "stop waiting so long") { return .listenLonger(false) }

        // Finding the door.
        if has("(find|show me|where is|where's|locate|help me find|help me with)( the| a)? (front )?(door|entrance|way in)", "find the sign") {
            let after = Rx("\\b(?:door|entrance|way in|sign)\\s+(?:to|for|of|at|into)\\s+(?:the\\s+)?(.+)$").find(t)?.groups[1]
            let before = Rx("^(?:i am |i'm |im |we are |we're )?(?:looking for|trying to find|going to|at|here at|outside)\\s+(?:the\\s+)?(.+?)\\s+(?:and\\s+)?(?:can you\\s+)?(?:help me|please|now)?\\s*(?:find|locate|show me)").find(t)?.groups[1]
            let target = (after ?? before)?.trimmingCharacters(in: .whitespaces).removingSuffix(" please")
            return .findDoor(target.flatMap { $0.isEmpty || ["it", "there", "here", "this place"].contains($0) ? nil : $0 })
        }

        // Beacon.
        if has("beacon", "beep(ing)? (to|toward|towards|at|on)", "sonar") {
            if has("(stop|turn off|cancel|end|remove|clear|no more|kill|disable)( the)? beacon", "beacon off", "beacon stop") { return .beaconOff }
            if has("where('s| is)( the)? beacon", "beacon (distance|direction|where|status)", "how far( is| to)?( the)? beacon") { return .beaconWhere }
            let m = Rx("\\b(?:beacon|beep(?:ing)?|sonar)\\b(?: me)?(?: (?:on|at|to|for|toward|towards))? (.+)$").find(t)
            var rest = Rx("^(?:the|a|an|my)\\s+").replace((m?.groups[1] ?? "").trimmingCharacters(in: .whitespaces), "")
            var nearest = false
            if let n = Rx("^(?:nearest|closest)\\s+").find(rest) { nearest = true; rest = String(rest[n.range.upperBound...]) }
            if ["", "on", "please", "destination", "the destination", "my destination", "there", "it", "that", "this place"].contains(rest) { return .beacon(nil, nearest: false) }
            return .beacon(rest, nearest: nearest)
        }

        if let c = contact(t) { return c }

        if let m = Rx("^(?:where is|where are|find|find me|search for|look for|look up|locate|is there|are there|any|show me)(?: an?| the| some)? ?(nearest|closest)? ?(.+?)(?: near me| nearby| around here| close by)?$").find(t) {
            let what = m.groups[2].trimmingCharacters(in: .whitespaces)
            if !what.isEmpty && !Rx("^(i|we|my location|the beacon|beacon|that|it|this|updates?|new updates?|app updates?|new maps?|map updates?|door|the door|front door|entrance|crosswalk|traffic lights?)$").contains(what) && !what.hasPrefix("am i") {
                return .find(Rx("^(?:the|a|an)\\s+").replace(what, ""), nearest: !m.groups[1].isEmpty || !Rx("\\d").contains(what))
            }
        }

        // A kind of place on its own.
        let k = Rx("^(?:the |a |an )").replace(t, "")
        if placeKinds.contains(k) || placeKinds.contains(k.removingSuffix("s")) { return .place(k) }

        if let m = Rx("^(?:please )?(?:go to|open|show( me)?|switch to|take me to)(?: the)? (explore|map browsing|browse|go to|where to|favorites|favourites|settings and help|settings|help|active route|updates|offline maps)(?: tab| screen| page)?(?: please)?$").find(t) {
            return .openTab(m.groups[2])
        }

        if Rx("^(?:please )?(?:(?:take|bring|get|guide|lead) me|go|navigate|head|drive|walk|directions|(?:walking|driving|transit) directions|route)(?: back)? home$").contains(t) {
            return .navigate(mode: modeIn(t), target: "home", nearest: false)
        }

        // Directions: a travel word, then "to <somewhere>".
        if let verb = Rx("\\b(directions?|navigate|navigation|route|guide me|guidance|take me|bring me|get me|head|drive|walk|how do i get|go|lead me|find me a way|getting warmer)\\b").find(t),
           !has("route (type|options)", "avoid", "while guiding", "during guidance", "go to sleep"),
           let to = Rx("\\bto\\b").find(t, from: verb.range.lowerBound) {
            let target = String(t[to.range.upperBound...]).trimmingCharacters(in: .whitespaces)
            var rest = target
            var nearest = false
            if let n = Rx("^(?:the |a |an |some )?(?:nearest|closest|nearby|close by|nearest by) ").find(rest) { nearest = true; rest = String(rest[n.range.upperBound...]) }
            if Rx("^(?:a|an|some) ").contains(rest) { nearest = true }
            rest = Rx("^(?:the|a|an|some) ").replace(rest, "")
            rest = Rx("\\s+(?:please|by car|on foot|walking|driving|by bus|using transit|in getting warmer mode|with getting warmer|near me|nearby|around here)$").replace(rest, "").trimmingCharacters(in: .whitespaces)
            let before = String(t[..<to.range.lowerBound])
            let mode = modeIn(before) ?? Rx("(?:by car|driving|walking|on foot|by bus|using transit|getting warmer)$").find(target).flatMap { modeIn($0.groups[0]) }
            if !rest.isEmpty { return .navigate(mode: mode, target: rest, nearest: nearest || Rx("\\b(?:near me|nearby|around here)$").contains(target)) }
        }
        if let m = Rx("^(?:(walk|walking|pedestrian|on foot|drive|driving|motorized|motorised|by car|navigate|directions|route|head|go|take me|guide me|warmer|getting warmer|transit|public transit)\\s+)(?:mode\\s+)?(?:(?:to|towards|toward)\\s+)?(?:(?:the|a|an)\\s+)?(nearest |closest )?(.+)$").find(t) {
            let what = m.groups[3].trimmingCharacters(in: .whitespaces)
            let tabs: Set<String> = ["explore", "settings", "help", "favorites", "favourites", "browse", "map browsing", "updates", "offline maps", "sleep", "back to sleep"]
            if !tabs.contains(what) && what.split(separator: " ").count <= 6 && !Rx("^(mode|instead|now|please|on|off|faster|slower)$").contains(what) {
                return .navigate(mode: modeIn(m.groups[1]), target: what, nearest: !m.groups[2].isEmpty)
            }
        }
        if let m = Rx("^(?:(?:the|a|an)\\s+)?(nearest |closest )?(.+?)\\s+(by car|driving|walking|on foot|by bus|getting warmer)$").find(t) {
            return .navigate(mode: modeIn(m.groups[3]), target: m.groups[2], nearest: !m.groups[1].isEmpty)
        }
        if let m = Rx("^(?:the\\s+)?(?:nearest|closest)\\s+(.+)$").find(t) { return .navigate(mode: nil, target: m.groups[1], nearest: true) }

        if whole("where am i", "where are we", "where am i now", "what is my location", "my location", "location", "where is this") { return .whereAmI }
        if has("where am i", "where are we") { return .whereAmI }
        if whole("repeat", "repeat that", "say (that|it) again", "again", "repeat (the )?(last )?instruction", "what was that", "what is next",
                 "next instruction", "next turn", "what was the last instruction", "repeat last instruction", "come again", "pardon") { return .repeatIt }
        if has("(stop|cancel|end|quit|exit) (the )?(guidance|navigation|route|directions|trip)", "stop navigating", "stop guiding") { return .stopGuidance }
        if has("recalculate", "reroute", "re route", "new route", "find (a|another) (new )?route") { return .recalculate }
        if has("how far", "how much (further|farther|longer)", "distance (remaining|left)", "remaining distance", "how long until") { return .remaining }
        if has("step by step", "list (the |all )?(steps|directions)", "read (all |me )?(the )?(steps|directions)", "all the directions") { return .steps }
        if whole("pause", "mute", "be quiet", "quiet", "shut up", "silence", "stop talking", "(mute|pause|silence) (the )?announcements", "pause (live )?exploration", "hush") { return .pause }
        if whole("resume", "unmute", "un mute", "unpause", "un pause", "continue", "start talking", "(resume|unmute|unpause) (the )?announcements", "resume (live )?exploration", "talk to me") { return .resume }

        if has("switch|change|set|go|use|mode|travel mode|i am|we are") || t.split(separator: " ").count <= 3 {
            var tm: String?
            if has("automatic", "auto") && !has("update") { tm = "automatic" }
            else if has("motorized", "motorised", "driving", "drive", "car", "vehicle") && !has("avoid") { tm = "motorized" }
            else if has("pedestrian", "walking", "walk", "on foot") { tm = "pedestrian" }
            if let tm, !has("directions?", "to the") { return .travelMode(tm) }
        }
        if has("wand", "what is around wand") { return .wand(!has("off", "stop", "disable", "close", "end")) }
        if has("save (this|my|the current|current|here)( spot| location| place| position)?", "remember (this|here)", "add (this|here) to (my )?favorites", "save as favorite", "favorite this", "save this spot") {
            let name = Rx("\\b(?:as|called|named)(?: a)? (.+)$").find(t)?.groups[1].removingSuffix(" please")
            let n = name.flatMap { ["favorite", "a favorite", "favourite"].contains($0) ? nil : $0 }
            return .saveSpot(n.map { Rx("^(?:my )?favorite ").replace($0, "") })
        }
        if has("nearest intersection", "closest intersection") { return .nearestIntersection }
        if whole("what is (around|near|nearby|close)( me| here)?", "places nearby", "nearby places", "what is near me", "places (around|near) (me|here)", "what is around here") { return .nearbyPlaces }
        if has("camera", "crosswalk mode", "find the door", "traffic light (mode|camera|detection)", "read the address", "look for the door") {
            return .camera(has("door", "address", "number", "sign") ? "door" : has("traffic light", "stop light", "stoplight", "signal") ? "lights" : "crosswalk")
        }
        if has("check for (app )?updates?", "update the app", "update blind explorer", "update blindexplorer", "any updates") { return .checkUpdates }
        if has("update (the )?maps?", "check (for )?(new )?maps", "map updates?") { return .updateMaps }
        if let m = Rx("\\b(?:speech rate|speaking rate|speed|rate)(?: to)? ([0-9.]+|one|two|three|four|five|six|seven|eight|normal|half)\\b").find(t),
           let v = Double(m.groups[1]) ?? numbers[m.groups[1]] { return .rate(v) }
        if has("(speak|talk|read) faster", "faster", "speed up", "quicker") { return .faster }
        if has("(speak|talk|read) slower", "slower", "slow down") { return .slower }
        if has("(speak|talk) louder", "louder", "volume up", "turn (it )?up", "raise (the )?volume") { return .louder }
        if has("(speak|talk) (more )?(quieter|softer)", "quieter", "softer", "volume down", "turn (it )?down", "lower (the )?volume") { return .quieter }
        if settingAction.contains(t) || Rx("\\b(verbosity|ducking|boost|pitch)\\b").contains(t) { return .other(t) }
        if let c = fuzzy(t) { return c }
        if t.split(separator: " ").count <= 6 { return .place(Rx("^(?:the|a|an|my)\\s+").replace(t, "")) }
        return .other(t)
    }

    /// Words that mean a command on their own, with common mishearings.
    private static let keywords: [([String], (String) -> Command)] = [
        (["settings"], { _ in .openTab("settings") }),
        (["favorites", "favourites"], { _ in .openTab("favorites") }),
        (["sleep", "bye", "goodbye", "goodnight", "finished", "done"], { _ in .sleep }),
        (["where", "wear", "ware", "location", "lost", "position", "here"], { _ in .whereAmI }),
        (["repeat", "again", "pardon", "next", "instruction"], { _ in .repeatIt }),
        (["far", "distance", "remaining", "long"], { _ in .remaining }),
        (["steps", "directions", "list", "route"], { _ in .steps }),
        (["recalculate", "reroute", "recalc", "wrong"], { _ in .recalculate }),
        (["stop", "cancel", "end", "quit", "exit"], { _ in .stopGuidance }),
        (["mute", "quiet", "shh", "shush", "hush", "silence", "pause", "silent"], { _ in .pause }),
        (["unmute", "resume", "talk", "speak", "continue", "unpause", "sound"], { _ in .resume }),
        (["home", "house"], { t in .navigate(mode: modeIn(t), target: "home", nearest: false) }),
        (["drive", "driving", "car", "motorized", "vehicle", "motor"], { _ in .travelMode("motorized") }),
        (["walk", "walking", "pedestrian", "foot"], { _ in .travelMode("pedestrian") }),
        (["automatic", "auto"], { _ in .travelMode("automatic") }),
        (["around", "nearby", "places", "surroundings", "neighborhood"], { _ in .nearbyPlaces }),
        (["intersection", "corner", "crossing", "cross"], { _ in .nearestIntersection }),
        (["help", "commands", "options", "menu"], { _ in .help }),
        (["faster", "quicker"], { _ in .faster }),
        (["slower"], { _ in .slower }),
        (["louder", "volume"], { _ in .louder }),
        (["softer", "quieter"], { _ in .quieter }),
        (["wand"], { t in .wand(!Rx("\\b(off|stop|no)\\b").contains(t)) }),
        (["camera", "crosswalk", "door", "light", "lights"], { t in .camera(Rx("door|address").contains(t) ? "door" : Rx("light").contains(t) ? "lights" : "crosswalk") }),
        (["save", "remember", "bookmark", "favorite", "mark"], { _ in .saveSpot(nil) }),
        (["aira", "ira", "agent"], { _ in .callHelp("aira") }),
        (["volunteer", "eyes"], { _ in .callHelp("be my eyes") }),
        (["updates", "update"], { _ in .checkUpdates }),
        (["maps"], { _ in .updateMaps }),
    ]

    /// Edit distance, for misheard words: "reapeat" is still repeat.
    static func distance(_ a: String, _ b: String) -> Int {
        let a = Array(a), b = Array(b)
        var d = Array(0...b.count)
        if a.isEmpty { return b.count }
        for i in 1...a.count {
            var prev = d[0]; d[0] = i
            if b.isEmpty { continue }
            for j in 1...b.count { let tmp = d[j]; d[j] = min(d[j] + 1, d[j - 1] + 1, prev + (a[i - 1] == b[j - 1] ? 0 : 1)); prev = tmp }
        }
        return d[b.count]
    }

    private static func near(_ word: String, _ key: String) -> Bool {
        word == key || (key.count >= 5 && word.count >= 4 && distance(word, key) <= (key.count >= 8 ? 2 : 1))
    }

    static func fuzzy(_ t: String) -> Command? {
        let words = t.split(separator: " ").map(String.init)
        if words.isEmpty || words.count > 5 { return nil }
        for (keys, make) in keywords { for w in words where keys.contains(where: { near(w, $0) }) { return make(t) } }
        return nil
    }

    static let placeKinds: Set<String> = ["gas station", "gas", "restaurant", "fast food", "coffee", "coffee shop", "cafe", "pharmacy", "drugstore", "grocery store", "grocery", "supermarket", "atm", "bank", "hospital", "doctor", "bus stop", "park", "library", "post office", "hotel", "bar", "pizza", "school", "church", "gym", "dentist", "hardware store", "convenience store", "car wash", "restroom", "bathroom", "parking"]

    static let settingAction = Rx("\\b(turn|switch|set|use|enable|disable|avoid|prefer|allow|make|change|put|increase|decrease|raise|lower|announce|announcing|stop avoiding|on|off)\\b")

    /// Of the speech recognizer's guesses, best first, the first that's a command BlindExplorer knows.
    static func pickBest(_ guesses: [String]) -> String {
        let list = guesses.filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
        guard let first = list.first else { return "" }
        if let g = list.first(where: { !parse($0).isOtherOrPlace }) { return g }
        let clear = Rx("\\b(on|off|avoid|prefer|allow|set|use|enable|disable)\\b")
        if let g = list.first(where: { clear.contains(normalize($0)) }) { return g }
        if let g = list.first(where: { settingAction.contains(normalize($0)) }) { return g }
        return first
    }

    /// Speech that stopped mid-thought, like "directions to the", waiting for the rest.
    static func unfinished(_ raw: String) -> Bool {
        let t = clean(raw)
        return Rx("(?:^|\\s)(to|the|a|an|at|on|for|near|nearest|closest|and|of|directions|beacon|take me|get me|find|where is|go|walk|drive|navigate|set|turn|switch|use)$").contains(t)
            && !["go", "walk", "drive"].contains(t)
    }

    /// "walking", "driving" and so on, anywhere in the text.
    static func modeIn(_ t: String) -> String? {
        for (mode, words) in modeWords { for w in words where Rx("\\b\(w)\\b").contains(t) { return mode } }
        return nil
    }
}
