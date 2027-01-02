package com.willwalsh.treker

import com.willwalsh.treker.tr

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/** How a direction is spoken. */
enum class DirectionStyle(val label: String) {
    RELATIVE(tr("Ahead, slightly to the left, to the left, behind you and so on")),
    CLOCK(tr("Clock face, like 2 o'clock")),
}

/** How distances are spoken. */
enum class Units(val label: String) {
    FEET(tr("Feet and miles")),
    YARDS(tr("Yards and miles")),
    METERS(tr("Meters and kilometers")),
    /** Meters for short distances, miles for long ones, the way they're given in the UK. */
    METERS_MILES(tr("Meters and miles")),
}

/** Walking or in a vehicle: worked out from your speed, or set by hand. */
enum class TravelModeSetting(val label: String) {
    AUTOMATIC(tr("Automatic, from your speed")),
    PEDESTRIAN(tr("Always pedestrian")),
    MOTORIZED(tr("Always motorized")),
}

/** How much BlindExplorer says for one kind of announcement. */
enum class Verbosity(val label: String) { BRIEF(tr("Brief")), NORMAL(tr("Normal")), DETAILED(tr("Detailed")) }

/** How intersections are announced, walking or in a vehicle: the cross street alone, or one of the verbosity levels. */
enum class IntersectionStyle { CROSS_STREET, BRIEF, NORMAL, DETAILED }

/** Driving routes: quickest or shortest. */
enum class RouteType(val label: String) { FASTEST(tr("Fastest")), SHORTEST(tr("Shortest")) }

/** How a route from one map into another is made: asked each time, online (most accurate) or offline. */
enum class CrossMapRoutes { ASK, ONLINE, OFFLINE }

/** How hard a shake has to be to say where you are. */
/**
 * Audio ducking: other audio is lowered while BlindExplorer speaks, and BlindExplorer's voice is lifted
 * above it by [boostDb] decibels more for the stronger levels.
 */
/** Which microphone voice control listens through. */
enum class VoiceMic(val label: String) { HEADSET(tr("A headset's, when one is connected")), PHONE(tr("The phone's own")) }
enum class AudioDucking(val label: String, val boostDb: Int) { OFF(tr("Off"), 0), LIGHT(tr("Light"), 0), MEDIUM(tr("Medium"), 4), STRONG(tr("Strong"), 8) }

/** Makes BlindExplorer's own voice louder than the phone's normal level, without changing any volume setting. */
/**
 * Whether what BlindExplorer says also goes to your screen reader, which shows it on a braille display.
 * Screen reader only: BlindExplorer's own voice stays quiet and the screen reader speaks and brailles it.
 */
enum class BrailleOutput(val label: String) { OFF(tr("Off")), WITH_VOICE(tr("On, with BlindExplorer's voice")), SCREEN_READER_ONLY(tr("On, screen reader only")) }

enum class VoiceBoost(val label: String, val db: Int) { OFF(tr("Off"), 0), LIGHT(tr("Light"), 4), MEDIUM(tr("Medium"), 8), STRONG(tr("Strong"), 12) }

enum class ShakeStrength(val label: String, val g: Float) { LIGHT(tr("Light"), 2.0f), MEDIUM(tr("Medium"), 2.6f), FIRM(tr("Firm"), 3.3f) }

/**
 * How precise your GPS position must be before BlindExplorer names streets, intersections, addresses and
 * places, or says you've arrived. Worse than this, BlindExplorer says the signal is weak and waits.
 */
enum class GpsAccuracy(val label: String, val meters: Float) {
    TIGHT(tr("About 30 feet or 9 meters, most accurate"), 9.2f),
    MEDIUM(tr("About 50 feet or 15 meters"), 15.3f),
    LOOSE(tr("About 80 feet or 25 meters, works in more places"), 25f),
}

/** How close to a walking destination BlindExplorer says you've arrived. */
enum class ArrivalDistance(val label: String, val meters: Double) {
    CLOSE(tr("About 15 feet or 5 meters"), 4.6),
    NORMAL(tr("About 30 feet or 9 meters"), 9.2),
    WIDE(tr("About 50 feet or 15 meters"), 15.3),
}

/** Which speech recognizer writes down what you say to voice control. */
enum class SpeechEngine(val label: String, val about: String) {
    PHONE(tr("Your phone's speech recognition"), tr("Uses the speech recognition built into your phone, on the phone. About 50 megabytes to download.")),
    PARAKEET(tr("Parakeet"), tr("The most accurate, especially with names and addresses. About 720 megabytes to download, on Wi-Fi, and uses more memory.")),
}

/** How long voice control waits in silence before deciding you've finished speaking. */
enum class ListenPause(val label: String, val ms: Long) {
    SHORT(tr("Short"), 800),
    NORMAL(tr("Normal"), 1500),
    LONG(tr("Long"), 2500),
    VERY_LONG(tr("Very long"), 4000),
}

