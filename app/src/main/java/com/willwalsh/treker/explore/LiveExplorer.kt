package com.willwalsh.treker.explore

import com.willwalsh.treker.tr

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import com.willwalsh.treker.DirectionStyle
import com.willwalsh.treker.LiveItem
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.Verbosity
import com.willwalsh.treker.data.AreaInfo
import com.willwalsh.treker.data.Geo
import com.willwalsh.treker.data.LatLon
import com.willwalsh.treker.data.Offline
import com.willwalsh.treker.data.Place
import com.willwalsh.treker.data.StreetArea
import com.willwalsh.treker.data.StreetMap
import com.willwalsh.treker.location.Fix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Live exploration: as you move, announces the things you've switched on — country, state, city,
 * zip code, street, intersections you're approaching, places you pass and your direction.
 */
class LiveExplorer(private val app: TrekerApp, private val scope: CoroutineScope) {
    /** Beyond this GPS error, in meters, street, intersection, address and place announcements wait. */
    private val MAX_ACCURACY: Float get() = app.settings.gpsAccuracy.meters

    private val settings get() = app.settings

    /** What BlindExplorer last said, newest first, shown on the Explore tab. */
    /** Recent announcements: everything said, kept by the speaker (see Speaker.history). */
    val history get() = app.speaker.history
    /** Where you are, for the "Where am I" button. */
    val area = mutableStateOf<AreaInfo?>(null)
    val street = mutableStateOf<String?>(null)
    /** The last intersection and place announced, shown on the Explore tab's switches. */
    val lastIntersection = mutableStateOf<String?>(null)
    val lastPlace = mutableStateOf<String?>(null)
    /** The last highway exit announced. */
    val lastExit = mutableStateOf<String?>(null)
    val status = mutableStateOf(tr("Waiting for GPS"))

    private var lastLookupAt: LatLon? = null
    private var lastLookupTime = 0L
    private var lookupJob: Job? = null
    private var announcedArea: AreaInfo? = null
    private var pendingStreet: String? = null
    private var pendingStreetCount = 0
    private var pendingStreetSince = 0L
    /** The street before this one, and when it changed: switching straight back takes more convincing. */
    private var previousStreet: String? = null
    private var streetChangedAt = 0L
    /** Names and highway numbers seen for the same road (TX 99 is West Grand Parkway South), by name. */
    private val sameRoad = HashMap<String, MutableSet<String>>()
    private fun rememberNames(w: com.willwalsh.treker.data.Way) {
        val names = refsOf(w).map { it } + w.name.uppercase()
        for (n in names) sameRoad.getOrPut(n) { HashSet() }.addAll(names)
    }
    private fun recentNames(name: String): Set<String> =
        sameRoad[name.uppercase()].orEmpty().flatMap { sameRoad[it].orEmpty() }.toSet()
    /** A road named only by its number, like TX 99: its number counts as the name. */
    private fun previousRefName(w: com.willwalsh.treker.data.Way): String? = w.name.uppercase().takeIf { refsOf(w).isEmpty() }
    private val announcedIntersections = HashMap<Long, Long>()
    private val announcedPlaces = HashMap<String, Long>()
    private var streetJob: Job? = null
    private var placesJob: Job? = null
    private var lastPlacesAt: LatLon? = null
    private var noMapWarned = false
    /** Where am I has been said once since BlindExplorer started. */
    private var startSummaryDone = false

    /** Starts weak: nothing is named until GPS has proved itself precise. */
    private var gpsWeak = true
    /** Precise fixes in a row; the street is only named after several. */
    private var preciseRun = 0
    /** When GPS started looking different from what was last announced, or 0. */
    private var gpsChangeSince = 0L
    private var lastGpsSpoken = 0L

    private var lastCourse: Double? = null
    private var lastCourseTime = 0L

    fun onFix(fix: Fix) {
        fix.course?.let { lastCourse = it; lastCourseTime = System.currentTimeMillis() }
        updateTravelMode(fix)
        val weak = fix.accuracy > MAX_ACCURACY
        status.value = if (weak) tr("GPS is weak, accurate to about %1\$s", Geo.distanceWords(fix.accuracy.toDouble(), settings.units))
        else tr("GPS good, accurate to about %1\$s", Geo.distanceWords(fix.accuracy.toDouble(), settings.units))
        // GPS accuracy wobbles around any cutoff. Only a change that lasts counts: weak for 20 seconds,
        // or good (with a margin) for 15 seconds. Then it's said at most once every 3 minutes.
        val now = System.currentTimeMillis()
        // Low-power fixes while you're still are rough by design: they don't change anything.
        if (app.location.lowPower) {
            status.value = tr("Saving battery while you're still. GPS will be precise again as soon as you move.")
            return
        }
        preciseRun = if (fix.accuracy <= MAX_ACCURACY) preciseRun + 1 else 0
        // At start-up, the first 5 precise fixes in a row are enough; after that, changes must last.
        if (gpsWeak && lastGpsSpoken == 0L && gpsChangeSince == 0L && preciseRun >= 5) { gpsWeak = false; preciseRun = 5 }
        val looksChanged = if (gpsWeak) fix.accuracy <= MAX_ACCURACY * 0.8f else weak
        if (!looksChanged) gpsChangeSince = 0L
        else {
            if (gpsChangeSince == 0L) gpsChangeSince = now
            if (now - gpsChangeSince > (if (gpsWeak) 15_000 else 20_000)) {
                gpsWeak = !gpsWeak
                gpsChangeSince = 0L
                if (settings.liveExploration && settings.announceGps && now - lastGpsSpoken > 180_000) {
                    lastGpsSpoken = now
                    say(if (gpsWeak) tr("GPS signal weak. Street and place announcements paused.") else tr("GPS signal good again."))
                }
            }
        }
        if (!settings.liveExploration) return
        if (!Offline.hasMapFor(fix.pos)) {
            if (!noMapWarned) {
                noMapWarned = true
                say(tr("There's no offline map for where you are. Download one in Settings and help, under Map manager."))
            }
            return
        }
        noMapWarned = false
        checkArea(fix)
        checkStreets(fix)
        checkPlaces(fix)
    }

