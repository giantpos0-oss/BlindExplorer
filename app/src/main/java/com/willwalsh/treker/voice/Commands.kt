package com.willwalsh.treker.voice

/**
 * What a spoken command means. The parser is deliberately forgiving: it looks for the words that
 * matter and ignores the rest, so "get me driving directions to the nearest gas station", "drive to
 * the closest gas station" and "take me to a gas station by car" all mean the same thing.
 */
sealed class Command {
    object Sleep : Command()
    object VoiceOff : Command()
    object Help : Command()
    object WhereAmI : Command()
    object Repeat : Command()
    object StopGuidance : Command()
    object Recalculate : Command()
    object Remaining : Command()
    object Steps : Command()
    object Pause : Command()
    object Resume : Command()
    object NearbyPlaces : Command()
    object NearestIntersection : Command()
    object CheckUpdates : Command()
    object UpdateMaps : Command()
    object Faster : Command()
    object Slower : Command()
    object Louder : Command()
    object Quieter : Command()
    /** [mode]: "warmer", "pedestrian", "motorized" or "transit", or null to use the travel mode. */
    data class Navigate(val mode: String?, val target: String, val nearest: Boolean) : Command()
    /** "automatic", "pedestrian" or "motorized". */
    data class TravelMode(val mode: String) : Command()
    data class Wand(val on: Boolean) : Command()
    data class SaveSpot(val name: String?) : Command()
    data class Camera(val mode: String) : Command()
    data class OpenTab(val tab: String) : Command()
    data class Rate(val value: Float) : Command()
    /** Open Aira or Be My Eyes: "aira", "be my eyes", or null for whichever is chosen in settings. */
    data class CallHelp(val which: String?) : Command()
    /** Anything else: matched against every setting by name by the runner. */
    data class Other(val text: String) : Command()
}

object CommandParser {
    private val MODE_WORDS = listOf(
        "warmer" to listOf("getting warmer", "warmer"),
        "transit" to listOf("public transit", "public transportation", "transit", "bus", "train", "subway"),
        "motorized" to listOf("driving", "drive", "by car", "car", "motorized", "vehicle"),
        "pedestrian" to listOf("walking", "walk", "on foot", "pedestrian"),
    )

    private val NUMBERS = mapOf("one" to 1f, "two" to 2f, "three" to 3f, "four" to 4f, "five" to 5f, "six" to 6f, "seven" to 7f, "eight" to 8f,
        "half" to 0.5f, "normal" to 1f)

    fun normalize(raw: String): String = raw.lowercase()
        .replace("’", "'").replace("what's", "what is").replace("where's", "where is").replace("i'm", "i am")
        .replace(Regex("[^a-z0-9' ]"), " ").replace(Regex("\\s+"), " ").trim()

