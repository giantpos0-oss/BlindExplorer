package com.willwalsh.treker.browse

import com.willwalsh.treker.tr

import androidx.compose.runtime.mutableStateOf
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.data.Geo
import com.willwalsh.treker.data.LatLon
import com.willwalsh.treker.data.StreetArea
import com.willwalsh.treker.data.StreetMap
import com.willwalsh.treker.data.Way

/**
 * Map browsing, the way HumanWare's Victor Reader Trek and StellarTrek do it:
 * - it starts facing north or east, whichever way the street runs, and says the street and heading;
 * - forward (swipe up, the Trek's 2 key) walks to the next intersection and says its type and cross streets;
 * - forward with points of interest (two-finger swipe up, holding 2) also lists the places along that stretch;
 * - left and right (4 and 6) scan the streets at an intersection, counter-clockwise and clockwise, with a
 *   beep at the last one; forward then walks the one you chose;
 * - down (8) turns around;
 * - Where am I (tap): heading, nearest address and nearest intersection; holding it (long press): nearby places;
 * - Record (double tap): saves where you are as a favorite.
 */
class VirtualWalker(private val app: TrekerApp) {
    val position = mutableStateOf<LatLon?>(null)
    val description = mutableStateOf(tr("Map browsing hasn't started."))

    private var area: StreetArea? = null
    private var node: Long? = null
    /** The street and the direction along it you're facing: the next node index step (+1 or -1). */
    private var way: Way? = null
    private var index = 0
    private var dir = 1

    /** Scanning the streets at an intersection with left and right: the choices, clockwise, and which one you face. */
    private var scan: List<Option>? = null
    private var scanAt = 0

    /** Places listed by forward with points of interest, or by holding Where am I; null when browsing the map. */
    private var placeList: List<String>? = null
    private var placeItems: List<com.willwalsh.treker.data.Place> = emptyList()
    private var placeAt = 0
    /** The place you're on in a list of points of interest, for its hours, phone and website. */
    val currentPlace get() = if (placeList != null) placeItems.getOrNull(placeAt) else null

    /** Opening hours, calling or the website of the place you're on in a list: [what] is "hours", "call" or "website". */
    fun placeDetail(what: String, activity: android.app.Activity?) {
        val p = currentPlace ?: return say(tr("Swipe left or right to a point of interest first."))
        when (what) {
            "hours" -> if (com.willwalsh.treker.data.Hours.parse(p.hours) != null) com.willwalsh.treker.ui.AppNav.hours.value = p
                else say(tr("I don't have opening hours for %1\$s.", p.name))
            "call" -> if (p.phone.isNotBlank()) com.willwalsh.treker.ui.callPlace(app, activity, p)
                else say(tr("I don't have a phone number for %1\$s.", p.name))
            else -> if (p.website.isNotBlank()) com.willwalsh.treker.ui.openWebsite(app, activity, p)
                else say(tr("I don't have a website for %1\$s.", p.name))
        }
    }

    private fun openWords(p: com.willwalsh.treker.data.Place) = com.willwalsh.treker.data.Hours.status(p.hours)
    val listingPlaces get() = placeList != null

    private val units get() = app.settings.units
    private fun say(text: String) { description.value = text; app.speaker.say(text, interrupt = true) }

    /** Starts at the street spot nearest [start] (your current position, or a place you chose). */
    suspend fun startAt(start: LatLon, label: String? = null) {
        say(tr("Loading streets."))
        val a = StreetMap.around(start, 900.0)
        if (a == null) { say(tr("There's no offline map here. Download one in Settings and help, under Offline maps.")); return }
        area = a
        val n = a.nearestNode(start)
        if (n == null) { say(tr("No streets found here.")); return }
        // Like the Trek: face north or east, whichever way the street runs.
        val options = directionsAt(n)
        val best = options.minByOrNull { minOf(Math.abs(Geo.angleDiff(0.0, it.bearing)), Math.abs(Geo.angleDiff(90.0, it.bearing))) } ?: return
        face(best)
        scan = null; placeList = null
        say((if (label != null) tr("Browsing from %1\$s. ", label) else "") + facingWords())
    }

    private fun face(o: Option) {
        way = o.way; index = o.index; dir = o.dir; node = o.node
        position.value = area?.nodes?.get(o.node)
    }