    private fun say(text: String) {
        com.willwalsh.treker.diag.AppLog.i("Explore", "Announce: $text")
        app.speaker.say(text)
    }

    // Country, state, county, city, neighborhood, zip and address, from the offline map.
    private var lastLookupInfo: AreaInfo? = null
    /** The road numbers of the street you're on, to know another name for the same road isn't a new street. */
    private var currentRefs: Set<String> = emptySet()
    private fun refsOf(w: com.willwalsh.treker.data.Way) = w.ref.split(';').map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet()

    /** The last name said for each kind of area. */
    private val spokenAreas = HashMap<LiveItem, String>()
    /** A new area name not yet announced: where and when it was first seen. */
    private data class AreaPending(val name: String, val since: Long, val where: LatLon)
    private val areaPending = HashMap<LiveItem, AreaPending>()
    /** For each kind of area, when you last left each name, to stay quiet when you come back to it soon after. */
    private val recentAreas = HashMap<LiveItem, HashMap<String, Long>>()

    private fun checkArea(fix: Fix) {
        val now = System.currentTimeMillis()
        val moved = lastLookupAt?.let { Geo.distance(it, fix.pos) } ?: Double.MAX_VALUE
        if (lookupJob?.isActive == true) return
        // Until the start-up summary has been said, keep trying every few seconds.
        if (moved < 30 && now - lastLookupTime < 120_000 && startSummaryDone) return
        if (now - lastLookupTime < 4_000) return
        lastLookupAt = fix.pos; lastLookupTime = now
        lookupJob = scope.launch {
            val raw = runCatching { Offline.areaInfo(fix.pos, StreetMap.around(fix.pos), fix.course) }.getOrNull() ?: return@launch
            area.value = raw
            // When BlindExplorer starts, say where you are once, whatever the switches say; the switches then
            // decide what's announced as things change.
            if (!startSummaryDone && fix.accuracy <= 30f) {
                startSummaryDone = true
                announcedArea = raw
                lastLookupInfo = raw
                if (raw.street != null && street.value == null) street.value = raw.street
                // Where you start counts as already said, for every kind of area.
                raw.country?.let { spokenAreas[LiveItem.COUNTRY] = it }
                raw.state?.let { spokenAreas[LiveItem.STATE] = it }
                raw.county?.let { spokenAreas[LiveItem.COUNTY] = it }
                raw.city?.let { spokenAreas[LiveItem.CITY] = it }
                raw.neighborhood?.let { spokenAreas[LiveItem.NEIGHBORHOOD] = it }
                // At start, just this: welcome, the street, the city, and that GPS is ready.
                say(listOfNotNull(tr("Welcome to Blind Explorer."), raw.street?.let { tr("On %1\$s.", it) }, raw.city?.let { "$it." }, tr("GPS ready.")).joinToString(" "))
                return@launch
            }
            val old = announcedArea
            // A change only counts once two lookups in a row agree, so a boundary you're standing
            // near, or a rough GPS fix, can't flip the city back and forth.
            val prev = lastLookupInfo
            lastLookupInfo = raw
            fun <T> steady(new: T, before: T?, said: T?): T? = if (prev == null || new == before) new else said
            val stable = AreaInfo(
                country = steady(raw.country, prev?.country, old?.country),
                state = steady(raw.state, prev?.state, old?.state),
                county = steady(raw.county, prev?.county, old?.county),
                city = steady(raw.city, prev?.city, old?.city),
                neighborhood = steady(raw.neighborhood, prev?.neighborhood, old?.neighborhood),
                zip = steady(raw.zip, prev?.zip, old?.zip),
                street = raw.street,
                address = steady(raw.address, prev?.address, old?.address),
                addressEstimated = raw.addressEstimated,
            )
            area.value = stable
            announcedArea = stable
            val info = stable
            val parts = ArrayList<String>()
            val v = settings.areaVerbosity
            // A name is said once when you enter it: a stretch where it isn't known (outside city limits for
            // a moment, say) doesn't make it new again. Only a different name is.
            fun changed(item: LiveItem, new: String?, prev: String?, detailed: String) {
                // Compared with what was last said, not the last lookup: a name still waiting to be confirmed must
                // keep counting even though the lookups already agree on it.
                if (new.isNullOrBlank() || spokenAreas[item].equals(new, ignoreCase = true)) { areaPending.remove(item); return }
                // Where boundaries zigzag (cities along a highway, like Houston, Sugar Land and Katy on the Grand
                // Parkway), a place is only announced once you've stayed in it a while: about half a kilometer
                // or 45 seconds in a vehicle, 50 meters or 20 seconds on foot. And one you were in during the last
                // 10 minutes isn't announced again: you've just come back to it.
                val p = areaPending[item]
                val pending = if (p != null && p.name.equals(new, true)) p else AreaPending(new, now, fix.pos).also { areaPending[item] = it }
                val (needMeters, needMs) = if (inVehicle()) 500.0 to 45_000L else 50.0 to 20_000L
                if (Geo.distance(pending.where, fix.pos) < needMeters && now - pending.since < needMs) return
                areaPending.remove(item)
                val recent = recentAreas.getOrPut(item) { HashMap() }
                spokenAreas[item]?.let { recent[it.lowercase()] = now }
                spokenAreas[item] = new
                val lastHere = recent[new.lowercase()]
                if (lastHere != null && now - lastHere < 600_000) return
                if (on(item)) parts.add(if (v == Verbosity.DETAILED) detailed else new)
            }
            changed(LiveItem.COUNTRY, info.country, old?.country, tr("Entering %1\$s", info.country))
            val inUs = info.country == null || info.country == "United States"
            changed(LiveItem.STATE, info.state, old?.state, if (inUs) tr("Entering the state of %1\$s", info.state) else tr("Entering %1\$s", info.state))
            changed(LiveItem.COUNTY, info.county, old?.county, tr("Entering %1\$s", info.county))
            changed(LiveItem.CITY, info.city, old?.city, tr("Entering %1\$s", info.city))
            changed(LiveItem.NEIGHBORHOOD, info.neighborhood, old?.neighborhood, tr("Neighborhood: %1\$s", info.neighborhood))
            // A U.K. postcode changes every few houses, so only its first part (SG1, the postcode district) is announced.
            val zipNow = postcodeArea(info.zip)
            if (on(LiveItem.ZIP) && !zipNow.isNullOrBlank() && zipNow != postcodeArea(old?.zip))
                parts.add(if (v == Verbosity.BRIEF) spellZip(zipNow) else "${zipWord(zipNow)} ${spellZip(zipNow)}")
            if (on(LiveItem.ADDRESS) && !gpsWeak && !info.address.isNullOrBlank() && info.address != old?.address)
                parts.add(addressWords(info, v == Verbosity.BRIEF))
            if (parts.isNotEmpty()) say(parts.joinToString(", "))

        }
    }

