package com.willwalsh.treker.ui

import com.willwalsh.treker.tr

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.data.Offline
import com.willwalsh.treker.data.RegionInfo
import com.willwalsh.treker.data.Regions
import kotlinx.coroutines.launch

/** Download, update and remove offline maps. Lives on the Settings and help tab. */
@Composable
fun OfflineMapsSection() {
    val app = LocalContext.current.applicationContext as TrekerApp
    // Bumped after a download or delete so the installed list redraws.
    var version by remember { mutableIntStateOf(0) }
    // Fresh each time the page opens, so a map rebuilt since BlindExplorer started shows its Update button.
    LaunchedEffect(Unit) { Regions.loadCatalog(); version++ }

    val catalog = Regions.catalog.value
    val here = app.location.fix.value?.pos
    val installed = remember(version) { Offline.installed }.sortedBy { it.name }
    if (Regions.catalogStatus.value.isNotBlank()) Text(Regions.catalogStatus.value, fontSize = 16.sp)
    if (catalog.isEmpty()) BigButton(tr("Check for maps")) { app.scope.launch { Regions.loadCatalog() } }
    else BigButton(tr("Check for map updates")) {
        app.scope.launch {
            Regions.loadCatalog(); version++
            val n = Regions.catalog.value.count { Regions.hasUpdate(it) }
            app.speaker.say(if (n == 0) tr("Your maps are up to date.") else if (n == 1) tr("A newer map is ready below.") else tr("%1\$s newer maps are ready below.", n), true)
        }
    }
    SwitchRow(tr("Update maps automatically on Wi-Fi"), app.settings.autoUpdateMaps) { app.settings.autoUpdateMaps = it }

    // Your maps first, in alphabetical order: Delete, and Update only when there's a newer map.
    if (installed.isEmpty()) Text(tr("No maps downloaded yet. BlindExplorer needs the map for your area to work."), fontSize = 16.sp)
    for (r in installed) {
        val info = catalog.firstOrNull { it.id == r.id }
        val p = Regions.progress[r.id]
        if (p != null) {
            Text(tr("Updating %1\$s map, %2\$s percent", r.name, (p * 100).toInt()), fontSize = 16.sp, modifier = Modifier.padding(vertical = 4.dp))
            continue
        }
        if (info != null && Regions.hasUpdate(info)) RegionButton(info, false, onDone = { version++ })
        BigButton(tr("Delete %1\$s map", r.name)) {
            app.scope.launch {
                Regions.delete(r.id); version++
                app.speaker.say(tr("Deleted the %1\$s map.", r.name), true)
            }
        }
    }

    // Maps downloading now, any number at once, each with its own progress, wherever they are in the list below.
    for (r in catalog.filter { Regions.progress[it.id] != null && !Regions.isInstalled(it.id) }) {
        Text(tr("Downloading %1\$s, %2\$s percent", r.name, ((Regions.progress[r.id] ?: 0f) * 100).toInt()), fontSize = 16.sp, modifier = Modifier.padding(vertical = 4.dp))
    }

    // Then every other map, by country: each country is one button that expands to its maps, in
    // alphabetical order, and collapses again, so the list never runs to a hundred buttons.
    val ids = installed.map { it.id }.toSet()
    // Map boxes overlap near borders (Virginia's box takes in Washington, D.C.), so only the smallest map
    // around you is marked as covering where you are.
    val yours = here?.let { h -> catalog.filter { it.covers(h) }.minByOrNull { (it.maxLat - it.minLat) * (it.maxLon - it.minLon) } }
    var open by rememberSaveable { mutableStateOf(listOf<String>()) }
    val byCountry = catalog.filter { it.id !in ids }.groupBy { it.group.ifBlank { tr("Other maps") } }.toSortedMap()
    for ((country, maps) in byCountry) {
        val expanded = country in open
        val n = if (maps.size == 1) tr("1 map") else tr("%1\$s maps", maps.size)
        val hint = if (!expanded && maps.any { it.id == yours?.id }) tr(", includes the map for where you are") else ""
        BigButton(if (expanded) tr("Collapse %1\$s", country) else tr("Expand %1\$s, %2\$s%3\$s", country, n, hint), Modifier.padding(vertical = 2.dp)) {
            open = if (expanded) open - country else open + country
            app.speaker.say(if (expanded) "$country collapsed." else tr("%1\$s expanded, %2\$s.", country, n), true)
        }
        if (expanded) {
            // A country with several maps: get them all with one button, each downloading alongside the others.
            val waiting = maps.filter { Regions.progress[it.id] == null }
            if (maps.size > 1 && waiting.size > 1)
                BigButton(tr("Download all %1\$s maps for %2\$s, %3\$s", waiting.size, country, Regions.sizeWords(waiting.sumOf { it.totalSize })),
                    Modifier.padding(vertical = 2.dp)) {
                    app.speaker.say(tr("Downloading %1\$s maps for %2\$s. You can keep using BlindExplorer.", waiting.size, country), true)
                    for (r in waiting) app.scope.launch {
                        try {
                            Regions.download(r)
                            app.speaker.say(tr("The %1\$s map is ready.", r.name), false)
                        } catch (e: Exception) {
                            app.speaker.say(tr("The %1\$s map didn't download: %2\$s", r.name, e.message), false)
                        }
                        version++
                    }
                }
            for (r in maps.sortedBy { it.name }) RegionButton(r, r.id == yours?.id, onDone = { version++ })
        }
    }
}

@Composable
private fun RegionButton(r: RegionInfo, coversYou: Boolean, onDone: () -> Unit) {
    val app = LocalContext.current.applicationContext as TrekerApp
    val p = Regions.progress[r.id]
    val installed = Regions.isInstalled(r.id)
    val label = when {
        p != null -> tr("Downloading %1\$s, %2\$s percent", r.name, (p * 100).toInt())
        installed -> tr("Update %1\$s map, newer map built %2\$s", r.name, r.built)
        else -> tr("Download %1\$s map, %2\$s", r.name, Regions.sizeWords(r.totalSize)) + if (coversYou) tr(", covers where you are") else ""
    }
    BigButton(label, Modifier.padding(vertical = 2.dp)) {
        if (p != null) return@BigButton
        app.speaker.say(if (installed) tr("Updating the %1\$s map. You can keep using BlindExplorer.", r.name) else tr("Downloading the %1\$s map. You can keep using BlindExplorer.", r.name), true)
        app.scope.launch {
            try {
                Regions.download(r)
                app.speaker.say(tr("The %1\$s map is ready.", r.name), true)
            } catch (e: Exception) {
                app.speaker.say(tr("The %1\$s map didn't download: %2\$s", r.name, e.message), true)
            }
            onDone()
        }
    }
}
