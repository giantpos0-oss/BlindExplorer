import Foundation
import Combine

/// A setting with exactly one choice, shown with its label.
protocol Choice: CaseIterable, Hashable, RawRepresentable where RawValue == String { var label: String { get } }

/// How a direction is spoken.
enum DirectionStyle: String, Choice {
    case RELATIVE, CLOCK
    var label: String { self == .RELATIVE ? tr("Ahead, slightly to the left, to the left, behind you and so on") : tr("Clock face, like 2 o'clock") }
}

/// How distances are spoken.
enum UnitsSetting: String, Choice {
    case FEET, YARDS, METERS, METERS_MILES
    var label: String {
        switch self {
        case .FEET: return tr("Feet and miles")
        case .YARDS: return tr("Yards and miles")
        case .METERS: return tr("Meters and kilometers")
        case .METERS_MILES: return tr("Meters and miles")
        }
    }
}

/// Walking or in a vehicle: worked out from your speed, or set by hand.
enum TravelModeSetting: String, Choice {
    case AUTOMATIC, PEDESTRIAN, MOTORIZED
    var label: String {
        switch self {
        case .AUTOMATIC: return tr("Automatic, from your speed")
        case .PEDESTRIAN: return tr("Always pedestrian")
        case .MOTORIZED: return tr("Always motorized")
        }
    }
}

/// How much BlindExplorer says for one kind of announcement.
enum Verbosity: String, Choice {
    case BRIEF, NORMAL, DETAILED
    var label: String { self == .BRIEF ? tr("Brief") : self == .NORMAL ? tr("Normal") : tr("Detailed") }
}

/// How intersections are announced, walking or in a vehicle: the cross street alone, or one of the verbosity levels.
enum IntersectionStyle: String, Choice {
    case CROSS_STREET, BRIEF, NORMAL, DETAILED
    var label: String {
        switch self {
        case .CROSS_STREET: return tr("Cross street only, for example: %1$s", tr("Oak Avenue."))
        case .BRIEF: return tr("Brief, for example: %1$s", tr("Main Street crossing Oak Avenue."))
        case .NORMAL: return tr("Normal, for example: %1$s", tr("3-way intersection. Main Street crossing Oak Avenue."))
        case .DETAILED: return tr("Detailed, for example: %1$s", tr("3-way intersection. Main Street with Elm Street in front, and Oak Avenue on the right."))
        }
    }
}

/// Driving routes: quickest or shortest.
enum RouteType: String, Choice {
    case FASTEST, SHORTEST
    var label: String { self == .FASTEST ? tr("Fastest") : tr("Shortest") }
}

/// How a route from one map into another is made: asked each time, online (most accurate) or offline.
enum CrossMapRoutes: String, Choice {
    case ASK, ONLINE, OFFLINE
    var label: String {
        switch self {
        case .ASK: return tr("Ask each time")
        case .ONLINE: return tr("Online, most accurate")
        case .OFFLINE: return tr("Offline, joined at the border")
        }
    }
}

/// Which microphone voice control listens through.
enum VoiceMic: String, Choice {
    case HEADSET, PHONE
    var label: String { self == .HEADSET ? tr("A headset's, when one is connected") : tr("The phone's own") }
}

/// Audio ducking: other audio is lowered while BlindExplorer speaks.
enum AudioDucking: String, Choice {
    case OFF, LIGHT, MEDIUM, STRONG
    var label: String { [tr("Off"), tr("Light"), tr("Medium"), tr("Strong")][Self.allCases.firstIndex(of: self)!] }
    var boostDb: Int { [0, 0, 4, 8][Self.allCases.firstIndex(of: self)!] }
}

/// Whether what BlindExplorer says also goes to your screen reader, which shows it on a braille display.
enum BrailleOutput: String, Choice {
    case OFF, WITH_VOICE, SCREEN_READER_ONLY
    var label: String {
        switch self {
        case .OFF: return tr("Off")
        case .WITH_VOICE: return tr("On, with BlindExplorer's voice")
        case .SCREEN_READER_ONLY: return tr("On, screen reader only")
        }
    }
}

/// Makes BlindExplorer's own voice louder than the phone's normal level.
enum VoiceBoost: String, Choice {
    case OFF, LIGHT, MEDIUM, STRONG
    var label: String { [tr("Off"), tr("Light"), tr("Medium"), tr("Strong")][Self.allCases.firstIndex(of: self)!] }
    var db: Int { [0, 4, 8, 12][Self.allCases.firstIndex(of: self)!] }
}

