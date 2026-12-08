package com.willwalsh.treker.voice

import com.willwalsh.treker.AnnounceDistance
import com.willwalsh.treker.ArrivalDistance
import com.willwalsh.treker.AudioDucking
import com.willwalsh.treker.DirectionStyle
import com.willwalsh.treker.GpsAccuracy
import com.willwalsh.treker.LiveItem
import com.willwalsh.treker.RouteType
import com.willwalsh.treker.ShakeStrength
import com.willwalsh.treker.TravelModeSetting
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.Units
import com.willwalsh.treker.Verbosity
import com.willwalsh.treker.VoiceBoost
import com.willwalsh.treker.data.Geo
import com.willwalsh.treker.data.Offline
import com.willwalsh.treker.data.Place
import com.willwalsh.treker.nav.TravelMode
import com.willwalsh.treker.ui.AppNav
import com.willwalsh.treker.ui.SettingsPage
import com.willwalsh.treker.ui.Tab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Carries out a spoken command and says what happened. */
class CommandRunner(private val app: TrekerApp) {
    private val s get() = app.settings
    private fun say(text: String) = app.speaker.say(text, true)

    suspend fun run(cmd: Command) {
        val g = app.guidance
        when (cmd) {
            Command.Sleep, Command.VoiceOff -> {}
            Command.Help -> say(HELP)
            Command.WhereAmI -> say(app.explorer.whereAmI())
            Command.Repeat -> if (g.active.value) g.repeat() else say("No guidance running. Say where am I to hear where you are.")
            Command.StopGuidance -> when {
                g.active.value -> { g.stop(); say("Guidance stopped.") }
                app.beacon.active -> app.beacon.stop()
                else -> say("Nothing to stop.")
            }
            Command.Recalculate -> g.recalculate()
            Command.Remaining -> say(if (g.active.value) "Remaining: ${Geo.distanceWords(g.remaining.value, s.units)}." else "No guidance running.")
            Command.Steps -> say(if (!g.active.value) "No guidance running." else if (g.steps.isEmpty()) "No more instructions."
                else g.steps.mapIndexed { i, st -> "${i + 1}. $st" }.joinToString(" "))
            Command.Pause -> if (s.liveExploration) app.togglePause() else say("Already paused.")
            Command.Resume -> if (!s.liveExploration) app.togglePause() else say("Already on.")
            Command.NearbyPlaces -> {
                val list = runCatching { app.explorer.nearbyPlaces() }.getOrDefault(emptyList()).take(6)
                say(if (list.isEmpty()) "No places found nearby." else list.joinToString(". ") { (p, d) -> "${p.name}, ${Geo.distanceWords(d, s.units)}" } + ".")
            }
            Command.NearestIntersection -> say(app.explorer.nearestIntersection())
            Command.CheckUpdates -> com.willwalsh.treker.update.Updater.checkNow().also { say(com.willwalsh.treker.update.Updater.status.value) }
            Command.UpdateMaps -> { say("Checking for newer maps."); com.willwalsh.treker.data.Regions.updateInstalled(true) { say(it) } }
            Command.Faster -> setRate(s.speechRate + 0.5f)
            Command.Slower -> setRate(s.speechRate - 0.5f)
            Command.Louder -> setBoost(+1)
            Command.Quieter -> setBoost(-1)
            is Command.Rate -> setRate(cmd.value)
            is Command.TravelMode -> {
                s.travelMode = when (cmd.mode) { "motorized" -> TravelModeSetting.MOTORIZED; "pedestrian" -> TravelModeSetting.PEDESTRIAN; else -> TravelModeSetting.AUTOMATIC }
                // While guided walking or driving, the route changes over too: "drive instead".
                val dest = g.destination.value
                val now = g.mode.value
                val want = when (cmd.mode) { "motorized" -> TravelMode.MOTORIZED; "pedestrian" -> TravelMode.PEDESTRIAN; else -> null }
                if (g.active.value && dest != null && want != null && now != want && (now == TravelMode.PEDESTRIAN || now == TravelMode.MOTORIZED)) {
                    say("${want.label} guidance to ${dest.name}.")
                    withContext(Dispatchers.Main) { app.guidance.start(dest, want) }
                } else say("Travel mode: ${s.travelMode.label}.")
            }
            is Command.Beacon -> beacon(cmd)
            Command.BeaconOff -> if (app.beacon.active) app.beacon.stop() else say("No beacon on.")
            Command.BeaconWhere -> app.beacon.tell()
            is Command.Find -> find(cmd)
            Command.Yes -> offered?.let { p -> offered = null; go(p, null) } ?: say("Nothing to say yes to. What would you like?")
            Command.No -> { offered = null; say("Okay.") }
            Command.Nothing -> {}
            is Command.ListenLonger -> {
                val all = com.willwalsh.treker.ListenPause.entries
                val i = (all.indexOf(s.listenPause) + if (cmd.longer) 1 else -1).coerceIn(0, all.size - 1)
                s.listenPause = all[i]
                say("I'll wait ${all[i].label.lowercase()} for you to finish speaking.")
            }
            is Command.Place -> place(cmd.text)
            is Command.Wand -> if (cmd.on) { s.whatsAround = true; app.whatsAround.start() } else { s.whatsAround = false; app.whatsAround.stop() }
            is Command.SaveSpot -> saveSpot(cmd.name)
            is Command.Camera -> {
                AppNav.camera.value = when (cmd.mode) { "door" -> com.willwalsh.treker.camera.CameraMode.DOOR; "lights" -> com.willwalsh.treker.camera.CameraMode.LIGHTS; else -> com.willwalsh.treker.camera.CameraMode.CROSSWALK }
                say("Camera, ${AppNav.camera.value!!.label}. Open BlindExplorer on screen to use it.")
            }
            is Command.OpenTab -> openTab(cmd.tab)
            is Command.Navigate -> navigate(cmd)
            is Command.CallHelp -> callHelp(cmd.which)
            is Command.Other -> other(cmd.text)
        }
    }

