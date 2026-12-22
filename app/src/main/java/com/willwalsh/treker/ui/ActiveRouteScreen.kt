package com.willwalsh.treker.ui

import com.willwalsh.treker.tr

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willwalsh.treker.LiveItem
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.data.Geo
import com.willwalsh.treker.data.Problem
import kotlinx.coroutines.launch

private const val STEPS = tr("Step-by-step directions")
private const val ANNOUNCE = tr("Announcements while guiding")

/**
 * The first tab while guidance is running: where you're going, the next instruction and the distances,
 * all updating as you move, and every guidance control in one place.
 */
@Composable
fun ActiveRouteScreen() {
    val app = LocalContext.current.applicationContext as TrekerApp
    val g = app.guidance
    val s = app.settings
    val scope = rememberCoroutineScope()
    BackHandler(enabled = AppNav.routePage.value != null) { AppNav.up() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        when (AppNav.routePage.value) {
            STEPS -> {
                if (g.steps.isEmpty()) Text(tr("No more instructions."), fontSize = 17.sp)
                g.steps.forEachIndexed { i, step -> Text("${i + 1}. $step", fontSize = 18.sp, modifier = Modifier.padding(vertical = 6.dp)) }
            }
            ANNOUNCE -> {
                Text(tr("What's announced while you're being guided, in every travel mode. The Explore tab's switches are used when you're not being guided."),
                    fontSize = 16.sp)
                for (item in LiveItem.entries) SwitchRow(item.label, s.isOn(item, guiding = true)) { s.set(item, it, guiding = true) }
            }
            else -> {
                // Live information: these read state that changes with every GPS fix, so they update by themselves.
                // Distances change every second; on screen they change only every 15 seconds or when the
                // words change, like a new turn, so screen readers stay quick while you swipe.
                val dest = g.destination.value?.name.orEmpty()
                Text(tr("%1\$s guidance. To. %2\$s.", g.mode.value?.label ?: "", dest), fontSize = 19.sp, modifier = Modifier.padding(top = 8.dp))
                val next by calmText { g.current.value }
                val remaining by calmText { Geo.distanceWords(g.remaining.value, s.units) }
                val traveled by calmText { Geo.distanceWords(g.traveled.value, s.units) }
                val status by calmText { g.status.value }
                if (next.isNotBlank()) Text(tr("Next: %1\$s", next), fontSize = 19.sp, modifier = Modifier.padding(vertical = 4.dp))
                Text(tr("Remaining: %1\$s.", remaining), fontSize = 17.sp)
                Text(tr("Traveled: %1\$s.", traveled), fontSize = 17.sp)
                if (status.isNotBlank()) Text(status, fontSize = 16.sp, modifier = Modifier.padding(vertical = 4.dp))

                BigButton(tr("Repeat instruction")) { g.repeat() }
                BigButton(tr("Where am I")) { scope.launch { app.speaker.say(app.explorer.whereAmI(), true) } }
                BigButton(tr("Recalculate route")) { g.recalculate() }
                // Near the end, the camera opens ready to find the door; otherwise on crosswalks.
                BigButton(tr("Camera")) {
                    AppNav.camera.value = if (g.remaining.value < 100) com.willwalsh.treker.camera.CameraMode.DOOR
                        else com.willwalsh.treker.camera.CameraMode.CROSSWALK
                }
                if (s.arrivalHelp != com.willwalsh.treker.ArrivalHelp.OFF)
                    BigButton(tr("Call %1\$s", s.arrivalHelp.label)) { com.willwalsh.treker.help.VisualHelp.open(app, s.arrivalHelp) }
                g.destination.value?.let { d ->
                    if (app.beacon.target.value == null) BigButton(tr("Beacon on destination")) { app.beacon.start(d) }
                    else BigButton(tr("Stop beacon")) { app.beacon.stop() }
                }
                BigButton(STEPS) { AppNav.routePage.value = STEPS }
                BigButton(ANNOUNCE) { AppNav.routePage.value = ANNOUNCE }
                BigButton(tr("Report a route problem")) {
                    app.location.fix.value?.pos?.let {
                        AppNav.report.value = ReportRequest(it, heard = g.current.value, problem = Problem.ROUTE)
                    }
                }
                BigButton(tr("Stop guidance")) { g.stop() }
            }
        }
    }
}
