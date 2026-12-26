package com.willwalsh.treker.nav

import com.willwalsh.treker.tr

import android.content.Context
import com.valhalla.valhalla.Valhalla
import com.valhalla.valhalla.config.ValhallaConfigFactory
import com.valhalla.valhalla.config.ValhallaConfigManager
import com.valhalla.valhalla.files.ValhallaFile
import com.willwalsh.treker.RouteType
import com.willwalsh.treker.Settings
import com.willwalsh.treker.Units
import com.willwalsh.treker.data.Geo
import com.willwalsh.treker.data.LatLon
import com.willwalsh.treker.data.tidyStreet
import com.willwalsh.treker.data.Offline
import com.willwalsh.treker.data.Regions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** One instruction on a route: where on the route it happens and what to say. */
data class Maneuver(
    val text: String,
    /** Said before reaching the turn, e.g. "Turn left onto Main Street." */
    val verbalBefore: String,
    /** Said just after, e.g. "Continue for 500 feet." */
    val verbalAfter: String,
    val shapeIndex: Int,
    val lengthMeters: Double,
    val type: Int,
    /** The street the maneuver puts you on, like Oak Avenue, or blank. */
    val street: String = "",
    /** Other names of that street, like US 59. */
    val otherStreets: List<String> = emptyList(),
    /** For a highway exit, from its signs: its number, like 12A, and where it goes, like NH 16, Portsmouth. */
    val exitNumber: String = "",
    val exitToward: String = "",
)

class Route(val points: List<LatLon>, val maneuvers: List<Maneuver>, val lengthMeters: Double, val seconds: Double) {
    /** Valhalla's U-turn maneuvers. */
    fun uTurnWithin(meters: Double): Boolean {
        var at = 0.0
        for (m in maneuvers) {
            if (at > meters) return false
            if (m.type == 12 || m.type == 13) return true
            at += m.lengthMeters
        }
        return false
    }

    /** The same route with [p] in front of it, for a route that starts a little ahead of where you are. */
    fun startingFrom(p: LatLon): Route = Route(listOf(p) + points,
        maneuvers.map { it.copy(shapeIndex = if (it.shapeIndex == 0) 0 else it.shapeIndex + 1) },
        lengthMeters + Geo.distance(p, points.firstOrNull() ?: p), seconds)
}

/**
 * Offline routing with Valhalla, on the phone, using the downloaded region's routing tiles.
 * Walking uses Valhalla's pedestrian costing; motorized uses auto.
 */
class Router(private val context: Context) {
    private var engine: Valhalla? = null
    private var engineRegion: String? = null

    @Synchronized
    private fun engineFor(p: LatLon): Valhalla {
        val region = Offline.regionFor(p) ?: throw Exception(tr("No offline map covers your location, so no route can be made. Download the map for this area in Settings and help."))
        if (engineRegion == region.id) engine?.let { return it }
        engine?.close()
        val tar = Regions.tilesFile(region.id)
        if (!tar.exists()) throw Exception(tr("The routing part of the %1\$s map is missing. Download the map again.", region.name))
        val config = ValhallaConfigFactory.usingTileExtract(tar.absolutePath)
        val manager = ValhallaConfigManager(context, ValhallaFile(context, "valhalla-${region.id}.json"))
        return Valhalla(context, config, manager).also { engine = it; engineRegion = region.id }
    }

    @Synchronized
    fun close() { engine?.close(); engine = null; engineRegion = null }

