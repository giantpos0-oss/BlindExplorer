import Foundation

/// How intersections are announced: the cross street alone, or one of the verbosity levels.
enum IntersectionStyle: String, CaseIterable, Identifiable {
    case crossStreet = "CROSS_STREET", brief = "BRIEF", normal = "NORMAL", detailed = "DETAILED"
    var id: String { rawValue }
    var label: String {
        switch self {
        case .crossStreet: return tr("Cross street only, for example: %1$s", tr("Oak Avenue."))
        case .brief: return tr("Brief, for example: %1$s", tr("Main Street crossing Oak Avenue."))
        case .normal: return tr("Normal, for example: %1$s", tr("3-way intersection. Main Street crossing Oak Avenue."))
        case .detailed: return tr("Detailed, for example: %1$s", tr("3-way intersection. Main Street with Elm Street in front, and Oak Avenue on the right."))
        }
    }
}

/// BlindExplorer's settings, kept with the same names and starting values as on Android.
final class Settings: ObservableObject {
    static let shared = Settings()
    private let d = UserDefaults.standard

    @Published var liveExploration: Bool { didSet { d.set(liveExploration, forKey: "live_exploration") } }
    @Published var announceStreets: Bool { didSet { d.set(announceStreets, forKey: "announce_streets") } }
    @Published var announceIntersections: Bool { didSet { d.set(announceIntersections, forKey: "announce_intersections") } }
    @Published var walkingIntersections: IntersectionStyle { didSet { d.set(walkingIntersections.rawValue, forKey: "verbosity_intersection") } }
    @Published var vehicleIntersections: IntersectionStyle { didSet { d.set(vehicleIntersections.rawValue, forKey: "vehicle_intersections") } }
    @Published var walkingIntersectionDistance: Bool { didSet { d.set(walkingIntersectionDistance, forKey: "intersection_distance_walking") } }
    @Published var vehicleIntersectionDistance: Bool { didSet { d.set(vehicleIntersectionDistance, forKey: "intersection_distance_vehicle") } }
    @Published var speechRate: Double { didSet { d.set(speechRate, forKey: "speech_rate") } }
    @Published var metric: Bool { didSet { d.set(metric, forKey: "metric") } }

    private init() {
        liveExploration = d.object(forKey: "live_exploration") as? Bool ?? false
        announceStreets = d.object(forKey: "announce_streets") as? Bool ?? true
        announceIntersections = d.object(forKey: "announce_intersections") as? Bool ?? true
        walkingIntersections = IntersectionStyle(rawValue: d.string(forKey: "verbosity_intersection") ?? "") ?? .detailed
        vehicleIntersections = IntersectionStyle(rawValue: d.string(forKey: "vehicle_intersections") ?? "") ?? .detailed
        walkingIntersectionDistance = d.object(forKey: "intersection_distance_walking") as? Bool ?? false
        vehicleIntersectionDistance = d.object(forKey: "intersection_distance_vehicle") as? Bool ?? false
        speechRate = d.object(forKey: "speech_rate") as? Double ?? 1.0
        metric = d.object(forKey: "metric") as? Bool ?? (Locale.current.measurementSystem != .us)
    }
}
