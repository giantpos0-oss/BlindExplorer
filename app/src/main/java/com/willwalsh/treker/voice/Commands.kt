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
    /** Opens Report a map problem, for a problem here or on the route. */
    object Report : Command()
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
    /** Beacon on a place; null target means the destination, or the place just found. */
    data class Beacon(val target: String?, val nearest: Boolean = false) : Command()
    object BeaconOff : Command()
    object BeaconWhere : Command()
    /** "Where's the nearest McDonald's": say where it is, and offer to go. */
    data class Find(val target: String, val nearest: Boolean) : Command()
    /** "Is Walgreens open", "call the nearest pharmacy": [what] is "open", "call" or "phone". */
    data class Contact(val what: String, val target: String, val nearest: Boolean) : Command()
    /** Yes, go, take me there: accept what was just offered. */
    object Yes : Command()
    object No : Command()
    /** Thanks, okay: nothing to do. */
    object Nothing : Command()
    /** Wait longer, or less long, before deciding you've finished speaking. */
    data class ListenLonger(val longer: Boolean) : Command()
    /** Open the camera to find a place's door, by its sign or house number; null means the destination. */
    data class FindDoor(val target: String?) : Command()
    /** "Number two", "the first one": picks from a list BlindExplorer just read out. */
    data class Choose(val n: Int) : Command()
    /** Words that aren't a command: maybe the name of a place, like "McDonald's" or "gas station". */
    data class Place(val text: String) : Command()
    /** Anything else: matched against every setting by name by the runner. */
    data class Other(val text: String) : Command()
}

object CommandParser {
    /** Questions about a place's hours or phone number, and calling it. */
    fun contact(t: String): Command.Contact? {
        fun target(raw: String): Pair<String, Boolean>? {
            var w = raw.trim().removeSuffix(" please").removeSuffix(" right now").removeSuffix(" now").removeSuffix(" today")
                .removeSuffix(" tonight").removeSuffix(" tomorrow").trim()
            var nearest = false
            w = w.replace(Regex("^(?:the|a|an|my)\\s+"), "")
            Regex("^(?:nearest|closest)\\s+").find(w)?.let { nearest = true; w = w.substring(it.range.last + 1) }
            w = w.replace(Regex("\\s+(?:near me|nearby|around here|close by)$"), "").trim()
            if (w.isBlank() || w in setOf("it", "that", "this", "there", "this place", "that place", "they", "you", "me", "home")) return null
            return w to (nearest || !Regex("\\d").containsMatchIn(w))
        }
        val open = listOf(
            Regex("^(?:is|are)\\s+(.+?)\\s+(?:still\\s+)?open(?:\\s+(?:now|right now|today|yet))?$"),
            Regex("^(?:when|what time)\\s+(?:does|do|is|will)\\s+(.+?)\\s+(?:open|close|closing|opening)(?:\\s+(?:today|tonight|tomorrow))?$"),
            Regex("^(?:what are|what is|tell me|give me|read|show me)?\\s*(?:the\\s+)?(?:opening\\s+)?hours\\s+(?:of|for|at)\\s+(.+)$"),
            Regex("^(?:what are\\s+)?(.+?)(?:'s|s')?\\s+(?:opening\\s+)?hours$"),
        )
        for (r in open) r.find(t)?.let { m -> target(m.groupValues[1])?.let { (w, n) -> return Command.Contact("open", w, n) } }
        Regex("^(?:what is|tell me|give me|read|find|look up|what's)?\\s*(?:the\\s+)?(?:phone\\s+number|number|phone)\\s+(?:of|for|at)\\s+(.+)$").find(t)?.let { m ->
            target(m.groupValues[1])?.let { (w, n) -> return Command.Contact("phone", w, n) }
        }
        Regex("^(?:what is\\s+)?(.+?)(?:'s|s')?\\s+phone\\s+number$").find(t)?.let { m ->
            target(m.groupValues[1])?.let { (w, n) -> return Command.Contact("phone", w, n) }
        }
        Regex("^(?:please\\s+)?(?:call|dial|phone|ring)\\s+(?:up\\s+)?(.+)$").find(t)?.let { m ->
            val w = m.groupValues[1]
            if (!Regex("^(?:an?\\s+)?(?:aira|ira|ayra|aria|be my eyes|agent|volunteer|for help|help|911|9 1 1)\\b").containsMatchIn(w))
                target(w)?.let { (x, n) -> return Command.Contact("call", x, n) }
        }
        return null
    }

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
        .replace(Regex("(\\d),(\\d{3})"), "$1$2")                     // 1,609 is 1609
        .replace(Regex("[^a-z0-9' ]"), " ").replace(Regex("\\s+"), " ").trim()
        .let { houseNumbers(it) }