    /** "Main Street, heading north." */
    private fun facingWords(): String = tr("%1\$s, heading %2\$s.", way?.name, Geo.compassWord(heading()))

    private data class Option(val way: Way, val node: Long, val index: Int, val dir: Int, val bearing: Double)

    /**
     * Every way you can go from node [n]: each named street through it, in both directions, and through
     * every other node of the same intersection, so a cross street that meets the other half of a
     * divided road, or a node a few feet away, still counts.
     */
    private fun directionsAt(n: Long): List<Option> {
        val a = area ?: return emptyList()
        val out = ArrayList<Option>()
        for (m in a.clusterNodes(n)) for (w in a.waysAt[m].orEmpty()) {
            if (w.name.isBlank()) continue
            w.nodes.withIndex().filter { it.value == m }.forEach { (i, _) ->
                for (d in listOf(1, -1)) {
                    val b = bearingAlong(w, i, d) ?: continue
                    out.add(Option(w, m, i, d, b))
                }
            }
        }
        return out
    }

    /**
     * The direction of a street from node [i] going [d], measured about 20 meters along it,
     * so a little kink right at the corner doesn't make a turn look like it goes the wrong way.
     */
    private fun bearingAlong(w: Way, i: Int, d: Int): Double? {
        val a = area ?: return null
        val here = a.nodes[w.nodes[i]] ?: return null
        var j = i; var dist = 0.0; var prev = here; var far: LatLon? = null
        while (true) {
            val nj = j + d
            if (nj !in w.nodes.indices) break
            val p = a.nodes[w.nodes[nj]] ?: break
            dist += Geo.distance(prev, p); prev = p; far = p; j = nj
            if (dist >= 20) break
        }
        return far?.let { Geo.bearing(here, it) }
    }

    private fun heading(): Double {
        val w = way ?: return 0.0
        return bearingAlong(w, index, dir) ?: 0.0
    }

    private data class Step(val way: Way, val index: Int, val dir: Int, val node: Long, val dist: Double, val path: List<LatLon>)

    /**
     * Walks along the current street to the next intersection or dead end, carrying on where the street
     * continues as another piece with the same name. Null when there's nowhere to go.
     */
    private fun walkAhead(): Step? {
        val a = area ?: return null
        var w = way ?: return null
        var i = index; var d = dir; var dist = 0.0
        val path = ArrayList<LatLon>(); a.nodes[w.nodes[i]]?.let { path.add(it) }
        // The intersection you're standing at, so the other half of a divided road isn't a "next" one.
        val here = a.clusterOf(w.nodes[index])
        var moved = false
        var guard = 0
        while (guard++ < 5000) {
            val ni = i + d
            if (ni !in w.nodes.indices) {
                // End of this piece: carry on along the same-named street, if it does.
                val n = w.nodes[i]
                val cont = a.waysAt[n].orEmpty().firstOrNull { it.id != w.id && it.name == w.name }
                if (cont == null) return if (moved) Step(w, i, d, n, dist, path) else null
                val ci = cont.nodes.indexOf(n)
                w = cont; i = ci; d = if (ci == 0) 1 else -1
                if (i + d !in w.nodes.indices) return if (moved) Step(w, i, d, n, dist, path) else null
                continue
            }
            val p1 = a.nodes[w.nodes[i]]; val p2 = a.nodes[w.nodes[ni]]
            if (p1 != null && p2 != null) { dist += Geo.distance(p1, p2); path.add(p2) }
            i = ni; moved = true
            val n = w.nodes[i]
            if (a.intersectionAt(n) != null && (here == null || a.clusterOf(n) != here)) return Step(w, i, d, n, dist, path)
        }
        return null
    }

    /** "4-way intersection. Oak Avenue." The type, then the cross street or streets. */
    private fun arrivalWords(n: Long, street: String): String {
        val a = area ?: return ""
        val inter = a.clusterIntersection(n) ?: return tr("Dead end.")
        val legs = a.legs(inter)
        val cross = inter.streets.filter { it != street }
        val crossWords = when (cross.size) {
            0 -> street
            1 -> cross[0]
            else -> cross.dropLast(1).joinToString(", ") + " and " + cross.last()
        }
        return (if (legs >= 3) tr("%1\$s-way intersection. ", legs) else tr("Intersection. ")) + "$crossWords."
    }