    // ---------------------------------------------------------------- going places

    /** The place just found and offered: "yes", "go" or "beacon" uses it. */
    private var offered: Place? = null

    private suspend fun resolve(target: String, nearest: Boolean, here: com.willwalsh.treker.data.LatLon): Place? =
        if (target == "home" || target == "my home") favorite("home") ?: favorite(target)
        else favorite(target)
            ?: (if (nearest || looksLikeKind(target)) nearest(target, here) else null)
            ?: bestMatch(target, here)
            ?: (if (!nearest) nearest(target, here) else null)
            ?: soundsLike(target, here)

    /**
     * A place whose name is spelled a little differently from what was heard: "Westco Donut" finds
     * Wesco Donut, "Rids Grill" finds Red's Grill. Nearest first, within 25 miles.
     */
    private suspend fun soundsLike(what: String, here: com.willwalsh.treker.data.LatLon): Place? = withContext(Dispatchers.IO) {
        val q = plain(what).replace(" ", "")
        if (q.length < 4) return@withContext null
        val allowed = when { q.length >= 12 -> 3; q.length >= 7 -> 2; else -> 1 }
        for (r in listOf(5000.0, 15000.0, 40000.0)) {
            val all = runCatching { Offline.pois(here, r) }.getOrDefault(emptyList())
            var best: Place? = null
            var bestScore = allowed + 1
            for (p in all) {
                val n = plain(p.name).replace(" ", "")
                if (n.isEmpty() || kotlin.math.abs(n.length - q.length) > allowed + 8) continue
                // The whole name, or its start, for names with more after: "Wesco Donuts and Kolaches".
                var score = CommandParser.distance(q, n)
                for (len in (q.length - 1)..(q.length + 2)) if (len in 1 until n.length) score = minOf(score, CommandParser.distance(q, n.substring(0, len)) + 1)
                if (score < bestScore) { best = p; bestScore = score }   // the list is nearest first: ties keep the nearer
            }
            if (best != null) return@withContext best
        }
        null
    }

    private suspend fun navigate(cmd: Command.Navigate) {
        val here = app.location.fix.value?.pos ?: return say("Your location isn't known yet. Wait for GPS and try again.")
        say("Looking for ${cmd.target}.")
        val place = resolve(cmd.target, cmd.nearest, here)
            ?: return say("I couldn't find ${cmd.target}. Try saying it another way, or the street address.")
        go(place, cmd.mode)
    }