    private val UNITS = mapOf("zero" to 0, "oh" to 0, "o" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9)
    private val TEENS = mapOf("ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15,
        "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19)
    private val TENS = mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "seventy" to 70,
        "eighty" to 80, "ninety" to 90)

    /**
     * House numbers said in words become digits, the way people say them: "fifteen oh five Lakeview
     * Court" is 1505, "one six zero nine" is 1609, "twelve thirty four" is 1234, "two hundred twelve" is 212,
     * and "16 09" is 1609. Only a number at the start, or after "to" or "at", and followed by a street name.
     */
    fun houseNumbers(t: String): String {
        val w = t.split(" ").toMutableList()
        var i = 0
        while (i < w.size) {
            val afterRoad = i > 0 && w[i - 1] in setOf("fm", "hwy", "highway", "route", "interstate", "road", "sr", "cr", "us")
            val atStart = i == 0 || w[i - 1] in setOf("to", "at", "is", "address") || afterRoad
            fun isNum(x: String) = x in UNITS || x in TEENS || x in TENS || x == "hundred" || x == "thousand" || x.all { it.isDigit() }
            if (!atStart || !isNum(w[i]) || (w[i] in setOf("o", "oh") )) { i++; continue }
            var j = i
            while (j < w.size && isNum(w[j])) j++
            // A street name after it, not just a number ("number two", "speech rate three").
            if ((j >= w.size && !afterRoad) || j - i < 1 || (j - i == 1 && w[i].none { it.isDigit() } && w[i] !in TEENS && w[i] !in TENS)) { i = j; continue }
            val digits = spokenNumber(w.subList(i, j).toList())
            if (digits != null) { for (k in i until j) w.removeAt(i); w.add(i, digits); i++ } else i = j
        }
        return w.joinToString(" ")
    }

    private fun spokenNumber(run: List<String>): String? {
        if (run.all { it.all { c -> c.isDigit() } }) return run.joinToString("")      // "16 09"
        if (run.any { it.any { c -> c.isDigit() } }) return null
        if ("hundred" in run || "thousand" in run) {
            var total = 0; var cur = 0
            for (x in run) when {
                x in UNITS -> cur += UNITS[x]!!
                x in TEENS -> cur += TEENS[x]!!
                x in TENS -> cur += TENS[x]!!
                x == "hundred" -> cur = maxOf(cur, 1) * 100
                x == "thousand" -> { total += maxOf(cur, 1) * 1000; cur = 0 }
            }
            return (total + cur).toString()
        }
        // Pieces said one after another: "sixteen" "oh nine", "twenty" "five", "one" "six" "zero" "nine".
        val out = StringBuilder()
        var k = 0
        while (k < run.size) {
            val x = run[k]
            when {
                x in TENS -> {
                    val next = run.getOrNull(k + 1)
                    if (next != null && next in UNITS && UNITS[next]!! > 0 && next !in setOf("o", "oh")) { out.append(TENS[x]!! + UNITS[next]!!); k += 2 }
                    else { out.append(TENS[x]!!); k++ }
                }
                x in TEENS -> { out.append(TEENS[x]!!); k++ }
                x in setOf("oh", "o") && run.getOrNull(k + 1) in UNITS -> { out.append("0").append(UNITS[run[k + 1]]!!); k += 2 }
                x in UNITS -> { out.append(UNITS[x]!!); k++ }
                else -> return null
            }
        }
        return out.toString().ifEmpty { null }
    }

    /** Fillers that carry no meaning, said at the start or anywhere. */
    private val FILLERS = Regex("\\b(um+|uh+|uhm+|er+m?|ah+|hmm+|mm+|you know|i mean|okay so|so um)\\b")
    private val POLITE = Regex("^(?:(?:hey|ok|okay|so|and|alright|all right|now|then|blind ?explorer|computer)\\s+)*(?:(?:please|can you|could you|would you|will you|i want to|i want|i'd like to|id like to|i would like to|i need to|i need|i wanna|let's|lets|help me|go ahead and|just)\\s+)*")