    private fun spellZip(z: String) = z.toCharArray().filter { it != ' ' }.joinToString(" ")

    // Street names and intersections, from OpenStreetMap.
    private var lastStreetCheckAt: LatLon? = null
    private var lastStreetCheckTime = 0L

    /**
     * Which street you're on, judged fairly for how good GPS is right now. With a precise fix, the
     * nearest street. With a rougher fix (up to about 100 feet), only when the nearest street is clearly
     * closer than any other, by at least half the GPS error. Otherwise BlindExplorer says nothing.
     */
    /**
     * Standing at a house, slowly or not at all: the street of that house's address, if it's one of the
     * streets close by. Back yards and side streets can be nearer than the street a house is on.
     */
    private suspend fun preferHome(map: com.willwalsh.treker.data.StreetArea, fix: Fix): com.willwalsh.treker.data.StreetArea.Candidate? {
        if (inVehicle() || fix.speed > 1.5f || fix.accuracy > 25f) return null
        val home = runCatching { Offline.addressStreetAt(fix.pos, 20.0) }.getOrNull() ?: return null
        return map.streetCandidates(fix.pos, fix.course).firstOrNull { it.way.name.equals(home, true) && it.distance < 60 }
    }

    private fun confidentStreet(map: com.willwalsh.treker.data.StreetArea, fix: Fix): com.willwalsh.treker.data.StreetArea.Candidate? {
        val acc = fix.accuracy.toDouble()
        if (acc > 30) return null
        val driving = inVehicle()
        val c = map.streetCandidates(fix.pos, fix.course).filter { cand ->
            // In a vehicle at speed, only a street running the way you're going can be the one you're on:
            // a bridge overhead or a cross street you pass under or over isn't.
            !(driving && fix.course != null && fix.speed > 5f && (cand.turn ?: 0.0) > 30)
        }
        val best = c.firstOrNull() ?: return null
        val reach = 20 + acc / 2
        // Being guided: the street the route has you on wins whenever it's close enough to be true,
        // so a lane running alongside (an HOV lane, a frontage road) can't take over.
        val route = app.guidance.routeStreets()
        if (route.isNotEmpty()) c.firstOrNull { cand -> route.any { it.equals(cand.way.name, true) } && cand.distance < reach + 5 }?.let { return it }
        // Stay with the street you're already on unless another is clearly better: parallel roads a few
        // meters apart, and GPS wobble, would otherwise flip back and forth.
        val stay = if (inVehicle()) 15.0 else 6.0
        c.firstOrNull { it.way.name == street.value }?.let { cur -> if (cur.distance < reach && cur.score - best.score < stay) return cur }
        val second = c.getOrNull(1)
        if (acc <= MAX_ACCURACY) return best.takeIf { it.distance < reach }
        val margin = (second?.score ?: Double.MAX_VALUE) - best.score
        return best.takeIf { it.distance < 25 + acc / 2 && margin >= acc * 0.5 }
    }

    /**
     * Guidance has just put you on [name] (the turn's been made): take it as the street you're on at once,
     * so it isn't announced again a few seconds later. True when it's a different street from before.
     */
    fun takeStreet(name: String): Boolean {
        if (name.equals(street.value, true)) return false
        previousStreet = street.value; streetChangedAt = System.currentTimeMillis()
        street.value = name
        pendingStreet = null; pendingStreetCount = 0
        com.willwalsh.treker.diag.AppLog.i("Explore", "Street from the route: $name")
        // Its road numbers and other names, so the same road under another name isn't announced as new.
        val pos = app.location.fix.value?.pos ?: return true
        scope.launch {
            val a = StreetMap.around(pos) ?: return@launch
            val w = a.ways.filter { it.name.equals(name, true) }
                .minByOrNull { way -> way.nodes.mapNotNull { a.nodes[it] }.minOfOrNull { Geo.distance(pos, it) } ?: Double.MAX_VALUE } ?: return@launch
            if (street.value == name) { rememberNames(w); currentRefs = refsOf(w) + setOfNotNull(previousRefName(w)) }
        }
        return true
    }

