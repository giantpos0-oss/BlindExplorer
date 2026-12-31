import SwiftUI
import UIKit

/// High contrast, for low vision and anyone who needs to tell the controls apart at a glance: black background,
/// white text, buttons in bright amber with black writing, switches as bordered panels in cyan, and anything
/// that deletes or stops in red. With the phone in light mode: white background, black text, deep blue buttons
/// with white writing.
struct Palette {
    let dark: Bool
    var background: Color { dark ? .black : .white }
    var onBackground: Color { dark ? .white : .black }
    var surface: Color { dark ? Color(hex: 0x101010) : Color(hex: 0xF4F4F4) }
    var surfaceVariant: Color { dark ? Color(hex: 0x1C1C1C) : Color(hex: 0xE8E8E8) }
    var primary: Color { dark ? Color(hex: 0xFFD54F) : Color(hex: 0x0B3D91) }
    var onPrimary: Color { dark ? .black : .white }
    var secondary: Color { dark ? Color(hex: 0x4DD0E1) : Color(hex: 0x00695C) }
    var onSecondary: Color { dark ? .black : .white }
    var error: Color { dark ? Color(hex: 0xFF8A80) : Color(hex: 0xB00020) }
    var onError: Color { dark ? .black : .white }
    var outline: Color { dark ? .white : .black }
}

extension Color {
    init(hex: UInt32) { self.init(red: Double((hex >> 16) & 0xff) / 255, green: Double((hex >> 8) & 0xff) / 255, blue: Double(hex & 0xff) / 255) }
}

private struct PaletteKey: EnvironmentKey { static let defaultValue = Palette(dark: true) }
extension EnvironmentValues { var palette: Palette { get { self[PaletteKey.self] } set { self[PaletteKey.self] = newValue } } }

/// A section heading with a bar under it in the button color, so sections stand apart.
struct Heading: View {
    let text: String
    @Environment(\.palette) private var c
    init(_ text: String) { self.text = text }
    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(text).font(.system(size: 23, weight: .bold)).accessibilityAddTraits(.isHeader)
            Rectangle().fill(c.primary).frame(height: 3).accessibilityHidden(true)
        }
        .padding(.top, 18).padding(.bottom, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// An on/off setting: the whole row is one switch for VoiceOver, a bordered panel unlike a button.
struct SwitchRow: View {
    let label: String
    let isOn: Bool
    let onChange: (Bool) -> Void
    @Environment(\.palette) private var c
    init(_ label: String, _ isOn: Bool, _ onChange: @escaping (Bool) -> Void) { self.label = label; self.isOn = isOn; self.onChange = onChange }
    var body: some View {
        Toggle(isOn: Binding(get: { isOn }, set: onChange)) {
            Text(label).font(.system(size: 18, weight: isOn ? .bold : .regular)).foregroundStyle(c.onBackground)
        }
        .tint(c.secondary)
        .padding(.horizontal, 14).padding(.vertical, 6)
        .frame(minHeight: 60)
        .background(RoundedRectangle(cornerRadius: 12).fill(c.surfaceVariant))
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(isOn ? c.secondary : c.outline, lineWidth: 2))
        .padding(.vertical, 4)
    }
}

/// A big button; anything that deletes, removes or stops is red, so it can't be mistaken for an ordinary button.
struct BigButton: View {
    let label: String
    let action: () -> Void
    @Environment(\.palette) private var c
    init(_ label: String, action: @escaping () -> Void) { self.label = label; self.action = action }
    private var danger: Bool { label.range(of: "^(Delete|Remove|Stop|Clear all)\\b", options: .regularExpression) != nil }
    var body: some View {
        Button(action: action) {
            Text(label).font(.system(size: 18, weight: .bold)).multilineTextAlignment(.center)
                .frame(maxWidth: .infinity, minHeight: 60).padding(.horizontal, 12)
                .foregroundStyle(danger ? c.onError : c.onPrimary)
                .background(RoundedRectangle(cornerRadius: 12).fill(danger ? c.error : c.primary))
                .overlay(RoundedRectangle(cornerRadius: 12).stroke(c.outline, lineWidth: 2))
        }
        .buttonStyle(.plain)
        .padding(.vertical, 5)
    }
}

/// Body text in the app's sizes.
struct BodyText: View {
    let text: String; let size: CGFloat
    init(_ text: String, size: CGFloat = 16) { self.text = text; self.size = size }
    var body: some View { Text(text).font(.system(size: size)).frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 2) }
}

