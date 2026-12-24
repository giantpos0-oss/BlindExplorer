package com.willwalsh.treker.data

import com.willwalsh.treker.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Where an address or place is, looked up online, for when nothing on your downloaded maps matches. It uses
 * Photon, an OpenStreetMap search run by Komoot: only the words you typed (and roughly where you are, so
 * nearby matches come first) are sent, and only when your maps found nothing.
 */
object OnlineLookup {
    data class Found(val label: String, val pos: LatLon, val street: String?, val number: String?, val city: String?)

    suspend fun find(query: String, near: LatLon?): Found? = withContext(Dispatchers.IO) {
        runCatching {
            val bias = near?.let { "&lat=${"%.3f".format(java.util.Locale.US, it.lat)}&lon=${"%.3f".format(java.util.Locale.US, it.lon)}" } ?: ""
            val c = URL("https://photon.komoot.io/api/?q=${URLEncoder.encode(query, "UTF-8")}&limit=1&lang=en$bias").openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 8000
            c.setRequestProperty("User-Agent", "BlindExplorer/${BuildConfig.VERSION_NAME} (Android GPS for blind people; https://github.com/giantpos0-oss/BlindExplorer)")
            val body = c.inputStream.bufferedReader().use { it.readText() }
            val f = JSONObject(body).getJSONArray("features").optJSONObject(0) ?: return@runCatching null
            val xy = f.getJSONObject("geometry").getJSONArray("coordinates")
            val p = f.getJSONObject("properties")
            fun s(k: String) = p.optString(k).ifBlank { null }
            val number = s("housenumber")
            val street = s("street") ?: if (number == null) null else s("name")
            val city = s("city") ?: s("town") ?: s("village") ?: s("county")
            val first = when {
                number != null && street != null -> "$number $street"
                else -> s("name") ?: street
            } ?: return@runCatching null
            val label = listOfNotNull(first, city?.takeIf { it != first }, s("state")).joinToString(", ")
            Found(label, LatLon(xy.getDouble(1), xy.getDouble(0)), street, number, city)
        }.getOrNull()
    }
}