enum ShakeStrength: String, Choice {
    case LIGHT, MEDIUM, FIRM
    var label: String { [tr("Light"), tr("Medium"), tr("Firm")][Self.allCases.firstIndex(of: self)!] }
    var g: Double { [2.0, 2.6, 3.3][Self.allCases.firstIndex(of: self)!] }
}

/// How precise your GPS position must be before BlindExplorer names streets, intersections and places.
enum GpsAccuracy: String, Choice {
    case TIGHT, MEDIUM, LOOSE
    var label: String {
        switch self {
        case .TIGHT: return tr("About 30 feet or 9 meters, most accurate")
        case .MEDIUM: return tr("About 50 feet or 15 meters")
        case .LOOSE: return tr("About 80 feet or 25 meters, works in more places")
        }
    }
    var meters: Double { [9.2, 15.3, 25][Self.allCases.firstIndex(of: self)!] }
}

/// How close to a walking destination BlindExplorer says you've arrived.
enum ArrivalDistance: String, Choice {
    case CLOSE, NORMAL, WIDE
    var label: String { [tr("About 15 feet or 5 meters"), tr("About 30 feet or 9 meters"), tr("About 50 feet or 15 meters")][Self.allCases.firstIndex(of: self)!] }
    var meters: Double { [4.6, 9.2, 15.3][Self.allCases.firstIndex(of: self)!] }
}

/// Which speech recognizer writes down what you say to voice control.
enum SpeechEngine: String, Choice {
    case PHONE, PARAKEET
    var label: String { self == .PHONE ? tr("Your phone's speech recognition") : tr("Parakeet") }
    var about: String {
        self == .PHONE ? tr("Uses the speech recognition built into your phone, on the phone. About 50 megabytes to download.")
            : tr("The most accurate, especially with names and addresses. About 720 megabytes to download, on Wi-Fi, and uses more memory.")
    }
}

/// How long voice control waits in silence before deciding you've finished speaking.
enum ListenPause: String, Choice {
    case SHORT, NORMAL, LONG, VERY_LONG
    var label: String { [tr("Short"), tr("Normal"), tr("Long"), tr("Very long")][Self.allCases.firstIndex(of: self)!] }
    var ms: Int { [800, 1500, 2500, 4000][Self.allCases.firstIndex(of: self)!] }
}

/// A sighted helper on a video call for the last few feet, offered when a route ends.
enum ArrivalHelp: String, Choice {
    case OFF, ASK, AIRA, BE_MY_EYES
    var label: String { [tr("Off"), tr("Ask each time"), tr("Aira"), tr("Be My Eyes")][Self.allCases.firstIndex(of: self)!] }
    /// The app's URL scheme on iOS, standing in for Android's package name.
    var pkg: String? { [nil, nil, "aira", "bemyeyes"][Self.allCases.firstIndex(of: self)!] }
}

/// When to announce an intersection ahead, in meters.
enum AnnounceDistance: String, Choice {
    case CLOSE, NORMAL, EARLY, VERY_EARLY
    var label: String {
        [tr("Close, about 50 feet or 15 meters"), tr("Normal, about 100 feet or 30 meters"),
         tr("Early, about 150 feet or 45 meters"), tr("Very early, about 200 feet or 60 meters")][Self.allCases.firstIndex(of: self)!]
    }
    var meters: Double { [15, 30, 45, 60][Self.allCases.firstIndex(of: self)!] }
}

/// One piece of information live exploration can announce, each with its own on/off setting.
enum LiveItem: String, CaseIterable {
    case COUNTRY, STATE, COUNTY, CITY, NEIGHBORHOOD, ZIP, STREET, ADDRESS, INTERSECTIONS, TRAFFIC_LIGHTS, PLACES, EXITS
    var key: String { rawValue.lowercased() }
    var label: String {
        switch self {
        case .COUNTRY: return tr("Country")
        case .STATE: return tr("State or province")
        case .COUNTY: return tr("County")
        case .CITY: return tr("City or town")
        case .NEIGHBORHOOD: return tr("Neighborhood")
        case .ZIP: return tr("Zip code or postcode")
        case .STREET: return tr("Street name")
        case .ADDRESS: return tr("Nearest street address")
        case .INTERSECTIONS: return tr("Approaching intersections")
        case .TRAFFIC_LIGHTS: return tr("Traffic lights at intersections")
        case .PLACES: return tr("Places you pass")
        case .EXITS: return tr("Highway exits")
        }
    }
    var defaultOn: Bool { ![.COUNTY, .NEIGHBORHOOD, .ADDRESS, .TRAFFIC_LIGHTS].contains(self) }
}

