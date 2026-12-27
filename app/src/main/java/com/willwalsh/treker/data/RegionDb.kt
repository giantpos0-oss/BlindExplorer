package com.willwalsh.treker.data

import com.willwalsh.treker.tr

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A place: a business, landmark, address, favorite or search result. */
data class Place(
    val name: String,
    val pos: LatLon,
    val address: String = "",
    val kind: String = "",
    val placeId: String? = null,
    /** Phone number, website and opening hours (OpenStreetMap's opening_hours form), when the map has them. */
    val phone: String = "",
    val website: String = "",
    val hours: String = "",
) {
    val hasContact get() = phone.isNotBlank() || website.isNotBlank() || hours.isNotBlank()

    fun toJson() = JSONObject().put("name", name).put("lat", pos.lat).put("lon", pos.lon)
        .put("address", address).put("kind", kind).put("placeId", placeId ?: "")
        .put("phone", phone).put("website", website).put("hours", hours)

    companion object {
        fun fromJson(o: JSONObject) = Place(
            o.getString("name"), LatLon(o.getDouble("lat"), o.getDouble("lon")),
            o.optString("address"), o.optString("kind"), o.optString("placeId").ifBlank { null },
            o.optString("phone"), o.optString("website"), o.optString("hours"),
        )
    }
}

/** Where a spot is: country down to street address, from the offline map. */
data class AreaInfo(
    val country: String?, val state: String?, val county: String?, val city: String?,
    val neighborhood: String?, val zip: String?, val street: String?, val address: String?,
    /** True when [address] is estimated from the street's house number ranges, not a mapped house. */
    val addressEstimated: Boolean = false,
)

/**
 * One downloaded region's street database (built by tools/build_region.py from OpenStreetMap).
 * Everything is looked up by ~1 km grid cells, so queries stay fast even for a whole state.
 */
class RegionDb(val file: File) {
    val db: SQLiteDatabase = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
    private val meta: Map<String, String> = buildMap {
        db.rawQuery("SELECT key, value FROM meta", null).use { c -> while (c.moveToNext()) put(c.getString(0), c.getString(1)) }
    }
    val id = meta["id"] ?: file.nameWithoutExtension
    val name = meta["name"] ?: id
    private val minLat = meta["minlat"]?.toDoubleOrNull() ?: -90.0
    private val minLon = meta["minlon"]?.toDoubleOrNull() ?: -180.0
    private val maxLat = meta["maxlat"]?.toDoubleOrNull() ?: 90.0
    private val maxLon = meta["maxlon"]?.toDoubleOrNull() ?: 180.0
    val boxSize get() = (maxLat - minLat) * (maxLon - minLon)

    fun covers(p: LatLon) = p.lat in minLat..maxLat && p.lon in minLon..maxLon

    /** Whether this map has any street within [meters] of [p]. */
    fun hasStreetsNear(p: LatLon, meters: Double): Boolean =
        db.rawQuery("SELECT 1 FROM street_cells WHERE cell IN (${cellList(p, meters)}) LIMIT 1", null).use { it.moveToFirst() }

    /** How far the nearest street in this map is from [p], if there's one within [maxMeters]. */
    fun nearestStreetMeters(p: LatLon, maxMeters: Double): Double? {
        if (!hasStreetsNear(p, maxMeters)) return null
        val a = streetArea(p, maxMeters)
        var best = Double.MAX_VALUE
        for (w in a.ways) {
            val pts = w.nodes.mapNotNull { a.nodes[it] }
            if (pts.size == 1) best = minOf(best, Geo.distance(p, pts[0]))
            for (i in 0 until pts.size - 1) best = minOf(best, StreetArea.distanceToSegment(p, pts[i], pts[i + 1]))
        }
        return best.takeIf { it <= maxMeters }
    }

    fun close() = db.close()