    private fun checkStreets(fix: Fix) {
        if (streetJob?.isActive == true) return
        // Looking up streets costs battery: only when you've moved a few meters, or every 5 seconds.
        val now = System.currentTimeMillis()
        val movedSince = lastStreetCheckAt?.let { Geo.distance(it, fix.pos) } ?: Double.MAX_VALUE
        if (movedSince < 3 && now - lastStreetCheckTime < 5_000) return
        lastStreetCheckAt = fix.pos; lastStreetCheckTime = now
        if (!on(LiveItem.STREET) && !on(LiveItem.INTERSECTIONS)) return
        streetJob = scope.launch {
            val map = StreetMap.around(fix.pos) ?: return@launch
            // With a weak GPS signal, BlindExplorer stays quiet about streets and intersections rather
            // than risk naming the wrong one. The street you're on is always kept track of, even with
            // street names switched off: intersections need it, so the street you're on isn't announced
            // as the cross street.
            // The same in live exploration and while guided: the map names the street, and guidance's
            // instructions use the map's names too (see Router.mapNames), so they always agree.
            run {
                val near = preferHome(map, fix) ?: confidentStreet(map, fix)
                // Another name for the road you're already on (the same highway number): not a new street.
                if (near != null && near.way.name != street.value &&
                    (refsOf(near.way).any { it in currentRefs } || near.way.name.uppercase() in currentRefs ||
                        street.value?.let { cur -> recentNames(cur).any { it.equals(near.way.name, true) } } == true)) {
                    pendingStreet = null; pendingStreetCount = 0
                    return@run
                }
                val name = near?.way?.name
                // Back on the street you were already on: whatever else was building up starts over.
                if (near != null && name == street.value) { pendingStreet = null; pendingStreetCount = 0 }
                if (near != null && name != null && name != street.value) {
                    // Only announce a new street once it's confirmed by 3 precise fixes in a row, so crossing
                    // a street, or one stray fix, isn't "on".
                    if (name == pendingStreet) pendingStreetCount++ else { pendingStreet = name; pendingStreetCount = 1; pendingStreetSince = now }
                    // Announced within a few meters of turning onto it: at once when it's clearly the street
                    // you're on (close, lined up with the way you're going, nothing else near), after a second
                    // fix otherwise.
                    val second = map.streetCandidates(fix.pos, fix.course).firstOrNull { it.way.name != name }
                    val driving = inVehicle()
                    val clear = !driving && fix.accuracy <= 15 && near.distance < 10 && fix.course != null &&
                        (second == null || second.distance > near.distance * 2 + 6)
                    // In a vehicle, roads run side by side (a highway and its frontage road, express lanes), and
                    // GPS drifts between them: a new street must hold for several fixes over several seconds, and
                    // going back to the street you just left takes longer still.
                    val backAgain = name == previousStreet && now - streetChangedAt < 60_000
                    // A road running alongside, close by and the same way (a frontage road, express lanes):
                    // only then does a car need more convincing. Otherwise a turn onto a street, or a road
                    // changing its name, is said on the second fix, a second or two after it happens.
                    val parallel = driving && second != null && second.distance < 40 && (second.turn ?: 90.0) < 30
                    val confirmed = when {
                        clear -> pendingStreetCount >= 1
                        !driving -> pendingStreetCount >= 2
                        backAgain -> pendingStreetCount >= 6 && now - pendingStreetSince >= 15_000
                        parallel -> pendingStreetCount >= 4 && now - pendingStreetSince >= 5_000
                        else -> pendingStreetCount >= 2
                    }
                    if (confirmed) {
                        previousStreet = street.value; streetChangedAt = now
                        rememberNames(near.way)
                        street.value = name
                        currentRefs = refsOf(near.way) + setOfNotNull(previousRefName(near.way))
                        if (on(LiveItem.STREET)) say(when (settings.streetVerbosity) {
                            Verbosity.BRIEF -> name
                            Verbosity.NORMAL -> tr("On %1\$s", name)
                            Verbosity.DETAILED -> tr("On %1\$s", name) + (near.way.kind.let { streetKind(it) }?.let { ", $it" } ?: "")
                        })
                    }
                }
            }
            // Highway exits coming up, at about half a mile and again just before.
            if (on(LiveItem.EXITS) && !gpsWeak) announceExits(fix)
            // Intersections ahead need a precise fix: their distance matters.
            if (on(LiveItem.INTERSECTIONS) && !gpsWeak && fix.accuracy <= MAX_ACCURACY) {
                val course = fix.course ?: return@launch
                val now = System.currentTimeMillis()
                val driving = inVehicle()
                // In a vehicle, the cross street is announced about 6 seconds before you pass it, so at highway
                // speed it's still said before the street, with GPS running a second or two behind.
                // Walking, the distance is counted from the corner, not the center: about 8 meters extra, plus
                // 2 seconds of walking for GPS running behind.
                val reach = if (driving) maxOf(60.0, fix.speed * 6.5) else settings.intersectionDistance.meters + 8.0 + fix.speed * 2.0
                val ahead = map.clusters
                    .map { it to Geo.distance(fix.pos, it.pos) }
                    .filter { (i, d) -> d in 8.0..reach && Math.abs(Geo.angleDiff(course, Geo.bearing(fix.pos, i.pos))) < 30 }
                    .minByOrNull { it.second }
                if (ahead != null && now - (announcedIntersections[ahead.first.node] ?: 0L) > 180_000) {
                    announcedIntersections[ahead.first.node] = now
                    val (i, d) = ahead
                    val dist = Geo.distanceWords(d, settings.units)
                    val here = street.value
                    // With Traffic lights at intersections on: " Traffic light." when the map has one there.
                    val light = if (on(LiveItem.TRAFFIC_LIGHTS) && signalAt(i.pos)) tr(" Traffic light.") else ""
                    // Walking and in a vehicle each have their own Intersections setting and distance switch.
                    val style = if (driving) settings.vehicleIntersections else settings.intersectionVerbosity
                    val level: Verbosity? = when (style) {
                        com.willwalsh.treker.IntersectionStyle.CROSS_STREET -> null
                        com.willwalsh.treker.IntersectionStyle.BRIEF -> Verbosity.BRIEF
                        com.willwalsh.treker.IntersectionStyle.NORMAL -> Verbosity.NORMAL
                        com.willwalsh.treker.IntersectionStyle.DETAILED -> Verbosity.DETAILED
                    }
                    val far = if (if (driving) settings.vehicleIntersectionDistance else settings.walkingIntersectionDistance)
                        " " + words(dist, direction(fix, i.pos)) + "." else ""
                    if (level == null) {
                        // Cross street only: not the street you're on, nor the one the route has you on.
                        val routeNow = app.guidance.routeStreets()
                        val cross = i.streets.firstOrNull { s -> s != here && routeNow.none { it.equals(s, true) } } ?: return@launch
                        lastIntersection.value = cross
                        say("$cross.$light$far")
                    } else {
                        // The kind of intersection and the streets. Detailed says where each way out goes,
                        // clockwise from in front, like HumanWare's Trek. Walking, a beep comes first.
                        val legs = map.legs(i)
                        val kind = if (legs >= 3) tr("%1\$s-way intersection.", legs) else tr("Intersection.")
                        val around = if (level == Verbosity.DETAILED) aroundWords(map, i, course, here) else null
                        lastIntersection.value = around ?: "${i.crossing(here)}, $dist"
                        if (!driving) app.speaker.beep()
                        say(when (level) {
                            Verbosity.BRIEF -> "${i.crossing(here)}."
                            Verbosity.NORMAL -> "$kind ${i.crossing(here)}."
                            Verbosity.DETAILED -> "$kind ${around ?: i.crossing(here) + "."}"
                        } + light + far)
                    }
                }
            }
        }
    }