    /** Forward to the next intersection (the Trek's 2 key). */
    fun forward() {
        placeList = null; scan = null
        val step = go() ?: return
        say(arrivalWords(step.node, step.way.name))
    }

    /** Forward, then the places along the stretch just walked (holding the Trek's 2 key). */
    suspend fun forwardWithPlaces() {
        placeList = null; scan = null
        val step = go() ?: return
        val arrived = arrivalWords(step.node, step.way.name)
        val pts = step.path
        val mid = pts.getOrNull(pts.size / 2) ?: return say(arrived)
        val radius = pts.maxOf { Geo.distance(mid, it) } + 40
        val places = runCatching { com.willwalsh.treker.data.Offline.pois(mid, radius) }.getOrDefault(emptyList())
            .filter { p -> pts.zipWithNext().any { (x, y) -> StreetArea.distanceToSegment(p.pos, x, y) < 40 } }
        if (places.isEmpty()) return say(tr("%1\$s No points of interest on this segment.", arrived))
        placeItems = places
        placeList = places.map { p -> listOfNotNull(p.name, p.address.takeIf { it.isNotBlank() }, openWords(p)).joinToString(", ") }
        placeAt = -1
        say(arrived + " " + (if (places.size == 1) tr("1 point of interest on this segment. Swipe left or right to hear it, down to go back to the map.")
            else tr("%1\$s points of interest on this segment. Swipe left or right to hear them, down to go back to the map.", places.size)))
    }

    private fun go(): Step? {
        val a = area ?: run { say(tr("Map browsing hasn't started.")); return null }
        val step = walkAhead() ?: run { say(tr("Dead end. Swipe down to turn around.")); return null }
        way = step.way; index = step.index; dir = step.dir; node = step.node
        position.value = a.nodes[step.node]
        maybeReload()
        return step
    }

    /** Turn around (the Trek's 8 key). */
    fun turnAround() {
        if (placeList != null) { placeList = null; return say(tr("Back to the map. %1\$s", facingWords())) }
        scan = null
        val w = way ?: return say(tr("Map browsing hasn't started."))
        dir = -dir
        say(facingWords())
    }

    /**
     * Left and right (the Trek's 4 and 6): in a list of places, the previous or next place. Otherwise, scan the
     * streets here: right goes clockwise, left counter-clockwise, starting from the way you face, with a beep at
     * the last one before coming back round.
     */
    fun turn(left: Boolean) {
        placeList?.let { list ->
            placeAt = if (left) (if (placeAt <= 0) list.size - 1 else placeAt - 1) else (placeAt + 1) % list.size
            if ((left && placeAt == 0) || (!left && placeAt == list.size - 1)) app.speaker.beep()
            return say(list[placeAt])
        }
        val n = node ?: return say(tr("Map browsing hasn't started."))
        val list = scan ?: run {
            val h = heading()
            // One choice per street and direction, clockwise from the way you face.
            val all = directionsAt(n)
            val distinct = ArrayList<Option>()
            for (o in all.sortedBy { ((it.bearing - h) % 360 + 360) % 360 }) {
                if (distinct.none { it.way.name == o.way.name && Math.abs(Geo.angleDiff(it.bearing, o.bearing)) < 35 }) distinct.add(o)
            }
            val facingIdx = distinct.indexOfFirst { it.way.name == way?.name && Math.abs(Geo.angleDiff(it.bearing, h)) < 35 }
            if (facingIdx > 0) { val f = distinct.removeAt(facingIdx); distinct.add(0, f) }
            else if (facingIdx < 0) distinct.add(0, Option(way!!, n, index, dir, h))
            scanAt = 0
            distinct.also { scan = it }
        }
        if (list.size < 2) return say(tr("No other streets here. %1\$s", facingWords()))
        scanAt = if (left) (scanAt - 1 + list.size) % list.size else (scanAt + 1) % list.size
        // The last street before coming back round to where you started.
        if ((left && scanAt == 1) || (!left && scanAt == list.size - 1)) app.speaker.beep()
        face(list[scanAt])
        say(facingWords())
    }