/// Text that changes on screen only when it means something new, so VoiceOver isn't slowed down: text that
/// differs only in its numbers is updated at most every 15 seconds; new words show at once.
struct CalmText: View {
    let read: () -> String
    var size: CGFloat = 16
    @State private var shown = ""
    @State private var shownAt = Date.distantPast
    var body: some View {
        BodyText(shown, size: size)
            .onAppear { shown = read(); shownAt = Date() }
            .onReceive(Timer.publish(every: 1, on: .main, in: .common).autoconnect()) { _ in
                let now = read()
                if now == shown { return }
                func shape(_ s: String) -> String { s.replacingOccurrences(of: "[0-9.,]+", with: "#", options: .regularExpression) }
                if shape(now) != shape(shown) || Date().timeIntervalSince(shownAt) >= 15 { shown = now; shownAt = Date() }
            }
    }
}

/// What can be done with a place: start guidance, hours, call, website, beacon, browse, report and favorites.
@MainActor
enum PlaceActions {
    static func list(_ place: Place, inFavorites: Bool) -> [(String, () -> Void)] {
        var l: [(String, () -> Void)] = []
        for m in TravelMode.allCases {
            l.append((tr("Start in %1$s mode", m.label.lowercased()), { AppNav.shared.routePage = nil; AppNav.shared.tab = .EXPLORE; Guidance.shared.start(place, m) }))
        }
        if !place.hours.isEmpty && Hours.parse(place.hours) != nil { l.append((tr("Opening hours"), { AppNav.shared.hours = place })) }
        if !place.phone.isEmpty { l.append((tr("Call %1$s", place.phone), { call(place) })) }
        if !place.website.isEmpty { l.append((tr("Open website"), { openWebsite(place) })) }
        l.append((tr("Beacon on this place"), { AppNav.shared.routePage = nil; AppNav.shared.tab = .EXPLORE; Beacon.shared.start(place) }))
        l.append((tr("Virtual map exploration"), { AppNav.shared.tab = .BROWSE; AppNav.shared.browseFrom = place }))
        l.append((tr("Report a problem with this place"), { AppNav.shared.report = ReportRequest(pos: place.pos, place: place) }))
        if inFavorites || Favorites.shared.contains(place) {
            l.append((tr("Rename"), { AppNav.shared.favoriteName = FavoriteNaming(place: place, adding: false) }))
            l.append((tr("Remove from favorites"), { Favorites.shared.remove(place); Speaker.shared.say(tr("Removed %1$s from favorites.", place.name), interrupt: true) }))
        } else {
            l.append((tr("Add to favorites"), { addFavorite(place) }))
        }
        return l
    }

    /// Adding a place to favorites: asks for its name first. Says so instead if it's already saved.
    static func addFavorite(_ place: Place) {
        if Favorites.shared.contains(place) { Speaker.shared.say(tr("%1$s is already in your favorites.", place.name), interrupt: true); return }
        AppNav.shared.favoriteName = FavoriteNaming(place: place, adding: true)
    }

    /// Opens the phone app with the place's number; you press call yourself.
    static func call(_ place: Place) {
        let number = place.phone.filter { $0.isNumber || $0 == "+" }
        if let u = URL(string: "tel:\(number)"), UIApplication.shared.canOpenURL(u) {
            UIApplication.shared.open(u)
            Speaker.shared.say(tr("Calling %1$s, %2$s. Press call in your phone app.", place.name, place.phone), interrupt: true)
        } else { Speaker.shared.say(tr("%1$s's phone number is %2$s.", place.name, place.phone), interrupt: true) }
    }

    static func openWebsite(_ place: Place) {
        if let u = URL(string: place.website) { UIApplication.shared.open(u); Speaker.shared.say(tr("Opening the website for %1$s.", place.name), interrupt: true) }
        else { Speaker.shared.say(tr("No app can open websites on this phone."), interrupt: true) }
    }
}

/// One place in a list. With VoiceOver, the actions are on the item itself (swipe up or down); double tap
/// opens them as buttons too.
struct PlaceRow: View {
    let listed: Place
    let distance: Double?
    var inFavorites = false
    @State private var place: Place?
    @State private var road: Double?
    @State private var showActions = false
    @State private var now = Date()
    @Environment(\.palette) private var c