    /**
     * "Main Street with Elm Street in front, and Oak Avenue on the left and right.": the street you're on,
     * then each other way out and where it goes, clockwise from in front. Null when there's nothing to say.
     */
    private fun aroundWords(map: StreetArea, i: com.willwalsh.treker.data.Intersection, course: Double, here: String?): String? {
        val ways = map.waysOut(i, course).filter { !it.first.equals(here, true) }
        if (ways.isEmpty()) return null
        // Each street once, with all the directions it goes, in the order first met.
        val byName = LinkedHashMap<String, MutableList<Int>>()
        for ((name, rel) in ways) byName.getOrPut(name) { ArrayList() }.add(sector(rel))
        val parts = byName.map { (name, sectors) ->
            val set = sectors.toSet()
            when {
                set == setOf(2, 6) -> tr("%1\$s on the left and right", name)
                set == setOf(0, 4) -> tr("%1\$s in front and behind", name)
                else -> sectors.distinct().map { sectorWords(it, name) }.let { joinList(it) }
            }
        }
        val list = joinList(parts)
        return if (here != null) tr("%1\$s with %2\$s.", here, list) else "$list."
    }

    /** 0 in front, then clockwise in eighths: 2 on the right, 4 behind, 6 on the left. */
    private fun sector(rel: Double): Int = (Math.floorMod(Math.round(rel / 45.0).toInt(), 8))

    private fun sectorWords(sector: Int, name: String): String = when (sector) {
        0 -> tr("%1\$s in front", name)
        1 -> tr("%1\$s ahead on the right", name)
        2 -> tr("%1\$s on the right", name)
        3 -> tr("%1\$s behind on the right", name)
        4 -> tr("%1\$s behind", name)
        5 -> tr("%1\$s behind on the left", name)
        6 -> tr("%1\$s on the left", name)
        else -> tr("%1\$s ahead on the left", name)
    }

    /** "A", "A and B", "A, B, and C", in the app's language. */
    private fun joinList(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        2 -> tr("%1\$s and %2\$s", items[0], items[1])
        else -> tr("%1\$s, and %2\$s", items.dropLast(1).reduce { a, b -> tr("%1\$s, %2\$s", a, b) }, items.last())
    }

    /** Whether [item] is switched on, using the route guidance switches while guidance is running. */
    private fun on(item: LiveItem) = settings.isOn(item, app.guidance.active.value)

    /** "near 1200 Main Street", or "about 1200 ..." when the number is worked out from the street's ranges. */
    private fun addressWords(a: AreaInfo, brief: Boolean): String {
        val addr = a.address ?: return ""
        return if (brief) addr else "near $addr"
    }

    // ---- Walking or in a vehicle, from your speed ----
    // Into a vehicle fast: 20 seconds of driving speed in the last minute, so stop signs and red lights in town
    // don't hold it back (needing two unbroken minutes, it never switched on residential streets). Back to
    // walking slowly: two minutes without driving speed, so a long light or a traffic jam doesn't switch it.

    private var vehicle = false
    /** When the current run of driving-speed fixes began, and the last one. */
    private var fastSince = 0L
    private var lastFast = 0L