    /**
     * Cleans up speech: fillers out, and stutters and repeats collapsed, so "g- g- go to the uh the
     * McDonald's" is "go to the mcdonald's". Repeated or broken-off words are dropped; numbers are kept,
     * since house numbers can repeat digits.
     */
    fun clean(raw: String): String {
        var t = normalize(raw).replace(FILLERS, " ").replace(Regex("\\s+"), " ").trim()
        val words = t.split(" ").filter { it.isNotBlank() }
        val out = ArrayList<String>()
        for ((i, w) in words.withIndex()) {
            val next = words.getOrNull(i + 1)
            val digits = w.all { it.isDigit() }
            // A word said twice in a row.
            if (!digits && out.isNotEmpty() && out.last() == w) continue
            // A broken-off start of the next word: "wh where", "d driving", "mc mcdonald's".
            if (!digits && next != null && w.length < next.length && next.startsWith(w) && w !in setOf("a", "i", "an", "to", "on", "in", "at", "go", "me", "my", "the", "no")) continue
            out.add(w)
        }
        // A repeated pair: "go to go to".
        val pairs = ArrayList<String>()
        var i = 0
        while (i < out.size) {
            if (i + 3 < out.size && out[i] == out[i + 2] && out[i + 1] == out[i + 3] && !out[i].all { it.isDigit() }) { i += 2; continue }
            pairs.add(out[i]); i++
        }
        t = pairs.joinToString(" ")
        val stripped = t.replace(POLITE, "").trim()
        return stripped.ifBlank { t }
    }