    fun parse(raw: String): Command {
        val t = normalize(raw)
        if (t.isEmpty()) return Command.Other(t)
        fun has(vararg re: String) = re.any { Regex("\\b(?:$it)\\b").containsMatchIn(t) }
        fun whole(vararg re: String) = re.any { Regex("^(?:please )?(?:$it)(?: please)?$").matches(t) }

        // Sleep and voice control.
        if (whole("go to sleep", "goodnight", "good night", "sleep", "go back to sleep", "that is all", "thats all", "i am done", "done", "never mind", "nevermind"))
            return Command.Sleep
        if (has("(turn off|stop|disable|switch off) voice control", "stop listening")) return Command.VoiceOff
        if (whole("help", "what can i say", "what can you do", "commands", "list commands", "voice commands")) return Command.Help

        // Aira and Be My Eyes. Speech recognition often hears Aira as Ira, Ayra or Aria.
        val aira = "aira|ira|ayra|aria|air a|ayira"
        val bme = "be my eyes|bee my eyes|b my eyes|be my eye|be my ice"
        if (has("(call|open|start|launch|connect (me )?(to|with)|get|use|dial|phone|ring)( up)?( an?)? ($aira|$bme)( agent| volunteer)?",
                "call (a|an) (volunteer|agent)", "call (for )?(visual )?help", "call (the )?helper"))
            return Command.CallHelp(when { has(aira, "agent") -> "aira"; has(bme, "volunteer") -> "be my eyes"; else -> null })
        if (whole(aira, bme)) return Command.CallHelp(if (has(aira)) "aira" else "be my eyes")

        // Tabs, before "go to ..." is taken as a destination.
        Regex("^(?:please )?(?:go to|open|show( me)?|switch to|take me to)(?: the)? (explore|map browsing|browse|go to|favorites|favourites|settings and help|settings|help|active route|updates|offline maps)(?: tab| screen| page)?(?: please)?$")
            .find(t)?.let { return Command.OpenTab(it.groupValues[2]) }

        // Home: "take me home", "walking directions home".
        if (Regex("^(?:please )?(?:(?:take|bring|get|guide|lead) me|go|navigate|head|drive|walk|directions|(?:walking|driving|transit) directions|route)(?: back)? home$").matches(t))
            return Command.Navigate(modeIn(t), "home", false)

        // Directions: a travel word, then "to <somewhere>". The place is everything after the first "to"
        // that follows the travel word, so names with "to" in them still work.
        val verb = Regex("\\b(directions?|navigate|navigation|route|guide me|guidance|take me|bring me|get me|head|drive|walk|how do i get|go|lead me|find me a way|getting warmer)\\b").find(t)
        if (verb != null && !has("route (type|options)", "avoid", "while guiding", "during guidance", "go to sleep")) {
            val to = Regex("\\bto\\b").find(t, verb.range.first)
            if (to != null) {
                val target = t.substring(to.range.last + 1).trim()
                var rest = target
                var nearest = false
                Regex("^(?:the |a |an |some )?(?:nearest|closest|nearby|close by|nearest by) ").find(rest)?.let { nearest = true; rest = rest.substring(it.range.last + 1) }
                if (Regex("^(?:a|an|some) ").containsMatchIn(rest)) nearest = true
                rest = rest.replace(Regex("^(?:the|a|an|some) "), "")
                rest = rest.replace(Regex("\\s+(?:please|by car|on foot|walking|driving|by bus|using transit|in getting warmer mode|with getting warmer|near me|nearby|around here)$"), "").trim()
                val before = t.substring(0, to.range.first)
                val mode = modeIn(before) ?: Regex("(?:by car|driving|walking|on foot|by bus|using transit|getting warmer)$").find(target)?.let { modeIn(it.value) }
                if (rest.isNotBlank()) return Command.Navigate(mode, rest, nearest || Regex("\\b(?:near me|nearby|around here)$").containsMatchIn(target))
            }
        }

        if (whole("where am i", "where are we", "where am i now", "what is my location", "my location", "location", "where is this")) return Command.WhereAmI
        if (has("where am i", "where are we")) return Command.WhereAmI
        if (whole("repeat", "repeat that", "say (that|it) again", "again", "repeat (the )?(last )?instruction", "what was that", "what is next",
                "next instruction", "next turn", "what was the last instruction", "repeat last instruction", "come again", "pardon"))
            return Command.Repeat
        if (has("(stop|cancel|end|quit|exit) (the )?(guidance|navigation|route|directions|trip)", "stop navigating", "stop guiding")) return Command.StopGuidance
        if (has("recalculate", "reroute", "re route", "new route", "find (a|another) (new )?route")) return Command.Recalculate
        if (has("how far", "how much (further|farther|longer)", "distance (remaining|left)", "remaining distance", "how long until")) return Command.Remaining
        if (has("step by step", "list (the |all )?(steps|directions)", "read (all |me )?(the )?(steps|directions)", "all the directions")) return Command.Steps

        if (whole("pause", "mute", "be quiet", "quiet", "shut up", "silence", "stop talking", "(mute|pause|silence) (the )?announcements",
                "pause (live )?exploration", "hush")) return Command.Pause
        if (whole("resume", "unmute", "un mute", "unpause", "un pause", "continue", "start talking", "(resume|unmute|unpause) (the )?announcements",
                "resume (live )?exploration", "talk to me")) return Command.Resume

        // Travel mode.
        if (has("switch|change|set|go|use|mode|travel mode|i am|we are") || t.split(" ").size <= 3) {
            val tm = when {
                has("automatic", "auto") && !has("update") -> "automatic"
                has("motorized", "motorised", "driving", "drive", "car", "vehicle") && !has("avoid") -> "motorized"
                has("pedestrian", "walking", "walk", "on foot") -> "pedestrian"
                else -> null
            }
            if (tm != null && !has("directions?", "to the")) return Command.TravelMode(tm)
        }

        // The wand.
        if (has("wand", "what is around wand")) {
            val off = has("off", "stop", "disable", "close", "end")
            return Command.Wand(!off)
        }
        if (has("save (this|my|the current|current|here)( spot| location| place| position)?", "remember (this|here)", "add (this|here) to (my )?favorites", "save as favorite", "favorite this", "save this spot")) {
            val name = Regex("\\b(?:as|called|named)(?: a)? (.+)$").find(t)?.groupValues?.get(1)?.removeSuffix(" please")
                ?.takeIf { it !in setOf("favorite", "a favorite", "favourite") }
            return Command.SaveSpot(name?.replace(Regex("^(?:my )?favorite "), ""))
        }
        if (has("nearest intersection", "closest intersection")) return Command.NearestIntersection
        if (whole("what is (around|near|nearby|close)( me| here)?", "places nearby", "nearby places", "what is near me", "places (around|near) (me|here)", "what is around here"))
            return Command.NearbyPlaces

        // Camera.
        if (has("camera", "crosswalk mode", "find the door", "traffic light (mode|camera|detection)", "read the address", "look for the door")) {
            val mode = when {
                has("door", "address", "number", "sign") -> "door"
                has("traffic light", "stop light", "stoplight", "signal") -> "lights"
                else -> "crosswalk"
            }
            return Command.Camera(mode)
        }

        if (has("check for (app )?updates?", "update the app", "update blind explorer", "update blindexplorer", "any updates")) return Command.CheckUpdates
        if (has("update (the )?maps?", "check (for )?(new )?maps", "map updates?")) return Command.UpdateMaps

        // Speech.
        Regex("\\b(?:speech rate|speaking rate|speed|rate)(?: to)? ([0-9.]+|one|two|three|four|five|six|seven|eight|normal|half)\\b").find(t)?.let {
            val v = it.groupValues[1].toFloatOrNull() ?: NUMBERS[it.groupValues[1]]
            if (v != null) return Command.Rate(v)
        }
        if (has("(speak|talk|read) faster", "faster", "speed up", "quicker")) return Command.Faster
        if (has("(speak|talk|read) slower", "slower", "slow down")) return Command.Slower
        if (has("(speak|talk) louder", "louder", "volume up", "turn (it )?up", "raise (the )?volume")) return Command.Louder
        if (has("(speak|talk) (more )?(quieter|softer)", "quieter", "softer", "volume down", "turn (it )?down", "lower (the )?volume")) return Command.Quieter

        return Command.Other(t)
    }