    /** Words alone, like "McDonald's" or "gas station": a place only if one is clearly meant. */
    private suspend fun place(text: String) {
        val here = app.location.fix.value?.pos ?: return say("Sorry, I didn't get that. I heard: $text.")
        val p = favorite(text) ?: (if (looksLikeKind(text)) nearest(text, here) else null) ?: exactNearby(text, here)
            ?: (if (Regex("^\\d+ ").containsMatchIn(text)) runCatching { Offline.search(text, here).firstOrNull { it.kind == "Address" } }.getOrNull() else null)
            ?: soundsLike(text, here)
            ?: return say("Sorry, I didn't get that. I heard: $text. Say what can I say for a list.")
        go(p, null)
    }

    /** A place named exactly that within 25 miles, nearest first. */
    private suspend fun exactNearby(what: String, here: com.willwalsh.treker.data.LatLon): Place? = withContext(Dispatchers.IO) {
        val name = plain(what)
        if (name.length < 3) return@withContext null
        for (r in listOf(1500.0, 8000.0, 40000.0))
            runCatching { Offline.pois(here, r) }.getOrDefault(emptyList()).firstOrNull { plain(it.name) == name }?.let { return@withContext it }
        null
    }

    private suspend fun find(cmd: Command.Find) {
        val f = app.location.fix.value ?: return say("Your location isn't known yet. Wait for GPS and try again.")
        val p = resolve(cmd.target, cmd.nearest, f.pos) ?: return say("I couldn't find ${cmd.target}.")
        offered = p
        val d = Geo.distance(f.pos, p.pos)
        val dir = app.explorer.direction(f, p.pos)
        say(listOf(p.name, p.address.takeIf { it.isNotBlank() && it != p.name }, Geo.distanceWords(d, s.units), dir.ifBlank { null })
            .filterNotNull().joinToString(", ") + ". Say go for directions, or beacon.")
    }

    private suspend fun beacon(cmd: Command.Beacon) {
        val f = app.location.fix.value
        val p = if (cmd.target == null) app.guidance.destination.value ?: offered
            else f?.let { resolve(cmd.target, cmd.nearest, it.pos) }
        if (p == null) return say(if (cmd.target == null) "Beacon on what? Say beacon on, and a place." else "I couldn't find ${cmd.target}.")
        offered = null
        withContext(Dispatchers.Main) { app.beacon.start(p) }
    }

    private suspend fun go(place: Place, wanted: String?) {
        val here = app.location.fix.value?.pos ?: return say("Your location isn't known yet. Wait for GPS and try again.")
        val mode = when (wanted) {
            "warmer" -> TravelMode.WARMER; "transit" -> TravelMode.TRANSIT
            "motorized" -> TravelMode.MOTORIZED; "pedestrian" -> TravelMode.PEDESTRIAN
            else -> if (s.travelMode == TravelModeSetting.MOTORIZED || app.explorer.inVehicle()) TravelMode.MOTORIZED else TravelMode.PEDESTRIAN
        }
        val d = Geo.distance(here, place.pos)
        say("${mode.label} guidance to ${place.name}${place.address.takeIf { it.isNotBlank() && it != place.name }?.let { ", $it" } ?: ""}, ${Geo.distanceWords(d, s.units)} away.")
        withContext(Dispatchers.Main) {
            AppNav.routePage.value = null
            AppNav.tab.value = Tab.EXPLORE
            app.guidance.start(place, mode)
        }
    }

    private fun favorite(name: String): Place? {
        val n = name.lowercase().removePrefix("my ").trim()
        return app.favorites.items.firstOrNull { it.name.equals(n, true) }
            ?: app.favorites.items.firstOrNull { it.name.lowercase().contains(n) && n.length >= 3 }
    }

