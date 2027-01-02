package com.willwalsh.treker.data

import com.willwalsh.treker.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

/**
 * A place shared to BlindExplorer from another app: Google Maps, Apple Maps, OpenStreetMap, OsmAnd,
 * Organic Maps, WhatsApp locations, a geo: link, or plain coordinates in a message. The name comes from
 * the link or the shared text; the position from the link. A short link, like maps.app.goo.gl, is opened
 * once online just to see where it leads; nothing else is sent anywhere.
 */
object SharedPlace {
    data class Found(val name: String?, val pos: LatLon?, val address: String = "")

    private val pair = """(-?\d{1,2}(?:\.\d+)?)\s*,\s*(-?\d{1,3}(?:\.\d+)?)"""
    private val patterns = listOf(
        Regex("""!3d(-?\d+\.\d+)!4d(-?\d+\.\d+)"""),                           // Google's place pin
        Regex("""[?&](?:q|query|ll|sll|daddr|destination|center|saddr)=(?:loc:)?$pair"""),
        Regex("""@$pair"""),                                                  // Google's map view
        Regex("""^geo:$pair"""),
        Regex("""[?&]mlat=(-?\d+\.\d+)&mlon=(-?\d+\.\d+)"""),                 // openstreetmap.org
        Regex("""#map=\d+/(-?\d+\.\d+)/(-?\d+\.\d+)"""),                      // openstreetmap.org
        Regex("""[?&]lat=(-?\d+\.\d+)&lon=(-?\d+\.\d+)"""),                   // OsmAnd, Organic Maps
        Regex("""[?&]latitude=(-?\d+\.\d+)&longitude=(-?\d+\.\d+)"""),
    )
    private val url = Regex("""(?:https?://|geo:)\S+""")
    private val shortHosts = listOf("maps.app.goo.gl", "goo.gl", "g.co", "maps.apple", "osm.org/go", "omaps.app", "ge0.me", "osmand.net/go")

    private fun ok(lat: Double, lon: Double) = lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)

    /** The position in one link, or null. */
    fun position(link: String): LatLon? {
        val l = runCatching { URLDecoder.decode(link, "UTF-8") }.getOrDefault(link)
        for (p in patterns) {
            val m = p.find(l) ?: continue
            val lat = m.groupValues[1].toDoubleOrNull() ?: continue
            val lon = m.groupValues[2].toDoubleOrNull() ?: continue
            if (ok(lat, lon)) return LatLon(lat, lon)
        }
        return null
    }

    /** The name in one link: Google's /place/Name/, geo:...?q=...(Name), Apple's q=Name, or null. */
    fun name(link: String): String? {
        val l = runCatching { URLDecoder.decode(link.replace("+", "%20"), "UTF-8") }.getOrDefault(link)
        Regex("""/place/([^/@?]+)""").find(l)?.let { return it.groupValues[1].trim() }
        Regex("""\(([^)]+)\)""").find(l)?.let { return it.groupValues[1].trim() }
        Regex("""[?&](?:q|name)=([^&]+)""").find(l)?.groupValues?.get(1)?.trim()?.takeIf { !Regex("^$pair$").matches(it) }?.let { return it }
        return null
    }

    /** Where a short link leads, following its redirects without downloading the page. */
    private fun expand(link: String): String = runCatching {
        var u = link
        repeat(6) {
            val c = (URL(u).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false; connectTimeout = 10_000; readTimeout = 10_000; requestMethod = "GET"
                setRequestProperty("User-Agent", "BlindExplorer/${BuildConfig.VERSION_NAME} (Android)")
            }
            val code = c.responseCode
            val next = c.getHeaderField("Location")
            c.disconnect()
            if (code !in 300..399 || next == null) return@runCatching u
            u = URL(URL(u), next).toString()
            if (position(u) != null) return@runCatching u
        }
        u
    }.getOrDefault(link)

    /** What the shared text points to. Null when it has neither a link nor a name worth searching for. */
    suspend fun read(text: String, subject: String? = null): Found? = withContext(Dispatchers.IO) {
        val t = text.trim()
        if (t.isEmpty()) return@withContext null
        val links = url.findAll(t).map { it.value.trimEnd('.', ',', ')') }.toList()
        // The words around the link: Google Maps shares "Name, address" and then the link.
        val words = url.replace(t, " ").lines().map { it.trim() }.filter { it.isNotEmpty() }
        val titled = subject?.trim()?.takeIf { it.isNotEmpty() && url.find(it) == null }
        var pos: LatLon? = null
        var name: String? = null
        for (l0 in links) {
            val l = if (position(l0) == null && shortHosts.any { l0.contains(it) }) expand(l0) else l0
            pos = pos ?: position(l)
            name = name ?: name(l)
            if (pos != null) break
        }
        // Plain coordinates in a message: "29.7604, -95.3698".
        if (pos == null) Regex(pair).find(t)?.let { m ->
            val lat = m.groupValues[1].toDouble(); val lon = m.groupValues[2].toDouble()
            if (ok(lat, lon) && m.value.contains('.')) pos = LatLon(lat, lon)
        }
        val first = words.firstOrNull()?.takeIf { Regex(pair).find(it) == null }
        name = titled ?: first?.substringBefore(",")?.trim()?.takeIf { it.length in 2..80 } ?: name
        val address = if (first != null && first.contains(",")) first.substringAfter(",").trim() else words.getOrNull(1).orEmpty()
        if (pos == null && name.isNullOrBlank()) return@withContext null
        Found(name, pos, address)
    }
}
