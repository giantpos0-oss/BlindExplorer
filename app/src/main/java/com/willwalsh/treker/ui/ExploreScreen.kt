package com.willwalsh.treker.ui

import com.willwalsh.treker.tr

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
        SwitchRow(tr("What's Around wand"), app.whatsAround.running.value) { on ->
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
            Text(tr("There's no offline map for where you are yet."), fontSize = 18.sp)
            BigButton(tr("Get the offline map")) { AppNav.tab.value = Tab.HELP }
        }

        // The beacon: beeps that rise in pitch as you get closer.
        app.beacon.target.value?.let { b ->
            val where by calmText { app.beacon.status.value }
            Heading(tr("Beacon on %1\$s", b.name))
            if (where.isNotBlank()) Text(where, fontSize = 17.sp)
            BigButton(tr("Say where the beacon is")) { app.beacon.tell() }
            BigButton(tr("Stop beacon")) { app.beacon.stop() }
        }

        // Just arrived: a sighted helper for the last few feet.
        val help = s.arrivalHelp
        if (help != com.willwalsh.treker.ArrivalHelp.OFF && com.willwalsh.treker.help.VisualHelp.recentlyArrived())
            BigButton(tr("Call %1\$s", help.label)) { com.willwalsh.treker.help.VisualHelp.open(app, help) }

        BigButton(tr("Where am I")) { scope.launch { app.speaker.say(app.explorer.whereAmI(), true) } }

        // Travel mode, right here rather than in settings: walking or in a vehicle changes how
        // intersections are announced. One button; each tap moves to the next mode and says it.
        var travel by remember { mutableStateOf(s.travelMode) }
        BigButton(tr("Travel mode: %1\$s", travel.label)) {
            val all = com.willwalsh.treker.TravelModeSetting.entries
            travel = all[(all.indexOf(travel) + 1) % all.size]
            s.travelMode = travel
            app.speaker.say(tr("Travel mode: %1\$s.", travel.label), true)
        }
        BigButton(tr("Camera: crosswalk, door and traffic lights")) { AppNav.camera.value = com.willwalsh.treker.camera.CameraMode.CROSSWALK }
        BigButton(tr("Save this spot as a favorite")) {
            val f = app.location.fix.value
            if (f == null) { app.speaker.say(tr("No GPS position yet."), true); return@BigButton }
            val a = app.explorer.area.value
            val name = a?.address ?: app.explorer.street.value ?: tr("Saved spot")
            val place = Place(name, f.pos, address = listOfNotNull(a?.address, a?.city).joinToString(", "), kind = tr("Saved spot"))
            if (app.favorites.add(place)) app.speaker.say(tr("Saved %1\$s to favorites. You can rename it on the Favorites tab.", name), true)
            else app.speaker.say(tr("%1\$s is already in your favorites.", name), true)
        }
        BigButton(tr("Places nearby")) {
            scope.launch {
                try {
                    val list = app.explorer.nearbyPlaces()
                    places = list
                    placesNote = if (list.isEmpty()) tr("No places found nearby.") else tr("%1\$s places nearby, nearest first.", list.size)
                } catch (e: Exception) { places = emptyList(); placesNote = e.message ?: tr("Couldn't get places.") }
                app.speaker.say(placesNote, true)
            }
        }
        BigButton(tr("Report a map problem")) {
            val here = app.location.fix.value?.pos
            if (here == null) app.speaker.say(tr("No GPS position yet."), true)
            else AppNav.report.value = ReportRequest(here, heard = app.explorer.history.firstOrNull())
        }
        places?.let { list ->
            Heading(tr("Places nearby"))
            Text(placesNote, fontSize = 16.sp)
            list.forEach { (p, d) -> PlaceRow(p, d, app) }
        }

        Heading(tr("Announce while moving"))
        for (item in LiveItem.entries) {
            // When a switch is on, it shows the latest information, so a screen reader reads it while moving through them.
            val value = if (s.isOn(item)) liveValue(app, item) else null
            SwitchRow(if (value.isNullOrBlank()) item.label else "${item.label}: $value", s.isOn(item)) { s.set(item, it) }
        }

        Heading(tr("Recent announcements"))
        val history = app.explorer.history
        if (history.isEmpty()) Text(tr("Nothing announced yet."), fontSize = 16.sp)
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
        LiveItem.ZIP -> a?.zip?.toCharArray()?.filter { it != ' ' }?.joinToString(" ")
        LiveItem.STREET -> app.explorer.street.value
        LiveItem.ADDRESS -> a?.address
        LiveItem.INTERSECTIONS -> app.explorer.lastIntersection.value
        LiveItem.PLACES -> app.explorer.lastPlace.value
        LiveItem.TRAFFIC_LIGHTS -> null
        LiveItem.EXITS -> app.explorer.lastExit.value
    }
}
