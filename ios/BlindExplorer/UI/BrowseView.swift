import SwiftUI
import UIKit

/// The Map browsing tab: Start from my location, what map browsing last said, Report a problem here, and the
/// swipe area.
struct BrowseView: View {
    @ObservedObject private var walker = VirtualWalker.shared
    @ObservedObject private var nav = AppNav.shared

    private func act(_ f: () -> Void) { f(); if walker.needsReload { Task { await walker.reloadAround() } } }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            BigButton(tr("Start from my location")) {
                if let here = LocationHub.shared.fix?.pos { Task { await walker.startAt(here) } }
                else { Speaker.shared.say(tr("No GPS position yet."), interrupt: true) }
            }
            BodyText(walker.description, size: 18).padding(.vertical, 8)
            BigButton(tr("Report a problem here")) {
                if let p = walker.position { nav.report = ReportRequest(pos: p, heard: walker.description) }
                else { Speaker.shared.say(tr("Map browsing hasn't started."), interrupt: true) }
            }
            SwipePad(
                up: { act { walker.forward() } },
                upWithPlaces: { Task { await walker.forwardWithPlaces(); if walker.needsReload { await walker.reloadAround() } } },
                down: { act { walker.turnAround() } },
                left: { act { walker.turn(left: true) } },
                right: { act { walker.turn(left: false) } },
                tap: { Task { await walker.describe() } },
                hold: { Task { await walker.nearbyPlaces() } },
                doubleTap: { Task { await walker.saveHere() } },
                report: { if let p = walker.position { nav.report = ReportRequest(pos: p, heard: walker.description) } },
                detail: { walker.placeDetail($0) })
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .padding(.horizontal, 16)
        .task(id: nav.browseFrom?.id) {
            // Opening this tab starts browsing from where you are, or from a place you chose.
            if let from = nav.browseFrom { nav.browseFrom = nil; await walker.startAt(from.pos, label: from.name) }
            else if walker.position == nil {
                if let here = LocationHub.shared.fix?.pos { await walker.startAt(here) }
                else { Speaker.shared.say(tr("Waiting for GPS to start map browsing."), interrupt: true) }
            }
        }
    }
}

/// The swipe area for map browsing. VoiceOver passes touches inside it straight to BlindExplorer (direct touch),
/// so swipes and taps here move around the map. The same moves are also VoiceOver actions on the area, as a backup.
struct SwipePad: UIViewRepresentable {
    let up: () -> Void, upWithPlaces: () -> Void, down: () -> Void, left: () -> Void, right: () -> Void
    let tap: () -> Void, hold: () -> Void, doubleTap: () -> Void, report: () -> Void
    let detail: (String) -> Void

    func makeUIView(context: Context) -> PadView { let v = PadView(); v.pad = self; return v }
    func updateUIView(_ v: PadView, context: Context) { v.pad = self }

    final class PadView: UIView {
        var pad: SwipePad!

