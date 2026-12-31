import SwiftUI
import UIKit
import AVFoundation

private let repo = "https://github.com/giantpos0-oss/BlindExplorer/blob/main/docs"

/// True when no single option is open, so the rest of a settings page should show.
@MainActor private var pageShowing: Bool { AppNav.shared.settingsOption == nil }

/// The Settings and help tab.
struct SettingsHelpView: View {
    @ObservedObject private var nav = AppNav.shared
    @ObservedObject private var s = Settings.shared
    @State private var share: URL?

    var body: some View {
        Page {
            switch nav.settingsPage {
            case .MAIN: main
            case .SPEECH: SpeechSettings()
            case .VOICE: VoiceControlSection()
            case .BACKUP: BackupSection()
            case .UPDATES: EmptyView()
            case .ANNOUNCEMENTS: AnnouncementSettings()
            case .ROUTES: RouteSettings()
            case .UNITS: UnitSettings()
            case .ACCURACY: AccuracySettings()
            case .GESTURES: GestureSettings()
            case .GLASSES: GlassesSection()
            case .MAPS: MapManagerSection()
            case .REPORTS: ReportsSection()
            case .LICENSES: GuideText(md: docText("open-source-licenses") ?? tr("# Open source licenses\n\nThe licenses are listed in the user guide, under Where the information comes from."))
            case .GUIDE: GuideText(md: docText(String(I18n.doc("user-guide").dropLast(3))) ?? docText("user-guide") ?? "")
            }
        }
        .sheet(item: Binding(get: { share.map { ShareItem(url: $0) } }, set: { if $0 == nil { share = nil } })) { ShareSheet(items: [$0.url]) }
    }

    @ViewBuilder private var main: some View {
        BigButton(tr("Open user guide in browser")) { open("\(repo)/\(I18n.doc("user-guide"))") }
        BigButton(tr("Open release notes in browser")) { open("\(repo)/\(I18n.doc("release-notes"))") }
        BodyText(tr("BlindExplorer version %1$s", AppInfo.version)).padding(.vertical, 4)
        Heading(tr("Settings"))
        // The App Store version is updated by the App Store, like the Play Store version on Android.
        ForEach([SettingsPage.MAPS, .VOICE, .SPEECH, .ANNOUNCEMENTS, .ROUTES, .UNITS, .ACCURACY, .GESTURES, .GLASSES, .REPORTS, .BACKUP], id: \.self) { p in
            BigButton(p.title) { nav.openPage(p) }
        }
        Heading(tr("Help"))
        BigButton(SettingsPage.GUIDE.title) { nav.openPage(.GUIDE) }
        BigButton(SettingsPage.LICENSES.title) { nav.openPage(.LICENSES) }
        BigButton(tr("Send logs")) {
            Speaker.shared.say(tr("Gathering logs."), interrupt: true)
            share = AppLog.reportFile()
        }
        BigButton(tr("Copy logs")) {
            AppLog.copy()
            Speaker.shared.say(tr("Logs copied. Paste them into a message to send them."), interrupt: true)
        }
        Heading(tr("Map data"))
        BodyText(tr("Map data © OpenStreetMap contributors, available under the Open Database License. Routes by Valhalla. Public transit trips by Transitous, transitous.org, from open timetable data. Zip code areas from the U.S. Census Bureau."))
        BigButton("Transitous data sources") { open("https://transitous.org/sources/") }
    }

    private func open(_ s: String) { if let u = URL(string: s) { UIApplication.shared.open(u) } }
}

private func docText(_ name: String) -> String? {
    let url = Bundle.main.url(forResource: name, withExtension: "md", subdirectory: "docs") ?? Bundle.main.url(forResource: name, withExtension: "md")
    return url.flatMap { try? String(contentsOf: $0, encoding: .utf8) }
}

private struct ShareItem: Identifiable { let url: URL; var id: String { url.path } }

/// The phone's share menu, for logs and backups.
struct ShareSheet: UIViewControllerRepresentable {
    let items: [Any]
    func makeUIViewController(context: Context) -> UIActivityViewController { UIActivityViewController(activityItems: items, applicationActivities: nil) }
    func updateUIViewController(_ c: UIActivityViewController, context: Context) {}
}

