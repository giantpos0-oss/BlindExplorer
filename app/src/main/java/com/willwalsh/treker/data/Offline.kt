package com.willwalsh.treker.data

import com.willwalsh.treker.tr

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class NoMapForHere : Exception(tr("No offline map covers this spot. Download the map for this area in Settings and help, under Map manager."))

/**
 * BlindExplorer's offline map: every downloaded region, opened once and kept open.
 * All lookups run off the main thread.
 */
object Offline {
    private val regions = ArrayList<RegionDb>()
    private lateinit var dir: File

    fun init(context: Context) {
        dir = File(context.filesDir, "maps").apply { mkdirs() }
        reload()
    }

    val mapsDir: File get() = dir

    @Synchronized
    fun reload() {
        regions.forEach { runCatching { it.close() } }
        regions.clear()
        picked.clear()
        dir.listFiles { f -> f.name.endsWith(".db") }?.forEach { f ->
            runCatching { RegionDb(f) }.onSuccess { regions.add(it) }
        }
    }

    @Synchronized
    fun close(id: String) {
        regions.filter { it.id == id }.forEach { runCatching { it.close() } }
        regions.removeAll { it.id == id }
        picked.clear()
    }

    val installed: List<RegionDb> @Synchronized get() = regions.toList()

    /** Which region was picked for each spot (about 200 m square), so the check below runs once per spot. */
    private val picked = HashMap<Long, RegionDb?>()

    /**
     * The downloaded region that has streets at [p]. Map boxes overlap (a neighbouring state's or county's
     * box can reach well over the border), and in the UK a county's streets can be just across a river from
     * you, so of the regions whose box contains [p], the one whose nearest street is closest wins, the
     * smallest box on a tie; if none has a street within 400 m, the smallest box with streets within a
     * kilometre, then the smallest box.
     */
    /**
     * [place] with its phone number, website and opening hours from the offline map, if it doesn't carry
     * them already (favorites saved before maps had them, say). Reads the map: not on the main thread.
     */
    fun withContact(place: Place): Place {
        if (place.hasContact) return place
        val found = runCatching { regionFor(place.pos)?.lookup(place) }.getOrNull() ?: return place
        return place.copy(phone = found.phone, website = found.website, hours = found.hours)
    }

    @Synchronized
    fun regionFor(p: LatLon): RegionDb? {
        val covering = regions.filter { it.covers(p) }.sortedBy { it.boxSize }
        if (covering.size <= 1) return covering.firstOrNull()
        val key = (Math.floor(p.lat * 500) * 1_000_000 + Math.floor(p.lon * 500)).toLong()
        if (picked.containsKey(key)) return picked[key]
        val near = covering.map { it to runCatching { it.nearestStreetMeters(p, 400.0) }.getOrNull() }
        val best = near.filter { it.second != null }.minByOrNull { it.second!! }
        val r = best?.let { b -> near.first { it.second != null && it.second!! <= b.second!! + 10 }.first }
            ?: covering.firstOrNull { runCatching { it.hasStreetsNear(p, 1000.0) }.getOrDefault(false) }
            ?: covering.first()
        if (picked.size > 5000) picked.clear()
        picked[key] = r
        return r
    }

    fun hasMapFor(p: LatLon) = regionFor(p) != null

    suspend fun streets(p: LatLon, radius: Double): StreetArea? = withContext(Dispatchers.IO) {
        val area = regionFor(p)?.let { runCatching { it.streetArea(p, radius) }.getOrNull() } ?: return@withContext null
        if (Corrections.items.none { it.type == MapCorrection.Type.RENAME_STREET }) return@withContext area
        // Street names you corrected on your phone take effect straight away.
        StreetArea(area.center, area.radius, area.ways.map { w ->
            val at = w.nodes.firstNotNullOfOrNull { area.nodes[it] } ?: p
            w.copy(name = Corrections.streetName(w.name, at))
        }, area.nodes)
    }

    suspend fun pois(p: LatLon, radius: Double): List<Place> = withContext(Dispatchers.IO) {
        val r = regionFor(p) ?: throw NoMapForHere()
        Corrections.applyToPlaces(r.pois(p, radius), p, radius)
    }