    /**
     * Every point of the streets of these [kinds] (all named streets when null) with any part in the box,
     * each packed as latitude and longitude in millionths of a degree, exactly as the map stores them.
     * The same OpenStreetMap point has the same packed value in every map, so two maps share a road where
     * their points match.
     */
    fun streetPointsInBox(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double, kinds: Set<String>?): List<Long> {
        val latLo = ((minLat + 90) / CELL).toLong(); val latHi = ((maxLat + 90) / CELL).toLong()
        val lonLo = ((minLon + 180) / CELL).toLong(); val lonHi = ((maxLon + 180) / CELL).toLong()
        val rows = (latLo..latHi).joinToString(" OR ") { "cell BETWEEN ${it * 100000 + lonLo} AND ${it * 100000 + lonHi}" }
        val kindFilter = kinds?.let { k -> " AND s.kind IN (${k.joinToString(",") { "'$it'" }})" } ?: ""
        val out = ArrayList<Long>()
        db.rawQuery("SELECT s.geom FROM streets s WHERE s.id IN (SELECT DISTINCT street FROM street_cells WHERE $rows)$kindFilter", null).use { c ->
            while (c.moveToNext()) {
                val buf = ByteBuffer.wrap(c.getBlob(0)).order(ByteOrder.LITTLE_ENDIAN)
                while (buf.remaining() >= 12) {
                    val lat = buf.int; val lon = buf.int; buf.int
                    out.add((lat.toLong() shl 32) or (lon.toLong() and 0xffffffffL))
                }
            }
        }
        return out
    }

    companion object {
        const val CELL = 0.01
        fun cellOf(lat: Double, lon: Double): Long = ((lat + 90) / CELL).toLong() * 100000 + ((lon + 180) / CELL).toLong()

        /** Every cell within [meters] of [p]. */
        fun cellsAround(p: LatLon, meters: Double): List<Long> {
            val dLat = meters / 110_540.0
            val dLon = meters / (111_320.0 * Math.cos(Math.toRadians(p.lat)).coerceAtLeast(0.01))
            val latLo = ((p.lat - dLat + 90) / CELL).toLong(); val latHi = ((p.lat + dLat + 90) / CELL).toLong()
            val lonLo = ((p.lon - dLon + 180) / CELL).toLong(); val lonHi = ((p.lon + dLon + 180) / CELL).toLong()
            val out = ArrayList<Long>()
            for (a in latLo..latHi) for (o in lonLo..lonHi) out.add(a * 100000 + o)
            return out
        }
    }

    private fun cellList(p: LatLon, meters: Double) = cellsAround(p, meters).joinToString(",")

    /**
     * Streets around [p]. Junction nodes keep their shared id (0 and up) so streets connect;
     * other nodes get a unique negative id.
     */
    /** Maps built from December 2026 on keep each road's numbers too. */
    private val hasRef by lazy {
        runCatching { db.rawQuery("PRAGMA table_info(streets)", null).use { c -> var f = false; while (c.moveToNext()) if (c.getString(1) == "ref") f = true; f } }.getOrDefault(false)
    }

    fun streetArea(p: LatLon, radius: Double): StreetArea {
        val ways = ArrayList<Way>()
        val nodes = HashMap<Long, LatLon>()
        var synthetic = -1L
        db.rawQuery(
            "SELECT s.id, s.name, s.kind, s.geom, ${if (hasRef) "s.ref" else "''"} FROM streets s WHERE s.id IN (SELECT DISTINCT street FROM street_cells WHERE cell IN (${cellList(p, radius)}))", null,
        ).use { c ->
            while (c.moveToNext()) {
                val blob = c.getBlob(3)
                val buf = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
                val ids = ArrayList<Long>(blob.size / 12)
                while (buf.remaining() >= 12) {
                    val lat = buf.int / 1e6; val lon = buf.int / 1e6; val j = buf.int
                    val id = if (j >= 0) j.toLong() else synthetic--
                    nodes[id] = LatLon(lat, lon)
                    ids.add(id)
                }
                ways.add(Way(c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "", ids, c.getString(4) ?: ""))
            }
        }
        return StreetArea(p, radius, ways, nodes)
    }

    /** Named places within [radius] meters, nearest first. */
    /** Whether the map has a traffic light within [meters] of [p]. Maps built before December 2026 have none. */
    fun hasSignal(p: LatLon, meters: Double = 30.0): Boolean {
        if (!hasSignals) return false
        db.rawQuery("SELECT lat, lon FROM signals WHERE cell IN (${cellList(p, meters)})", null).use { c ->
            while (c.moveToNext()) if (Geo.distance(p, LatLon(c.getDouble(0), c.getDouble(1))) <= meters) return true
        }
        return false
    }

    /** A highway exit: its number, name and where it goes, and the way its ramp leaves. */
    data class Exit(val pos: LatLon, val number: String, val name: String, val destination: String, val bearing: Double)

    private val hasExits by lazy { hasTable("exits") }

