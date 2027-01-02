package com.willwalsh.treker.voice

import com.willwalsh.treker.tr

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

    suspend fun run(cmd: Command, text: String = "") {
        val g = app.guidance
        // Just asked how to get there: "walking", "drive", "by bus" answers it.
        awaitingMode?.let { p ->
            awaitingMode = null
            val m = CommandParser.modeIn(CommandParser.clean(text))
            if (m != null && text.trim().split(Regex("\\s+")).size <= 6) return go(p, m)
            if (cmd == Command.No || cmd == Command.StopGuidance) return say(tr("Okay."))
        }
        when (cmd) {
            Command.Sleep, Command.VoiceOff -> {}
            Command.Help -> say(HELP)
            Command.WhereAmI -> say(app.explorer.whereAmI())
            Command.Repeat -> if (g.active.value) g.repeat() else say(tr("No guidance running. Say where am I to hear where you are."))
            Command.StopGuidance -> when {
                g.active.value -> { g.stop(); say(tr("Guidance stopped.")) }
                app.beacon.active -> app.beacon.stop()
                else -> say(tr("Nothing to stop."))
            }
            Command.Recalculate -> g.recalculate()
            Command.Remaining -> say(if (g.active.value) tr("Remaining: %1\$s.", Geo.distanceWords(g.remaining.value, s.units)) else tr("No guidance running."))
            Command.Steps -> say(if (!g.active.value) tr("No guidance running.") else if (g.steps.isEmpty()) tr("No more instructions.")
                else g.steps.mapIndexed { i, st -> "${i + 1}. $st" }.joinToString(" "))
            Command.Pause -> if (s.liveExploration) app.togglePause() else say(tr("Already paused."))
            Command.Resume -> if (!s.liveExploration) app.togglePause() else say(tr("Already on."))
            Command.NearbyPlaces -> {
                val list = runCatching { app.explorer.nearbyPlaces() }.getOrDefault(emptyList()).take(6)
                say(if (list.isEmpty()) tr("No places found nearby.") else list.joinToString(". ") { (p, d) -> "${p.name}, ${Geo.distanceWords(d, s.units)}" } + ".")
            }
            Command.NearestIntersection -> say(app.explorer.nearestIntersection())
            Command.CheckUpdates -> if (com.willwalsh.treker.BuildConfig.PLAY) say(PLAY_UPDATES) else com.willwalsh.treker.update.Updater.checkNow().also { say(com.willwalsh.treker.update.Updater.status.value) }
            Command.UpdateMaps -> { say(tr("Checking for newer maps.")); com.willwalsh.treker.data.Regions.updateInstalled(true) { say(it) } }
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
                    say(tr("%1\$s guidance to %2\$s.", want.label, dest.name))
                    withContext(Dispatchers.Main) { app.guidance.start(dest, want) }
                } else say(tr("Travel mode: %1\$s.", s.travelMode.label))
            }
            is Command.Beacon -> beacon(cmd)
            Command.BeaconOff -> if (app.beacon.active) app.beacon.stop() else say(tr("No beacon on."))
            Command.BeaconWhere -> app.beacon.tell()
            is Command.Find -> find(cmd)
            is Command.Contact -> contact(cmd)
            Command.Yes -> {
                val pend = pending
                when {
                    pend != null && pend.places.size == 1 -> { pending = null; perform(pend.places[0], pend.intent, pend.mode) }
                    pend != null -> say(tr("Which one? Say the number, one to %1\$s.", pend.places.size))
                    offered != null -> { val p = offered!!; offered = null; go(p, null) }
                    else -> say(tr("Nothing to say yes to. What would you like?"))
                }
            }
            Command.No -> { offered = null; pending = null; say(tr("Okay.")) }
            is Command.Choose -> {
                val pend = pending
                if (pend == null || cmd.n > pend.places.size) say(tr("There's no number %1\$s to choose.", cmd.n))
                else { pending = null; perform(pend.places[cmd.n - 1], pend.intent, pend.mode) }
            }
            Command.Nothing -> {}
            is Command.ListenLonger -> {
                val all = com.willwalsh.treker.ListenPause.entries
                val i = (all.indexOf(s.listenPause) + if (cmd.longer) 1 else -1).coerceIn(0, all.size - 1)
                s.listenPause = all[i]
                say(tr("I'll wait %1\$s for you to finish speaking.", all[i].label.lowercase()))
            }
            is Command.Place -> place(cmd.text)
            is Command.Wand -> if (cmd.on) { s.whatsAround = true; app.whatsAround.start() } else { s.whatsAround = false; app.whatsAround.stop() }
            is Command.SaveSpot -> saveSpot(cmd.name)
            is Command.Camera -> {
                AppNav.camera.value = when (cmd.mode) { "door" -> com.willwalsh.treker.camera.CameraMode.DOOR; "lights" -> com.willwalsh.treker.camera.CameraMode.LIGHTS; else -> com.willwalsh.treker.camera.CameraMode.CROSSWALK }
                say(tr("Camera, %1\$s. Open BlindExplorer on screen to use it.", AppNav.camera.value!!.label))
            }
            is Command.OpenTab -> openTab(cmd.tab)
            is Command.Navigate -> navigate(cmd)
            is Command.CallHelp -> callHelp(cmd.which)
            Command.Report -> {
                val here = app.location.fix.value?.pos
                if (here == null) say(tr("No GPS position yet."))
                else {
                    val g = app.guidance
                    AppNav.report.value = if (g.active.value) com.willwalsh.treker.ui.ReportRequest(here, heard = g.current.value, problem = com.willwalsh.treker.data.Problem.ROUTE)
                        else com.willwalsh.treker.ui.ReportRequest(here, heard = app.explorer.history.firstOrNull())
                    say(tr("Report a map problem is open on the screen. Choose what's wrong, then Send report."))
                }
            }
            is Command.FindDoor -> findDoor(cmd.target)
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

    private enum class Intent { GO, FIND, BEACON, DOOR, OPEN, CALL, PHONE }
    private class Pending(val places: List<Place>, val intent: Intent, val mode: String?)
    /** Places offered as "did you mean", or a numbered list to choose from. */
    private var pending: Pending? = null
    /** A place chosen, waiting for how to get there. */
    private var awaitingMode: Place? = null

    /**
     * The place meant: found exactly, or else the closest matches are offered to choose from, since what was
     * heard may be a little off, or have extra words: "La Casina Mexican restaurant" offers La Cocina.
     */
    /** "1505 Lakeview Court": a house number and a street, looked up as an address, never as a business. */
    private fun isAddress(t: String) = Regex("^\\d+[a-z]?\\s+\\S").containsMatchIn(t.trim())

    private suspend fun address(target: String, here: com.willwalsh.treker.data.LatLon): Place? {
        val found = runCatching { Offline.search(target, here) }.getOrDefault(emptyList())
        return found.firstOrNull { it.kind.startsWith(tr("Address")) } ?: found.firstOrNull { it.kind.startsWith(tr("Street")) }
    }

    private suspend fun locate(target: String, nearest: Boolean, here: com.willwalsh.treker.data.LatLon, intent: Intent, mode: String?): Place? {
        if (isAddress(target)) {
            address(target, here)?.let { return it }
            // Not on your maps as said: looked up online, which also offers the map it's on when you don't have it.
            val r = runCatching { com.willwalsh.treker.ui.FindAnywhere.search(target, here) }.getOrNull()
            r?.places?.let { p -> p.firstOrNull { it.kind.startsWith(tr("Address")) } ?: p.firstOrNull() }?.let { return it }
            say(r?.note ?: tr("I couldn't find the address %1\$s. Try saying it again, with the street name clearly.", target)); return null
        }
        resolve(target, nearest, here)?.let { return it }
        val c = candidates(target, here)
        if (c.isEmpty()) { say(tr("I couldn't find %1\$s. Try saying it another way, or the street address.", target)); return null }
        pending = Pending(c, intent, mode)
        if (c.size == 1) say(tr("I didn't find %1\$s exactly. Did you mean %2\$s? Say yes, or no.", target, describe(c[0], here)))
        else say(tr("I didn't find %1\$s exactly. Closest matches: ", target) + c.mapIndexed { i, p -> "${i + 1}, ${describe(p, here)}" }.joinToString(". ") +
            tr(". Which one? Say the number."))
        return null
    }

    private suspend fun describe(p: Place, here: com.willwalsh.treker.data.LatLon): String =
        listOfNotNull(p.name, p.kind.takeIf { it.isNotBlank() && !p.name.contains(it, true) && it != tr("Address") }?.lowercase(),
            far(p, here)).joinToString(", ")

    /** The real distance by road or on foot, as guidance would go; the straight line if there's no route. */
    private suspend fun far(p: Place, here: com.willwalsh.treker.data.LatLon): String =
        com.willwalsh.treker.nav.RoadDistance.words(app, com.willwalsh.treker.nav.RoadDistance.of(app, p), Geo.distance(here, p.pos)).orEmpty()

    private suspend fun perform(p: Place, intent: Intent, mode: String?) = when (intent) {
        Intent.GO -> go(p, mode)
        Intent.FIND -> tellAbout(p)
        Intent.BEACON -> withContext(Dispatchers.Main) { app.beacon.start(p) }
        Intent.DOOR -> openDoorCamera(p)
        Intent.OPEN -> tellContact(p, "open")
        Intent.CALL -> tellContact(p, "call")
        Intent.PHONE -> tellContact(p, "phone")
    }

    private suspend fun contact(cmd: Command.Contact) {
        val here = app.location.fix.value?.pos ?: return say(tr("Your location isn't known yet. Wait for GPS and try again."))
        val intent = when (cmd.what) { "call" -> Intent.CALL; "phone" -> Intent.PHONE; else -> Intent.OPEN }
        val place = locate(cmd.target, cmd.nearest, here, intent, null) ?: return
        tellContact(place, cmd.what)
    }

    /** Whether [p] is open, its phone number, or calling it, from the offline map. */
    private suspend fun tellContact(p0: Place, what: String) {
        val p = withContext(Dispatchers.IO) { Offline.withContact(p0) }
        offered = p
        val here = app.location.fix.value?.pos
        val where = here?.let { far(p, it) }.orEmpty()
        val who = listOf(p.name, where).filter { it.isNotBlank() }.joinToString(", ")
        when (what) {
            "call" -> if (p.phone.isNotBlank()) withContext(Dispatchers.Main) { com.willwalsh.treker.ui.callPlace(app, null, p) }
                else say(tr("I don't have a phone number for %1\$s.", who))
            "phone" -> say(if (p.phone.isNotBlank()) tr("%1\$s's phone number is %2\$s.", who, p.phone) else tr("I don't have a phone number for %1\$s.", who))
            else -> {
                val status = com.willwalsh.treker.data.Hours.status(p.hours)
                if (status != null) say(tr("%1\$s: %2\$s.", who, status))
                else say(tr("I don't have opening hours for %1\$s.", who) + if (p.phone.isNotBlank()) " " + tr("Its phone number is %1\$s.", p.phone) else "")
            }
        }
    }

    /** Words often said after a name that aren't part of it: "La Cocina Mexican restaurant". */
    private val GENERIC = setOf("restaurant", "restaurants", "cafe", "store", "shop", "place", "bar", "diner", "eatery", "location",
        "branch", "the", "a", "mexican", "italian", "chinese", "japanese", "thai", "indian", "vietnamese", "american", "korean",
        "greek", "tex", "mex", "seafood", "food", "kitchen", "near", "me", "nearby", "please", "here", "one", "on", "in")

    /**
     * Up to three places whose names are close to what was heard, with or without the extra words at the end,
     * best match first, then nearest; one per name. Within 25 miles.
     */
    private suspend fun candidates(what: String, here: com.willwalsh.treker.data.LatLon): List<Place> = withContext(Dispatchers.IO) {
        val words = plain(what).split(" ").filter { it.isNotBlank() }
        val variants = ArrayList<String>()
        var w = words
        while (w.isNotEmpty()) {
            variants.add(w.joinToString(""))
            if (w.size == 1 || w.last() !in GENERIC) break
            w = w.dropLast(1)
        }
        val hints = words.filter { it in GENERIC && it.length > 3 }
        if (variants.isEmpty() || variants.all { it.length < 4 }) return@withContext emptyList()
        fun allowed(q: String) = when { q.length >= 12 -> 3; q.length >= 7 -> 2; else -> 1 }
        fun bigrams(s: String) = (0 until s.length - 1).map { s.substring(it, it + 2) }.toSet()
        val vb = variants.map { bigrams(it) }
        for (r in listOf(8000.0, 40000.0)) {
            val all = runCatching { Offline.pois(here, r) }.getOrDefault(emptyList())
            val found = ArrayList<Triple<Place, Double, Int>>()   // place, score, order (nearest first)
            for ((i, p) in all.withIndex()) {
                val n = plain(p.name).replace(" ", "")
                if (n.length < 3) continue
                val nb = bigrams(n)
                var best = Double.MAX_VALUE
                for ((k, q) in variants.withIndex()) {
                    if (q.length < 4 || kotlin.math.abs(n.length - q.length) > allowed(q) + 12) continue
                    // A quick look first: enough letter pairs in common to be worth comparing.
                    if (nb.intersect(vb[k]).size * 2 < minOf(vb[k].size, nb.size)) continue
                    var score = CommandParser.distance(q, n).toDouble()
                    for (len in (q.length - 1)..(q.length + 2)) if (len in 1 until n.length) score = minOf(score, CommandParser.distance(q, n.substring(0, len)) + 1.0)
                    if (score <= allowed(q)) best = minOf(best, score)
                }
                if (best == Double.MAX_VALUE) continue
                // The extra words said, like Mexican restaurant, match its kind: a little better.
                if (hints.any { p.kind.lowercase().contains(it) }) best -= 0.5
                found.add(Triple(p, best, i))
            }
            if (found.isNotEmpty()) {
                return@withContext found.sortedWith(compareBy({ it.second }, { it.third }))
                    .distinctBy { plain(it.first.name) }.take(3).map { it.first }
            }
        }
        emptyList()
    }

    /** Kept for reference; candidates() replaced it. */
    @Suppress("unused") private suspend fun soundsLike(what: String, here: com.willwalsh.treker.data.LatLon): Place? = withContext(Dispatchers.IO) {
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
        val here = app.location.fix.value?.pos ?: return say(tr("Your location isn't known yet. Wait for GPS and try again."))
        say(tr("Looking for %1\$s.", cmd.target))
        val place = locate(cmd.target, cmd.nearest, here, Intent.GO, cmd.mode) ?: return
        go(place, cmd.mode)
    }

    /** Words alone, like "McDonald's" or "gas station": a place only if one is clearly meant. */
    private suspend fun place(text: String) {
        val here = app.location.fix.value?.pos ?: return say(tr("Sorry, I didn't get that. I heard: %1\$s.", text))
        val p = favorite(text) ?: (if (looksLikeKind(text)) nearest(text, here) else null) ?: exactNearby(text, here)
            ?: (if (isAddress(text)) address(text, here) ?: return say(tr("I couldn't find the address %1\$s. Try saying it again, with the street name clearly.", text)) else null)
            ?: run {
                val c = candidates(text, here)
                if (c.isEmpty()) return say(tr("Sorry, I didn't get that. I heard: %1\$s. Say what can I say for a list.", text))
                pending = Pending(c, Intent.GO, null)
                return say(if (c.size == 1) tr("Did you mean %1\$s? Say yes, or no.", describe(c[0], here))
                    else tr("Did you mean: ") + c.mapIndexed { i, x -> "${i + 1}, ${describe(x, here)}" }.joinToString(". ") + tr(". Say the number."))
            }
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
        val f = app.location.fix.value ?: return say(tr("Your location isn't known yet. Wait for GPS and try again."))
        val p = locate(cmd.target, cmd.nearest, f.pos, Intent.FIND, null) ?: return
        tellAbout(p)
    }

    private suspend fun tellAbout(p: Place) {
        val f = app.location.fix.value ?: return say(tr("Your location isn't known yet."))
        offered = p
        val dir = app.explorer.direction(f, p.pos)
        val status = com.willwalsh.treker.data.Hours.status(withContext(Dispatchers.IO) { Offline.withContact(p) }.hours)
        say(listOf(p.name, p.address.takeIf { it.isNotBlank() && it != p.name }, far(p, f.pos), dir.ifBlank { null }, status)
            .filterNotNull().joinToString(", ") + tr(". Say go for directions, or beacon."))
    }

    private suspend fun beacon(cmd: Command.Beacon) {
        val f = app.location.fix.value
        val p = if (cmd.target == null) app.guidance.destination.value ?: offered
            else f?.let { locate(cmd.target, cmd.nearest, it.pos, Intent.BEACON, null) ?: return }
        if (p == null) return say(if (cmd.target == null) tr("Beacon on what? Say beacon on, and a place.") else tr("Your location isn't known yet."))
        offered = null
        withContext(Dispatchers.Main) { app.beacon.start(p) }
    }

    private suspend fun go(place: Place, wanted: String?) {
        val here = app.location.fix.value?.pos ?: return say(tr("Your location isn't known yet. Wait for GPS and try again."))
        // How to get there wasn't said: ask.
        if (wanted == null) {
            awaitingMode = place
            return say(tr("%1\$s, %2\$s in a straight line. Walking, driving, public transit, or getting warmer?", place.name, Geo.distanceWords(Geo.distance(here, place.pos), s.units)))
        }
        val mode = when (wanted) {
            "warmer" -> TravelMode.WARMER; "transit" -> TravelMode.TRANSIT
            "motorized" -> TravelMode.MOTORIZED; "pedestrian" -> TravelMode.PEDESTRIAN
            else -> if (s.travelMode == TravelModeSetting.MOTORIZED || app.explorer.inVehicle()) TravelMode.MOTORIZED else TravelMode.PEDESTRIAN
        }
        val d = Geo.distance(here, place.pos)
        // The route's own length is said when guidance starts; a straight-line distance here would contradict it.
        say(tr("%1\$s guidance to %2\$s%3\$s.", mode.label, place.name, place.address.takeIf { it.isNotBlank() && it != place.name }?.let { ", $it" } ?: ""))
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

    /** "Help me find the door": the camera reads signs and house numbers, and says when it sees this place's. */
    private suspend fun findDoor(target: String?) {
        val p = if (target == null) AppNav.doorTarget ?: app.guidance.destination.value ?: app.guidance.lastArrived ?: offered
        else {
            val here = app.location.fix.value?.pos ?: return say(tr("Your location isn't known yet."))
            locate(target, false, here, Intent.DOOR, null) ?: return
        }
        if (p == null) return say(tr("Which place? Say, for example, I'm looking for Pulido's, help me find the door."))
        openDoorCamera(p)
    }

    private suspend fun openDoorCamera(p: Place) {
        AppNav.doorTarget = p
        val number = Regex("^\\s*(\\d{1,6}[A-Za-z]?)\\b").find(p.address.ifBlank { p.name })?.groupValues?.get(1)
        val business = !Regex("^\\s*\\d").containsMatchIn(p.name) && p.kind != tr("Address") && p.kind != tr("Saved spot")
        val what = when {
            business && number != null -> tr("the %1\$s sign or the number %2\$s", p.name, number)
            business -> tr("the %1\$s sign", p.name)
            number != null -> tr("house number %1\$s", number)
            else -> p.name
        }
        withContext(Dispatchers.Main) {
            AppNav.camera.value = com.willwalsh.treker.camera.CameraMode.DOOR
        }
        say(tr("Finding the door. The camera is looking for %1\$s. Hold the phone up, point it at doors, walls and signs, and turn slowly. BlindExplorer must be open on screen.", what))
    }

    private fun callHelp(which: String?) {
        val h = com.willwalsh.treker.help.VisualHelp
        val wanted = when (which) {
            "aira" -> com.willwalsh.treker.ArrivalHelp.AIRA
            "be my eyes" -> com.willwalsh.treker.ArrivalHelp.BE_MY_EYES
            else -> s.arrivalHelp.takeIf { it.pkg != null } ?: h.installedApps(app).firstOrNull()
        } ?: return say(tr("Neither Aira nor Be My Eyes is installed on this phone."))
        if (!h.installed(app, wanted)) return say(tr("%1\$s isn't installed on this phone.", wanted.label))
        say(tr("Opening %1\$s.", wanted.label))
        h.open(app, wanted)
    }

    // ---------------------------------------------------------------- everything else

    private fun saveSpot(name: String?) {
        val f = app.location.fix.value ?: return say(tr("No GPS position yet."))
        val a = app.explorer.area.value
        val n = name?.replaceFirstChar { it.uppercase() } ?: a?.address ?: app.explorer.street.value ?: tr("Saved spot")
        val place = Place(n, f.pos, address = listOfNotNull(a?.address, a?.city).joinToString(", "), kind = tr("Saved spot"))
        say(if (app.favorites.add(place)) tr("Saved %1\$s to favorites.", n) else tr("%1\$s is already in your favorites.", n))
    }

    private fun openTab(t: String) {
        when (t) {
            "explore", "active route" -> AppNav.tab.value = Tab.EXPLORE
            "map browsing", "browse" -> AppNav.tab.value = Tab.BROWSE
            "go to", "where to" -> AppNav.tab.value = Tab.ROUTES
            "favorites", "favourites" -> AppNav.tab.value = Tab.FAVORITES
            "updates" -> if (com.willwalsh.treker.BuildConfig.PLAY) say(PLAY_UPDATES) else { AppNav.tab.value = Tab.HELP; AppNav.settingsPage.value = SettingsPage.UPDATES }
            "offline maps" -> { AppNav.tab.value = Tab.HELP; AppNav.settingsPage.value = SettingsPage.MAPS }
            else -> { AppNav.tab.value = Tab.HELP; AppNav.settingsPage.value = SettingsPage.MAIN }
        }
        AppNav.settingsOption.value = null
        say("${AppNav.title}.")
    }

    private fun setRate(v: Float) {
        s.speechRate = Math.round(v.coerceIn(0.5f, 8f) * 2) / 2f
        app.speaker.rate = s.speechRate
        say(tr("Speech rate %1\$s.", s.speechRate.toString().removeSuffix(".0")))
    }

    private fun setBoost(step: Int) {
        val all = VoiceBoost.entries
        val i = (all.indexOf(s.voiceBoost) + step).coerceIn(0, all.size - 1)
        s.voiceBoost = all[i]
        app.speaker.applyAudio()
        say(if (step > 0 && i == all.size - 1 && all[i] == s.voiceBoost) tr("Voice boost %1\$s. That's as loud as I go; turn up your media volume for more.", all[i].label.lowercase())
            else tr("Voice boost %1\$s.", all[i].label.lowercase()))
    }

    /** Settings by name: "turn off street names", "use clock face directions", "set street verbosity to brief". */
    private fun other(t: String) {
        fun has(vararg w: String) = w.any { Regex("\\b$it\\b").containsMatchIn(t) }
        // Only a sentence that asks to change something changes a setting; anything else is not guessed at.
        if (!CommandParser.SETTING_ACTION.containsMatchIn(t) && !has("verbosity", "ducking", "boost", "pitch", "louder", "quieter", "higher", "lower", "faster", "slower"))
            return say(tr("Sorry, I didn't get that. I heard: %1\$s. Say what can I say for a list.", t))
        val off = has("off", "disable", "stop announcing", "do not announce", "dont announce", "don't announce", "hide", "mute")
        val on = !off && has("on", "enable", "announce", "start announcing", "show", "unmute")
        val guiding = has("while guiding", "during guidance", "while guided", "when guided", "on routes?", "while navigating")

        // Speech recognition: "use Parakeet", "switch to phone recognition".
        if (has("parakeet", "parrot ?keet")) { app.voice.setEngine(com.willwalsh.treker.SpeechEngine.PARAKEET); return say(tr("Speech recognition: Parakeet.")) }
        if (has("phone'?s? (speech )?recogni\\w*", "phone speech")) { app.voice.setEngine(com.willwalsh.treker.SpeechEngine.PHONE); return say(tr("Speech recognition: your phone's.")) }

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
            if (choose("Intersection verbosity", arrayOf("intersections?"), verb, { s.intersectionVerbosity = com.willwalsh.treker.IntersectionStyle.valueOf(it.name) }, { it.label })) return
            if (choose("Places verbosity", arrayOf("places?"), verb, { s.placeVerbosity = it }, { it.label })) return
            if (choose("Area verbosity", arrayOf("areas?", "city", "cities", "county", "state", "zip"), verb, { s.areaVerbosity = it }, { it.label })) return
        }
        if (choose("Directions", arrayOf("clock", "relative", "directions?", "left and right"),
                listOf(DirectionStyle.CLOCK to arrayOf("clock"), DirectionStyle.RELATIVE to arrayOf("relative", "left and right", "ahead", "left right")),
                { s.directionStyle = it }, { if (it == DirectionStyle.CLOCK) tr("clock face") else tr("left, right, ahead and behind") })) return
        if (choose("Units", arrayOf("units?", "feet", "yards", "meters", "metres", "metric", "imperial"),
                listOf(Units.FEET to arrayOf("feet", "imperial", "miles"), Units.YARDS to arrayOf("yards"), Units.METERS_MILES to arrayOf("meters and miles", "metres and miles"), Units.METERS to arrayOf("meters", "metres", "metric", "kilometers")),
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
        if (has("pitch")) { s.speechPitch = (s.speechPitch + if (has("higher", "up", "raise")) 0.1f else -0.1f).coerceIn(0.5f, 2f); app.speaker.pitch = s.speechPitch; return say(tr("Pitch %1\$s.", "%.1f".format(s.speechPitch))) }

        say(tr("Sorry, I didn't get that. I heard: %1\$s. Say what can I say for a list.", t))
    }

    companion object {
        val LIVE_WORDS: Map<LiveItem, List<String>> = mapOf(
            LiveItem.COUNTRY to listOf("country"), LiveItem.STATE to listOf("state", "province"), LiveItem.COUNTY to listOf("county"),
            LiveItem.CITY to listOf("city", "cities", "town"), LiveItem.NEIGHBORHOOD to listOf("neighborhoods?", "neighbourhoods?"),
            LiveItem.ZIP to listOf("zip( codes?)?", "postal codes?", "postcodes?"), LiveItem.STREET to listOf("street names?", "streets"),
            LiveItem.ADDRESS to listOf("address(es)?", "house numbers?"), LiveItem.TRAFFIC_LIGHTS to listOf("traffic lights?", "stop ?lights?", "signals"),
            LiveItem.INTERSECTIONS to listOf("intersections?", "cross streets?"), LiveItem.PLACES to listOf("places", "points? of interest", "businesses"),
        )

        val HELP = tr("Talk naturally, in as few words as you like. For example: McDonald's. Nearest gas station. Drive home. Where's the closest pharmacy, then go. where am I. Get me driving directions to the nearest gas station. Walking directions to 1200 Main Street. Getting warmer to Starbucks. Take me home. Repeat. How far. List the directions. Recalculate. Stop navigation. Switch to motorized, pedestrian or automatic. Pause, or mute. Resume, or unmute. What's around me. Nearest intersection. Is Walgreens open. Call the nearest pharmacy. What's the phone number for Joe's Diner. I'm looking for Pulido's, help me find the door. Turn the wand on or off. Beacon on the nearest bus stop. Beacon off. Where's the beacon. Save this spot as home. Call Aira, or call Be My Eyes. Turn off street names. Turn on traffic lights while guiding. Speak faster or slower. Speech rate 3. Louder or quieter. Audio ducking strong. Use clock face directions. Use meters. Avoid highways. Street verbosity detailed. Open the camera to find the door. Go to settings. Check for updates. Go to sleep when you're done, or stop listening to turn voice control off.")
    }
}

private val PLAY_UPDATES get() = tr("This copy of BlindExplorer is updated by the Play Store.")