    /** Where am I (the Trek's 5 key): heading, nearest address, nearest intersection. */
    suspend fun describe() {
        val w = way ?: return say(tr("Map browsing hasn't started."))
        val p = position.value ?: return
        val a = area ?: return
        val parts = arrayListOf(tr("Heading %1\$s.", Geo.compassWord(heading())))
        val addr = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { com.willwalsh.treker.data.Offline.regionFor(p)?.nearestAddress(p, 60.0, w.name) }.getOrNull() }
        parts.add(tr("Near %1\$s", addr?.first ?: w.name) + (addr?.second?.let { ", $it" } ?: "") + ".")
        val i = a.clusters.minByOrNull { Geo.distance(p, it.pos) }
        if (i != null) {
            val d = Geo.distance(p, i.pos)
            parts.add(if (d < 10) tr("At %1\$s.", i.crossing(w.name)) else tr("Nearest intersection, %1\$s, %2\$s.", i.crossing(w.name), Geo.distanceWords(d, units)))
        }
        say(parts.joinToString(" "))
    }

    /** Holding Where am I: the places around you, nearest first, to go through with left and right. */
    suspend fun nearbyPlaces() {
        val p = position.value ?: return say(tr("Map browsing hasn't started."))
        val places = runCatching { com.willwalsh.treker.data.Offline.pois(p, app.settings.placesRadius.toDouble().coerceAtLeast(100.0)) }.getOrDefault(emptyList())
        if (places.isEmpty()) return say(tr("No points of interest nearby."))
        val h = heading()
        placeItems = places
        placeList = places.map { pl ->
            val d = Geo.distance(p, pl.pos)
            val side = Geo.angleDiff(h, Geo.bearing(p, pl.pos))
            listOfNotNull(pl.name, Geo.distanceWords(d, units), sideWord(side), openWords(pl)).joinToString(", ")
        }
        placeAt = -1
        scan = null
        say(if (places.size == 1) tr("1 point of interest nearby. Swipe left or right to hear it, down to go back to the map.")
            else tr("%1\$s points of interest nearby, nearest first. Swipe left or right to hear them, down to go back to the map.", places.size))
    }

    /** Record (the Trek's Record key): saves the spot you've browsed to as a favorite. */
    suspend fun saveHere() {
        val p = position.value ?: return say(tr("Map browsing hasn't started."))
        val w = way ?: return
        val inter = node?.let { area?.clusterIntersection(it) }?.takeIf { Geo.distance(p, it.pos) < 10 }
        val addr = if (inter == null) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { com.willwalsh.treker.data.Offline.regionFor(p)?.nearestAddress(p, 30.0, w.name)?.first }.getOrNull() } else null
        val name = inter?.crossing(w.name) ?: addr ?: w.name
        val added = app.favorites.add(com.willwalsh.treker.data.Place(name, p))
        say(if (added) tr("Saved %1\$s to Favorites.", name) else tr("%1\$s is already in your Favorites.", name))
    }

    private fun sideWord(d: Double) = when {
        Math.abs(d) <= 20 -> tr("ahead")
        Math.abs(d) >= 160 -> tr("behind you")
        d < 0 -> tr("to the left")
        else -> tr("to the right")
    }

    /** Streets are downloaded an area at a time; fetch the next area when browsing nears the edge. */
    private fun maybeReload() {
        val p = position.value ?: return
        val a = area ?: return
        if (a.covers(p, 250.0)) return
        // Reloading is a network call; flagged here and done by the screen, which owns a coroutine scope.
        needsReload = true
    }

    var needsReload = false
        private set

    suspend fun reloadAround() {
        val p = position.value ?: return
        needsReload = false
        val a = StreetMap.around(p, 900.0) ?: return
        val oldWay = way ?: return
        val n = node ?: return
        area = a
        val fresh = a.waysAt[n].orEmpty().firstOrNull { it.name == oldWay.name }
            ?: a.waysAt[n].orEmpty().firstOrNull()
        if (fresh != null) {
            val h = heading()
            way = fresh; index = fresh.nodes.indexOf(n)
            dir = if (index + 1 < fresh.nodes.size && a.nodes[fresh.nodes[index + 1]]?.let { Math.abs(Geo.angleDiff(h, Geo.bearing(a.nodes[n]!!, it))) < 90 } == true) 1 else -1
        }
    }
}