    /** Words for kinds of place, and the kinds of place in the map that they mean. */
    private val KINDS = mapOf(
        "gas station" to listOf("fuel", "gas station", "gas"), "gas" to listOf("fuel", "gas station"),
        "restaurant" to listOf("restaurant", "fast food"), "fast food" to listOf("fast food"),
        "coffee" to listOf("cafe", "coffee"), "coffee shop" to listOf("cafe", "coffee"), "cafe" to listOf("cafe", "coffee"),
        "pharmacy" to listOf("pharmacy", "chemist", "drugstore"), "drugstore" to listOf("pharmacy", "drugstore"),
        "grocery store" to listOf("supermarket", "grocery"), "grocery" to listOf("supermarket", "grocery"), "supermarket" to listOf("supermarket", "grocery"),
        "atm" to listOf("atm"), "bank" to listOf("bank"), "hospital" to listOf("hospital"), "doctor" to listOf("doctor", "clinic"),
        "bus stop" to listOf("bus stop", "transit stop"), "park" to listOf("park"), "library" to listOf("library"), "post office" to listOf("post office"),
        "hotel" to listOf("hotel", "motel", "lodging"), "bar" to listOf("bar", "pub"), "pizza" to listOf("pizza"), "school" to listOf("school"),
        "church" to listOf("church", "place of worship"), "gym" to listOf("gym", "fitness"), "dentist" to listOf("dentist", "dental"),
        "hardware store" to listOf("hardware"), "convenience store" to listOf("convenience"), "car wash" to listOf("car wash"),
        "restroom" to listOf("toilets", "restroom"), "bathroom" to listOf("toilets", "restroom"), "parking" to listOf("parking"),
    )

    private fun looksLikeKind(t: String) = KINDS.containsKey(t.lowercase()) || KINDS.containsKey(t.lowercase().removeSuffix("s"))

    /** Letters and digits only: "McDonald's" and "mcdonalds" are the same. */
    private fun plain(s: String) = s.lowercase().replace(Regex("[^a-z0-9 ]"), "").replace(Regex("\\s+"), " ").trim()

    /**
     * From a search: a place named exactly that, nearest first (McDonald's, not McDonald's Mobile Homes);
     * then a name starting with it; then anything else, nearest first.
     */
    private suspend fun bestMatch(what: String, here: com.willwalsh.treker.data.LatLon): Place? {
        val found = runCatching { Offline.search(what, here) }.getOrDefault(emptyList())
        if (found.isEmpty()) return null
        val w = plain(what)
        return found.firstOrNull { plain(it.name) == w }
            ?: found.firstOrNull { plain(it.name).startsWith(w) }
            ?: found.first()
    }

    /** The nearest place of that kind, or with that name, looking farther and farther out. */
    private suspend fun nearest(what: String, here: com.willwalsh.treker.data.LatLon): Place? = withContext(Dispatchers.IO) {
        val w = what.lowercase().trim().removeSuffix("s").let { if (KINDS.containsKey(it)) it else what.lowercase().trim() }
        val kinds = KINDS[w] ?: KINDS[what.lowercase().trim()]
        val name = plain(w)
        for (r in listOf(400.0, 1500.0, 5000.0, 15000.0, 40000.0)) {
            val all = runCatching { Offline.pois(here, r) }.getOrDefault(emptyList())
            val hit = if (kinds != null) all.firstOrNull { p ->
                val k = p.kind.lowercase(); val n = p.name.lowercase()
                kinds.any { k.contains(it) || n.contains(it) }
            } else {
                // By name: the exact name first, so the nearest McDonald's beats McDonald's Mobile Homes next door.
                all.firstOrNull { plain(it.name) == name }
            }
            if (hit != null) return@withContext hit
        }
        // No place with exactly that name within 25 miles: the nearest whose name starts with it.
        if (kinds == null) runCatching { Offline.pois(here, 40000.0) }.getOrDefault(emptyList())
            .firstOrNull { plain(it.name).startsWith(name) }?.let { return@withContext it }
        // Beyond 25 miles, search the whole map, nearest first.
        bestMatch(what, here)
    }

    private fun callHelp(which: String?) {
        val h = com.willwalsh.treker.help.VisualHelp
        val wanted = when (which) {
            "aira" -> com.willwalsh.treker.ArrivalHelp.AIRA
            "be my eyes" -> com.willwalsh.treker.ArrivalHelp.BE_MY_EYES
            else -> s.arrivalHelp.takeIf { it != com.willwalsh.treker.ArrivalHelp.OFF } ?: h.installedApps(app).firstOrNull()
        } ?: return say("Neither Aira nor Be My Eyes is installed on this phone.")
        if (!h.installed(app, wanted)) return say("${wanted.label} isn't installed on this phone.")
        say("Opening ${wanted.label}.")
        h.open(app, wanted)
    }

    // ---------------------------------------------------------------- everything else

