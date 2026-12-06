package com.willwalsh.treker.ui

import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willwalsh.treker.LiveItem
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.data.Offline
import com.willwalsh.treker.data.Place
import kotlinx.coroutines.launch

@Composable
fun ExploreScreen() {
    val app = LocalContext.current.applicationContext as TrekerApp
    val s = app.settings
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var places by remember { mutableStateOf<List<Pair<Place, Double>>?>(null) }
    var placesNote by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        // What's Around wand is the very first thing on the screen.
        SwitchRow("What's Around wand", app.whatsAround.running.value) { on ->
            s.whatsAround = on
            if (on) app.whatsAround.start() else app.whatsAround.stop()
        }
        // Voice control, right under the wand: say "wake up", then a command.
        VoiceControlSwitch()
        val pointing = app.whatsAround.pointingAt.value
        if (pointing.isNotBlank()) Text(pointing, fontSize = 18.sp, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })

        val exploreStatus by calmText { app.explorer.status.value }
        Text(exploreStatus, fontSize = 16.sp, modifier = Modifier.padding(vertical = 4.dp))
        val fix = app.location.fix.value
        if (fix != null && !Offline.hasMapFor(fix.pos)) {
            Text("There's no offline map for where you are yet.", fontSize = 18.sp)
            BigButton("Get the offline map") { AppNav.tab.value = Tab.HELP }
        }

        // The beacon: beeps that rise in pitch as you get closer.
        app.beacon.target.value?.let { b ->
            val where by calmText { app.beacon.status.value }
            Heading("Beacon on ${b.name}")
            if (where.isNotBlank()) Text(where, fontSize = 17.sp)
            BigButton("Say where the beacon is") { app.beacon.tell() }
            BigButton("Stop beacon") { app.beacon.stop() }
        }

        // Just arrived: a sighted helper for the last few feet.
        val help = s.arrivalHelp
        if (help != com.willwalsh.treker.ArrivalHelp.OFF && com.willwalsh.treker.help.VisualHelp.recentlyArrived())
            BigButton("Call ${help.label}") { com.willwalsh.treker.help.VisualHelp.open(app, help) }

        BigButton("Where am I") { scope.launch { app.speaker.say(app.explorer.whereAmI(), true) } }

        // Travel mode, right here rather than in settings: walking or in a vehicle changes how
        // intersections are announced. A radio group, one choice selected.
        var travel by remember { mutableStateOf(s.travelMode) }
        Text("Travel mode", fontSize = 18.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            modifier = Modifier.padding(top = 10.dp).semantics { heading() })
        Column(Modifier.selectableGroup()) {
            for (m in com.willwalsh.treker.TravelModeSetting.entries) {
                androidx.compose.foundation.layout.Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .selectable(selected = travel == m, role = androidx.compose.ui.semantics.Role.RadioButton) {
                            travel = m; s.travelMode = m
                        },
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.RadioButton(selected = travel == m, onClick = null)
                    Text(m.label, fontSize = 18.sp, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
        BigButton("Camera: crosswalk, door and traffic lights") { AppNav.camera.value = com.willwalsh.treker.camera.CameraMode.CROSSWALK }
        BigButton("Save this spot as a favorite") {
            val f = app.location.fix.value
            if (f == null) { app.speaker.say("No GPS position yet.", true); return@BigButton }
            val a = app.explorer.area.value
            val name = a?.address ?: app.explorer.street.value ?: "Saved spot"
            val place = Place(name, f.pos, address = listOfNotNull(a?.address, a?.city).joinToString(", "), kind = "Saved spot")
            if (app.favorites.add(place)) app.speaker.say("Saved $name to favorites. You can rename it on the Favorites tab.", true)
            else app.speaker.say("$name is already in your favorites.", true)
        }
        BigButton("Places nearby") {
            scope.launch {
                try {
                    val list = app.explorer.nearbyPlaces()
                    places = list
                    placesNote = if (list.isEmpty()) "No places found nearby." else "${list.size} places nearby, nearest first."
                } catch (e: Exception) { places = emptyList(); placesNote = e.message ?: "Couldn't get places." }
                app.speaker.say(placesNote, true)
            }
        }
        BigButton("Report a map problem") {
            val here = app.location.fix.value?.pos
            if (here == null) app.speaker.say("No GPS position yet.", true)
            else AppNav.report.value = ReportRequest(here, heard = app.explorer.history.firstOrNull())
        }
        places?.let { list ->
            Heading("Places nearby")
            Text(placesNote, fontSize = 16.sp)
            list.forEach { (p, d) -> PlaceRow(p, d, app) }
        }

        Heading("Announce while moving")
        for (item in LiveItem.entries) {
            // When a switch is on, it shows the latest information, so a screen reader reads it while moving through them.
            val value = if (s.isOn(item)) liveValue(app, item) else null
            SwitchRow(if (value.isNullOrBlank()) item.label else "${item.label}: $value", s.isOn(item)) { s.set(item, it) }
        }

        Heading("Recent announcements")
        val history = app.explorer.history
        if (history.isEmpty()) Text("Nothing announced yet.", fontSize = 16.sp)
        history.take(15).forEach { Text(it, fontSize = 16.sp, modifier = Modifier.padding(vertical = 4.dp)) }
    }
}

/** The latest value for one live exploration item, or null if there isn't one yet. */
fun liveValue(app: TrekerApp, item: LiveItem): String? {
    val a = app.explorer.area.value
    return when (item) {
        LiveItem.COUNTRY -> a?.country
        LiveItem.STATE -> a?.state
        LiveItem.COUNTY -> a?.county
        LiveItem.CITY -> a?.city
        LiveItem.NEIGHBORHOOD -> a?.neighborhood
        // Digits spaced out so it's read as a zip code, not a number.
        LiveItem.ZIP -> a?.zip?.toCharArray()?.joinToString(" ")
        LiveItem.STREET -> app.explorer.street.value
        LiveItem.ADDRESS -> a?.address
        LiveItem.INTERSECTIONS -> app.explorer.lastIntersection.value
        LiveItem.PLACES -> app.explorer.lastPlace.value
        LiveItem.TRAFFIC_LIGHTS -> null
    }
}