    /** Highway exits within [meters] of [p]: maps built from late December 2026 on have them. */
    fun exits(p: LatLon, meters: Double): List<Exit> {
        if (!hasExits) return emptyList()
        val out = ArrayList<Exit>()
        db.rawQuery("SELECT lat, lon, number, name, destination, bearing FROM exits WHERE cell IN (${cellList(p, meters)})", null).use { c ->
            while (c.moveToNext()) {
                val pos = LatLon(c.getDouble(0), c.getDouble(1))
                if (Geo.distance(p, pos) <= meters)
                    out.add(Exit(pos, c.getString(2) ?: "", c.getString(3) ?: "", c.getString(4) ?: "", c.getDouble(5)))
            }
        }
        return out
    }

    /** Maps built from December 2026 on keep phone numbers, websites and opening hours. */
    private val hasContact by lazy {
        runCatching { db.rawQuery("PRAGMA table_info(pois)", null).use { c -> var f = false; while (c.moveToNext()) if (c.getString(1) == "hours") f = true; f } }.getOrDefault(false)
    }
    private val poiCols get() = "id, name, kind, lat, lon, address, osm" + if (hasContact) ", phone, website, hours" else ""

    /** In Germany and Turkey the house number comes after the street, like Leopoldstraße 12. */
    val numberAfterStreet = id.startsWith("de-") || id.startsWith("tr-")

    /** A house address the local way: 1200 Main Street, or Leopoldstraße 12 in Germany. */
    fun house(number: String, street: String): String = if (numberAfterStreet) "$street $number" else "$number $street"

    /** A place's address the local way, whichever order the map has it in. */
    private fun localAddress(a: String?): String {
        val s = a?.trim().orEmpty()
        if (!numberAfterStreet) return s
        val m = Regex("^(\\d+[A-Za-z]?(?:-\\d+[A-Za-z]?)?)\\s+([^,]+)(.*)$").find(s) ?: return s
        return "${m.groupValues[2].trim()} ${m.groupValues[1]}${m.groupValues[3]}"
    }

    private fun placeAt(c: android.database.Cursor) = Place(
        c.getString(1), LatLon(c.getDouble(3), c.getDouble(4)), localAddress(c.getString(5)), c.getString(2) ?: "", placeKey(c.getString(6), c.getLong(0)),
        if (hasContact) c.getString(7) ?: "" else "", if (hasContact) c.getString(8) ?: "" else "", if (hasContact) c.getString(9) ?: "" else "",
    )

    fun pois(p: LatLon, radius: Double): List<Place> {
        val out = ArrayList<Pair<Place, Double>>()
        db.rawQuery("SELECT $poiCols FROM pois WHERE cell IN (${cellList(p, radius)})", null).use { c ->
            while (c.moveToNext()) {
                val place = placeAt(c)
                val d = Geo.distance(p, place.pos)
                if (d <= radius) out.add(place to d)
            }
        }
        return out.sortedBy { it.second }.map { it.first }
    }