/// The bundled user guide: # lines become headings, the rest paragraphs.
struct GuideText: View {
    let md: String
    var body: some View {
        let blocks = md.components(separatedBy: "\n\n").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        ForEach(Array(blocks.enumerated()), id: \.offset) { _, t in
            if t.hasPrefix("#") { Heading(String(t.drop { $0 == "#" }).trimmingCharacters(in: .whitespaces)) }
            else { BodyText(t.replacingOccurrences(of: "(?m)^- ", with: "• ", options: .regularExpression), size: 17).padding(.vertical, 4) }
        }
    }
}

/// One option in a settings page: a button saying its name and current value. Pressing it opens the option on its
/// own screen; Navigate up comes back, and VoiceOver lands on the button again.
struct OptionPage<Content: View>: View {
    let title: String
    let current: String
    @ViewBuilder let content: Content
    @ObservedObject private var nav = AppNav.shared
    @AccessibilityFocusState private var focused: Bool

    var body: some View {
        if nav.settingsOption == nil {
            BigButton(current.isEmpty ? title : "\(title): \(current)") { nav.lastOption = title; nav.settingsOption = title }
                .accessibilityFocused($focused)
                .onAppear {
                    if nav.lastOption == title {
                        DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { focused = true; nav.lastOption = nil }
                    }
                }
        } else if nav.settingsOption == title {
            content
        }
    }
}

/// An option with exactly one choice selected; on its screen they're radio buttons. Choosing one takes it at once
/// and goes back.
struct Choices<T: Hashable, Extra: View>: View {
    let title: String
    let options: [(T, String)]
    let selected: T
    let extra: Extra
    let onSelect: (T) -> Void

    init(_ title: String, _ options: [(T, String)], _ selected: T, @ViewBuilder extra: () -> Extra = { EmptyView() }, onSelect: @escaping (T) -> Void) {
        self.title = title; self.options = options; self.selected = selected; self.extra = extra(); self.onSelect = onSelect
    }

