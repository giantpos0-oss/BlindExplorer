package com.willwalsh.treker.nav

import com.willwalsh.treker.tr

import com.willwalsh.treker.TravelModeSetting
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.data.Geo
import com.willwalsh.treker.data.LatLon
import com.willwalsh.treker.data.Place
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * How far a place really is: along the roads by car, or along paths on foot, from the offline routes, the
 * same way guidance would go. Straight-line distance can be far shorter, around a lake or to the
 * nearest bridge, so lists show this once it's worked out. One at a time, and remembered for a while.
 */
object RoadDistance {
    private val lock = Mutex()
    private class Entry(val meters: Double?, val from: LatLon, val at: Long)
    private val cache = HashMap<String, Entry>()

    /** Whether distances are by car: your travel mode, or in Automatic, whether you're in a vehicle now. */
    fun driving(app: TrekerApp) = when (app.settings.travelMode) {
        TravelModeSetting.MOTORIZED -> true
        TravelModeSetting.PEDESTRIAN -> false
        else -> app.explorer.inVehicle()
    }

    /** The route distance to [p] in meters, or null if there's no route (or no position yet). */
    suspend fun of(app: TrekerApp, p: Place): Double? {
        val here = app.location.fix.value?.pos ?: return null
        val car = driving(app)
        if (Geo.distance(here, p.pos) > 400_000) return null
        val key = "${if (car) "c" else "w"}:${p.name}:${"%.5f".format(p.pos.lat)}:${"%.5f".format(p.pos.lon)}"
        lock.withLock {
            cache[key]?.let { e ->
                // Still good if you haven't moved much, and it's from the last ten minutes.
                if (Geo.distance(e.from, here) < 200 && System.currentTimeMillis() - e.at < 600_000) return e.meters
            }
            val meters = runCatching { app.guidance.router.route(here, p.pos, !car, app.settings, online = false, acrossMaps = false).lengthMeters }.getOrNull()
            cache[key] = Entry(meters, here, System.currentTimeMillis())
            if (cache.size > 500) cache.clear()
            return meters
        }
    }

    /** "12 miles by road", "1.2 miles walking", or the straight line while it isn't known. */
    fun words(app: TrekerApp, road: Double?, straight: Double?): String? {
        val u = app.settings.units
        return when {
            road != null -> Geo.distanceWords(road, u) + if (driving(app)) tr(" by road") else " walking"
            straight != null -> Geo.distanceWords(straight, u) + tr(" in a straight line")
            else -> null
        }
    }
}