    suspend fun route(from: LatLon, to: LatLon, walking: Boolean, settings: Settings, heading: Double? = null, online: Boolean = true): Route =
        withContext(Dispatchers.IO) {
            val start = JSONObject().put("lat", from.lat).put("lon", from.lon)
            if (heading != null) start.put("heading", ((heading.toInt() % 360) + 360) % 360).put("heading_tolerance", 45)
            val costing = if (walking) "pedestrian" else "auto"
            val req = JSONObject()
                .put("locations", JSONArray().put(start).put(JSONObject().put("lat", to.lat).put("lon", to.lon)))
                .put("costing", costing)
                .put("costing_options", JSONObject().put(costing, costingOptions(walking, settings)))
                .put("units", if (settings.units == Units.METERS) "kilometers" else "miles")
                .put("directions_options", JSONObject().put("language", when (com.willwalsh.treker.I18n.lang) {
                    // Valhalla's own wording, used only where BlindExplorer has no wording of its own; it has no Arabic.
                    "es" -> "es-ES"; "ja" -> "ja-JP"; "de" -> "de-DE"; "tr" -> "tr-TR"; else -> "en-US" }))
            // Each map's routing only knows its own roads, so a trip from one map into another, like New Hampshire
            // to Maine, can't be made on the phone: that one is made online, by the same routing engine, when allowed.
            val here = Offline.regionFor(from)
            val there = Offline.regionFor(to)
            val raw = if (here != null && there != null && here.id != there.id) {
                if (!online) throw Exception(tr("Couldn't make a route."))
                try { onlineRoute(req) } catch (e: java.io.IOException) {
                    throw Exception(tr("That trip goes from the %1\$s map into the %2\$s map. A route across two maps needs an internet connection for now.", here.name, there.name))
                }
            } else {
                // One route at a time: guidance and the distances in lists share the engine.
                try { synchronized(this@Router) { engineFor(from).routeRaw(req.toString()) } } catch (e: Exception) {
                    throw Exception(friendly(e.message))
                }
            }
            mapNames(parse(JSONObject(raw)))
        }