    var body: some View {
        OptionPage(title: title, current: options.first { $0.0 == selected }?.1 ?? "") {
            extra
            ForEach(options.indices, id: \.self) { i in
                let (value, label) = options[i]
                Button { onSelect(value); AppNav.shared.settingsOption = nil } label: {
                    HStack {
                        Image(systemName: value == selected ? "largecircle.fill.circle" : "circle").accessibilityHidden(true)
                        Text(label).font(.system(size: 17)).multilineTextAlignment(.leading)
                        Spacer()
                    }.frame(minHeight: 48).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(value == selected ? [.isSelected] : [])
                .accessibilityValue(tr("Radio button"))
            }
        }
    }
}

/// A labeled slider that says its value.
private struct LabeledSlider: View {
    let label: String
    @Binding var value: Double
    let range: ClosedRange<Double>
    let step: Double
    let spoken: (Double) -> String
    let onDone: () -> Void
    var body: some View {
        Text(label).font(.system(size: 18)).padding(.top, 12)
        Slider(value: $value, in: range, step: step) { Text(label) } onEditingChanged: { if !$0 { onDone() } }
            .accessibilityValue(spoken(value))
    }
}

private struct SpeechSettings: View {
    @ObservedObject private var s = Settings.shared
    @State private var allLanguages = false
    var body: some View {
        // The app's language: the phone's, or one chosen here. It changes straight away.
        Choices(tr("Language"), [("", tr("The phone's language"))] + I18n.languages, I18n.chosen) { code in
            if code != I18n.chosen { I18n.choose(code); AppNav.shared.reset() }
        }
        if pageShowing {
            BodyText(tr("BlindExplorer's own voice speaks live exploration, What's Around wand and guidance, so it works with the screen off. It's separate from your screen reader's voice."))
            BigButton(tr("Test speech")) { Speaker.shared.say(tr("This is BlindExplorer. Approaching Main Street and Oak Avenue, 100 feet."), interrupt: true) }
        }
        let lang = I18n.language
        let voices = Speaker.shared.voices.filter { allLanguages || $0.0.contains(".\(lang)") || (AVSpeechSynthesisVoice(identifier: $0.0)?.language.hasPrefix(lang) ?? false) }
        Choices(tr("Voice"), [("", tr("Engine's default voice"))] + voices, s.speechVoice, extra: {
            SwitchRow(tr("Show voices for all languages"), allLanguages) { allLanguages = $0 }
        }) { v in s.speechVoice = v; Speaker.shared.say(tr("This is the voice you chose."), interrupt: true) }
        Choices(tr("Audio ducking"), AudioDucking.allCases.map { ($0, $0.label) }, s.audioDucking) { v in
            s.audioDucking = v
            Speaker.shared.applyAudio()
            Speaker.shared.say(v == .OFF ? tr("Audio ducking off.") : tr("Audio ducking %1$s. Music and other audio is turned down while I speak.", v.label.lowercased()), interrupt: true)
        }
        if pageShowing { BodyText(tr("Audio ducking turns music, podcasts and other audio down while BlindExplorer's own voice speaks, then back up. Medium and Strong also lift BlindExplorer's voice further above it. It never changes your phone's volume settings, and doesn't affect your screen reader.")) }
        Choices(tr("Braille display"), BrailleOutput.allCases.map { ($0, $0.label) }, s.brailleOutput) { v in
            s.brailleOutput = v
            let on = UIAccessibility.isVoiceOverRunning
            Speaker.shared.say(v == .OFF ? tr("Braille display off. Announcements are only spoken by BlindExplorer.")
                : !on ? tr("Braille display on. Announcements will go to your screen reader once it's running.")
                : v == .WITH_VOICE ? tr("Braille display on. Announcements go to your screen reader too.")
                : tr("Braille display on. Announcements now go to your screen reader only."), interrupt: true)
        }
        if pageShowing { BodyText(tr("Braille display sends everything BlindExplorer says, including live exploration, turn-by-turn directions and Where am I, to your screen reader as well, so it shows on your braille display. With BlindExplorer's voice keeps BlindExplorer's own voice too; turn your screen reader's speech off if you only want braille. Screen reader only leaves BlindExplorer quiet and lets your screen reader speak and braille it. In your screen reader's braille display settings, turn on Show device messages, or announcements won't show in braille. Screen readers clear the braille display while the screen is off, so keep the screen on to read along; with the screen off, or with no screen reader running, BlindExplorer always speaks.")) }
        Choices(tr("Voice boost"), VoiceBoost.allCases.map { ($0, $0.label) }, s.voiceBoost) { v in
            s.voiceBoost = v
            Speaker.shared.say(tr("Voice boost %1$s. This is how loud I am now.", v.label.lowercased()), interrupt: true)
        }
        if pageShowing {
            BodyText(tr("Voice boost makes BlindExplorer's own voice louder than your media volume alone would, without changing any volume setting. Medium is the default."))
            LabeledSlider(label: tr("Speech rate"), value: Binding(get: { s.speechRate }, set: { s.speechRate = ($0 * 2).rounded() / 2 }), range: 0.5...8, step: 0.5,
                          spoken: { String(format: "%.1f", $0) }) { Speaker.shared.say(tr("Speech rate %1$s", String(format: "%.1f", s.speechRate)), interrupt: true) }
            LabeledSlider(label: tr("Pitch"), value: Binding(get: { s.speechPitch }, set: { s.speechPitch = ($0 * 10).rounded() / 10 }), range: 0.5...2, step: 0.1,
                          spoken: { String(format: "%.1f", $0) }) { Speaker.shared.say(tr("Pitch %1$s", String(format: "%.1f", s.speechPitch)), interrupt: true) }
            LabeledSlider(label: tr("Volume"), value: Binding(get: { s.speechVolume }, set: { s.speechVolume = ($0 * 10).rounded() / 10 }), range: 0.2...1, step: 0.1,
                          spoken: { tr("%1$s percent", Int($0 * 100)) }) { Speaker.shared.say(tr("Volume %1$s percent", Int(s.speechVolume * 100)), interrupt: true) }
        }
    }
}

private func intersectionStyles() -> [(IntersectionStyle, String)] { IntersectionStyle.allCases.map { ($0, $0.label) } }

private struct AnnouncementSettings: View {
    @ObservedObject private var s = Settings.shared
    private func opts(_ brief: String, _ normal: String, _ detailed: String) -> [(Verbosity, String)] {
        [(.BRIEF, tr("Brief, for example: %1$s", brief)), (.NORMAL, tr("Normal, for example: %1$s", normal)), (.DETAILED, tr("Detailed, for example: %1$s", detailed))]
    }
    var body: some View {
        if pageShowing { BodyText(tr("Choose what live exploration announces, and how much it says for each.")) }
        Choices(tr("Where am I"), opts(tr("Heading north. Near 1200 Main Street."),
            tr("Heading north. Near 1200 Main Street, Springfield. Next intersection in 250 feet. 3 ways, Main Street crossing Oak Avenue."),
            tr("Heading north. Near 1200 Main Street, Springfield. Oak Hills, 12345, Greene County, Texas. Next intersection in 250 feet. 3 ways, Main Street crossing Oak Avenue. GPS accurate to about 15 feet.")),
            s.whereAmIVerbosity) { s.whereAmIVerbosity = $0 }
        Choices(tr("Streets"), opts(tr("Main Street"), tr("On Main Street"), tr("On Main Street, residential street")), s.streetVerbosity) { s.streetVerbosity = $0 }
        Choices(tr("Intersections when walking"), intersectionStyles(), s.intersectionVerbosity) { s.intersectionVerbosity = $0 }
        if pageShowing { SwitchRow(tr("Say the distance to intersections when walking"), s.walkingIntersectionDistance) { s.walkingIntersectionDistance = $0 } }
        Choices(tr("Intersections in a vehicle"), intersectionStyles(), s.vehicleIntersections) { s.vehicleIntersections = $0 }
        if pageShowing { SwitchRow(tr("Say the distance to intersections in a vehicle"), s.vehicleIntersectionDistance) { s.vehicleIntersectionDistance = $0 } }
        Choices(tr("Announce intersections ahead"), AnnounceDistance.allCases.map { ($0, $0.label) }, s.intersectionDistance) { s.intersectionDistance = $0 }
        Choices(tr("Places you pass"), opts(tr("Corner Cafe"), tr("Corner Cafe, to the right, 50 feet"), tr("Corner Cafe, Cafe, to the right, 50 feet")), s.placeVerbosity) { s.placeVerbosity = $0 }
        if pageShowing { SwitchRow(tr("Only announce places on the street you're on"), s.placesOnStreetOnly) { s.placesOnStreetOnly = $0 } }
        Choices(tr("Announce places you pass within"), [15, 25, 50, 100].map { ($0, Units.words(Double($0))) }, s.passRadius) { s.passRadius = $0 }
        Choices(tr("Country, state, county, city and zip code"), opts(tr("Austin"), tr("Austin, zip code 7 8 7 0 1"), tr("Entering Austin, zip code 7 8 7 0 1")), s.areaVerbosity) { s.areaVerbosity = $0 }
        if pageShowing {
            SwitchRow(tr("Announce when the GPS signal turns weak or good again"), s.announceGps) { s.announceGps = $0 }
            SwitchRow(tr("Alert when you're within about 30 feet of a favorite"), s.nearFavoriteAlert) { s.nearFavoriteAlert = $0 }
            SwitchRow(tr("Count down the distance to the favorite your screen reader is on"), s.favoriteCountdown) { s.favoriteCountdown = $0 }
        }
    }
}

private struct RouteSettings: View {
    @ObservedObject private var s = Settings.shared
    var body: some View {
        Choices(tr("Route type"), [(RouteType.FASTEST, tr("Fastest")), (.SHORTEST, tr("Shortest distance"))], s.routeType) { s.routeType = $0 }
        Choices(tr("Routes from one map into another"), [(CrossMapRoutes.ASK, tr("Ask each time")), (.ONLINE, tr("Online, most accurate")), (.OFFLINE, tr("Offline, no internet needed"))], s.crossMapRoutes) { s.crossMapRoutes = $0 }
        Choices(tr("Public transit: walk to and from stops, up to"), [5, 10, 15, 20, 30, 45].map { ($0, tr("%1$s minutes", $0)) }, s.transitWalkMinutes) { s.transitWalkMinutes = $0 }
        if pageShowing {
            Text(tr("Walking")).font(.system(size: 19)).padding(.top, 14).padding(.bottom, 4)
            SwitchRow(tr("Avoid stairs"), s.avoidStairs) { s.avoidStairs = $0 }
            SwitchRow(tr("Prefer sidewalks and footpaths"), s.preferSidewalks) { s.preferSidewalks = $0 }
            SwitchRow(tr("Avoid alleys"), s.avoidAlleys) { s.avoidAlleys = $0 }
            SwitchRow(tr("Prefer lit streets"), s.preferLitStreets) { s.preferLitStreets = $0 }
            Text(tr("Driving")).font(.system(size: 19)).padding(.top, 14).padding(.bottom, 4)
            SwitchRow(tr("Avoid highways"), s.avoidHighways) { s.avoidHighways = $0 }
            SwitchRow(tr("Avoid toll roads"), s.avoidTolls) { s.avoidTolls = $0 }
            SwitchRow(tr("Avoid ferries"), s.avoidFerries) { s.avoidFerries = $0 }
            Text(tr("Testing")).font(.system(size: 19)).padding(.top, 14).padding(.bottom, 4)
            SwitchRow(tr("Practice mode: guidance moves along the route by itself"), s.simulate) { s.simulate = $0 }
            BodyText(tr("Route settings apply to the next route you start."))
        }
    }
}

private struct UnitSettings: View {
    @ObservedObject private var s = Settings.shared
    var body: some View {
        Choices(tr("Distances"), UnitsSetting.allCases.map { ($0, $0.label) }, s.units) { s.units = $0 }
        Choices(tr("Directions"), DirectionStyle.allCases.map { ($0, $0.label) }, s.directionStyle) { s.directionStyle = $0 }
    }
}

private struct AccuracySettings: View {
    @ObservedObject private var s = Settings.shared
    @ObservedObject private var loc = LocationHub.shared
    var body: some View {
        if pageShowing { BodyText(loc.fix.map { tr("Right now, GPS is accurate to about %1$s.", Units.words($0.accuracy)) } ?? tr("No GPS position yet."), size: 17) }
        Choices(tr("Required GPS accuracy"), GpsAccuracy.allCases.map { ($0, $0.label) }, s.gpsAccuracy) { s.gpsAccuracy = $0 }
        if pageShowing { BodyText(tr("BlindExplorer only announces intersections, addresses and places you pass, and only says you've arrived, when your GPS position is at least this precise. Street names can be given with GPS up to about 100 feet off, but only when one street is clearly the nearest. When GPS isn't good enough, BlindExplorer says nothing rather than guess. Out in the open, most phones manage about 15 feet; between tall buildings, under trees or indoors, GPS can't reach 30 feet, and BlindExplorer will tell you so.")) }
        Choices(tr("Say you've arrived when walking within"), ArrivalDistance.allCases.map { ($0, $0.label) }, s.arrivalDistance) { s.arrivalDistance = $0 }
        Choices(tr("When you arrive, offer a call to"), ArrivalHelp.allCases.map { ($0, $0.label) }, s.arrivalHelp) { s.arrivalHelp = $0 }
        // Only one app can be opened by itself; with Ask each time or Off, there's nothing to open.
        if pageShowing && s.arrivalHelp.pkg != nil {
            SwitchRow(tr("Open %1$s automatically when you arrive", s.arrivalHelp.label), s.arrivalHelpOpen) { s.arrivalHelpOpen = $0 }
        }
        if pageShowing {
            BodyText(tr("For the last few feet to the door, a sighted person on a video call can help. When a walking or driving route ends, BlindExplorer offers Aira or Be My Eyes, whichever you choose here, if it's installed. With Ask each time, it offers both, if both are installed, and you choose then. Say call Aira or call Be My Eyes, or tap the Call button on the Explore tab, and BlindExplorer opens the app; start the call there. With the switch to open it automatically on, the app opens as soon as you arrive."))
            BodyText(tr("In the last 150 feet of a walk, BlindExplorer counts down the distance and says which way the destination is, right up to the door, not just the end of the street."))
        }
    }
}

private struct GestureSettings: View {
    @ObservedObject private var s = Settings.shared
    var body: some View {
        if pageShowing { SwitchRow(tr("Shake the phone for Where am I"), s.shakeWhereAmI) { s.shakeWhereAmI = $0 } }
        Choices(tr("How hard to shake"), ShakeStrength.allCases.map { ($0, $0.label) }, s.shakeStrength) { s.shakeStrength = $0 }
        if pageShowing {
            BodyText(tr("Works with the screen off and in other apps, while live exploration is running. If walking sets it off, choose Firm; if it's hard to trigger, choose Light."))
            SwitchRow(tr("Vibrate for shakes and in What's Around wand"), s.vibrate) { s.vibrate = $0 }
        }
        Choices(tr("What's Around wand distance"), [50, 100, 150, 300, 500].map { ($0, tr("Up to %1$s", Units.words(Double($0)))) }, s.placesRadius) { s.placesRadius = $0 }
    }
}

/// Download, update and remove offline maps.
struct MapManagerSection: View {
    @ObservedObject private var regions = Regions.shared
    @ObservedObject private var s = Settings.shared
    @ObservedObject private var loc = LocationHub.shared
    @State private var open: [String] = []