    private fun updateTravelMode(fix: Fix) {
        val now = System.currentTimeMillis()
        // Faster than about 15 miles an hour: nobody walks that fast. A bike can, but not for long at 25.
        if (fix.speed > 6.7f) {
            if (fastSince == 0L || now - lastFast > 60_000) fastSince = now
            lastFast = now
            val held = now - fastSince
            if (!vehicle && (held >= 20_000 || (fix.speed > 11f && held >= 5_000))) switchTravelMode(true)
        } else if (vehicle && fix.speed < 3f && (now - lastFast > 120_000 || (now - lastFast > 30_000 && steps.walking()))) {
            // Back to walking: two minutes without driving speed, or 30 seconds when the motion sensor
            // feels steady steps, which nobody takes sitting on a bus or in a car.
            fastSince = 0L
            switchTravelMode(false)
        }
    }

    /** Feels for walking with the motion sensor; only listens while you're in a vehicle. */
    val steps = StepWatch(app)

    private fun switchTravelMode(toVehicle: Boolean) {
        vehicle = toVehicle
        // The motion sensor is only needed to notice you've started walking again.
        if (toVehicle) steps.start() else steps.stop()
        com.willwalsh.treker.diag.AppLog.i("Explore", if (toVehicle) "Travel mode now motorized" else "Travel mode now pedestrian")
        // Only worth saying when it's deciding for you and no route has fixed the mode.
        if (settings.travelMode == com.willwalsh.treker.TravelModeSetting.AUTOMATIC && !app.guidance.active.value)
            say(if (toVehicle) tr("Motorized mode.") else tr("Pedestrian mode."))
    }

    /** True when announcements should be the in-vehicle kind. */
    fun inVehicle(): Boolean {
        when (settings.travelMode) {
            com.willwalsh.treker.TravelModeSetting.PEDESTRIAN -> return false
            com.willwalsh.treker.TravelModeSetting.MOTORIZED -> return true
            else -> {}
        }
        val g = app.guidance
        if (g.active.value) when (g.mode.value) {
            com.willwalsh.treker.nav.TravelMode.MOTORIZED -> return true
            com.willwalsh.treker.nav.TravelMode.PEDESTRIAN, com.willwalsh.treker.nav.TravelMode.WARMER -> return false
            else -> {}
        }
        return vehicle
    }

    /** Joins the parts of an announcement with commas, skipping any that are empty. */
    private fun words(vararg parts: String) = parts.filter { it.isNotBlank() }.joinToString(", ")

    /** What kind of street it is, in plain words, for detailed street announcements. */
    private fun streetKind(highway: String): String? = when (highway) {
        "motorway", "trunk" -> "highway"
        "primary", "secondary" -> tr("major road")
        "tertiary" -> tr("through street")
        "residential", "living_street", "unclassified" -> tr("residential street")
        "service" -> tr("service road")
        "pedestrian" -> tr("pedestrian street")
        "footway", "path" -> "footpath"
        "cycleway" -> tr("bike path")
        "steps" -> "stairs"
        else -> null
    }

    // Places you pass: businesses and landmarks close by, from the offline map.
    private fun checkPlaces(fix: Fix) {
        if (!on(LiveItem.PLACES) || placesJob?.isActive == true || gpsWeak || fix.accuracy > MAX_ACCURACY) return
        val last = lastPlacesAt
        if (last != null && Geo.distance(last, fix.pos) < 10) return
        lastPlacesAt = fix.pos
        placesJob = scope.launch {
            val places = try { Offline.pois(fix.pos, 60.0) } catch (e: Exception) { return@launch }
            val now = System.currentTimeMillis()
            var close = places.map { it to Geo.distance(fix.pos, it.pos) }.filter { it.second < settings.passRadius }.sortedBy { it.second }
            if (settings.placesOnStreetOnly) {
                val mine = street.value ?: area.value?.street
                val goal = app.guidance.destination.value?.takeIf { app.guidance.active.value }
                if (mine != null) {
                    val map = try { StreetMap.around(fix.pos) } catch (e: Exception) { null }
                    close = close.filter { (p, _) ->
                        (goal != null && Geo.distance(goal.pos, p.pos) < 30) || sameStreet(placeStreet(p, map), mine)
                    }
                }
            }
            for ((p, d) in close.take(2)) {
                val key = p.placeId ?: p.name
                if (now - (announcedPlaces[key] ?: 0L) < 15 * 60_000) continue
                announcedPlaces[key] = now
                val dist = Geo.distanceWords(d, settings.units)
                lastPlace.value = words(p.name, dist)
                say(when (settings.placeVerbosity) {
                    Verbosity.BRIEF -> p.name
                    Verbosity.NORMAL -> words(p.name, direction(fix, p.pos), dist)
                    Verbosity.DETAILED -> words(p.name, p.kind, direction(fix, p.pos), dist)
                })
            }
        }
    }

    /** The street a place is on: from its address, else the named street nearest to it. */
    private fun placeStreet(p: Place, map: StreetArea?): String? {
        val words = p.address.substringBefore(",").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        // 1200 Main Street, or Leopoldstraße 12 in Germany.
        var w = words
        if (w.firstOrNull()?.any { it.isDigit() } == true) w = w.drop(1)
        if (w.size > 1 && w.last().any { it.isDigit() }) w = w.dropLast(1)
        val street = w.joinToString(" ")
        return street.ifBlank { null } ?: map?.nearestStreet(p.pos)?.first?.name
    }

    private fun sameStreet(a: String?, b: String): Boolean = a != null && streetKey(a) == streetKey(b)