    /**
     * The map's own record for [place] (the same name within about 80 meters), for its phone number, website
     * and hours: favorites and places saved before the map had them, or picked from somewhere else.
     */
    fun lookup(place: Place): Place? {
        if (!hasContact) return null
        val key = place.name.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")
        if (key.isEmpty()) return null
        var best: Place? = null; var bestD = 80.0
        db.rawQuery("SELECT $poiCols FROM pois WHERE cell IN (${cellList(place.pos, 80.0)})", null).use { c ->
            while (c.moveToNext()) {
                val p = placeAt(c)
                val d = Geo.distance(place.pos, p.pos)
                if (d < bestD && p.name.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "") == key) { best = p; bestD = d }
            }
        }
        return best
    }

    /** "osm:node/123" when the map knows the OpenStreetMap object, so reports can point at it. */
    private fun placeKey(osm: String?, rowId: Long) = if (!osm.isNullOrBlank()) "osm:$osm" else "treker:$id:$rowId"

    /**
     * The nearest house address within [maxMeters]. An address on the street you're on wins over a
     * slightly closer one around the corner.
     */
    fun nearestAddress(p: LatLon, maxMeters: Double = 50.0, street: String? = null): Triple<String, String?, String?>? {
        var best: Triple<String, String?, String?>? = null
        var bestD = maxMeters
        db.rawQuery("SELECT number, street, city, postcode, lat, lon FROM addresses WHERE cell IN (${cellList(p, maxMeters)})", null).use { c ->
            while (c.moveToNext()) {
                var d = Geo.distance(p, LatLon(c.getDouble(4), c.getDouble(5)))
                // A house on the street you're on wins over a closer one on the next street, like across a back fence.
                if (street != null && !tidyStreet(c.getString(1)).equals(street, ignoreCase = true)) d += 25
                if (d < bestD) {
                    bestD = d
                    best = Triple(house(c.getString(0), tidyStreet(c.getString(1))), c.getString(2)?.ifBlank { null }, c.getString(3)?.ifBlank { null })
                }
            }
        }
        return best
    }

    /** The street of the nearest mapped house within [maxMeters], with no preference for any street. */
    fun nearestAddressStreet(p: LatLon, maxMeters: Double): String? {
        var best: String? = null
        var bestD = maxMeters
        db.rawQuery("SELECT street, lat, lon FROM addresses WHERE cell IN (${cellList(p, maxMeters)})", null).use { c ->
            while (c.moveToNext()) {
                val d = Geo.distance(p, LatLon(c.getDouble(1), c.getDouble(2)))
                if (d < bestD) { bestD = d; best = tidyStreet(c.getString(0)) }
            }
        }
        return best
    }

    private fun hasTable(name: String) = runCatching {
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(name)).use { it.moveToFirst() }
    }.getOrDefault(false)
    private val hasRanges = hasTable("ranges")
    private val hasSignals by lazy { hasTable("signals") }
    private val hasZipCity = hasTable("zip_city")

    /** The city a zip code's mail goes to, for places outside any city's limits. */
    fun mailingCity(zip: String): String? = if (!hasZipCity) null else
        db.rawQuery("SELECT city FROM zip_city WHERE zip = ?", arrayOf(zip.take(5))).use { if (it.moveToFirst()) it.getString(0) else null }

    /** A house number worked out from the Census address ranges: the number, street and zip code. */
    data class Estimate(val number: Int, val street: String, val zip: String?)

    /**
     * Your house number, estimated from where you are along the street and which side of it you're on,
     * using the Census Bureau's house number ranges. [street] is the street BlindExplorer thinks you're on;
     * a range on that street wins over a slightly closer one on another.
     */
    fun estimateAddress(p: LatLon, street: String?, maxMeters: Double = 60.0): Estimate? {
        if (!hasRanges) return null
        var best: Estimate? = null
        var bestScore = Double.MAX_VALUE
        db.rawQuery("SELECT street, lfrom, lto, rfrom, rto, zipl, zipr, geom FROM ranges WHERE id IN (SELECT DISTINCT range FROM range_cells WHERE cell IN (${cellList(p, maxMeters)}))", null).use { c ->
            while (c.moveToNext()) {
                val b = ByteBuffer.wrap(c.getBlob(7)).order(ByteOrder.LITTLE_ENDIAN)
                val pts = ArrayList<LatLon>()
                while (b.remaining() >= 8) pts.add(LatLon(b.int / 1e6, b.int / 1e6))
                if (pts.size < 2) continue
                // Nearest segment, and how far along the whole line that is.
                var total = 0.0
                val lengths = DoubleArray(pts.size - 1) { i -> Geo.distance(pts[i], pts[i + 1]).also { total += it } }
                var segBest = -1; var dBest = Double.MAX_VALUE
                for (i in 0 until pts.size - 1) {
                    val d = StreetArea.distanceToSegment(p, pts[i], pts[i + 1])
                    if (d < dBest) { dBest = d; segBest = i }
                }
                if (dBest > maxMeters || total <= 0) continue
                val name = c.getString(0) ?: continue
                val score = dBest - (if (street != null && name.equals(street, ignoreCase = true)) 25.0 else 0.0)
                if (score >= bestScore) continue
                val a = pts[segBest]; val bb = pts[segBest + 1]
                val t = StreetArea.projectT(p, a, bb)
                val along = (lengths.take(segBest).sum() + t * lengths[segBest]) / total
                // Which side: left or right of the line's direction (flat-earth cross product).
                val k = Math.cos(Math.toRadians(p.lat))
                val cross = (bb.lon - a.lon) * k * (p.lat - a.lat) - (bb.lat - a.lat) * (p.lon - a.lon) * k
                val left = cross > 0
                var from = if (left) c.getIntOrNull(1) else c.getIntOrNull(3)
                var to = if (left) c.getIntOrNull(2) else c.getIntOrNull(4)
                if (from == null || to == null) { from = c.getIntOrNull(if (left) 3 else 1); to = c.getIntOrNull(if (left) 4 else 2) }
                if (from == null || to == null) continue
                var n = Math.round(from + along * (to - from)).toInt()
                if ((n - from) % 2 != 0) n += if (to >= from) 1 else -1 // same odd or even as that side
                val zip = c.getString(if (left) 5 else 6)?.ifBlank { null }
                bestScore = score
                best = Estimate(n, name, zip)
            }
        }
        return best
    }

    private fun android.database.Cursor.getIntOrNull(i: Int): Int? = if (isNull(i)) null else getInt(i)

    /**
     * The bounds (south, west, north, east) of a city, town, neighborhood or county called [name] in this
     * map, the smallest if there are several, for searches like "Home Depot in Newington".
     */
    fun townBounds(name: String): DoubleArray? {
        val n = name.trim()
        if (n.length < 3) return null
        var best: DoubleArray? = null; var bestSize = Double.MAX_VALUE
        db.rawQuery("SELECT level, minlat, minlon, maxlat, maxlon FROM areas WHERE name = ? COLLATE NOCASE OR name LIKE ? COLLATE NOCASE",
            arrayOf(n, "$n %")).use { c ->
            while (c.moveToNext()) {
                if (c.getString(0) in setOf("country", "state", "zip")) continue
                val b = doubleArrayOf(c.getDouble(1), c.getDouble(2), c.getDouble(3), c.getDouble(4))
                val size = (b[2] - b[0]) * (b[3] - b[1])
                if (size < bestSize) { best = b; bestSize = size }
            }
        }
        val key = townKey(n)
        if (best == null && n.length >= 4) {
            // Spelled a little differently, like Elliot or Elliott for Eliot: same letters, doubled ones counted once.
            db.rawQuery("SELECT level, name, minlat, minlon, maxlat, maxlon FROM areas WHERE name LIKE ? COLLATE NOCASE",
                arrayOf(n.take(1) + "%")).use { c ->
                while (c.moveToNext()) {
                    if (c.getString(0) in setOf("country", "state", "zip")) continue
                    if (townKey(c.getString(1) ?: continue) != key) continue
                    val b = doubleArrayOf(c.getDouble(2), c.getDouble(3), c.getDouble(4), c.getDouble(5))
                    val size = (b[2] - b[0]) * (b[3] - b[1])
                    if (size < bestSize) { best = b; bestSize = size }
                }
            }
        }
        if (!hasZipCity || key.length < 3) return best
        // The zip codes whose mail goes to the town. Addresses use the mailing town, which often covers far more
        // than the Census place (Springfield, Michigan), and New England towns like Eliot aren't Census places at all.
        val zips = ArrayList<String>()
        db.rawQuery("SELECT zip, city FROM zip_city WHERE city LIKE ? COLLATE NOCASE", arrayOf(n.take(1) + "%")).use { c ->
            while (c.moveToNext()) if (townKey(c.getString(1) ?: "") == key) zips.add(c.getString(0))
        }
        if (zips.isEmpty()) return best
        db.rawQuery("SELECT MIN(minlat), MIN(minlon), MAX(maxlat), MAX(maxlon) FROM areas WHERE level = 'zip' AND name IN (${zips.joinToString(",") { "?" }})",
            zips.toTypedArray()).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) {
                val z = doubleArrayOf(c.getDouble(0), c.getDouble(1), c.getDouble(2), c.getDouble(3))
                val b = best
                best = if (b == null) z else doubleArrayOf(minOf(b[0], z[0]), minOf(b[1], z[1]), maxOf(b[2], z[2]), maxOf(b[3], z[3]))
            }
        }
        return best
    }

    private fun townKey(s: String): String =
        s.lowercase().filter { it.isLetter() }.replace(Regex("(.)\\1+"), "$1")

    /** Country, state, county, city, neighborhood and zip areas containing [p], smallest wins per level. */
    fun areasAt(p: LatLon): Map<String, String> {
        val found = HashMap<String, Pair<String, Double>>()
        db.rawQuery(
            "SELECT level, name, minlat, minlon, maxlat, maxlon, geom FROM areas WHERE minlat <= ? AND maxlat >= ? AND minlon <= ? AND maxlon >= ?",
            arrayOf(p.lat.toString(), p.lat.toString(), p.lon.toString(), p.lon.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                if (!inside(p, c.getBlob(6))) continue
                val level = c.getString(0)
                val size = (c.getDouble(4) - c.getDouble(2)) * (c.getDouble(5) - c.getDouble(3))
                val prev = found[level]
                if (prev == null || size < prev.second) found[level] = c.getString(1) to size
            }
        }
        return found.mapValues { it.value.first }
    }

    /** Even-odd point-in-polygon over every ring of the packed geometry. */
    private fun inside(p: LatLon, blob: ByteArray): Boolean {
        val b = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        val y = p.lat; val x = p.lon
        var inside = false
        repeat(b.int) {
            val n = b.int
            if (n == 0) return@repeat
            var py = b.int / 1e6; var px = b.int / 1e6
            for (i in 1 until n) {
                val cy = b.int / 1e6; val cx = b.int / 1e6
                if ((cy > y) != (py > y) && x < (px - cx) * (y - cy) / (py - cy) + cx) inside = !inside
                py = cy; px = cx
            }
        }
        return inside
    }

    /**
     * Search by name, address or street. "123 Main St" finds the house; "Main Street" the street;
     * anything else matches place names. Nearest to [near] first.
     */
    fun search(query: String, near: LatLon?): List<Place> {
        val q = query.trim()
        val out = ArrayList<Place>()
        // 123 Main St, or the German way, Leopoldstraße 12.
        val number = Regex("^(\\d+[A-Za-z]?)\\s+(.+)$").find(q)
        val after = if (number == null && numberAfterStreet) Regex("^([^,\\d][^,]*?)\\s+(\\d+[A-Za-z]?)\\s*(,.*)?$").find(q) else null
        if (number != null || after != null) {
            val num = number?.groupValues?.get(1) ?: after!!.groupValues[2]
            val streetPart = (number?.groupValues?.get(2) ?: after!!.groupValues[1]).substringBefore(",").trim()
            val pattern = streetPattern(streetPart)
            db.rawQuery("SELECT number, street, city, postcode, lat, lon FROM addresses WHERE number = ? AND street LIKE ? LIMIT 50",
                arrayOf(num, pattern)).use { c ->
                while (c.moveToNext()) {
                    val line = listOfNotNull(house(c.getString(0), c.getString(1)), c.getString(2)?.ifBlank { null }, c.getString(3)?.ifBlank { null }).joinToString(", ")
                    out.add(Place(house(c.getString(0), c.getString(1)), LatLon(c.getDouble(4), c.getDouble(5)), line, tr("Address")))
                }
            }
            // No mapped house, or none near where we're looking (the same address in another town): estimate it from the Census ranges.
            val noneNear = near != null && out.none { Geo.distance(near, it.pos) < 15000 }
            if (out.isEmpty() || noneNear) num.filter { it.isDigit() }.toIntOrNull()?.let { out.addAll(rangeAddresses(it, pattern, near)) }
            if (out.isEmpty()) {
                // Spelled a little differently, like Ashly Road for Ashley Road: the house on the closest-sounding streets.
                for (name in soundAlikeStreets(streetPart)) {
                    val exact = name
                    db.rawQuery("SELECT number, street, city, postcode, lat, lon FROM addresses WHERE number = ? AND street = ? LIMIT 20",
                        arrayOf(num, name)).use { c ->
                        while (c.moveToNext()) {
                            val line = listOfNotNull(house(c.getString(0), c.getString(1)), c.getString(2)?.ifBlank { null }, c.getString(3)?.ifBlank { null }).joinToString(", ")
                            out.add(Place(house(c.getString(0), c.getString(1)), LatLon(c.getDouble(4), c.getDouble(5)), line, tr("Address")))
                        }
                    }
                    if (out.none { it.name.endsWith(name) }) num.filter { it.isDigit() }.toIntOrNull()?.let { out.addAll(rangeAddresses(it, exact, near)) }
                }
            }
            if (out.isEmpty()) {
                // No exact house: offer the street itself.
                streets(pattern, 10).forEach { out.add(it.copy(kind = tr("Street, house %1\$s not found", num))) }
            }
        }
        // Apostrophes, periods and dashes don't matter: "mcdonalds" finds McDonald's, "walmart" finds Wal-Mart.
        val like = "%" + q.replace("%", "").replace("_", "\\_").replace(Regex("['’.\\-]"), "") + "%"
        val plain = "REPLACE(REPLACE(REPLACE(REPLACE(name, '''', ''), '’', ''), '.', ''), '-', '')"
        // Nearest first, so a chain with hundreds of stores gives you the ones close by.
        val order = if (near != null) {
            val k = Math.cos(Math.toRadians(near.lat)).let { it * it }
            " ORDER BY (lat - ${near.lat}) * (lat - ${near.lat}) + (lon - ${near.lon}) * (lon - ${near.lon}) * $k"
        } else ""
        db.rawQuery("SELECT $poiCols FROM pois WHERE $plain LIKE ? ESCAPE '\\' OR kind LIKE ? ESCAPE '\\'$order LIMIT 400",
            arrayOf(like, like)).use { c ->
            while (c.moveToNext()) out.add(placeAt(c))
        }
        if (number == null) {
            streets(streetPattern(q), 10).forEach { out.add(it) }
            // "Ashley Road" typed as "Ashly Road": the closest-sounding streets.
            if (out.isEmpty()) soundAlikeStreets(q).forEach { name -> streets(name, 1).forEach { out.add(it) } }
        }
        val sorted = if (near != null) out.sortedBy { Geo.distance(near, it.pos) } else out
        return sorted.distinctBy { it.placeId ?: "${it.name}|${it.pos}" }.take(50)
    }

    /**
     * Where house [number] on a street matching [pattern] is, worked out from the Census house number ranges,
     * for streets nobody has mapped house by house.
     */
    private fun rangeAddresses(number: Int, pattern: String, near: LatLon? = null): List<Place> {
        if (!hasRanges) return emptyList()
        val out = ArrayList<Place>()
        val n = number.toString()
        db.rawQuery("SELECT street, lfrom, lto, rfrom, rto, zipl, zipr, geom FROM ranges WHERE street LIKE ? AND " +
            "((MIN(lfrom, lto) <= ? AND MAX(lfrom, lto) >= ?) OR (MIN(rfrom, rto) <= ? AND MAX(rfrom, rto) >= ?)) LIMIT 500",
            arrayOf(pattern, n, n, n, n)).use { c ->
            while (c.moveToNext()) {
                val b = ByteBuffer.wrap(c.getBlob(7)).order(ByteOrder.LITTLE_ENDIAN)
                val pts = ArrayList<LatLon>()
                while (b.remaining() >= 8) pts.add(LatLon(b.int / 1e6, b.int / 1e6))
                if (pts.size < 2) continue
                // The side whose numbers include it, and its share of the way along the line.
                val left = !c.isNull(1) && !c.isNull(2) && number in minOf(c.getInt(1), c.getInt(2))..maxOf(c.getInt(1), c.getInt(2))
                val from = if (left) c.getInt(1) else c.getIntOrNull(3) ?: continue
                val to = if (left) c.getInt(2) else c.getIntOrNull(4) ?: continue
                val t = if (to == from) 0.5 else ((number - from).toDouble() / (to - from)).coerceIn(0.0, 1.0)
                val pos = pointAlong(pts, t)
                val street = c.getString(0) ?: continue
                val zip = (if (left) c.getString(5) else c.getString(6))?.ifBlank { null }
                out.add(Place(house(n, street), pos, listOfNotNull(house(n, street), zip?.let { mailingCity(it) }, zip).joinToString(", "), tr("Address")))
            }
        }
        return out.distinctBy { "${it.name}|${(it.pos.lat * 200).toInt()}|${(it.pos.lon * 200).toInt()}" }
            .sortedBy { p -> near?.let { Geo.distance(it, p.pos) } ?: 0.0 }.take(40)
    }

    private fun pointAlong(pts: List<LatLon>, t: Double): LatLon {
        val lengths = DoubleArray(pts.size - 1) { i -> Geo.distance(pts[i], pts[i + 1]) }
        var want = lengths.sum() * t
        for (i in lengths.indices) {
            if (want <= lengths[i] || i == lengths.size - 1) {
                val f = if (lengths[i] > 0) (want / lengths[i]).coerceIn(0.0, 1.0) else 0.0
                return LatLon(pts[i].lat + (pts[i + 1].lat - pts[i].lat) * f, pts[i].lon + (pts[i + 1].lon - pts[i].lon) * f)
            }
            want -= lengths[i]
        }
        return pts.last()
    }

    /** "Main St" also matches "Main Street": common abbreviations become wildcards. */
    private fun streetPattern(s: String): String {
        val words = s.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }.map { w ->
            when (w.trimEnd('.')) {
                "st", "street" -> "st%"
                "ave", "av", "avenue" -> "av%"
                "rd", "road" -> "r%d"
                "dr", "drive" -> "dr%"
                "blvd", "boulevard" -> "b%l%v%d"
                "ln", "lane" -> "l%n%"
                "ct", "court" -> "c%t"
                "pl", "place" -> "pl%"
                "hwy", "highway" -> "h%w%y"
                "n", "north" -> "n%"
                "s", "south" -> "s%"
                "e", "east" -> "e%"
                "w", "west" -> "w%"
                else -> w
            }
        }
        return words.joinToString(" ") + "%"
    }

    /**
     * Street names that sound like [typed], for the way people spell names they've only heard: Ashly
     * for Ashley, Oakfeld for Oakfield. The street type has to match (Road, Drive) when one is given, and
     * the first letter. Closest first, at most three.
     */
    internal fun soundAlikeStreets(typed: String): List<String> {
        val words = typed.lowercase().split(Regex("[\\s,]+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val type = words.last().trimEnd('.').takeIf { it in STREET_TYPES }
        val core = (if (type != null) words.dropLast(1) else words).joinToString(" ")
        val key = soundKey(core)
        if (key.length < 3) return emptyList()
        val pattern = core.take(1) + "%" + (type?.let { " " + streetPattern(it).trimEnd('%') + "%" } ?: "")
        val seen = HashMap<String, Int>()
        db.rawQuery("SELECT DISTINCT name FROM streets WHERE name LIKE ? LIMIT 20000", arrayOf(pattern)).use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val nw = name.lowercase().split(Regex("\\s+"))
                val nameCore = (if (type != null && nw.size > 1) nw.dropLast(1) else nw).joinToString(" ")
                val d = editDistance(key, soundKey(nameCore))
                if (d <= (if (key.length <= 5) 1 else 2)) seen[name] = d
            }
        }
        return seen.entries.sortedBy { it.value }.take(3).map { it.key }
    }

    private fun streets(pattern: String, limit: Int): List<Place> {
        val out = ArrayList<Place>()
        db.rawQuery("SELECT name, geom FROM streets WHERE name LIKE ? GROUP BY name LIMIT ?", arrayOf(pattern, limit.toString())).use { c ->
            while (c.moveToNext()) {
                val b = ByteBuffer.wrap(c.getBlob(1)).order(ByteOrder.LITTLE_ENDIAN)
                val n = b.remaining() / 12
                b.position((n / 2) * 12)
                val pos = LatLon(b.int / 1e6, b.int / 1e6)
                out.add(Place(c.getString(0), pos, "", tr("Street")))
            }
        }
        return out
    }
}