    var body: some View {
        let catalog = regions.catalog
        let installed = Offline.shared.installed.sorted { $0.name < $1.name }
        if !regions.status.isEmpty { BodyText(regions.status) }
        if catalog.isEmpty { BigButton(tr("Check for maps")) { Task { await regions.loadCatalog() } } }
        else {
            BigButton(tr("Check for map updates")) {
                Task {
                    await regions.loadCatalog()
                    let n = regions.catalog.filter { regions.hasUpdate($0) }.count
                    Speaker.shared.say(n == 0 ? tr("Your maps are up to date.") : n == 1 ? tr("A newer map is ready below.") : tr("%1$s newer maps are ready below.", n), interrupt: true)
                }
            }
        }
        SwitchRow(tr("Update maps automatically on Wi-Fi"), s.autoUpdateMaps) { s.autoUpdateMaps = $0 }
        // Your maps first, in alphabetical order: Delete, and Update only when there's a newer map.
        if installed.isEmpty { BodyText(tr("No maps downloaded yet. BlindExplorer needs the map for your area to work.")) }
        ForEach(installed, id: \.id) { r in
            if let p = regions.progress[r.id] {
                BodyText(tr("Updating %1$s map, %2$s percent", r.name, Int(p * 100))).padding(.vertical, 4)
            } else {
                if let info = catalog.first(where: { $0.id == r.id }), regions.hasUpdate(info) { RegionButton(r: info, coversYou: false) }
                BigButton(tr("Delete %1$s map", r.name)) {
                    Task { await regions.delete(r.id); Speaker.shared.say(tr("Deleted the %1$s map.", r.name), interrupt: true) }
                }
            }
        }
        // Maps downloading now, any number at once, each with its own progress.
        ForEach(catalog.filter { regions.progress[$0.id] != nil && !regions.isInstalled($0.id) }) { r in
            BodyText(tr("Downloading %1$s, %2$s percent", r.name, Int((regions.progress[r.id] ?? 0) * 100))).padding(.vertical, 4)
        }
        // Then every other map, by country: each country is one button that expands to its maps.
        let ids = Set(installed.map(\.id))
        let yours = loc.fix.flatMap { FirstMap.mapFor(catalog, $0.pos) }
        let byCountry = Dictionary(grouping: catalog.filter { !ids.contains($0.id) }) { $0.group.isEmpty ? tr("Other maps") : $0.group }
        ForEach(byCountry.keys.sorted(), id: \.self) { country in
            let maps = byCountry[country]!
            let expanded = open.contains(country)
            let n = maps.count == 1 ? tr("1 map") : tr("%1$s maps", maps.count)
            let hint = !expanded && maps.contains { $0.id == yours?.id } ? tr(", includes the map for where you are") : ""
            BigButton(expanded ? tr("Collapse %1$s", country) : tr("Expand %1$s, %2$s%3$s", country, n, hint)) {
                if expanded { open.removeAll { $0 == country } } else { open.append(country) }
                Speaker.shared.say(expanded ? "\(country) collapsed." : tr("%1$s expanded, %2$s.", country, n), interrupt: true)
            }
            if expanded {
                // A country with several maps: get them all with one button, each downloading alongside the others.
                let waiting = maps.filter { regions.progress[$0.id] == nil }
                if maps.count > 1 && waiting.count > 1 {
                    BigButton(tr("Download all %1$s maps for %2$s, %3$s", waiting.count, country, Regions.sizeWords(waiting.reduce(0) { $0 + $1.totalSize }))) {
                        Speaker.shared.say(tr("Downloading %1$s maps for %2$s. You can keep using BlindExplorer.", waiting.count, country), interrupt: true)
                        for r in waiting {
                            Task {
                                do { try await regions.download(r); Speaker.shared.say(tr("The %1$s map is ready.", r.name)) }
                                catch { Speaker.shared.say(tr("The %1$s map didn't download: %2$s", r.name, error.localizedDescription)) }
                            }
                        }
                    }
                }
                ForEach(maps.sorted { $0.name < $1.name }) { r in RegionButton(r: r, coversYou: r.id == yours?.id) }
            }
        }
        // Fresh each time the page opens, so a map rebuilt since BlindExplorer started shows its Update button.
        Color.clear.frame(height: 0).task { await regions.loadCatalog() }
    }
}

private struct RegionButton: View {
    let r: RegionInfo
    let coversYou: Bool
    @ObservedObject private var regions = Regions.shared
    var body: some View {
        let p = regions.progress[r.id]
        let installed = regions.isInstalled(r.id)
        let label = p.map { tr("Downloading %1$s, %2$s percent", r.name, Int($0 * 100)) }
            ?? (installed ? tr("Update %1$s map, newer map built %2$s", r.name, r.built)
                : tr("Download %1$s map, %2$s", r.name, Regions.sizeWords(r.totalSize)) + (coversYou ? tr(", covers where you are") : ""))
        BigButton(label) {
            if p != nil { return }
            Speaker.shared.say(installed ? tr("Updating the %1$s map. You can keep using BlindExplorer.", r.name) : tr("Downloading the %1$s map. You can keep using BlindExplorer.", r.name), interrupt: true)
            Task {
                do { try await regions.download(r); Speaker.shared.say(tr("The %1$s map is ready.", r.name), interrupt: true) }
                catch { Speaker.shared.say(tr("The %1$s map didn't download: %2$s", r.name, error.localizedDescription), interrupt: true) }
            }
        }
    }
}

/// Your map reports and the fixes you made on your phone.
private struct ReportsSection: View {
    @ObservedObject private var reports = Reports.shared
    @ObservedObject private var corrections = Corrections.shared
    var body: some View {
        BodyText(tr("To report a map problem, use Report a map problem on the Explore tab, the Report a problem action on any place, or Report a problem here in map browsing."))
        let waiting = reports.waiting
        if waiting > 0 {
            BigButton(tr("Send %1$s waiting %2$s now", waiting, waiting == 1 ? "report" : "reports")) {
                Task {
                    let n = await reports.sendWaiting()
                    Speaker.shared.say(n == waiting ? tr("All sent.") : tr("%1$s sent. The rest will be tried again later.", n), interrupt: true)
                }
            }
        }
        ForEach(reports.items.filter { $0.noteId != nil }.suffix(10).reversed()) { r in
            let date = DateFormatter.localizedString(from: Date(timeIntervalSince1970: r.created / 1000), dateStyle: .medium, timeStyle: .none)
            BigButton(tr("Open report from %1$s: %2$s%3$s", date, r.problem.label, r.placeName.map { ", \($0)" } ?? "")) {
                if let s = Reports.noteLink(r), let u = URL(string: s) { UIApplication.shared.open(u) }
            }
        }
        if !corrections.items.isEmpty { BodyText(tr("Fixes on this phone. Each one stays until you undo it.")) }
        ForEach(corrections.items) { c in
            BigButton(tr("Undo: %1$s", c.spoken())) {
                corrections.remove(c)
                Task { await StreetMap.shared.clear() }
                Speaker.shared.say(tr("Undone."), interrupt: true)
            }
        }
    }
}

/// Back up favorites, settings and, if wanted, maps to a file; restore them from one.
private struct BackupSection: View {
    @State private var status = ""
    @State private var busy = false
    @State private var withMaps = false
    @State private var shareFile: URL?
    @State private var picking = false
    @State private var restoreFrom: URL?
    private let mapsSize = Backup.mapsSize()