    /**
     * Searches every downloaded map, nearest to [near] first, so a place in the next state turns up too.
     * "Home Depot in Newington", "Home Depot, Newington NH" or "Home Depot near Portsmouth" searches in
     * that town.
     */
    suspend fun search(query: String, near: LatLon?): List<Place> = withContext(Dispatchers.IO) {
        val list = installed
        if (list.isEmpty()) throw NoMapForHere()
        // "on the  kirb": extra spaces, easy to type by accident, would match nothing.
        val q = tidyQuery(query.trim().replace(Regex("\\s+"), " "))
        inTown(q, list)?.let { return@withContext it }
        // "Home Depot Newington", "12 Elm Street Kittery": a town at the end, with nothing before it to say so.
        trailingTown(q, list)?.let { return@withContext it }
        // The map you're in first, then the others; nearest first across all of them.
        val here = near?.let { regionFor(it) }
        val ordered = listOfNotNull(here) + list.filter { it !== here }
        val found = ordered.flatMap { runCatching { it.search(q, near) }.getOrDefault(emptyList()) } + Corrections.searchAdded(q)
        val result = Corrections.applyToPlaces(found, null, 0.0)
            .let { all -> if (near != null) all.sortedBy { Geo.distance(near, it.pos) } else all }
            .distinctBy { it.placeId ?: "${it.name}|${it.pos}" }
            .take(50)
        if (result.isNotEmpty()) return@withContext result
        // Just a town, like "Portsmouth New Hampshire": its middle.
        townPlace(q, list)?.let { listOf(it) } ?: result
    }

    private val US_STATES = listOf("alabama", "alaska", "arizona", "arkansas", "california", "colorado", "connecticut", "delaware",
        "florida", "georgia", "hawaii", "idaho", "illinois", "indiana", "iowa", "kansas", "kentucky", "louisiana", "maine", "maryland",
        "massachusetts", "michigan", "minnesota", "mississippi", "missouri", "montana", "nebraska", "nevada", "new hampshire",
        "new jersey", "new mexico", "new york", "north carolina", "north dakota", "ohio", "oklahoma", "oregon", "pennsylvania",
        "rhode island", "south carolina", "south dakota", "tennessee", "texas", "utah", "vermont", "virginia", "washington",
        "west virginia", "wisconsin", "wyoming", "district of columbia", "puerto rico", "england", "scotland", "wales")
    private val US_STATE_CODES = setOf("al", "ak", "az", "ar", "ca", "co", "ct", "de", "dc", "fl", "ga", "hi", "id", "il", "in", "ia", "ks",
        "ky", "la", "me", "md", "ma", "mi", "mn", "ms", "mo", "mt", "ne", "nv", "nh", "nj", "nm", "ny", "nc", "nd", "oh", "ok", "or",
        "pa", "ri", "sc", "sd", "tn", "tx", "ut", "vt", "va", "wa", "wv", "wi", "wy", "pr")
    private val STATE_WORDS = Regex("\\s*,?\\s+(?:" + US_STATES.joinToString("|") + ")$", RegexOption.IGNORE_CASE)

    /** Without a trailing zip code, state or country, like 03903, Maine, NH or USA, and stray commas. */
    internal fun tidyQuery(query: String): String {
        var q = query.trim().trimEnd(',', '.', ' ')
        repeat(4) {
            val before = q
            q = q.replace(Regex("[,\\s]+\\d{5}(?:-\\d{4})?$"), "")
                .replace(Regex("[,\\s]+(?:usa|u\\.s\\.a\\.?|united states|us|uk|united kingdom)$", RegexOption.IGNORE_CASE), "")
                .replace(STATE_WORDS, "")
            val last = Regex("[,\\s]+([A-Za-z]{2})$").find(q)
            // A two-letter state code only counts after a comma or in capitals, so "Main Dr" stays a street.
            if (last != null && last.groupValues[1].lowercase() in US_STATE_CODES && q.length > 4 &&
                (last.value.contains(',') || last.groupValues[1].all { it.isUpperCase() })) q = q.substring(0, last.range.first)
            q = q.trim().trimEnd(',', '.', ' ')
            if (q == before) return q
        }
        return q
    }

    /** The places matching [what] in the town with bounds [b], nearest its middle first. */
    private fun searchIn(what: String, b: DoubleArray, list: List<RegionDb>): List<Place> {
        val center = LatLon((b[0] + b[2]) / 2, (b[1] + b[3]) / 2)
        // A little past the town's edge, since stores often sit just outside it.
        val pad = 0.03
        val found = list.flatMap { runCatching { it.search(what, center) }.getOrDefault(emptyList()) }
            .filter { it.pos.lat in (b[0] - pad)..(b[2] + pad) && it.pos.lon in (b[1] - pad)..(b[3] + pad) }
        return Corrections.applyToPlaces(found, null, 0.0).sortedBy { Geo.distance(center, it.pos) }
            .distinctBy { it.placeId ?: "${it.name}|${it.pos}" }.take(50)
    }