/** A sighted helper on a video call for the last few feet, offered when a route ends. */
enum class ArrivalHelp(val label: String, val pkg: String?) {
    OFF(tr("Off"), null),
    /** Offer whichever of Aira and Be My Eyes are installed, and let you choose at the time. */
    ASK(tr("Ask each time"), null),
    AIRA(tr("Aira"), "io.aira.explorer"),
    BE_MY_EYES(tr("Be My Eyes"), "com.bemyeyes.bemyeyes"),
}

/** When to announce an intersection ahead, in meters. */
enum class AnnounceDistance(val label: String, val meters: Double) {
    CLOSE(tr("Close, about 50 feet or 15 meters"), 15.0),
    NORMAL(tr("Normal, about 100 feet or 30 meters"), 30.0),
    EARLY(tr("Early, about 150 feet or 45 meters"), 45.0),
    VERY_EARLY(tr("Very early, about 200 feet or 60 meters"), 60.0),
}

/** One piece of information live exploration can announce, each with its own on/off setting. */
enum class LiveItem(val key: String, val label: String, val defaultOn: Boolean) {
    COUNTRY("country", tr("Country"), true),
    STATE("state", tr("State or province"), true),
    COUNTY("county", tr("County"), false),
    CITY("city", tr("City or town"), true),
    NEIGHBORHOOD("neighborhood", tr("Neighborhood"), false),
    ZIP("zip", tr("Zip code or postcode"), true),
    STREET("street", tr("Street name"), true),
    ADDRESS("address", tr("Nearest street address"), false),
    INTERSECTIONS("intersections", tr("Approaching intersections"), true),
    TRAFFIC_LIGHTS("traffic_lights", tr("Traffic lights at intersections"), false),
    PLACES("places", tr("Places you pass"), true),
    EXITS("exits", tr("Highway exits"), true),
}