    private func sizeWords(_ b: Int64) -> String {
        b >= 1_000_000_000 ? tr("%1$s gigabytes", String(format: "%.1f", Double(b) / 1e9)) : b >= 1_000_000 ? tr("%1$s megabytes", b / 1_000_000) : tr("none downloaded")
    }

    var body: some View {
        BodyText(tr("Save your favorites, settings, and map reports and fixes in one file, kept wherever you choose: on your phone, in iCloud Drive or another app. Restore it on this phone or a new one."))
        SwitchRow(tr("Include offline maps, %1$s", sizeWords(mapsSize)), withMaps) { withMaps = $0 }
        BodyText(withMaps ? tr("With maps, the backup is a large .zip file and takes a while; maps can also simply be downloaded again.") : "The backup is one small .json file.", size: 15)
        BigButton(busy ? tr("Working…") : tr("Back up to a file")) {
            if busy { return }
            busy = true; status = tr("Backing up.")
            let maps = withMaps
            Task.detached {
                do {
                    let (file, msg) = try Backup.export(withMaps: maps) { p in Task { @MainActor in status = p } }
                    await MainActor.run { status = msg; busy = false; shareFile = file; Speaker.shared.say(msg, interrupt: true) }
                } catch {
                    await MainActor.run { status = tr("That didn't work: %1$s.", error.localizedDescription); busy = false; Speaker.shared.say(status, interrupt: true) }
                }
            }
        }
        BigButton(tr("Restore from a backup file")) { if !busy { picking = true } }
        if !status.isEmpty { BodyText(status, size: 17).padding(.vertical, 8).accessibilityAddTraits(.updatesFrequently) }
        Color.clear.frame(height: 0)
            .sheet(item: Binding(get: { shareFile.map { ShareItem(url: $0) } }, set: { if $0 == nil { shareFile = nil } })) { ShareSheet(items: [$0.url]) }
            .fileImporter(isPresented: $picking, allowedContentTypes: [.json, .zip, .data]) { r in if case .success(let u) = r { restoreFrom = u } }
            .alert(tr("Restore this backup?"), isPresented: Binding(get: { restoreFrom != nil }, set: { if !$0 { restoreFrom = nil } })) {
                Button(tr("Restore")) {
                    guard let u = restoreFrom else { return }
                    restoreFrom = nil; busy = true; status = tr("Restoring.")
                    Task.detached {
                        let ok = u.startAccessingSecurityScopedResource(); defer { if ok { u.stopAccessingSecurityScopedResource() } }
                        let msg: String
                        do { msg = try Backup.import(u) { p in Task { @MainActor in status = p } } + tr(" BlindExplorer will now close. Open it again.") }
                        catch { msg = tr("That didn't work: %1$s.", error.localizedDescription) }
                        await MainActor.run {
                            status = msg; busy = false; Speaker.shared.say(msg, interrupt: true)
                            // Like on Android, BlindExplorer closes so it starts again with what was restored.
                            if msg.hasSuffix(tr(" BlindExplorer will now close. Open it again.")) { DispatchQueue.main.asyncAfter(deadline: .now() + 5) { exit(0) } }
                        }
                    }
                }
                Button(tr("Cancel"), role: .cancel) { restoreFrom = nil }
            } message: { Text(tr("Its favorites are added to yours. Your settings, and maps if it has them, are replaced. BlindExplorer then closes; open it again to use what was restored.")) }
    }
}