    /** The same Valhalla routing, run by FOSSGIS on the OpenStreetMap servers, for a trip across two maps. */
    private fun onlineRoute(req: JSONObject): String {
        val c = java.net.URL("https://valhalla1.openstreetmap.de/route").openConnection() as java.net.HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.connectTimeout = 10_000; c.readTimeout = 20_000
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("User-Agent", "BlindExplorer/${com.willwalsh.treker.BuildConfig.VERSION_NAME} (Android GPS for blind people; https://github.com/giantpos0-oss/BlindExplorer)")
        c.outputStream.use { it.write(req.toString().toByteArray()) }
        if (c.responseCode !in 200..299) {
            val err = c.errorStream?.bufferedReader()?.use { it.readText() }
            throw Exception(friendly(err ?: "HTTP ${c.responseCode}"))
        }
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    /** The route settings, in Valhalla's terms. */
    private fun costingOptions(walking: Boolean, s: Settings): JSONObject {
        val o = JSONObject()
        if (s.routeType == RouteType.SHORTEST) o.put("shortest", true)
        if (s.avoidFerries) o.put("use_ferry", 0.0)
        if (walking) {
            if (s.avoidStairs) o.put("step_penalty", 600)
            if (s.preferSidewalks) o.put("sidewalk_factor", 0.6).put("walkway_factor", 0.8)
            if (s.avoidAlleys) o.put("alley_factor", 5.0)
            if (s.preferLitStreets) o.put("use_lit", 1.0)
        } else {
            if (s.avoidHighways) o.put("use_highways", 0.0)
            if (s.avoidTolls) o.put("use_tolls", 0.0)
        }
        return o
    }

    private fun friendly(msg: String?): String = when {
        msg == null -> tr("Couldn't make a route.")
        msg.contains("No path could be found", true) || msg.contains("442") -> tr("No route found between here and there.")
        msg.contains("No suitable edges", true) || msg.contains("171") -> tr("Couldn't find a street or path near the start or the destination.")
        msg.contains("exceeds", true) -> tr("That destination is too far for the offline map.")
        else -> tr("Couldn't make a route: %1\$s", msg)
    }

    /**
     * Each turn's street named as the offline map names it, the same name live exploration says: of the
     * names the route gives a street (Valhalla may give "US 67" and "Big Bend Trail"), the one the map
     * uses for the road there, matched by name or by road number. Unchanged where the map doesn't match.
     */
    private fun mapNames(route: Route): Route {
        val pts = route.points
        val fixed = route.maneuvers.map { m ->
            val names = (listOf(m.street) + m.otherStreets).filter { it.isNotBlank() }
            if (names.isEmpty() || pts.isEmpty()) return@map m
            // A point about 20 meters into the new street, and the way it runs there.
            var i = m.shapeIndex.coerceIn(0, pts.size - 1)
            var walked = 0.0
            while (i < pts.size - 1 && walked < 20) { walked += Geo.distance(pts[i], pts[i + 1]); i++ }
            val at = pts[i]
            val prev = pts[(i - 1).coerceAtLeast(0)]
            val bearing = if (Geo.distance(prev, at) > 1) Geo.bearing(prev, at) else null
            val area = runCatching { Offline.regionFor(at)?.streetArea(at, 80.0) }.getOrNull() ?: return@map m
            fun norm(s: String) = tidyStreet(s).lowercase().replace(Regex("[^a-z0-9 ]"), "").replace(Regex("\\s+"), " ").trim()
            val wanted = names.map { norm(it) }.toSet()
            val match = area.streetCandidates(at, bearing).firstOrNull { c ->
                c.distance < 25 && (norm(c.way.name) in wanted ||
                    c.way.ref.split(';').map { norm(it) }.any { it.isNotEmpty() && it in wanted })
            } ?: return@map m
            val mapName = match.way.name
            if (mapName.equals(m.street, true)) m
            else m.copy(street = mapName, otherStreets = names.filterNot { it.equals(mapName, true) },
                text = m.text.replace(m.street, mapName), verbalBefore = m.verbalBefore.replace(m.street, mapName))
        }
        return Route(route.points, fixed, route.lengthMeters, route.seconds)
    }

    private fun parse(o: JSONObject): Route {
        val trip = o.getJSONObject("trip")
        val points = ArrayList<LatLon>()
        val maneuvers = ArrayList<Maneuver>()
        val legs = trip.getJSONArray("legs")
        for (l in 0 until legs.length()) {
            val leg = legs.getJSONObject(l)
            val offset = points.size
            points.addAll(decodePolyline6(leg.getString("shape")))
            val ms = leg.getJSONArray("maneuvers")
            for (i in 0 until ms.length()) {
                val m = ms.getJSONObject(i)
                val text = m.optString("instruction")
                val type = m.optInt("type")
                // "Main Street becomes Oak Avenue" is only a name change, not a turn: the stretch before it
                // simply runs on, so "Continue for ..." always leads to a real turn.
                if (type == 7 && maneuvers.isNotEmpty()) continue
                val names = m.optJSONArray("street_names")
                val sign = m.optJSONObject("sign")
                fun signText(key: String) = sign?.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("text")?.takeIf { t -> t.isNotBlank() } } }.orEmpty()
                maneuvers.add(Maneuver(
                    text = text,
                    verbalBefore = m.optString("verbal_pre_transition_instruction").ifBlank { text },
                    verbalAfter = m.optString("verbal_post_transition_instruction"),
                    shapeIndex = offset + m.optInt("begin_shape_index"),
                    lengthMeters = m.optDouble("length", 0.0) * (if (o.optJSONObject("trip")?.optString("units") == "kilometers") 1000.0 else 1609.344),
                    type = type,
                    street = names?.optString(0).orEmpty(),
                    otherStreets = names?.let { a -> (1 until a.length()).map { a.optString(it) } }.orEmpty(),
                    exitNumber = signText("exit_number_elements").firstOrNull().orEmpty(),
                    exitToward = (signText("exit_branch_elements") + signText("exit_toward_elements")).distinct().take(3).joinToString(", "),
                ))
            }
        }
        val summary = trip.getJSONObject("summary")
        val unit = if (trip.optString("units") == "kilometers") 1000.0 else 1609.344
        return Route(points, maneuvers, summary.optDouble("length") * unit, summary.optDouble("time"))
    }

    companion object {
        /** Valhalla's shape encoding: Google polyline format with six decimal places. */
        fun decodePolyline6(s: String): List<LatLon> {
            val out = ArrayList<LatLon>()
            var i = 0; var lat = 0L; var lon = 0L
            while (i < s.length) {
                for (k in 0..1) {
                    var shift = 0; var result = 0L
                    while (true) {
                        val b = s[i++].code - 63
                        result = result or ((b and 0x1f).toLong() shl shift)
                        shift += 5
                        if (b < 0x20) break
                    }
                    val d = if ((result and 1L) != 0L) (result shr 1).inv() else (result shr 1)
                    if (k == 0) lat += d else lon += d
                }
                out.add(LatLon(lat / 1e6, lon / 1e6))
            }
            return out
        }
    }
}