    /** West 4th St and W 4th Street come out the same, and Leopoldstr. and Leopoldstraße. */
    private fun streetKey(name: String): String =
        name.lowercase().replace(Regex("[.,']"), "").split(Regex("\\s+")).filter { it.isNotEmpty() }
            .joinToString(" ") { w -> STREET_WORDS[w] ?: w.replace(Regex("^(\\d+)(st|nd|rd|th)$"), "$1").replace(Regex("(?<=.)(str|strasse)$"), "straße") }

    /** Direction to [target] in the chosen style. Clock directions need a direction of travel or the compass. */
    fun direction(fix: Fix?, target: LatLon, facing: Double? = null): String {
        val from = fix?.pos ?: return ""
        val b = Geo.bearing(from, target)
        // The way you're walking; else the way the phone points (What's Around wand on); else the way you last walked.
        val heading = facing ?: fix.course ?: app.compass.heading.value
            ?: lastCourse?.takeIf { System.currentTimeMillis() - lastCourseTime < 120_000 }
        // Without a direction of travel or the compass, there's no honest left or right to give.
        heading ?: return ""
        return when (settings.directionStyle) {
            DirectionStyle.CLOCK -> Geo.clockWord(heading, b)
            DirectionStyle.RELATIVE -> Geo.relativeWord(heading, b)
        }
    }

    /**
     * The next intersection along your street, HumanWare style:
     * "Next intersection in 250 feet. 3 ways, Main Street crossing Oak Avenue."
     */
    suspend fun nextIntersectionWords(fix: Fix, heading: Double? = null): String? {
        val map = StreetMap.around(fix.pos) ?: return null
        val h = heading ?: fix.course ?: lastCourse?.takeIf { System.currentTimeMillis() - lastCourseTime < 120_000 }
        val streetName = street.value ?: area.value?.street
        val n = map.nextIntersection(fix.pos, h, streetName) ?: return null
        val ways = if (n.legs >= 3) tr("%1\$s ways, ", n.legs) else ""
        val light = if (on(LiveItem.TRAFFIC_LIGHTS) && signalAt(n.intersection.pos)) tr(" Traffic light.") else ""
        return tr("Next intersection in %1\$s. %2\$s%3\$s.%4\$s", Geo.distanceWords(n.distance, settings.units), ways, n.intersection.crossing(streetName), light)
    }

    /** Whether the offline map has a traffic light at an intersection. */
    // ---- Highway exits ----
    private var exitCache: List<com.willwalsh.treker.data.RegionDb.Exit> = emptyList()
    private var exitCacheAt: com.willwalsh.treker.data.LatLon? = null
    private val exitFar = HashMap<com.willwalsh.treker.data.LatLon, Long>()
    private val exitNear = HashMap<com.willwalsh.treker.data.LatLon, Long>()

    /** "Exit 3, NH 16, Portsmouth, Dover", or its name when it has no number. */
    private fun exitWords(e: com.willwalsh.treker.data.RegionDb.Exit): String {
        val head = if (e.number.isNotBlank()) tr("Exit %1\$s", e.number) else e.name
        val rest = e.destination.ifBlank { if (e.number.isNotBlank()) e.name else "" }
        return listOf(head, rest).filter { it.isNotBlank() }.joinToString(", ")
    }

    /**
     * At highway speed, the exits coming up on your side of the road: about half a mile before, like
     * "Exit 3, NH 16, Portsmouth, in 0.5 miles.", and again about 6 seconds before, "Exit 3, NH 16, Portsmouth."
     * An exit only counts when its ramp leaves in the direction you're going, so the other side's aren't said.
     */
    private fun announceExits(fix: com.willwalsh.treker.location.Fix) {
        val course = fix.course ?: return
        if (fix.speed < 13.0 || !inVehicle()) return
        val at = exitCacheAt
        if (at == null || com.willwalsh.treker.data.Geo.distance(at, fix.pos) > 400) {
            exitCache = runCatching { com.willwalsh.treker.data.Offline.regionFor(fix.pos)?.exits(fix.pos, 2000.0) }.getOrNull().orEmpty()
            exitCacheAt = fix.pos
        }
        val now = System.currentTimeMillis()
        val near = maxOf(150.0, fix.speed * 6.5)
        val ahead = exitCache.map { it to com.willwalsh.treker.data.Geo.distance(fix.pos, it.pos) }
            .filter { (e, d) ->
                d in 30.0..1300.0 &&
                    Math.abs(com.willwalsh.treker.data.Geo.angleDiff(course, com.willwalsh.treker.data.Geo.bearing(fix.pos, e.pos))) < 20 &&
                    Math.abs(com.willwalsh.treker.data.Geo.angleDiff(course, e.bearing)) < 70
            }
            .minByOrNull { it.second } ?: return
        val (e, d) = ahead
        if (d <= near) {
            if (now - (exitNear[e.pos] ?: 0L) < 600_000) return
            exitNear[e.pos] = now; exitFar[e.pos] = now
            lastExit.value = exitWords(e)
            say(exitWords(e) + ".")
        } else if (d <= 1000) {
            if (now - (exitFar[e.pos] ?: 0L) < 600_000) return
            exitFar[e.pos] = now
            lastExit.value = tr("%1\$s, %2\$s", exitWords(e), com.willwalsh.treker.data.Geo.distanceWords(d, settings.units))
            say(tr("%1\$s, in %2\$s.", exitWords(e), com.willwalsh.treker.data.Geo.distanceWords(d, settings.units)))
        }
    }

    private fun signalAt(p: com.willwalsh.treker.data.LatLon): Boolean =
        runCatching { com.willwalsh.treker.data.Offline.regionFor(p)?.hasSignal(p, 30.0) == true }.getOrDefault(false)

