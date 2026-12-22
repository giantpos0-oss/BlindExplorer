package com.willwalsh.treker.ui

import com.willwalsh.treker.tr

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.data.Offline
import com.willwalsh.treker.data.Geo
import com.willwalsh.treker.data.Place
import kotlinx.coroutines.launch

@Composable
fun FavoritesScreen() {
    val app = LocalContext.current.applicationContext as TrekerApp
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        BigButton(tr("Save my current location")) {
            val fix = app.location.fix.value
            if (fix == null) { app.speaker.say(tr("No GPS position yet."), true); return@BigButton }
            scope.launch {
                val info = runCatching { Offline.areaInfo(fix.pos) }.getOrNull()
                val name = info?.address ?: info?.street ?: tr("Saved spot %1\$s", app.favorites.items.size + 1)
                app.favorites.add(Place(name, fix.pos, info?.address.orEmpty(), tr("Saved location")))
                app.speaker.say(if (info?.address == null && info?.street == null) tr("Saved this spot to favorites as %1\$s.", name) else tr("Saved %1\$s to favorites.", name), true)
            }
        }
        Heading(tr("Favorites"))
        val here = app.location.fix.value?.pos
        if (app.favorites.items.isEmpty()) Text(tr("No favorites yet. Add places from search results, places nearby, or save where you are."), fontSize = 16.sp)
        // Nearest first, in the order they were when the tab opened (or the list changed), so the list doesn't
        // reshuffle under your screen reader as you walk; the distances themselves keep up.
        val order = remember(app.favorites.items.size, app.favorites.items.toList()) {
            val start = app.location.fix.value?.pos
            app.favorites.items.toList().sortedBy { p -> start?.let { Geo.distance(it, p.pos) } ?: 0.0 }
        }
        order.forEach { p -> PlaceRow(p, here?.let { Geo.distance(it, p.pos) }, app, inFavorites = true) }
        FavoriteCountdown(app)
    }
}


/**
 * Like BlindSquare: while your screen reader stays on a favorite, its distance is spoken as it changes,
 * counting down as you walk towards it. Which favorite your screen reader is on is asked of the screen
 * itself once a second; nothing is spoken without a screen reader, or for the moment it reads the row itself.
 */
@Composable
private fun FavoriteCountdown(app: TrekerApp) {
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(Unit) {
        var lastKey: String? = null
        var lastD = 0.0
        var lastAt = 0L
        var arrivedKey: String? = null
        while (true) {
            kotlinx.coroutines.delay(1000)
            if (!app.settings.favoriteCountdown) { lastKey = null; continue }
            val text = runCatching {
                view.accessibilityNodeProvider?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
                    ?.let { (it.contentDescription ?: it.text)?.toString() }
            }.getOrNull()
            val p = text?.let { t -> app.favorites.items.toList().filter { t == it.name || t.startsWith(it.name + ",") }.maxByOrNull { it.name.length } }
            val f = app.location.fix.value
            if (p == null || f == null) { lastKey = null; continue }
            val key = "${p.name}|${p.pos.lat}|${p.pos.lon}"
            val d = Geo.distance(f.pos, p.pos)
            val now = System.currentTimeMillis()
            // Just arrived on this favorite: the screen reader is reading it, distance included.
            if (key != lastKey) { lastKey = key; lastD = d; lastAt = now; continue }
            if (d <= 10) {
                if (arrivedKey != key) { arrivedKey = key; app.speaker.say(tr("At %1\$s.", p.name), false); lastD = d; lastAt = now }
                continue
            }
            if (d > 20) arrivedKey = null
            // Count down in steps that suit the distance, at most every 3 seconds.
            val step = when { d < 50 -> 3.0; d < 200 -> 10.0; d < 1000 -> 50.0; else -> 200.0 }
            if (Math.abs(d - lastD) >= step && now - lastAt >= 3000) {
                app.speaker.say(Geo.distanceWords(d, app.settings.units), false)
                lastD = d; lastAt = now
            }
        }
    }
}