    private fun saveSpot(name: String?) {
        val f = app.location.fix.value ?: return say("No GPS position yet.")
        val a = app.explorer.area.value
        val n = name?.replaceFirstChar { it.uppercase() } ?: a?.address ?: app.explorer.street.value ?: "Saved spot"
        val place = Place(n, f.pos, address = listOfNotNull(a?.address, a?.city).joinToString(", "), kind = "Saved spot")
        say(if (app.favorites.add(place)) "Saved $n to favorites." else "$n is already in your favorites.")
    }

    private fun openTab(t: String) {
        when (t) {
            "explore", "active route" -> AppNav.tab.value = Tab.EXPLORE
            "map browsing", "browse" -> AppNav.tab.value = Tab.BROWSE
            "go to" -> AppNav.tab.value = Tab.ROUTES
            "favorites", "favourites" -> AppNav.tab.value = Tab.FAVORITES
            "updates" -> { AppNav.tab.value = Tab.HELP; AppNav.settingsPage.value = SettingsPage.UPDATES }
            "offline maps" -> { AppNav.tab.value = Tab.HELP; AppNav.settingsPage.value = SettingsPage.MAPS }
            else -> { AppNav.tab.value = Tab.HELP; AppNav.settingsPage.value = SettingsPage.MAIN }
        }
        AppNav.settingsOption.value = null
        say("${AppNav.title}.")
    }

    private fun setRate(v: Float) {
        s.speechRate = Math.round(v.coerceIn(0.5f, 8f) * 2) / 2f
        app.speaker.rate = s.speechRate
        say("Speech rate ${s.speechRate.toString().removeSuffix(".0")}.")
    }

    private fun setBoost(step: Int) {
        val all = VoiceBoost.entries
        val i = (all.indexOf(s.voiceBoost) + step).coerceIn(0, all.size - 1)
        s.voiceBoost = all[i]
        app.speaker.applyAudio()
        say(if (step > 0 && i == all.size - 1 && all[i] == s.voiceBoost) "Voice boost ${all[i].label.lowercase()}. That's as loud as I go; turn up your media volume for more."
            else "Voice boost ${all[i].label.lowercase()}.")
    }

