import SwiftUI

/// Where to: search the offline maps for an address or place, then walk or drive there with guidance.
struct WhereToView: View {
    @State private var query = ""
    @State private var results: [Place] = []
    @State private var searching = false
    @State private var picked: Place?
    @ObservedObject private var guidance = Guidance.shared
    @FocusState private var focused: Bool

    var body: some View {
        NavigationStack {
            List {
                if guidance.active {
                    Section(tr("Active route")) {
                        Text(guidance.status)
                        Button(tr("Stop route")) { guidance.stop() }
                    }
                }
                Section {
                    HStack {
                        TextField(tr("Address or place"), text: $query)
                            .focused($focused).submitLabel(.search).onSubmit(search)
                        if !query.isEmpty { Button(tr("Clear text")) { query = ""; results = []; focused = true } }
                    }
                    Button(tr("Search")) { search() }.disabled(query.trimmingCharacters(in: .whitespaces).isEmpty)
                }
                if searching { Text(tr("Searching.")) }
                ForEach(results) { p in
                    Button { picked = p } label: {
                        VStack(alignment: .leading) {
                            Text(p.name)
                            Text([p.kind, p.address].filter { !$0.isEmpty }.joined(separator: ", ")).font(.subheadline).foregroundStyle(.secondary)
                        }
                    }
                }
            }
            .navigationTitle(tr("Where to"))
            .confirmationDialog(picked?.name ?? "", isPresented: Binding(get: { picked != nil }, set: { if !$0 { picked = nil } }), titleVisibility: .visible) {
                if let p = picked {
                    Button(tr("Walking route")) { Task { await guidance.start(to: p, walking: true) } }
                    Button(tr("Driving route")) { Task { await guidance.start(to: p, walking: false) } }
                }
            }
        }
    }

    private func search() {
        let q = query.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty else { return }
        searching = true; focused = false
        Task {
            let near = LocationHub.shared.fix?.pos
            let found = await Task.detached { Offline.shared.search(q, near: near) }.value
            results = found; searching = false
            Speaker.shared.say(found.isEmpty ? tr("Nothing found.") : (found.count == 1 ? tr("1 result.") : tr("%1$s results.", found.count)), interrupt: true)
        }
    }
}