/// Settings, saved on the phone with the same names and starting values as on Android. SwiftUI views watch
/// this object, so screens update when a setting changes.
final class Settings: ObservableObject {
    static let shared = Settings()
    private let d = UserDefaults.standard

    private func b(_ k: String, _ def: Bool) -> Bool { d.object(forKey: k) as? Bool ?? def }
    private func f(_ k: String, _ def: Double) -> Double { d.object(forKey: k) as? Double ?? def }
    private func i(_ k: String, _ def: Int) -> Int { d.object(forKey: k) as? Int ?? def }
    private func s(_ k: String, _ def: String) -> String { d.string(forKey: k) ?? def }
    private func e<E: RawRepresentable>(_ k: String, _ def: E) -> E where E.RawValue == String { d.string(forKey: k).flatMap(E.init(rawValue:)) ?? def }
    private func put(_ k: String, _ v: Any) { objectWillChange.send(); d.set(v, forKey: k) }

    func isOn(_ item: LiveItem, guiding: Bool = false) -> Bool { b((guiding ? "guide_" : "live_") + item.key, item.defaultOn) }
    func set(_ item: LiveItem, _ on: Bool, guiding: Bool = false) { put((guiding ? "guide_" : "live_") + item.key, on) }

    /// False while paused: live exploration and route guidance both stay quiet.
    var liveExploration: Bool { get { b("live_exploration", true) } set { put("live_exploration", newValue) } }
    var whatsAround: Bool { get { b("whats_around", false) } set { put("whats_around", newValue) } }
    var units: UnitsSetting { get { e("units", Locale.current.measurementSystem == .us ? .FEET : .METERS) } set { put("units", newValue.rawValue) } }
    var metric: Bool { units == .METERS }
    var directionStyle: DirectionStyle { get { e("direction_style", .RELATIVE) } set { put("direction_style", newValue.rawValue) } }

    // Speech
    var speechVoice: String { get { s("speech_voice", "") } set { put("speech_voice", newValue) } }
    var speechRate: Double { get { f("speech_rate", 1.0) } set { put("speech_rate", newValue) } }
    var speechPitch: Double { get { f("speech_pitch", 1.0) } set { put("speech_pitch", newValue) } }
    var speechVolume: Double { get { f("speech_volume", 1.0) } set { put("speech_volume", newValue) } }

    // Announcements
    var streetVerbosity: Verbosity { get { e("verbosity_street", .NORMAL) } set { put("verbosity_street", newValue.rawValue) } }
    var intersectionVerbosity: IntersectionStyle { get { e("verbosity_intersection", .DETAILED) } set { put("verbosity_intersection", newValue.rawValue) } }
    var vehicleIntersections: IntersectionStyle { get { e("vehicle_intersections", .DETAILED) } set { put("vehicle_intersections", newValue.rawValue) } }
    var walkingIntersectionDistance: Bool { get { b("intersection_distance_walking", false) } set { put("intersection_distance_walking", newValue) } }
    var vehicleIntersectionDistance: Bool { get { b("intersection_distance_vehicle", false) } set { put("intersection_distance_vehicle", newValue) } }
    var placeVerbosity: Verbosity { get { e("verbosity_place", .NORMAL) } set { put("verbosity_place", newValue.rawValue) } }
    var areaVerbosity: Verbosity { get { e("verbosity_area", .NORMAL) } set { put("verbosity_area", newValue.rawValue) } }
    var whereAmIVerbosity: Verbosity { get { e("verbosity_where_am_i", .NORMAL) } set { put("verbosity_where_am_i", newValue.rawValue) } }
    var intersectionDistance: AnnounceDistance { get { e("intersection_distance", .NORMAL) } set { put("intersection_distance", newValue.rawValue) } }
    var travelMode: TravelModeSetting { get { e("travel_mode", .AUTOMATIC) } set { put("travel_mode", newValue.rawValue) } }