    /** Settings by name: "turn off street names", "use clock face directions", "set street verbosity to brief". */
    private fun other(t: String) {
        fun has(vararg w: String) = w.any { Regex("\\b$it\\b").containsMatchIn(t) }
        // Only a sentence that asks to change something changes a setting; anything else is not guessed at.
        if (!CommandParser.SETTING_ACTION.containsMatchIn(t) && !has("verbosity", "ducking", "boost", "pitch", "louder", "quieter", "higher", "lower", "faster", "slower"))
            return say("Sorry, I didn't get that. I heard: $t. Say what can I say for a list.")
        val off = has("off", "disable", "stop announcing", "do not announce", "dont announce", "don't announce", "hide", "mute")
        val on = !off && has("on", "enable", "announce", "start announcing", "show", "unmute")
        val guiding = has("while guiding", "during guidance", "while guided", "when guided", "on routes?", "while navigating")

        // Speech recognition: "use Parakeet", "switch to phone recognition".
        if (has("parakeet", "parrot ?keet")) { app.voice.setEngine(com.willwalsh.treker.SpeechEngine.PARAKEET); return say("Speech recognition: Parakeet.") }
        if (has("phone'?s? (speech )?recogni\\w*", "phone speech")) { app.voice.setEngine(com.willwalsh.treker.SpeechEngine.PHONE); return say("Speech recognition: your phone's.") }

        // Announcements, on or off.
        val item = LIVE_WORDS.entries.firstOrNull { (_, words) -> words.any { has(it) } }?.key
        if (item != null && (on || off)) {
            s.set(item, !off, guiding)
            return say("${item.label} ${if (off) "off" else "on"}${if (guiding) " while guiding" else ""}.")
        }

        // Yes or no settings.
        fun flag(name: String, words: Array<String>, setter: (Boolean) -> Unit): Boolean {
            if (!has(*words)) return false
            val value = when {
                has("don't avoid", "dont avoid", "do not avoid", "stop avoiding", "allow") -> false
                has("avoid", "prefer") -> true
                off -> false
                on -> true
                else -> return false
            }
            setter(value); say("$name ${if (value) "on" else "off"}."); return true
        }
        if (flag("Avoid highways", arrayOf("highways?", "freeways?", "motorways?")) { s.avoidHighways = it }) return
        if (flag("Avoid tolls", arrayOf("tolls?", "toll roads?")) { s.avoidTolls = it }) return
        if (flag("Avoid ferries", arrayOf("ferry", "ferries")) { s.avoidFerries = it }) return
        if (flag("Avoid stairs", arrayOf("stairs", "steps")) { s.avoidStairs = it }) return
        if (flag("Prefer sidewalks", arrayOf("sidewalks?")) { s.preferSidewalks = it }) return
        if (flag("Avoid alleys", arrayOf("alleys?", "alleyways?")) { s.avoidAlleys = it }) return
        if (flag("Prefer lit streets", arrayOf("lit streets?", "street ?lights?")) { s.preferLitStreets = it }) return
        if (flag("Vibration", arrayOf("vibrat\\w*")) { s.vibrate = it }) return
        if (flag("Shake for where am I", arrayOf("shake", "shaking")) { s.shakeWhereAmI = it }) return
        if (flag("GPS signal announcements", arrayOf("gps (signal )?announcements?", "gps signal")) { s.announceGps = it }) return
        if (flag("Practice mode", arrayOf("practice mode", "simulat\\w*")) { s.simulate = it }) return

        // Choices.
        fun <T> choose(name: String, words: Array<String>, options: List<Pair<T, Array<String>>>, setter: (T) -> Unit, label: (T) -> String): Boolean {
            if (!has(*words)) return false
            val pick = options.firstOrNull { (_, ow) -> ow.any { has(it) } }?.first ?: return say("Which $name? ${options.joinToString(", ") { label(it.first) }}.").let { true }
            setter(pick); say("$name: ${label(pick)}."); return true
        }
        val verb = arrayOf("brief" to arrayOf("brief", "short", "less"), "normal" to arrayOf("normal", "medium", "default"), "detailed" to arrayOf("detailed", "detail", "full", "more", "verbose"))
            .map { (k, w) -> Verbosity.valueOf(k.uppercase()) to w }
        if (has("where am i")) { if (choose("Where am I", arrayOf("where am i"), verb, { s.whereAmIVerbosity = it }, { it.label })) return }
        if (has("verbosity", "detail", "brief", "detailed")) {
            if (choose("Street verbosity", arrayOf("streets?"), verb, { s.streetVerbosity = it }, { it.label })) return
            if (choose("Intersection verbosity", arrayOf("intersections?"), verb, { s.intersectionVerbosity = it }, { it.label })) return
            if (choose("Places verbosity", arrayOf("places?"), verb, { s.placeVerbosity = it }, { it.label })) return
            if (choose("Area verbosity", arrayOf("areas?", "city", "cities", "county", "state", "zip"), verb, { s.areaVerbosity = it }, { it.label })) return
        }
        if (choose("Directions", arrayOf("clock", "relative", "directions?", "left and right"),
                listOf(DirectionStyle.CLOCK to arrayOf("clock"), DirectionStyle.RELATIVE to arrayOf("relative", "left and right", "ahead", "left right")),
                { s.directionStyle = it }, { if (it == DirectionStyle.CLOCK) "clock face" else "left, right, ahead and behind" })) return
        if (choose("Units", arrayOf("units?", "feet", "yards", "meters", "metres", "metric", "imperial"),
                listOf(Units.FEET to arrayOf("feet", "imperial", "miles"), Units.YARDS to arrayOf("yards"), Units.METERS to arrayOf("meters", "metres", "metric", "kilometers")),
                { s.units = it }, { it.label })) return
        if (choose("Route type", arrayOf("route type", "fastest", "shortest", "quickest"),
                listOf(RouteType.FASTEST to arrayOf("fastest", "quickest"), RouteType.SHORTEST to arrayOf("shortest")), { s.routeType = it }, { it.label })) return
        if (choose("Audio ducking", arrayOf("duck\\w*"), listOf(AudioDucking.OFF to arrayOf("off", "no", "disable"), AudioDucking.LIGHT to arrayOf("light", "low"),
                AudioDucking.MEDIUM to arrayOf("medium"), AudioDucking.STRONG to arrayOf("strong", "high", "heavy")), { s.audioDucking = it; app.speaker.applyAudio() }, { it.label })) return
        if (choose("Voice boost", arrayOf("voice boost", "boost"), listOf(VoiceBoost.OFF to arrayOf("off", "no"), VoiceBoost.LIGHT to arrayOf("light", "low"),
                VoiceBoost.MEDIUM to arrayOf("medium"), VoiceBoost.STRONG to arrayOf("strong", "high", "max\\w*")), { s.voiceBoost = it; app.speaker.applyAudio() }, { it.label })) return
        if (choose("Shake strength", arrayOf("shake strength", "shake sensitivity"), listOf(ShakeStrength.LIGHT to arrayOf("light", "easy"),
                ShakeStrength.MEDIUM to arrayOf("medium"), ShakeStrength.FIRM to arrayOf("firm", "hard", "strong")), { s.shakeStrength = it }, { it.label })) return
        if (choose("GPS accuracy", arrayOf("gps accuracy", "accuracy"), listOf(GpsAccuracy.TIGHT to arrayOf("tight", "most accurate", "high"),
                GpsAccuracy.MEDIUM to arrayOf("medium"), GpsAccuracy.LOOSE to arrayOf("loose", "low", "more places")), { s.gpsAccuracy = it }, { it.label })) return
        if (choose("Arrival distance", arrayOf("arrival( distance)?", "arrive"), listOf(ArrivalDistance.CLOSE to arrayOf("close", "short", "15"),
                ArrivalDistance.NORMAL to arrayOf("normal", "30"), ArrivalDistance.WIDE to arrayOf("wide", "far", "50")), { s.arrivalDistance = it }, { it.label })) return
        if (choose("Announce intersections ahead", arrayOf("intersections? (ahead|early|distance)", "announce intersections"),
                listOf(AnnounceDistance.CLOSE to arrayOf("close", "50"), AnnounceDistance.NORMAL to arrayOf("normal", "100"),
                    AnnounceDistance.EARLY to arrayOf("early", "150"), AnnounceDistance.VERY_EARLY to arrayOf("very early", "200")),
                { s.intersectionDistance = it }, { it.label })) return
        if (has("pitch")) { s.speechPitch = (s.speechPitch + if (has("higher", "up", "raise")) 0.1f else -0.1f).coerceIn(0.5f, 2f); app.speaker.pitch = s.speechPitch; return say("Pitch ${"%.1f".format(s.speechPitch)}.") }

        say("Sorry, I didn't get that. I heard: $t. Say what can I say for a list.")
    }

