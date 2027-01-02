package com.willwalsh.treker.nav

import com.willwalsh.treker.tr

import com.willwalsh.treker.BuildConfig
import com.willwalsh.treker.data.LatLon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A stop along a transit ride. */
data class Stop(val name: String, val pos: LatLon)

/** One part of a transit trip: a walk, or a ride on one bus or train. */
class TransitLeg(
    val walking: Boolean,
    val from: Stop,
    val to: Stop,
    val instruction: String,
    val lineName: String = "",
    /** Stops the vehicle calls at between boarding and getting off. */
    val between: List<Stop> = emptyList(),
) {
    var boarded = false
    var stopsPassed = 0
    var warned = false
}

class TransitTrip(val legs: List<TransitLeg>, val summary: String) { var index = 0 }

/**
 * Public transit trips from Transitous (transitous.org), a free community service built on
 * open timetables (GTFS) and OpenStreetMap. Needs internet; walking parts are guided offline.
 */
object Transit {
    private const val BASE = "https://api.transitous.org/api"
    private val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    /**
     * A trip by bus or train with walking at each end, as long as [walkMinutes] at most: walk to the stop,
     * ride, and walk the rest of the way, each walking part guided turn by turn.
     */
    suspend fun plan(from: LatLon, to: LatLon, units: com.willwalsh.treker.Units, walkMinutes: Int = 15): TransitTrip? = withContext(Dispatchers.IO) {
        val walk = walkMinutes.coerceIn(5, 60) * 60
        val q = "fromPlace=${place(from)}&toPlace=${place(to)}&detailedTransfers=false&maxItineraries=3&maxPreTransitTime=$walk&maxPostTransitTime=$walk"
        val json = try {
            try { get("$BASE/v6/plan?$q") } catch (e: NotFound) { get("$BASE/v5/plan?$q") }
        } catch (e: BadRequest) {
            // Refused as asked: try once more with only where from and where to, the service's own defaults for the rest.
            try { get("$BASE/v6/plan?fromPlace=${place(from)}&toPlace=${place(to)}") }
            catch (e2: BadRequest) { throw Exception(tr("Public transit trips aren't available here yet. Transitous, the free service BlindExplorer uses for them, may not have bus and train timetables for this area. Choose Pedestrian or Motorized instead.")) }
        }
        val its = json.optJSONArray("itineraries") ?: return@withContext null
        // The first itinerary that actually uses transit; otherwise the first one (walking only).
        var chosen: JSONObject? = null
        for (i in 0 until its.length()) {
            val itin = its.getJSONObject(i)
            val legs = itin.getJSONArray("legs")
            if ((0 until legs.length()).any { n -> legs.getJSONObject(n).optString("mode") != "WALK" }) { chosen = itin; break }
        }
        chosen = chosen ?: its.optJSONObject(0) ?: return@withContext null
        parse(chosen, units)
    }

    private fun parse(itin: JSONObject, units: com.willwalsh.treker.Units): TransitTrip {
        val legs = itin.getJSONArray("legs")
        val out = ArrayList<TransitLeg>()
        for (i in 0 until legs.length()) {
            val l = legs.getJSONObject(i)
            val mode = l.optString("mode")
            val from = stop(l.getJSONObject("from"))
            val to = stop(l.getJSONObject("to"))
            if (mode == "WALK") {
                val meters = l.optDouble("distance", Double.NaN)
                val dist = if (meters.isNaN()) "" else ", " + com.willwalsh.treker.data.Geo.distanceWords(meters, units)
                out.add(TransitLeg(true, from, to, tr("Walk to %1\$s%2\$s.", to.name, dist)))
            } else {
                val vehicle = when (mode) {
                    "BUS", "COACH" -> "bus"
                    "TRAM" -> "streetcar"
                    "SUBWAY", "METRO" -> "subway"
                    "FERRY" -> "ferry"
                    "RAIL", "REGIONAL_RAIL", "SUBURBAN", "REGIONAL_FAST_RAIL", "HIGHSPEED_RAIL", "LONG_DISTANCE", "NIGHT_RAIL" -> "train"
                    else -> "transit"
                }
                val short = l.optString("routeShortName").ifBlank { l.optString("displayName") }.ifBlank { l.optString("routeLongName") }
                val lineName = "$vehicle $short".trim()
                val headsign = l.optString("headsign")
                val between = l.optJSONArray("intermediateStops")?.let { arr -> List(arr.length()) { k -> stop(arr.getJSONObject(k)) } } ?: emptyList()
                val departs = time(l.optString("startTime"))
                val track = l.getJSONObject("from").optString("track")
                val text = buildString {
                    append(tr("At %1\$s, take the %2\$s", from.name, lineName))
                    if (headsign.isNotBlank()) append(" toward $headsign")
                    if (departs != null) append(tr(", leaving at %1\$s", departs))
                    if (track.isNotBlank()) append(tr(" from track %1\$s", track))
                    val rides = between.size + 1
                    append(tr(". Ride %1\$s and get off at %2\$s.", if (rides == 1) tr("1 stop") else tr("%1\$s stops", rides), to.name))
                }
                out.add(TransitLeg(false, from, to, text, lineName, between))
            }
        }
        val minutes = itin.optLong("duration") / 60
        val rides = out.count { leg -> !leg.walking }
        val transfers = itin.optInt("transfers", 0)
        val summary = buildString {
            append("about ${if (minutes >= 60) "${minutes / 60} hours ${minutes % 60} minutes" else "$minutes minutes"}")
            append(if (rides == 0) tr(", walking only.") else if (rides == 1) tr(", 1 ride.") else tr(", %1\$s rides with %2\$s transfers.", rides, transfers))
            time(itin.optString("endTime"))?.let { t -> append(tr(" Arriving at %1\$s.", t)) }
        }
        return TransitTrip(out, summary)
    }

    private fun stop(o: JSONObject) = Stop(o.optString("name").ifBlank { tr("the stop") }, LatLon(o.getDouble("lat"), o.getDouble("lon")))

    private fun time(iso: String): String? = runCatching {
        OffsetDateTime.parse(iso).atZoneSameInstant(java.time.ZoneId.systemDefault()).format(clock)
    }.getOrNull()

    private class NotFound : Exception()
    private class BadRequest : Exception()

    /** "6.927100,79.861200": always plain decimals, never 1.0E-4. */
    private fun place(p: LatLon) = String.format(Locale.US, "%.6f,%.6f", p.lat, p.lon)

    private fun get(url: String): JSONObject {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000
            // Transitous asks every app to identify itself with a way to reach the developer.
            setRequestProperty("User-Agent", "BlindExplorer/${BuildConfig.VERSION_NAME} (Android; https://github.com/giantpos0-oss/BlindExplorer)")
        }
        val code = c.responseCode
        if (code == 404) throw NotFound()
        if (code == 400) {
            val why = runCatching { c.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull().orEmpty().take(300)
            com.willwalsh.treker.diag.AppLog.i("Transit", "Refused (400): $why")
            throw BadRequest()
        }
        if (code !in 200..299) throw Exception(tr("The transit service didn't answer (error %1\$s). Try again in a moment.", code))
        return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
    }
}
