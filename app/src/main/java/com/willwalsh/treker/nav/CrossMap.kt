package com.willwalsh.treker.nav

import com.willwalsh.treker.data.Geo
import com.willwalsh.treker.data.LatLon
import com.willwalsh.treker.data.Offline
import com.willwalsh.treker.data.RegionDb

/**
 * Where two neighboring maps meet, for routing from one into the other offline.
 *
 * A road that crosses from one map's area into the next is kept whole in both maps, so near the border
 * both maps have the same stretch of road, point for point. A route is made on the first map to a point on
 * such a road, and on the second map from that point on, and the two are joined.
 */
object CrossMap {
    private val MAJOR = setOf("motorway", "trunk", "primary", "secondary", "tertiary")
    private val BIG = setOf("motorway", "trunk", "primary")

    /** Points on roads both maps have, near where the trip crosses from [a] into [b]: the most direct first. */
    fun crossings(a: RegionDb, b: RegionDb, from: LatLon, to: LatLon, walking: Boolean): List<LatLon> {
        val border = borderPoint(a, from, to) ?: return emptyList()
        // Widen the search if no road crosses nearby (a lake or mountains along the border, say).
        val tries: List<Pair<Double, Set<String>?>> =
            if (walking) listOf(3_000.0 to null, 10_000.0 to MAJOR)
            else listOf(25_000.0 to MAJOR, 75_000.0 to BIG)
        for ((radius, kinds) in tries) {
            val dLat = radius / 110_540.0
            val dLon = radius / (111_320.0 * Math.cos(Math.toRadians(border.lat)).coerceAtLeast(0.01))
            val box = doubleArrayOf(border.lat - dLat, border.lon - dLon, border.lat + dLat, border.lon + dLon)
            val inB = runCatching { b.streetPointsInBox(box[0], box[1], box[2], box[3], kinds) }.getOrNull()?.toHashSet() ?: continue
            if (inB.isEmpty()) continue
            val shared = runCatching { a.streetPointsInBox(box[0], box[1], box[2], box[3], kinds) }.getOrNull()
                ?.filter { it in inB }?.distinct()?.map { unpack(it) } ?: continue
            if (shared.isEmpty()) continue
            // The ones that add least to the trip, at least a mile or so apart so they're different crossings.
            val picked = ArrayList<LatLon>()
            for (q in shared.sortedBy { Geo.distance(from, it) + Geo.distance(it, to) }) {
                if (picked.none { Geo.distance(it, q) < 1_500 }) picked.add(q)
                if (picked.size == 4) break
            }
            return picked
        }
        return emptyList()
    }

    /** Where the straight line from [from] to [to] leaves map [a]. */
    private fun borderPoint(a: RegionDb, from: LatLon, to: LatLon): LatLon? {
        fun at(f: Double) = LatLon(from.lat + (to.lat - from.lat) * f, from.lon + (to.lon - from.lon) * f)
        fun onA(f: Double) = runCatching { Offline.regionFor(at(f))?.id == a.id }.getOrDefault(false)
        if (!onA(0.0)) return null
        var lo = 0.0; var hi = 1.0
        repeat(16) {
            val mid = (lo + hi) / 2
            if (onA(mid)) lo = mid else hi = mid
        }
        return at((lo + hi) / 2)
    }

    private fun unpack(k: Long) = LatLon((k shr 32).toInt() / 1e6, k.toInt() / 1e6)
}