    fun parse(raw: String): Command {
        val t = clean(raw)
        if (t.isEmpty()) return Command.Other(t)
        fun has(vararg re: String) = re.any { Regex("\\b(?:$it)\\b").containsMatchIn(t) }
        fun whole(vararg re: String) = re.any { Regex("^(?:please )?(?:$it)(?: please)?$").matches(t) }

        // Sleep and voice control.
        if (whole("go to sleep", "goodnight", "good night", "sleep", "go back to sleep", "that is all", "thats all", "i am done", "done", "never mind", "nevermind"))
            return Command.Sleep
        if (has("(turn off|stop|disable|switch off) voice control", "stop listening")) return Command.VoiceOff
        if (whole("help", "what can i say", "what can you do", "commands", "list commands", "voice commands")) return Command.Help
        if (has("report (a |the |this |that )?(map |route |street |place )?(problem|error|mistake|issue|bug)", "(send|make|file) (a )?(map )?report", "this (map|street|route) is wrong")) return Command.Report

        // Aira and Be My Eyes. Speech recognition often hears Aira as Ira, Ayra or Aria.
        val aira = "aira|ira|ayra|aria|air a|ayira"
        val bme = "be my eyes|bee my eyes|b my eyes|be my eye|be my ice"
        if (has("(call|open|start|launch|connect (me )?(to|with)|get|use|dial|phone|ring)( up)?( an?)? ($aira|$bme)( agent| volunteer)?",
                "call (a|an) (volunteer|agent)", "call (for )?(visual )?help", "call (the )?helper"))
            return Command.CallHelp(when { has(aira, "agent") -> "aira"; has(bme, "volunteer") -> "be my eyes"; else -> null })
        if (whole(aira, bme)) return Command.CallHelp(if (has(aira)) "aira" else "be my eyes")

        if (whole("yes", "yeah", "yep", "yup", "sure", "ok go", "okay go", "go", "go there", "take me there", "let's go", "lets go", "start",
                "start it", "do it", "yes please", "yes go", "correct", "that one", "go ahead")) return Command.Yes
        Regex("^(?:number |option |the |it's |its )?(one|1|first|two|2|second|three|3|third|four|4|fourth|five|5|fifth)(?: one)?$").find(t)?.let { m ->
            val n = when (m.groupValues[1]) { "one", "1", "first" -> 1; "two", "2", "second" -> 2; "three", "3", "third" -> 3; "four", "4", "fourth" -> 4; else -> 5 }
            return Command.Choose(n)
        }
        if (whole("no", "nope", "no thanks", "not that one", "wrong", "cancel that")) return Command.No
        if (whole("what", "huh", "what did you say")) return Command.Repeat
        if (whole("thanks", "thank you", "wake up", "i am here", "hello", "hi", "thank you very much", "ok", "okay", "cool", "great", "got it", "alright", "all right", "good")) return Command.Nothing
        if (has("(listen|wait) (longer|more|a bit longer|longer for me)", "give me more time", "i (talk|speak) slow(ly)?", "slow speaker"))
            return Command.ListenLonger(true)
        if (has("(listen|wait) (less|shorter|less long)", "stop waiting so long")) return Command.ListenLonger(false)

        // Finding the door: "I'm looking for Pulido's, help me find the door", "find the entrance to 350 Pine Road".
        if (has("(find|show me|where is|where's|locate|help me find|help me with)( the| a)? (front )?(door|entrance|way in)", "find the sign")) {
            val after = Regex("\\b(?:door|entrance|way in|sign)\\s+(?:to|for|of|at|into)\\s+(?:the\\s+)?(.+)$").find(t)?.groupValues?.get(1)
            val before = Regex("^(?:i am |i'm |im |we are |we're )?(?:looking for|trying to find|going to|at|here at|outside)\\s+(?:the\\s+)?(.+?)\\s+(?:and\\s+)?(?:can you\\s+)?(?:help me|please|now)?\\s*(?:find|locate|show me)").find(t)?.groupValues?.get(1)
            val target = (after ?: before)?.trim()?.removeSuffix(" please")?.takeIf { it.isNotBlank() && it !in setOf("it", "there", "here", "this place") }
            return Command.FindDoor(target)
        }

        // Beacon.
        if (has("beacon", "beep(ing)? (to|toward|towards|at|on)", "sonar")) {
            if (has("(stop|turn off|cancel|end|remove|clear|no more|kill|disable)( the)? beacon", "beacon off", "beacon stop")) return Command.BeaconOff
            if (has("where('s| is)( the)? beacon", "beacon (distance|direction|where|status)", "how far( is| to)?( the)? beacon")) return Command.BeaconWhere
            val m = Regex("\\b(?:beacon|beep(?:ing)?|sonar)\\b(?: me)?(?: (?:on|at|to|for|toward|towards))? (.+)$").find(t)
            var rest = m?.groupValues?.get(1)?.trim().orEmpty().replace(Regex("^(?:the|a|an|my)\\s+"), "")
            var nearest = false
            Regex("^(?:nearest|closest)\\s+").find(rest)?.let { nearest = true; rest = rest.substring(it.range.last + 1) }
            if (rest in setOf("", "on", "please", "destination", "the destination", "my destination", "there", "it", "that", "this place"))
                return Command.Beacon(null)
            return Command.Beacon(rest, nearest)
        }

        // Opening hours, phone numbers: "is Walgreens open", "when does the nearest pharmacy close",
        // "call the closest pizza place", "what's the phone number for Joe's Diner".
        contact(t)?.let { return it }

        // "Where's the nearest McDonald's", "find a pharmacy", "is there a Starbucks nearby".
        Regex("^(?:where is|where are|find|find me|search for|look for|look up|locate|is there|are there|any|show me)(?: an?| the| some)? ?(nearest|closest)? ?(.+?)(?: near me| nearby| around here| close by)?$").find(t)?.let { m ->
            val what = m.groupValues[2].trim()
            if (what.isNotBlank() && !Regex("^(i|we|my location|the beacon|beacon|that|it|this|updates?|new updates?|app updates?|new maps?|map updates?|door|the door|front door|entrance|crosswalk|traffic lights?)$").matches(what) && !what.startsWith("am i"))
                return Command.Find(what.replace(Regex("^(?:the|a|an)\\s+"), ""), m.groupValues[1].isNotBlank() || !Regex("\\d").containsMatchIn(what))
        }

        // A kind of place on its own, before its words are taken as commands: "car wash", "bus stop".
        t.replace(Regex("^(?:the |a |an )"), "").let { k -> if (k in PLACE_KINDS || k.removeSuffix("s") in PLACE_KINDS) return Command.Place(k) }

        // Tabs, before "go to ..." is taken as a destination.
        Regex("^(?:please )?(?:go to|open|show( me)?|switch to|take me to)(?: the)? (explore|map browsing|browse|go to|where to|favorites|favourites|settings and help|settings|help|active route|updates|offline maps)(?: tab| screen| page)?(?: please)?$")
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
        // Fewer words: "drive mcdonald's", "walk gas station", "navigate walmart", "directions home".
        // Also a travel mode first: "pedestrian to Wesco Donut", "motorized mode to the airport", "by car to Walmart".
        Regex("^(?:(walk|walking|pedestrian|on foot|drive|driving|motorized|motorised|by car|navigate|directions|route|head|go|take me|guide me|warmer|getting warmer|transit|public transit)\\s+)(?:mode\\s+)?(?:(?:to|towards|toward)\\s+)?(?:(?:the|a|an)\\s+)?(nearest |closest )?(.+)$").find(t)?.let { m ->
            val what = m.groupValues[3].trim()
            val tabs = setOf("explore", "settings", "help", "favorites", "favourites", "browse", "map browsing", "updates", "offline maps", "sleep", "back to sleep")
            if (what !in tabs && what.split(" ").size <= 6 && !Regex("^(mode|instead|now|please|on|off|faster|slower)$").matches(what))
                return Command.Navigate(modeIn(m.groupValues[1]), what, m.groupValues[2].isNotBlank())
        }
        // "McDonald's by car", "gas station walking".
        Regex("^(?:(?:the|a|an)\\s+)?(nearest |closest )?(.+?)\\s+(by car|driving|walking|on foot|by bus|getting warmer)$").find(t)?.let { m ->
            return Command.Navigate(modeIn(m.groupValues[3]), m.groupValues[2], m.groupValues[1].isNotBlank())
        }
        // "nearest gas station", "closest McDonald's".
        Regex("^(?:the\\s+)?(?:nearest|closest)\\s+(.+)$").find(t)?.let { return Command.Navigate(null, it.groupValues[1], true) }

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

        // Settings: "turn off street names", "audio ducking strong".
        if (SETTING_ACTION.containsMatchIn(t) || Regex("\\b(verbosity|ducking|boost|pitch)\\b").containsMatchIn(t)) return Command.Other(t)

        // Few words, or misheard ones: the meaning from the words that matter.
        fuzzy(t)?.let { return it }

        // A short phrase that's none of the above may be a place: "McDonald's", "gas station".
        if (t.split(" ").size <= 6) return Command.Place(t.replace(Regex("^(?:the|a|an|my)\\s+"), ""))
        return Command.Other(t)
    }