/** Settings, saved on the phone. Compose reads them as state so screens update when they change. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    /** The country the phone is in, from the mobile network or the SIM, else the phone's region setting. */
    private val country: String = runCatching {
        val t = context.getSystemService(Context.TELEPHONY_SERVICE) as android.telephony.TelephonyManager
        t.networkCountryIso.ifBlank { t.simCountryIso }
    }.getOrNull().orEmpty().ifBlank { java.util.Locale.getDefault().country }

    private val liveStates = LiveItem.entries.associateWith {
        mutableStateOf(prefs.getBoolean("live_${it.key}", it.defaultOn))
    }
    /** The same switches, kept separately for while route guidance is running. */
    private val guideStates = LiveItem.entries.associateWith {
        mutableStateOf(prefs.getBoolean("guide_${it.key}", it.defaultOn))
    }
    fun isOn(item: LiveItem, guiding: Boolean = false) = (if (guiding) guideStates else liveStates).getValue(item).value
    fun set(item: LiveItem, on: Boolean, guiding: Boolean = false) {
        (if (guiding) guideStates else liveStates).getValue(item).value = on
        prefs.edit().putBoolean(if (guiding) "guide_${item.key}" else "live_${item.key}", on).apply()
    }

    /** False while paused: live exploration and route guidance both stay quiet. */
    var liveExploration by bool("live_exploration", true)
    var whatsAround by bool("whats_around", false)
    var units by enumPref("units", if (prefs.getBoolean("metric", false)) Units.METERS else defaultUnits(country))
    val metric: Boolean get() = units == Units.METERS
    var directionStyle by enumPref("direction_style", DirectionStyle.RELATIVE)

    // Speech
    /** Package of the preferred speech engine; empty uses the phone's default. */
    var speechEngine by string("speech_engine", "")
    /** Name of the preferred voice in that engine; empty uses the engine's default. */
    var speechVoice by string("speech_voice", "")
    var speechRate by float("speech_rate", 1.0f)
    var speechPitch by float("speech_pitch", 1.0f)
    var speechVolume by float("speech_volume", 1.0f)
    /** Route guidance's own voice, or "" for the same voice as everything else. */
    var guidanceVoice by string("guidance_voice", "")
    var guidanceVolume by float("guidance_volume", 1.0f)

    // Announcements
    var streetVerbosity by enumPref("verbosity_street", Verbosity.NORMAL)
    /** Intersections when walking. */
    var intersectionVerbosity by enumPref("verbosity_intersection", IntersectionStyle.DETAILED)
    /** Intersections in a vehicle, set apart from walking. */
    var vehicleIntersections by enumPref("vehicle_intersections", IntersectionStyle.DETAILED)
    /** Adds how far away and which way, like "100 feet, ahead.", to intersections: walking, and in a vehicle. */
    var walkingIntersectionDistance by bool("intersection_distance_walking", false)
    var vehicleIntersectionDistance by bool("intersection_distance_vehicle", false)
    var placeVerbosity by enumPref("verbosity_place", Verbosity.NORMAL)
    var areaVerbosity by enumPref("verbosity_area", Verbosity.NORMAL)
    var whereAmIVerbosity by enumPref("verbosity_where_am_i", Verbosity.NORMAL)
    var intersectionDistance by enumPref("intersection_distance", AnnounceDistance.NORMAL)
    var travelMode by enumPref("travel_mode", TravelModeSetting.AUTOMATIC)

    // Accuracy
    var gpsAccuracy by enumPref("gps_accuracy", GpsAccuracy.TIGHT)
    var arrivalDistance by enumPref("arrival_distance", ArrivalDistance.NORMAL)
    var arrivalHelp by enumPref("arrival_help", ArrivalHelp.OFF)
    var arrivalHelpOpen by bool("arrival_help_open", false)

    /** Say when the GPS signal turns weak or good again. */
    var announceGps by bool("announce_gps", true)

    // Shake
    var shakeWhereAmI by bool("shake_where_am_i", true)
    /** A sound and the name when you come within about 10 meters of one of your favorites. */
    var nearFavoriteAlert by bool("near_favorite_alert", true)
    /** Places you pass: only those on the street you're on (plus your destination). */
    var placesOnStreetOnly by bool("places_street_only", false)
    /** On the Favorites tab, the distance spoken as it changes while your screen reader is on a favorite. */
    var favoriteCountdown by bool("favorite_countdown", true)
    var shakeStrength by enumPref("shake_strength", ShakeStrength.MEDIUM)
    var audioDucking by enumPref("audio_ducking", AudioDucking.OFF)
    var voiceMic by enumPref("voice_mic", VoiceMic.HEADSET)
    /** Only this Bluetooth device's microphone (its name), or any when blank: so the car's doesn't pick up everyone. */
    var voiceMicDevice by string("voice_mic_device", "")
    /** Bluetooth microphones seen so far, for choosing one while it isn't connected. */
    var voiceMicSeen by string("voice_mic_seen", "")
    var voiceBoost by enumPref("voice_boost", VoiceBoost.MEDIUM)
    var brailleOutput by enumPref("braille_output", BrailleOutput.OFF)
    var voiceControl by bool("voice_control", false)
    var listenPause by enumPref("listen_pause", ListenPause.NORMAL)
    var recognizer by enumPref("recognizer", SpeechEngine.PHONE)
    var recognizerChosen by bool("recognizer_chosen", false)

    // Routes
    var routeType by enumPref("route_type", RouteType.FASTEST)
    var crossMapRoutes by enumPref("cross_map_routes", CrossMapRoutes.ASK)
    var autoUpdateMaps by bool("auto_update_maps", true)
    /** Public transit: the longest walk to the first stop, and from the last stop to where you're going, in minutes. */
    var transitWalkMinutes by int("transit_walk_minutes", 15)
    var avoidHighways by bool("avoid_highways", false)
    var avoidTolls by bool("avoid_tolls", false)
    var avoidFerries by bool("avoid_ferries", false)
    var avoidStairs by bool("avoid_stairs", true)
    var preferSidewalks by bool("prefer_sidewalks", true)
    var avoidAlleys by bool("avoid_alleys", true)
    var preferLitStreets by bool("prefer_lit", false)
    /** How far around you What's Around wand and Places you pass look, in meters. */
    var placesRadius by int("places_radius", 150)
    /** How close a place you pass has to be to be announced, in meters. */
    var passRadius by int("pass_radius", 25)
    var vibrate by bool("vibrate", true)
    /** Practice mode: walking and driving guidance move along the route by themselves, for trying it at home. */
    var simulate by bool("simulate", false)

    private fun bool(key: String, def: Boolean) = Pref(mutableStateOf(prefs.getBoolean(key, def))) { prefs.edit().putBoolean(key, it).apply() }
    private fun float(key: String, def: Float) = Pref(mutableStateOf(prefs.getFloat(key, def))) { prefs.edit().putFloat(key, it).apply() }
    private fun string(key: String, def: String) = Pref(mutableStateOf(prefs.getString(key, def) ?: def)) { prefs.edit().putString(key, it).apply() }
    private fun int(key: String, def: Int) = Pref(mutableStateOf(prefs.getInt(key, def))) { prefs.edit().putInt(key, it).apply() }
    private fun <E : Enum<E>> enumPref(key: String, def: E): Pref<E> {
        val stored = prefs.getString(key, def.name)
        val value = def.declaringJavaClass.enumConstants?.firstOrNull { it.name == stored } ?: def
        return Pref(mutableStateOf(value)) { prefs.edit().putString(key, it.name).apply() }
    }

    class Pref<T>(private val state: androidx.compose.runtime.MutableState<T>, private val save: (T) -> Unit) {
        operator fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>): T = state.value
        operator fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: T) {
            state.value = value; save(value)
        }
    }
}

val LocalSettings = staticCompositionLocalOf<Settings> { error(tr("No settings")) }

/** Distances as people there say them: feet and miles in the United States, Liberia and Myanmar; meters and
 *  miles in the United Kingdom; meters and kilometers everywhere else. Only until you choose in Settings. */
fun defaultUnits(country: String): Units = when (country.uppercase()) {
    "US", "LR", "MM", "PR", "GU", "VI", "AS", "MP" -> Units.FEET
    "GB" -> Units.METERS_MILES
    else -> Units.METERS
}