private val KEEP_CAPS = setOf("FM", "RM", "CR", "SH", "US", "IH", "NE", "NW", "SE", "SW", "II", "III", "IV", "PR", "SR")

/** Address files sometimes shout ("MAIN Street"); a screen reader would spell that out, so say it normally. */
fun tidyStreet(name: String): String {
    val words = name.trim().split(Regex("\\s+"))
    val shouting = words.count { w -> w.length > 1 && w.any { it.isLetter() } && w == w.uppercase() }
    if (shouting * 2 < words.size) return name
    return words.joinToString(" ") { w ->
        if (w.any { it.isDigit() } || w.uppercase() in KEEP_CAPS) w else w.lowercase().replaceFirstChar { it.uppercase() }
    }
}

private val STREET_TYPES = setOf("st", "street", "ave", "av", "avenue", "rd", "road", "dr", "drive", "blvd", "boulevard", "ln", "lane",
    "ct", "court", "pl", "place", "hwy", "highway", "way", "cir", "circle", "trl", "trail", "pkwy", "parkway", "ter", "terrace", "loop")

/** How a name sounds, roughly: letters only, doubled letters once, and endings that sound the same made the same (Ashley, Ashly). */
internal fun soundKey(s: String): String {
    var k = s.lowercase().filter { it.isLetter() || it == ' ' }.replace("ph", "f").replace("ck", "k")
    k = k.split(' ').filter { it.isNotEmpty() }.joinToString(" ") { w -> w.replace(Regex("(ey|ie|ee|i)$"), "y") }
    return k.replace(Regex("(.)\\1+"), "$1")
}

/** Letters to change, add or remove to turn [a] into [b]. */
internal fun editDistance(a: String, b: String): Int {
    if (kotlin.math.abs(a.length - b.length) > 2) return 99
    var prev = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
        val cur = IntArray(b.length + 1); cur[0] = i
        for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        prev = cur
    }
    return prev[b.length]
}