    /** Words that change a setting. Without one of these, a sentence isn't taken as a setting. */
    val SETTING_ACTION = Regex("\\b(turn|switch|set|use|enable|disable|avoid|prefer|allow|make|change|put|increase|decrease|raise|lower|announce|announcing|stop avoiding|on|off)\\b")

    /**
     * Of the speech recognizer's guesses, best first, the first that's a command BlindExplorer knows.
     * A guess that only sounds like a setting is used if no guess is a clear command.
     */
    fun pickBest(guesses: List<String>): String {
        val list = guesses.filter { it.isNotBlank() }
        if (list.isEmpty()) return ""
        list.firstOrNull { parse(it) !is Command.Other }?.let { return it }
        val clear = Regex("\\b(on|off|avoid|prefer|allow|set|use|enable|disable)\\b")
        list.firstOrNull { clear.containsMatchIn(normalize(it)) }?.let { return it }
        list.firstOrNull { SETTING_ACTION.containsMatchIn(normalize(it)) }?.let { return it }
        return list.first()
    }

    /** "walking", "driving" and so on, anywhere in the text. */
    fun modeIn(t: String): String? {
        for ((mode, words) in MODE_WORDS) for (w in words) if (Regex("\\b$w\\b").containsMatchIn(t)) return mode
        return null
    }

}