    /**
     * Where am I, exactly as HumanWare says it:
     * "Heading north. Near 1200 Main Street, Springfield. Next intersection in 250 feet.
     * 3 ways, Main Street crossing Oak Avenue."
     * During route guidance it's the route version instead ([com.willwalsh.treker.nav.Guidance.whereAmIOnRoute]).
     */
    suspend fun whereAmI(): String {
        com.willwalsh.treker.diag.AppLog.i("Explore", "Where am I asked")
        if (app.guidance.active.value) return app.guidance.whereAmIOnRoute()
        val fix = app.location.fix.value ?: return tr("No GPS position yet.")
        val parts = ArrayList<String>()
        // Heading: the way you're walking, else the way the phone points (read briefly), else the way you last walked.
        val heading = fix.course ?: app.compass.heading.value ?: run {
            if (!app.compass.available) null else {
                app.compass.start()
                kotlinx.coroutines.delay(700)
                app.compass.heading.value.also { app.compass.stop() }
            }
        } ?: lastCourse?.takeIf { System.currentTimeMillis() - lastCourseTime < 120_000 }
        heading?.let { parts.add(tr("Heading %1\$s.", Geo.compassWord(it))) }
        val level = settings.whereAmIVerbosity
        parts.addAll(placeWords(fix, withCity = level != Verbosity.BRIEF, details = level == Verbosity.DETAILED))
        if (level != Verbosity.BRIEF) nextIntersectionWords(fix, heading)?.let { parts.add(it) }
        gpsWords(fix, level)?.let { parts.add(it) }
        return if (parts.isEmpty()) tr("Looking up where you are.") else parts.joinToString(" ")
    }

    /**
     * "Near 1200 Main Street, Springfield." and, in detail, the neighborhood, zip code, county
     * and state: "Oak Hills, 12345, Greene County, Texas."
     */
    suspend fun placeWords(fix: Fix, withCity: Boolean, details: Boolean): List<String> {
        val a = area.value ?: runCatching { Offline.areaInfo(fix.pos, StreetMap.around(fix.pos), fix.course) }.getOrNull()
        val place = a?.address ?: street.value ?: a?.street
        val city = a?.city?.takeIf { withCity }
        val out = ArrayList<String>()
        when {
            place != null -> out.add(tr("Near %1\$s", place) + (city?.let { ", $it" } ?: "") + ".")
            city != null -> out.add(tr("Near %1\$s.", city))
        }
        if (details && a != null) {
            val more = listOfNotNull(a.neighborhood?.takeIf { it != a.city }, a.zip, a.county, a.state)
            if (more.isNotEmpty()) out.add(more.joinToString(", ") + ".")
        }
        return out
    }

    /** How good GPS is: always said in detail, otherwise only when it's rough. */
    fun gpsWords(fix: Fix, level: Verbosity): String? = when {
        fix.accuracy > MAX_ACCURACY -> tr("GPS is only accurate to about %1\$s.", Geo.distanceWords(fix.accuracy.toDouble(), settings.units))
        level == Verbosity.DETAILED -> tr("GPS accurate to about %1\$s.", Geo.distanceWords(fix.accuracy.toDouble(), settings.units))
        else -> null
    }

    /** The nearest intersection, for the "Nearest intersection" button. */
    suspend fun nearestIntersection(): String {
        val fix = app.location.fix.value ?: return tr("No GPS position yet.")
        val map = StreetMap.around(fix.pos) ?: return tr("There's no offline map for where you are.")
        val i = map.clusters.minByOrNull { Geo.distance(fix.pos, it.pos) } ?: return tr("No intersections nearby.")
        return words(i.spoken(), direction(fix, i.pos), Geo.distanceWords(Geo.distance(fix.pos, i.pos), settings.units))
    }

    /** Places around you, nearest first, for the list on the Explore tab. */
    suspend fun nearbyPlaces(): List<Pair<Place, Double>> {
        val fix = app.location.fix.value ?: return emptyList()
        return Offline.pois(fix.pos, settings.placesRadius.toDouble().coerceAtLeast(100.0))
            .map { it to Geo.distance(fix.pos, it.pos) }
    }
}

/** The part of a postcode worth announcing while moving: all of a U.S. zip code, the first half of a U.K. postcode. */
fun postcodeArea(zip: String?): String? {
    val z = zip?.trim()?.uppercase() ?: return null
    return if (z.any { it.isLetter() } && ' ' in z) z.substringBefore(' ') else z
}

/** "zip code" for U.S. zip codes, "postcode" for ones with letters in them. */
fun zipWord(zip: String): String = if (zip.any { it.isLetter() }) "postcode" else tr("zip code")

private val STREET_WORDS = mapOf(
    "st" to "street", "ave" to "avenue", "av" to "avenue", "rd" to "road", "blvd" to "boulevard", "dr" to "drive",
    "ln" to "lane", "pl" to "place", "ct" to "court", "pkwy" to "parkway", "hwy" to "highway", "ter" to "terrace",
    "sq" to "square", "cir" to "circle", "n" to "north", "s" to "south", "e" to "east", "w" to "west",
    "first" to "1", "second" to "2", "third" to "3", "fourth" to "4", "fifth" to "5", "sixth" to "6",
    "seventh" to "7", "eighth" to "8", "ninth" to "9", "tenth" to "10",
    // Turkish: Atatürk Cad. and Atatürk Caddesi, 5. Sk. and 5. Sokak.
    "cad" to "caddesi", "cd" to "caddesi", "cadde" to "caddesi", "sk" to "sokak", "sok" to "sokak", "sokağı" to "sokak",
    "blv" to "bulvarı", "bul" to "bulvarı", "bulvar" to "bulvarı",
)