    // ---------------------------------------------------------------- understanding few words

    /** Words that mean a command on their own, with common mishearings. */
    private val KEYWORDS: List<Pair<List<String>, (String) -> Command?>> = listOf(
        listOf("settings") to { _ -> Command.OpenTab("settings") },
        listOf("favorites", "favourites") to { _ -> Command.OpenTab("favorites") },
        listOf("sleep", "bye", "goodbye", "goodnight", "finished", "done") to { _ -> Command.Sleep },
        listOf("where", "wear", "ware", "location", "lost", "position", "here") to { _ -> Command.WhereAmI },
        listOf("repeat", "again", "pardon", "next", "instruction") to { _ -> Command.Repeat },
        listOf("far", "distance", "remaining", "long") to { _ -> Command.Remaining },
        listOf("steps", "directions", "list", "route") to { _ -> Command.Steps },
        listOf("recalculate", "reroute", "recalc", "wrong") to { _ -> Command.Recalculate },
        listOf("stop", "cancel", "end", "quit", "exit") to { _ -> Command.StopGuidance },
        listOf("mute", "quiet", "shh", "shush", "hush", "silence", "pause", "silent") to { _ -> Command.Pause },
        listOf("unmute", "resume", "talk", "speak", "continue", "unpause", "sound") to { _ -> Command.Resume },
        listOf("home", "house") to { t -> Command.Navigate(modeIn(t), "home", false) },
        listOf("drive", "driving", "car", "motorized", "vehicle", "motor") to { _ -> Command.TravelMode("motorized") },
        listOf("walk", "walking", "pedestrian", "foot") to { _ -> Command.TravelMode("pedestrian") },
        listOf("automatic", "auto") to { _ -> Command.TravelMode("automatic") },
        listOf("around", "nearby", "places", "surroundings", "neighborhood") to { _ -> Command.NearbyPlaces },
        listOf("intersection", "corner", "crossing", "cross") to { _ -> Command.NearestIntersection },
        listOf("help", "commands", "options", "menu") to { _ -> Command.Help },
        listOf("faster", "quicker") to { _ -> Command.Faster },
        listOf("slower") to { _ -> Command.Slower },
        listOf("louder", "volume") to { _ -> Command.Louder },
        listOf("softer", "quieter") to { _ -> Command.Quieter },
        listOf("wand") to { t -> Command.Wand(!Regex("\\b(off|stop|no)\\b").containsMatchIn(t)) },
        listOf("camera", "crosswalk", "door", "light", "lights") to { t ->
            Command.Camera(if (Regex("door|address").containsMatchIn(t)) "door" else if (Regex("light").containsMatchIn(t)) "lights" else "crosswalk") },
        listOf("save", "remember", "bookmark", "favorite", "mark") to { _ -> Command.SaveSpot(null) },
        listOf("aira", "ira", "agent") to { _ -> Command.CallHelp("aira") },
        listOf("volunteer", "eyes") to { _ -> Command.CallHelp("be my eyes") },
        listOf("updates", "update") to { _ -> Command.CheckUpdates },
        listOf("maps") to { _ -> Command.UpdateMaps },
    )