    companion object {
        val LIVE_WORDS: Map<LiveItem, List<String>> = mapOf(
            LiveItem.COUNTRY to listOf("country"), LiveItem.STATE to listOf("state", "province"), LiveItem.COUNTY to listOf("county"),
            LiveItem.CITY to listOf("city", "cities", "town"), LiveItem.NEIGHBORHOOD to listOf("neighborhoods?", "neighbourhoods?"),
            LiveItem.ZIP to listOf("zip( codes?)?", "postal codes?", "postcodes?"), LiveItem.STREET to listOf("street names?", "streets"),
            LiveItem.ADDRESS to listOf("address(es)?", "house numbers?"), LiveItem.TRAFFIC_LIGHTS to listOf("traffic lights?", "stop ?lights?", "signals"),
            LiveItem.INTERSECTIONS to listOf("intersections?", "cross streets?"), LiveItem.PLACES to listOf("places", "points? of interest", "businesses"),
        )

        const val HELP = "Talk naturally, in as few words as you like. For example: McDonald's. Nearest gas station. Drive home. Where's the closest pharmacy, then go. where am I. Get me driving directions to the nearest gas station. Walking directions to 1303 Emily Morgan Circle. " +
            "Getting warmer to Starbucks. Take me home. Repeat. How far. List the directions. Recalculate. Stop navigation. " +
            "Switch to motorized, pedestrian or automatic. Pause, or mute. Resume, or unmute. What's around me. Nearest intersection. " +
            "Turn the wand on or off. Beacon on the nearest bus stop. Beacon off. Where's the beacon. Save this spot as home. Call Aira, or call Be My Eyes. Turn off street names. Turn on traffic lights while guiding. " +
            "Speak faster or slower. Speech rate 3. Louder or quieter. Audio ducking strong. Use clock face directions. Use meters. " +
            "Avoid highways. Street verbosity detailed. Open the camera to find the door. Go to settings. Check for updates. " +
            "Go to sleep when you're done, or stop listening to turn voice control off."
    }
}