    // Accuracy
    var gpsAccuracy: GpsAccuracy { get { e("gps_accuracy", .TIGHT) } set { put("gps_accuracy", newValue.rawValue) } }
    var arrivalDistance: ArrivalDistance { get { e("arrival_distance", .NORMAL) } set { put("arrival_distance", newValue.rawValue) } }
    var arrivalHelp: ArrivalHelp { get { e("arrival_help", .OFF) } set { put("arrival_help", newValue.rawValue) } }
    var arrivalHelpOpen: Bool { get { b("arrival_help_open", false) } set { put("arrival_help_open", newValue) } }
    var announceGps: Bool { get { b("announce_gps", true) } set { put("announce_gps", newValue) } }

    // Shake and more
    var shakeWhereAmI: Bool { get { b("shake_where_am_i", true) } set { put("shake_where_am_i", newValue) } }
    var nearFavoriteAlert: Bool { get { b("near_favorite_alert", true) } set { put("near_favorite_alert", newValue) } }
    var placesOnStreetOnly: Bool { get { b("places_street_only", false) } set { put("places_street_only", newValue) } }
    var favoriteCountdown: Bool { get { b("favorite_countdown", true) } set { put("favorite_countdown", newValue) } }
    var shakeStrength: ShakeStrength { get { e("shake_strength", .MEDIUM) } set { put("shake_strength", newValue.rawValue) } }
    var audioDucking: AudioDucking { get { e("audio_ducking", .OFF) } set { put("audio_ducking", newValue.rawValue) } }
    var voiceMic: VoiceMic { get { e("voice_mic", .HEADSET) } set { put("voice_mic", newValue.rawValue) } }
    var voiceMicDevice: String { get { s("voice_mic_device", "") } set { put("voice_mic_device", newValue) } }
    var voiceBoost: VoiceBoost { get { e("voice_boost", .MEDIUM) } set { put("voice_boost", newValue.rawValue) } }
    var brailleOutput: BrailleOutput { get { e("braille_output", .OFF) } set { put("braille_output", newValue.rawValue) } }
    var voiceControl: Bool { get { b("voice_control", false) } set { put("voice_control", newValue) } }
    var listenPause: ListenPause { get { e("listen_pause", .NORMAL) } set { put("listen_pause", newValue.rawValue) } }
    var recognizer: SpeechEngine { get { e("recognizer", .PHONE) } set { put("recognizer", newValue.rawValue) } }
    var recognizerChosen: Bool { get { b("recognizer_chosen", false) } set { put("recognizer_chosen", newValue) } }

    // Routes
    var routeType: RouteType { get { e("route_type", .FASTEST) } set { put("route_type", newValue.rawValue) } }
    var crossMapRoutes: CrossMapRoutes { get { e("cross_map_routes", .ASK) } set { put("cross_map_routes", newValue.rawValue) } }
    var autoUpdateMaps: Bool { get { b("auto_update_maps", true) } set { put("auto_update_maps", newValue) } }
    var transitWalkMinutes: Int { get { i("transit_walk_minutes", 15) } set { put("transit_walk_minutes", newValue) } }
    var avoidHighways: Bool { get { b("avoid_highways", false) } set { put("avoid_highways", newValue) } }
    var avoidTolls: Bool { get { b("avoid_tolls", false) } set { put("avoid_tolls", newValue) } }
    var avoidFerries: Bool { get { b("avoid_ferries", false) } set { put("avoid_ferries", newValue) } }
    var avoidStairs: Bool { get { b("avoid_stairs", true) } set { put("avoid_stairs", newValue) } }
    var preferSidewalks: Bool { get { b("prefer_sidewalks", true) } set { put("prefer_sidewalks", newValue) } }
    var avoidAlleys: Bool { get { b("avoid_alleys", true) } set { put("avoid_alleys", newValue) } }
    var preferLitStreets: Bool { get { b("prefer_lit", false) } set { put("prefer_lit", newValue) } }
    var placesRadius: Int { get { i("places_radius", 150) } set { put("places_radius", newValue) } }
    var passRadius: Int { get { i("pass_radius", 25) } set { put("pass_radius", newValue) } }
    var vibrate: Bool { get { b("vibrate", true) } set { put("vibrate", newValue) } }
    /// Practice mode: walking and driving guidance move along the route by themselves, for trying it at home.
    var simulate: Bool { get { b("simulate", false) } set { put("simulate", newValue) } }
}