    private var p: Place { place ?? listed }
    private var label: String {
        var s = p.name
        // Favorites close by show the straight-line distance, which keeps up as you move.
        let nearFavorite = inFavorites && (distance ?? .greatestFiniteMagnitude) < 300
        if let w = RoadDistance.words(nearFavorite ? nil : road, distance) { s += ", " + w }
        if let o = Hours.status(p.hours, now: now) { s += ", " + o }
        if !p.kind.isEmpty { s += ", " + p.kind }
        if !p.address.isEmpty && p.address != p.name { s += ", " + p.address }
        return s
    }

    var body: some View {
        let actions = PlaceActions.list(p, inFavorites: inFavorites)
        VStack(spacing: 0) {
            Button { showActions = true } label: {
                Text(label).font(.system(size: 18)).frame(maxWidth: .infinity, minHeight: 56, alignment: .leading).padding(.vertical, 10)
                    .foregroundStyle(c.onBackground).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint(tr("Show actions"))
            .accessibilityActions { ForEach(actions.indices, id: \.self) { i in Button(actions[i].0) { actions[i].1() } } }
            Divider()
        }
        .task(id: listed.id) {
            let l = listed
            place = await Task.detached { Offline.shared.withContact(l) }.value
            if let here = LocationHub.shared.fix?.pos { road = await RoadDistance.shared.of(l, from: here, car: RoadDistance.driving()) }
        }
        .onReceive(Timer.publish(every: 60, on: .main, in: .common).autoconnect()) { now = $0 }
        .confirmationDialog(p.name, isPresented: $showActions, titleVisibility: .visible) {
            ForEach(actions.indices, id: \.self) { i in Button(actions[i].0) { actions[i].1() } }
            Button(tr("Close"), role: .cancel) {}
        }
    }
}

/// A place's opening hours, one day per line.
struct HoursSheet: View {
    let place: Place
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 6) {
                    if let s = Hours.status(place.hours) { Text(s).font(.system(size: 18, weight: .bold)).padding(.bottom, 8) }
                    ForEach(Hours.week(place.hours) ?? [], id: \.self) { Text($0).font(.system(size: 18)) }
                    Text(tr("Hours come from the map and can be out of date.")).font(.system(size: 15)).padding(.top, 10)
                }.padding()
            }
            .navigationTitle(tr("Opening hours of %1$s", place.name))
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button(tr("Close")) { dismiss() } } }
        }
    }
}

/// Naming a favorite, when adding one or renaming one: the name field opens with the keyboard up and the whole
/// name selected, so typing or dictating replaces it. Clear text sits right next to the field; then Cancel and Save.
struct FavoriteNameSheet: View {
    let naming: FavoriteNaming
    @State private var name = ""
    @FocusState private var focused: Bool
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        NavigationStack {
            VStack(alignment: .leading) {
                HStack {
                    TextField(tr("Favorite name"), text: $name)
                        .textInputAutocapitalization(.words).submitLabel(.done).onSubmit(save)
                        .font(.system(size: 18)).padding(10)
                        .overlay(RoundedRectangle(cornerRadius: 8).stroke(.secondary))
                        .focused($focused)
                        .onReceive(NotificationCenter.default.publisher(for: UITextField.textDidBeginEditingNotification)) { n in
                            (n.object as? UITextField)?.selectAll(nil)
                        }
                    Button(tr("Clear text")) { name = ""; focused = true; Speaker.shared.say(tr("Name cleared."), interrupt: true) }
                        .buttonStyle(.borderedProminent).frame(minHeight: 56)
                }
                Spacer()
            }
            .padding()
            .navigationTitle(naming.adding ? tr("Add to favorites") : tr("Rename favorite"))
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(tr("Cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button(tr("Save"), action: save) }
            }
            .onAppear { name = naming.place.name; DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) { focused = true } }
        }
    }
    private func save() {
        let n = name.trimmingCharacters(in: .whitespaces)
        if n.isEmpty { Speaker.shared.say(tr("Type a name first."), interrupt: true); return }
        if naming.adding {
            var p = naming.place; p.name = n
            Speaker.shared.say(Favorites.shared.add(p) ? tr("Saved %1$s to favorites.", n) : tr("%1$s is already in your favorites.", n), interrupt: true)
        } else {
            Favorites.shared.rename(naming.place, n)
            Speaker.shared.say(tr("Renamed to %1$s.", n), interrupt: true)
        }
        dismiss()
    }
}

/// A scrolling page with the app's side margins.
struct Page<Content: View>: View {
    @ViewBuilder let content: Content
    var body: some View {
        ScrollView { VStack(alignment: .leading, spacing: 0) { content }.padding(.horizontal, 16).padding(.bottom, 24) }
    }
}
