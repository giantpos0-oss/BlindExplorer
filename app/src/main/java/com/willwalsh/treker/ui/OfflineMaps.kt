package com.willwalsh.treker.ui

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
    if (catalog.isEmpty()) BigButton("Check for maps") { app.scope.launch { Regions.loadCatalog() } }
    else BigButton("Check for map updates") {
        app.scope.launch {
            Regions.loadCatalog(); version++
            val n = Regions.catalog.value.count { Regions.hasUpdate(it) }
            app.speaker.say(if (n == 0) "Your maps are up to date." else if (n == 1) "A newer map is ready below." else "$n newer maps are ready below.", true)
        }
    }
    SwitchRow("Update maps automatically on Wi-Fi", app.settings.autoUpdateMaps) { app.settings.autoUpdateMaps = it }

    // Your maps first, in alphabetical order: Delete, and Update only when there's a newer map.
    if (installed.isEmpty()) Text("No maps downloaded yet. BlindExplorer needs the map for your area to work.", fontSize = 16.sp)
    for (r in installed) {
        val info = catalog.firstOrNull { it.id == r.id }
        val p = Regions.progress[r.id]
        if (p != null) {
            Text("Updating ${r.name} map, ${(p * 100).toInt()} percent", fontSize = 16.sp, modifier = Modifier.padding(vertical = 4.dp))
            continue
        }
        if (info != null && Regions.hasUpdate(info)) RegionButton(info, false, onDone = { version++ })
        BigButton("Delete ${r.name} map") {
            app.scope.launch {
                Regions.delete(r.id); version++
                app.speaker.say("Deleted the ${r.name} map.", true)
            }
        }
    }

    // Then every other map, by country: each country is one button that expands to its maps, in
    // alphabetical order, and collapses again, so the list never runs to a hundred buttons.
    val ids = installed.map { it.id }.toSet()
    // Map boxes overlap near borders (Virginia's box takes in Washington, D.C.), so only the smallest map
    // around you is marked as covering where you are.
    val yours = here?.let { h -> catalog.filter { it.covers(h) }.minByOrNull { (it.maxLat - it.minLat) * (it.maxLon - it.minLon) } }
    var open by rememberSaveable { mutableStateOf(listOf<String>()) }
    val byCountry = catalog.filter { it.id !in ids }.groupBy { it.group.ifBlank { "Other maps" } }.toSortedMap()
    for ((country, maps) in byCountry) {
        val expanded = country in open
        val n = if (maps.size == 1) "1 map" else "${maps.size} maps"
        val hint = if (!expanded && maps.any { it.id == yours?.id }) ", includes the map for where you are" else ""
        BigButton(if (expanded) "Collapse $country" else "Expand $country, $n$hint", Modifier.padding(vertical = 2.dp)) {
            open = if (expanded) open - country else open + country
            app.speaker.say(if (expanded) "$country collapsed." else "$country expanded, $n.", true)
        }
        if (expanded) for (r in maps.sortedBy { it.name }) RegionButton(r, r.id == yours?.id, onDone = { version++ })
    }
}

@Composable
private fun RegionButton(r: RegionInfo, coversYou: Boolean, onDone: () -> Unit) {
    val app = LocalContext.current.applicationContext as TrekerApp
    val p = Regions.progress[r.id]
    val installed = Regions.isInstalled(r.id)
    val label = when {
        p != null -> "Downloading ${r.name}, ${(p * 100).toInt()} percent"
        installed -> "Update ${r.name} map, newer map built ${r.built}"
        else -> "Download ${r.name} map, ${Regions.sizeWords(r.totalSize)}" + if (coversYou) ", covers where you are" else ""
    }
    BigButton(label, Modifier.padding(vertical = 2.dp)) {
        if (p != null) return@BigButton
        app.speaker.say((if (installed) "Updating" else "Downloading") + " the ${r.name} map. You can keep using BlindExplorer.", true)
        app.scope.launch {
            try {
                Regions.download(r)
                app.speaker.say("The ${r.name} map is ready.", true)
            } catch (e: Exception) {
                app.speaker.say("The ${r.name} map didn't download: ${e.message}", true)
            }
            onDone()
        }
    }
}
