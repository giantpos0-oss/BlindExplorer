import SwiftUI

/// The Settings and help tab. Every setting with several choices takes the choice at once and goes back,
/// as on Android; switches stay where they are.
struct SettingsHelpView: View {
    @ObservedObject private var s = Settings.shared

    var body: some View {
        NavigationStack {
            List {
                NavigationLink(tr("Map manager")) { MapManagerView() }
                Section(tr("Announcements")) {
                    Toggle(tr("Streets"), isOn: $s.announceStreets)
                    Toggle(tr("Announce intersections ahead"), isOn: $s.announceIntersections)
                    ChoiceLink(title: tr("Intersections when walking"), choices: IntersectionStyle.allCases.map { ($0, $0.label) }, selection: $s.walkingIntersections)
                    Toggle(tr("Say the distance to intersections when walking"), isOn: $s.walkingIntersectionDistance)
                    ChoiceLink(title: tr("Intersections in a vehicle"), choices: IntersectionStyle.allCases.map { ($0, $0.label) }, selection: $s.vehicleIntersections)
                    Toggle(tr("Say the distance to intersections in a vehicle"), isOn: $s.vehicleIntersectionDistance)
                }
                Section(tr("Speech")) {
                    Slider(value: $s.speechRate, in: 0.5...2.0, step: 0.1) { Text(tr("Speech rate")) }
                        .accessibilityValue(String(format: "%.1f", s.speechRate))
                    Toggle(tr("Metric units"), isOn: $s.metric)
                }
                Section(tr("Help")) {
                    NavigationLink(tr("User guide")) { GuideView(file: "user-guide") }
                    NavigationLink(tr("Release notes")) { GuideView(file: "release-notes") }
                }
            }
            .navigationTitle(tr("Settings and help"))
        }
    }
}

/// A setting with exactly one choice: its screen lists the choices; choosing one takes it at once and
/// goes back to the page.
struct ChoiceLink<T: Hashable>: View {
    let title: String
    let choices: [(T, String)]
    @Binding var selection: T
    @State private var open = false

    var body: some View {
        Button { open = true } label: {
            VStack(alignment: .leading) {
                Text(title)
                Text(choices.first { $0.0 == selection }?.1 ?? "").font(.subheadline).foregroundStyle(.secondary)
            }
        }
        .navigationDestination(isPresented: $open) {
            List(choices, id: \.0) { value, label in
                Button { selection = value; open = false } label: {
                    HStack { Text(label); Spacer(); if value == selection { Image(systemName: "checkmark") } }
                }
                .accessibilityAddTraits(value == selection ? [.isSelected] : [])
            }
            .navigationTitle(title)
        }
    }
}

/// The user guide or release notes, in the app's language, from the same files the Android app shows.
/// Lines starting with # are headings, so VoiceOver's headings rotor moves by chapter and section.
struct GuideView: View {
    let file: String

    private var paragraphs: [String] {
        let lang = I18n.language == "en" ? "" : ".\(I18n.language)"
        let url = Bundle.main.url(forResource: file + lang, withExtension: "md", subdirectory: "docs")
            ?? Bundle.main.url(forResource: file, withExtension: "md", subdirectory: "docs")
        let text = url.flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? ""
        return text.components(separatedBy: "\n\n").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 12) {
                ForEach(Array(paragraphs.enumerated()), id: \.offset) { _, p in
                    if p.hasPrefix("#") {
                        Text(p.drop { $0 == "#" }.trimmingCharacters(in: .whitespaces))
                            .font(p.hasPrefix("###") ? .headline : .title2).accessibilityAddTraits(.isHeader)
                    } else {
                        Text(p)
                    }
                }
            }.padding()
        }
    }
}
