import Foundation

/// Saved places, kept on the phone.
@MainActor
final class Favorites: ObservableObject {
    static let shared = Favorites()
    @Published private(set) var items: [Place] = []

    private init() { items = JsonStore.load("favorites.list").compactMap(Place.fromJson) }

    func contains(_ p: Place) -> Bool { items.contains { same($0, p) } }

    @discardableResult func add(_ p: Place) -> Bool {
        if contains(p) { return false }
        items.append(p); save(); return true
    }

    func remove(_ p: Place) { items.removeAll { same($0, p) }; save() }

    func rename(_ p: Place, _ name: String) {
        if let i = items.firstIndex(where: { same($0, p) }) { items[i].name = name; save() }
    }

    func replaceAll(_ list: [Place]) { items = list; save() }

    private func same(_ a: Place, _ b: Place) -> Bool {
        (a.placeId != nil && a.placeId == b.placeId) || (a.name == b.name && Geo.distance(a.pos, b.pos) < 5)
    }

    private func save() { JsonStore.save("favorites.list", items.map { $0.toJson() }) }
}