        override init(frame: CGRect) {
            super.init(frame: frame)
            backgroundColor = UIColor(red: 0x10 / 255, green: 0x18 / 255, blue: 0x20 / 255, alpha: 1)
            isAccessibilityElement = true
            accessibilityTraits = [.allowsDirectInteraction]
            accessibilityLabel = tr("Map browsing area. Swipe up to move forward to the next intersection, two fingers up to hear the points of interest on the way. Swipe left or right to go through the streets here, down to turn around. Tap for Where am I, long press for nearby places, double tap to save this spot to Favorites.")
            for (dir, sel) in [(UISwipeGestureRecognizer.Direction.up, #selector(swUp)), (.down, #selector(swDown)), (.left, #selector(swLeft)), (.right, #selector(swRight))] {
                let g = UISwipeGestureRecognizer(target: self, action: sel); g.direction = dir; addGestureRecognizer(g)
            }
            let two = UISwipeGestureRecognizer(target: self, action: #selector(swUp2)); two.direction = .up; two.numberOfTouchesRequired = 2; addGestureRecognizer(two)
            let dbl = UITapGestureRecognizer(target: self, action: #selector(dTap)); dbl.numberOfTapsRequired = 2; addGestureRecognizer(dbl)
            let one = UITapGestureRecognizer(target: self, action: #selector(sTap)); one.require(toFail: dbl); addGestureRecognizer(one)
            addGestureRecognizer(UILongPressGestureRecognizer(target: self, action: #selector(lPress)))
            let list: [(String, (SwipePad) -> Void)] = [
                (tr("Move forward"), { $0.up() }), (tr("Move forward with points of interest"), { $0.upWithPlaces() }),
                (tr("Turn around"), { $0.down() }), (tr("Previous street, counter-clockwise"), { $0.left() }),
                (tr("Next street, clockwise"), { $0.right() }), (tr("Where am I"), { $0.tap() }),
                (tr("Nearby points of interest"), { $0.hold() }), (tr("Save this spot to Favorites"), { $0.doubleTap() }),
                (tr("Report a problem here"), { $0.report() }),
                // For the point of interest you're on in a list: its hours, calling it, its website.
                (tr("Opening hours of this place"), { $0.detail("hours") }), (tr("Call this place"), { $0.detail("call") }),
                (tr("Open this place's website"), { $0.detail("website") }),
            ]
            accessibilityCustomActions = list.map { item in
                let run = item.1
                return UIAccessibilityCustomAction(name: item.0) { [weak self] _ in if let p = self?.pad { run(p) }; return true }
            }
        }
        required init?(coder: NSCoder) { fatalError() }

        @objc private func swUp() { pad.up() }
        @objc private func swUp2() { pad.upWithPlaces() }
        @objc private func swDown() { pad.down() }
        @objc private func swLeft() { pad.left() }
        @objc private func swRight() { pad.right() }
        @objc private func sTap() { pad.tap() }
        @objc private func dTap() { pad.doubleTap() }
        @objc private func lPress(_ g: UILongPressGestureRecognizer) { if g.state == .began { pad.hold() } }
        override func accessibilityActivate() -> Bool { pad.tap(); return true }
    }
}

/// Report a map problem in three steps: pick what's wrong, optionally say more, press Send. Where it makes sense,
/// the fix can also take effect on this phone straight away.
struct ReportSheet: View {
    let req: ReportRequest
    @State private var problem: Problem?
    @State private var details = ""
    @State private var correctName = ""
    @State private var fixHere = true
    @Environment(\.dismiss) private var dismiss
    private var street: String? { LiveExplorer.shared.street }

    private var problems: [Problem] { req.place != nil ? [.PLACE_WRONG, .PLACE_NAME, .ADDRESS, .OTHER] : Problem.allCases }
    private var localFix: String? {
        switch problem {
        case .PLACE_WRONG: return req.place.map { tr("Also hide %1$s on my phone now", $0.name) }
        case .PLACE_NAME: return req.place != nil ? tr("Also use the correct name on my phone now") : nil
        case .PLACE_MISSING: return tr("Also add this place on my phone now, at this spot")
        case .STREET_NAME: return street.map { tr("Also use the correct name for %1$s on my phone now", $0) }
        default: return nil
        }
    }
    private var needsName: Bool { [.PLACE_NAME, .PLACE_MISSING, .STREET_NAME].contains(problem) }

    var body: some View {
        NavigationStack {
            Form {
                Text(tr("Your report becomes a public OpenStreetMap note at this spot, so volunteers nearby can fix the map. It doesn't include your name.")).font(.system(size: 15))
                Picker(tr("What's wrong?"), selection: $problem) {
                    ForEach(problems) { Text($0.label).tag(Optional($0)) }
                }.pickerStyle(.inline)
                if let lf = localFix { Toggle(lf, isOn: $fixHere) }
                if needsName { TextField(problem == .PLACE_MISSING ? tr("Name of the missing place") : tr("Correct name"), text: $correctName) }
                TextField(tr("Tell mappers more (optional)"), text: $details).submitLabel(.done)
            }
            .navigationTitle(tr("Report a map problem") + (req.place.map { ": \($0.name)" } ?? ""))
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(tr("Cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button(tr("Send report"), action: send).disabled(problem == nil) }
            }
            .onAppear { problem = req.problem ?? (req.place != nil ? .PLACE_WRONG : nil) }
        }
    }

    private func send() {
        guard let p = problem else { return }
        let extra = needsName && !correctName.trimmingCharacters(in: .whitespaces).isEmpty ? "Correct name: \(correctName.trimmingCharacters(in: .whitespaces)). " : ""
        let report = Report(problem: p, pos: req.pos, details: (extra + details).trimmingCharacters(in: .whitespaces),
                            placeName: req.place?.name ?? (p == .STREET_NAME ? street : nil), placeKey: req.place?.placeId, heard: req.heard)
        if fixHere && localFix != nil {
            let name = correctName.trimmingCharacters(in: .whitespaces)
            let c = Corrections.shared
            switch p {
            case .PLACE_WRONG: if let pl = req.place { c.add(MapCorrection(type: .HIDE_PLACE, name: pl.name, newName: "", pos: pl.pos, placeKey: pl.placeId)) }
            case .PLACE_NAME: if !name.isEmpty, let pl = req.place { c.add(MapCorrection(type: .RENAME_PLACE, name: pl.name, newName: name, pos: pl.pos, placeKey: pl.placeId)) }
            case .PLACE_MISSING: if !name.isEmpty { c.add(MapCorrection(type: .ADD_PLACE, name: "", newName: name, pos: req.pos, placeKey: nil)) }
            case .STREET_NAME: if !name.isEmpty, let st = street { c.add(MapCorrection(type: .RENAME_STREET, name: st, newName: name, pos: req.pos, placeKey: nil)) }
            default: break
            }
            Task { await StreetMap.shared.clear() }
        }
        dismiss()
        Speaker.shared.say(tr("Sending your report."), interrupt: true)
        Task {
            let ok = await Reports.shared.submit(report)
            Speaker.shared.say(ok ? tr("Report sent to OpenStreetMap. Local mappers can now fix it, and the fix reaches BlindExplorer with the next monthly map update.")
                               : tr("Report saved. It couldn't be sent right now, so BlindExplorer will send it later."), interrupt: true)
        }
    }
}
