package com.willwalsh.treker.ui

import com.willwalsh.treker.data.Geo
import com.willwalsh.treker.data.LatLon
import com.willwalsh.treker.data.NoMapForHere
import com.willwalsh.treker.data.Offline
import com.willwalsh.treker.data.OnlineLookup
import com.willwalsh.treker.data.Place
import com.willwalsh.treker.data.Regions
import com.willwalsh.treker.tr

/**
 * Search your downloaded maps, and when they find nothing, look the address or place up online: then it's
 * found on your maps in the map's own words (Ashley Road for Ashly Road), or, when it's on a map you haven't
 * downloaded, you're asked whether to download that map.
 */
object FindAnywhere {
    /** What was found, and what to say instead of the usual count when nothing was. */
    data class Result(val places: List<Place>, val note: String?)

    suspend fun search(q: String, here: LatLon?, onLookingOnline: () -> Unit = {}): Result {
        val list = try { Offline.search(q, here) } catch (e: NoMapForHere) { emptyList() }
        if (list.isNotEmpty()) return Result(list, null)
        onLookingOnline()
        val found = OnlineLookup.find(q, here) ?: return Result(emptyList(), null)
        if (Offline.regionFor(found.pos) != null) {
            val words = listOfNotNull(found.number, found.street).joinToString(" ").ifBlank { found.label }
            val again = runCatching { Offline.search(words, found.pos) }.getOrDefault(emptyList())
                .filter { Geo.distance(found.pos, it.pos) < 2000 }
            return Result(again.ifEmpty { listOf(Place(found.label, found.pos, found.label, tr("Address"))) }, null)
        }
        val catalog = Regions.catalog.value.ifEmpty { Regions.loadCatalog() }
        val map = FirstMap.mapFor(catalog, found.pos)
            ?: return Result(emptyList(), tr("%1\$s isn't on any BlindExplorer map yet.", found.label))
        if (Regions.progress[map.id] == null) FirstMap.offer.value = FirstMap.Offer(map,
            tr("%1\$s is on the %2\$s map, which you haven't downloaded. Do you want to download it? It's %3\$s.", found.label, map.name, Regions.sizeWords(map.totalSize)),
            tr("The %1\$s map is ready. Search again to find %2\$s.", map.name, found.label))
        return Result(emptyList(), tr("%1\$s is on the %2\$s map, which you haven't downloaded.", found.label, map.name))
    }
}