    /** Edit distance, for misheard words: "reapeat" is still repeat. */
    fun distance(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) {
                val tmp = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return d[b.length]
    }

    private fun near(word: String, key: String) = word == key ||
        (key.length >= 5 && word.length >= 4 && distance(word, key) <= (if (key.length >= 8) 2 else 1))

    /**
     * For one to three words, or a sentence whose words point clearly at one command: the first
     * keyword found decides. Longer sentences without a keyword aren't guessed at.
     */
    fun fuzzy(t: String): Command? {
        val words = t.split(" ").filter { it.isNotBlank() }
        if (words.isEmpty() || words.size > 5) return null
        for ((keys, make) in KEYWORDS) for (w in words) if (keys.any { near(w, it) }) return make(t)
        return null
    }

    /** Kinds of place the runner can find the nearest of; the same list as CommandRunner's. */
    val PLACE_KINDS = setOf("gas station", "gas", "restaurant", "fast food", "coffee", "coffee shop", "cafe", "pharmacy", "drugstore", "grocery store", "grocery", "supermarket", "atm", "bank", "hospital", "doctor", "bus stop", "park", "library", "post office", "hotel", "bar", "pizza", "school", "church", "gym", "dentist", "hardware store", "convenience store", "car wash", "restroom", "bathroom", "parking")

    /** Words that change a setting. Without one of these, a sentence isn't taken as a setting. */
    val SETTING_ACTION = Regex("\\b(turn|switch|set|use|enable|disable|avoid|prefer|allow|make|change|put|increase|decrease|raise|lower|announce|announcing|stop avoiding|on|off)\\b")

    /**
     * Of the speech recognizer's guesses, best first, the first that's a command BlindExplorer knows.
     * A guess that only sounds like a setting is used if no guess is a clear command.
     */
    fun pickBest(guesses: List<String>): String {
        val list = guesses.filter { it.isNotBlank() }
        if (list.isEmpty()) return ""
        list.firstOrNull { val c = parse(it); c !is Command.Other && c !is Command.Place }?.let { return it }
        val clear = Regex("\\b(on|off|avoid|prefer|allow|set|use|enable|disable)\\b")
        list.firstOrNull { clear.containsMatchIn(normalize(it)) }?.let { return it }
        list.firstOrNull { SETTING_ACTION.containsMatchIn(normalize(it)) }?.let { return it }
        return list.first()
    }

    /** Speech that stopped mid-thought, like "directions to the", waiting for the rest. */
    fun unfinished(raw: String): Boolean {
        val t = clean(raw)
        return Regex("(?:^|\\s)(to|the|a|an|at|on|for|near|nearest|closest|and|of|directions|beacon|take me|get me|find|where is|go|walk|drive|navigate|set|turn|switch|use)$").containsMatchIn(t)
            && t != "go" && t != "walk" && t != "drive"
    }

    /** "walking", "driving" and so on, anywhere in the text. */
    fun modeIn(t: String): String? {
        for ((mode, words) in MODE_WORDS) for (w in words) if (Regex("\\b$w\\b").containsMatchIn(t)) return mode
        return null
    }

}