    private fun boundsOf(town: String, list: List<RegionDb>): DoubleArray? =
        list.firstNotNullOfOrNull { r -> runCatching { r.townBounds(town) }.getOrNull() }

    /** "X in Town", "X near Town" or "X, Town": the place searched for in that town, if a map has the town. */
    private fun inTown(query: String, list: List<RegionDb>): List<Place>? {
        val m = Regex("^(.+?)(?:\\s*,\\s*|\\s+(?:in|near|at)\\s+)(.+)$", RegexOption.IGNORE_CASE).find(query) ?: return null
        val what = m.groupValues[1].trim()
        val town = tidyQuery(m.groupValues[2])
        if (what.isBlank() || town.isBlank()) return null
        val b = boundsOf(town, list) ?: return null
        return searchIn(what, b, list).ifEmpty { null }
    }

    /** "Home Depot Newington" or "12 Elm Street Kittery": the last one to three words, if a map has a town by that name. */
    private fun trailingTown(query: String, list: List<RegionDb>): List<Place>? {
        val words = query.split(Regex("\\s+")).filter { it.isNotBlank() }
        for (k in 3 downTo 1) {
            if (words.size <= k) continue
            val what = words.dropLast(k).joinToString(" ")
            // At least a word that isn't just a house number has to be left.
            if (what.all { it.isDigit() }) continue
            val b = boundsOf(words.takeLast(k).joinToString(" "), list) ?: continue
            val found = searchIn(what, b, list)
            if (found.isNotEmpty()) return found
        }
        return null
    }

    /** A town on its own, as a place at its middle. */
    private fun townPlace(query: String, list: List<RegionDb>): Place? {
        val b = boundsOf(query, list) ?: return null
        return Place(query.split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } },
            LatLon((b[0] + b[2]) / 2, (b[1] + b[3]) / 2), "", tr("City or town"))
    }

    /** The street of the house you're standing at, if there's one within [maxMeters]. */
    suspend fun addressStreetAt(p: LatLon, maxMeters: Double): String? = withContext(Dispatchers.IO) {
        regionFor(p)?.let { r -> runCatching { r.nearestAddressStreet(p, maxMeters) }.getOrNull() }
    }

    /** Where [p] is, from boundaries, the nearest address and the nearest street. */
    suspend fun areaInfo(p: LatLon, streetsHere: StreetArea? = null, course: Double? = null): AreaInfo? = withContext(Dispatchers.IO) {
        val r = regionFor(p) ?: return@withContext null
        val areas = runCatching { r.areasAt(p) }.getOrDefault(emptyMap())
        val area = streetsHere ?: runCatching { r.streetArea(p, 150.0) }.getOrNull()
        // Standing still at a house: the street that house is on, if it's close by, over a nearer back street.
        val homeStreet = (if (course == null) runCatching { r.nearestAddressStreet(p, 20.0) }.getOrNull() else null)
            ?.takeIf { h -> area?.streetCandidates(p, course)?.any { it.way.name.equals(h, true) && it.distance < 60 } == true }
        val street = homeStreet ?: area?.nearestStreet(p, course)?.takeIf { it.second < 30 }?.first?.name
        // A mapped house close by wins; otherwise the house number is worked out from the street's ranges.
        val addr = runCatching { r.nearestAddress(p, maxMeters = 50.0, street = street) }.getOrNull()
        val est = if (addr == null) runCatching { r.estimateAddress(p, street) }.getOrNull() else null
        val zip = areas["zip"] ?: addr?.third ?: est?.zip
        AreaInfo(
            country = areas["country"],
            state = areas["state"],
            county = areas["county"],
            // Outside any city's limits, the city your mail goes to, like Springfield for Oak Hills.
            // Census-designated places like Oak Hills aren't cities; the mailing city is what people say.
            city = areas["city"] ?: zip?.let { runCatching { r.mailingCity(it) }.getOrNull() } ?: addr?.second ?: areas["cdp"],
            neighborhood = areas["neighborhood"] ?: areas["cdp"],
            zip = zip,
            street = street,
            address = addr?.first ?: est?.let { "${it.number} ${it.street}" },
            addressEstimated = addr == null && est != null,
        )
    }
}
