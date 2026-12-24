package com.willwalsh.treker.ui

import com.willwalsh.treker.tr

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.data.Offline
import com.willwalsh.treker.data.RegionInfo
import com.willwalsh.treker.data.Regions
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * With no maps downloaded, BlindExplorer finds where you are as soon as it starts and asks whether to
 * download the map for there. Asked once each time BlindExplorer starts, until a map is downloaded.
 */
object FirstMap {
    /** Already checked since BlindExplorer started. */
    private var checked = false
    val offer = mutableStateOf<RegionInfo?>(null)

    /** The smallest published map around [p]: boxes overlap near borders. */
    fun mapFor(catalog: List<RegionInfo>, p: com.willwalsh.treker.data.LatLon) =
        catalog.filter { it.covers(p) }.minByOrNull { (it.maxLat - it.minLat) * (it.maxLon - it.minLon) }

    suspend fun check(app: TrekerApp) {
        if (checked) return
        checked = true
        if (Offline.installed.isNotEmpty() || Regions.progress.isNotEmpty()) return
        // A first GPS fix can take a while indoors; give it two minutes.
        val here = withTimeoutOrNull(120_000) { app.location.fix.filterNotNull().first() }?.pos ?: return
        val catalog = Regions.catalog.value.ifEmpty { Regions.loadCatalog() }
        if (catalog.isEmpty() || Offline.installed.isNotEmpty() || Regions.progress.isNotEmpty()) return
        val map = mapFor(catalog, here)
        if (map == null) app.speaker.say(tr("There's no map for your current location yet. You can see every map in Settings and help, Offline maps."), true)
        else offer.value = map
    }
}

@Composable
fun FirstMapPrompt() {
    val app = LocalContext.current.applicationContext as TrekerApp
    LaunchedEffect(Unit) { FirstMap.check(app) }
    val map = FirstMap.offer.value ?: return
    val close = { FirstMap.offer.value = null }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr("No map yet"), modifier = Modifier.semantics { heading() }) },
        text = {
            Text(tr("Do you want to download the map for your current location, %1\$s? It's %2\$s.", map.name, Regions.sizeWords(map.totalSize)), fontSize = 18.sp)
        },
        confirmButton = {
            TextButton(onClick = {
                close()
                app.speaker.say(tr("Downloading the %1\$s map. You can keep using BlindExplorer.", map.name), true)
                app.scope.launch {
                    try {
                        Regions.download(map)
                        app.speaker.say(tr("The %1\$s map is ready.", map.name), true)
                    } catch (e: Exception) {
                        app.speaker.say(tr("The %1\$s map didn't download: %2\$s", map.name, e.message), true)
                    }
                }
            }) { Text(tr("Yes"), fontSize = 18.sp) }
        },
        dismissButton = {
            TextButton(onClick = {
                close()
                app.speaker.say(tr("You can download maps any time in Settings and help, Offline maps."), true)
            }) { Text(tr("No"), fontSize = 18.sp) }
        },
    )
}
