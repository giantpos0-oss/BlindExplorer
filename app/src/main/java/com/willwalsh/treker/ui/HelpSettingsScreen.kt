package com.willwalsh.treker.ui

import com.willwalsh.treker.tr

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willwalsh.treker.AnnounceDistance
import com.willwalsh.treker.ArrivalDistance
import com.willwalsh.treker.GpsAccuracy
import com.willwalsh.treker.BuildConfig
import com.willwalsh.treker.DirectionStyle
import com.willwalsh.treker.LiveItem
import com.willwalsh.treker.RouteType
import com.willwalsh.treker.ShakeStrength
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.Units
import com.willwalsh.treker.Verbosity
import com.willwalsh.treker.data.Geo
import java.util.Locale

private typealias Page = SettingsPage

private const val REPO = "https://github.com/giantpos0-oss/BlindExplorer/blob/main/docs"

@Composable
fun HelpSettingsScreen() {
    val context = LocalContext.current
    val page = AppNav.settingsPage.value
    BackHandler(enabled = AppNav.canGoUp) { AppNav.up() }

    fun open(url: String) = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        when (page) {
            Page.MAIN -> {
                BigButton(tr("Open user guide in browser")) { open("$REPO/" + com.willwalsh.treker.I18n.doc("user-guide")) }
                BigButton(tr("Open release notes in browser")) { open("$REPO/" + com.willwalsh.treker.I18n.doc("release-notes")) }
                Text(tr("BlindExplorer version %1\$s", BuildConfig.VERSION_NAME), fontSize = 16.sp, modifier = Modifier.padding(vertical = 4.dp))
                // The Play Store version updates through the Play Store: this goes straight to BlindExplorer there.
                if (BuildConfig.PLAY) BigButton(tr("Check for updates in the Play Store")) {
                    val id = context.packageName
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=$id")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { open("https://play.google.com/store/apps/details?id=$id") }
                }
                Heading(tr("Settings"))
                for (p in listOf(Page.MAPS, Page.VOICE, Page.SPEECH, Page.ANNOUNCEMENTS, Page.ROUTES, Page.UNITS, Page.ACCURACY, Page.GESTURES, Page.GLASSES, Page.REPORTS, Page.BACKUP, Page.UPDATES).filter { !(BuildConfig.PLAY && it == Page.UPDATES) && !(!BuildConfig.PLAY && it == Page.GLASSES) }) {
                    BigButton(p.title) { AppNav.openPage(p) }
                }
                Heading(tr("Help"))
                BigButton(Page.GUIDE.title) { AppNav.openPage(Page.GUIDE) }
                BigButton(Page.LICENSES.title) { AppNav.openPage(Page.LICENSES) }
                BigButton(tr("Send logs")) {
                    val sp = (context.applicationContext as com.willwalsh.treker.TrekerApp).speaker
                    sp.say(tr("Gathering logs."), true)
                    Thread {
                        runCatching { com.willwalsh.treker.diag.AppLog.share(context) }
                            .onFailure { com.willwalsh.treker.diag.AppLog.e("App", "Send logs failed", it); sp.say("Couldn't open the share menu. Try Copy logs.", true) }
                    }.start()
                }
                BigButton(tr("Copy logs")) {
                    val sp = (context.applicationContext as com.willwalsh.treker.TrekerApp).speaker
                    Thread {
                        com.willwalsh.treker.diag.AppLog.copy(context)
                        sp.say(tr("Logs copied. Paste them into a message to send them."), true)
                    }.start()
                }
                Heading(tr("Map data"))
                Text(tr("Map data © OpenStreetMap contributors, available under the Open Database License. Routes by Valhalla. Public transit trips by Transitous, transitous.org, from open timetable data. Zip code areas from the U.S. Census Bureau."), fontSize = 16.sp)
                BigButton("Transitous data sources") { open("https://transitous.org/sources/") }
            }
            Page.SPEECH -> SpeechSettings()
            Page.VOICE -> VoiceControlSection()
            Page.BACKUP -> BackupSection()
            Page.UPDATES -> com.willwalsh.treker.update.UpdatesSection("BlindExplorer", BuildConfig.VERSION_NAME)
            Page.ANNOUNCEMENTS -> AnnouncementSettings()
            Page.ROUTES -> RouteSettings()
            Page.UNITS -> UnitSettings()
            Page.ACCURACY -> AccuracySettings()
            Page.GESTURES -> GestureSettings()
            Page.GLASSES -> GlassesSection()
            Page.MAPS -> OfflineMapsSection()
            Page.REPORTS -> ReportsSection()
            Page.LICENSES -> {
                val text = remember {
                    runCatching { context.assets.open("open-source-licenses.md").bufferedReader().use { it.readText() } }
                        .getOrDefault(tr("# Open source licenses\n\nThe licenses are listed in the user guide, under Where the information comes from."))
                }
                GuideText(text)
            }
            Page.GUIDE -> {
                val guide = remember { runCatching { context.assets.open(com.willwalsh.treker.I18n.doc("user-guide")).bufferedReader().use { it.readText() } }
                    .recoverCatching { context.assets.open("user-guide.md").bufferedReader().use { it.readText() } }.getOrDefault("") }
                GuideText(guide)
            }
        }
    }
}

/** True when no single option is open, so the rest of a settings page should show. */
private val pageShowing: Boolean get() = AppNav.settingsOption.value == null

/**
 * One option in a settings page: a button saying its name and current value. Pressing it opens the
 * option on its own screen; Navigate up comes back.
 */
/** The intersection choices, each with an example, for walking and for a vehicle. */
private fun intersectionStyles() = listOf(
    com.willwalsh.treker.IntersectionStyle.CROSS_STREET to tr("Cross street only, for example: %1\$s", tr("Oak Avenue.")),
    com.willwalsh.treker.IntersectionStyle.BRIEF to tr("Brief, for example: %1\$s", tr("Main Street crossing Oak Avenue.")),
    com.willwalsh.treker.IntersectionStyle.NORMAL to tr("Normal, for example: %1\$s", tr("3-way intersection. Main Street crossing Oak Avenue.")),
    com.willwalsh.treker.IntersectionStyle.DETAILED to tr("Detailed, for example: %1\$s", tr("3-way intersection. Main Street with Elm Street in front, and Oak Avenue on the right.")))

@Composable
fun OptionPage(title: String, current: String, content: @Composable () -> Unit) {
    when (AppNav.settingsOption.value) {
        null -> {
            // Coming back from this option's screen, the screen reader lands on it again.
            val focus = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
            BigButton(if (current.isBlank()) title else "$title: $current",
                Modifier.focusRequester(focus)) { AppNav.lastOption = title; AppNav.settingsOption.value = title }
            if (AppNav.lastOption == title) androidx.compose.runtime.LaunchedEffect(Unit) {
                kotlinx.coroutines.delay(150); runCatching { focus.requestFocus() }; AppNav.lastOption = null
            }
        }
        title -> content()
        else -> {}
    }
}

/** An option with exactly one choice selected; on its screen they're radio buttons. Choosing one takes it at once and goes back. */
@Composable
fun <T> Choices(title: String, options: List<Pair<T, String>>, selected: T, extra: @Composable () -> Unit = {}, onSelect: (T) -> Unit) {
    val current = options.firstOrNull { it.first == selected }?.second.orEmpty()
    OptionPage(title, current) {
        extra()
        Column(Modifier.selectableGroup()) {
            for ((value, label) in options) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(selected = value == selected, role = Role.RadioButton, onClick = { onSelect(value); AppNav.settingsOption.value = null }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = value == selected, onClick = null)
                    Text(label, fontSize = 17.sp, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, spoken: (Float) -> String,
                          onChange: (Float) -> Unit, onDone: () -> Unit) {
    Text(label, fontSize = 18.sp, modifier = Modifier.padding(top = 12.dp))
    Slider(
        value = value, onValueChange = onChange, onValueChangeFinished = onDone,
        valueRange = range, steps = steps,
        modifier = Modifier.semantics { contentDescription = label; stateDescription = spoken(value) },
    )
}

@Composable
private fun SpeechSettings() {
    val app = LocalContext.current.applicationContext as TrekerApp
    val s = app.settings
    val sp = app.speaker
    var allLanguages by remember { mutableStateOf(false) }
    val ctx = LocalContext.current

    // The app's language: the phone's, or one chosen here. Changing it restarts BlindExplorer in that language.
    Choices(tr("Language"), listOf("" to tr("The phone's language")) + com.willwalsh.treker.I18n.languages,
        com.willwalsh.treker.I18n.chosen(ctx)) { code ->
        if (code != com.willwalsh.treker.I18n.chosen(ctx)) {
            com.willwalsh.treker.I18n.choose(ctx, code)
            val restart = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
                ?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ctx.startActivity(restart)
            Runtime.getRuntime().exit(0)
        }
    }

    if (pageShowing) {
        Text(tr("BlindExplorer's own voice speaks live exploration, What's Around wand and guidance, so it works with the screen off. It's separate from your screen reader's voice."), fontSize = 16.sp)
        BigButton(tr("Test speech")) { sp.say(tr("This is BlindExplorer. Approaching Main Street and Oak Avenue, 100 feet."), true) }
    }

    Choices(tr("Speech engine"), listOf("" to tr("Phone's default engine")) + sp.engines.toList(), s.speechEngine) {
        s.speechEngine = it; s.speechVoice = ""
        sp.reload()
        sp.say(tr("Speech engine changed."), true)
    }

    val lang = Locale.getDefault().language
    val voices = sp.voices.toList().filter { allLanguages || it.first.startsWith(lang) || it.second.startsWith(Locale.getDefault().displayLanguage) }
    if (sp.voices.isEmpty()) { if (pageShowing) Text(tr("This engine doesn't list its voices. Its default voice is used."), fontSize = 16.sp) }
    else Choices(tr("Voice"), listOf("" to tr("Engine's default voice")) + voices, s.speechVoice,
        extra = { SwitchRow(tr("Show voices for all languages"), allLanguages) { allLanguages = it } }) {
        sp.setVoice(it)
        if (it.isBlank()) sp.reload()
        sp.say(tr("This is the voice you chose."), true)
    }
    // Route guidance can have a voice of its own, so directions stand out from live exploration.
    if (sp.voices.isNotEmpty()) Choices(tr("Route guidance voice"), listOf("" to tr("Same as the voice above")) + voices, s.guidanceVoice,
        extra = { SwitchRow(tr("Show voices for all languages"), allLanguages) { allLanguages = it } }) {
        s.guidanceVoice = it
        sp.say(tr("In 200 feet, turn left onto Oak Avenue."), true, guide = true)
    }
    if (pageShowing) Text(tr("Route guidance voice speaks turn-by-turn directions in a different voice from everything else, so you can tell them apart. Directions also always come first: live exploration never cuts one off, and leaves an announcement out rather than pile up behind one."), fontSize = 16.sp)

    Choices(tr("Audio ducking"), com.willwalsh.treker.AudioDucking.entries.map { it to it.label }, s.audioDucking) {
        s.audioDucking = it
        sp.applyAudio()
        sp.say(if (it == com.willwalsh.treker.AudioDucking.OFF) tr("Audio ducking off.") else tr("Audio ducking %1\$s. Music and other audio is turned down while I speak.", it.label.lowercase()), true)
    }
    if (pageShowing) Text(tr("Audio ducking turns music, podcasts and other audio down while BlindExplorer's own voice speaks, then back up. Medium and Strong also lift BlindExplorer's voice further above it. It never changes your phone's volume settings, and doesn't affect your screen reader."), fontSize = 16.sp)
    Choices(tr("Braille display"), com.willwalsh.treker.BrailleOutput.entries.map { it to it.label }, s.brailleOutput) {
        s.brailleOutput = it
        val on = com.willwalsh.treker.speech.ScreenReaders.running(app)
        sp.say(when {
            it == com.willwalsh.treker.BrailleOutput.OFF -> tr("Braille display off. Announcements are only spoken by BlindExplorer.")
            !on -> tr("Braille display on. Announcements will go to your screen reader once it's running.")
            it == com.willwalsh.treker.BrailleOutput.WITH_VOICE -> tr("Braille display on. Announcements go to your screen reader too.")
            else -> tr("Braille display on. Announcements now go to your screen reader only.")
        }, true)
    }
    if (pageShowing) Text(tr("Braille display sends everything BlindExplorer says, including live exploration, turn-by-turn directions and Where am I, to your screen reader as well, so it shows on your braille display. With BlindExplorer's voice keeps BlindExplorer's own voice too; turn your screen reader's speech off if you only want braille. Screen reader only leaves BlindExplorer quiet and lets your screen reader speak and braille it. In your screen reader's braille display settings, turn on Show device messages, or announcements won't show in braille. Screen readers clear the braille display while the screen is off, so keep the screen on to read along; with the screen off, or with no screen reader running, BlindExplorer always speaks."), fontSize = 16.sp)
    Choices(tr("Voice boost"), com.willwalsh.treker.VoiceBoost.entries.map { it to it.label }, s.voiceBoost) {
        s.voiceBoost = it
        sp.applyAudio()
        sp.say(tr("Voice boost %1\$s. This is how loud I am now.", it.label.lowercase()), true)
    }
    if (pageShowing) Text(tr("Voice boost makes BlindExplorer's own voice louder than your media volume alone would, without changing any volume setting. Medium is the default."), fontSize = 16.sp)

    if (pageShowing) {
        // Big steps: half a step at a time, up to 8 times normal speed.
        LabeledSlider(tr("Speech rate"), s.speechRate, 0.5f..8f, 14, { "%.1f".format(it) },
            { s.speechRate = Math.round(it * 2) / 2f; sp.rate = s.speechRate }, { sp.say(tr("Speech rate %1\$s", "%.1f".format(s.speechRate)), true) })
        LabeledSlider(tr("Pitch"), s.speechPitch, 0.5f..2f, 14, { "%.1f".format(it) },
            { s.speechPitch = Math.round(it * 10) / 10f; sp.pitch = s.speechPitch }, { sp.say(tr("Pitch %1\$s", "%.1f".format(s.speechPitch)), true) })
        LabeledSlider(tr("Volume"), s.speechVolume, 0.2f..1f, 7, { tr("%1\$s percent", (it * 100).toInt()) },
            { s.speechVolume = Math.round(it * 10) / 10f }, { sp.say(tr("Volume %1\$s percent", (s.speechVolume * 100).toInt()), true) })
        LabeledSlider(tr("Route guidance volume"), s.guidanceVolume, 0.2f..1f, 7, { tr("%1\$s percent", (it * 100).toInt()) },
            { s.guidanceVolume = Math.round(it * 10) / 10f }, { sp.say(tr("Route guidance volume %1\$s percent", (s.guidanceVolume * 100).toInt()), true, guide = true) })
    }
}

@Composable
private fun AnnouncementSettings() {
    val app = LocalContext.current.applicationContext as TrekerApp
    val s = app.settings
    fun opts(brief: String, normal: String, detailed: String) = listOf(
        Verbosity.BRIEF to tr("Brief, for example: %1\$s", brief), Verbosity.NORMAL to tr("Normal, for example: %1\$s", normal),
        Verbosity.DETAILED to tr("Detailed, for example: %1\$s", detailed))

    if (pageShowing) Text(tr("Choose what live exploration announces, and how much it says for each."), fontSize = 16.sp)
    Choices(tr("Where am I"), opts(tr("Heading north. Near 1200 Main Street."),
        tr("Heading north. Near 1200 Main Street, Springfield. Next intersection in 250 feet. 3 ways, Main Street crossing Oak Avenue."),
        tr("Heading north. Near 1200 Main Street, Springfield. Oak Hills, 12345, Greene County, Texas. Next intersection in 250 feet. 3 ways, Main Street crossing Oak Avenue. GPS accurate to about 15 feet.")),
        s.whereAmIVerbosity) { s.whereAmIVerbosity = it }
    Choices(tr("Streets"), opts(tr("Main Street"), tr("On Main Street"), tr("On Main Street, residential street")), s.streetVerbosity) { s.streetVerbosity = it }
    Choices(tr("Intersections when walking"), intersectionStyles(), s.intersectionVerbosity) { s.intersectionVerbosity = it }
    if (pageShowing) SwitchRow(tr("Say the distance to intersections when walking"), s.walkingIntersectionDistance) { s.walkingIntersectionDistance = it }
    Choices(tr("Intersections in a vehicle"), intersectionStyles(),
        s.vehicleIntersections) { s.vehicleIntersections = it }
    if (pageShowing) SwitchRow(tr("Say the distance to intersections in a vehicle"), s.vehicleIntersectionDistance) { s.vehicleIntersectionDistance = it }
    Choices(tr("Announce intersections ahead"), AnnounceDistance.entries.map { it to it.label }, s.intersectionDistance) { s.intersectionDistance = it }
    Choices(tr("Places you pass"), opts(tr("Corner Cafe"), tr("Corner Cafe, to the right, 50 feet"), tr("Corner Cafe, Cafe, to the right, 50 feet")), s.placeVerbosity) { s.placeVerbosity = it }
    SwitchRow(tr("Only announce places on the street you're on"), s.placesOnStreetOnly) { s.placesOnStreetOnly = it }
    Choices(tr("Announce places you pass within"), listOf(15, 25, 50, 100).map { it to Geo.distanceWords(it.toDouble(), s.units) },
        s.passRadius) { s.passRadius = it }
    Choices(tr("Country, state, county, city and zip code"), opts(tr("Austin"), tr("Austin, zip code 7 8 7 0 1"), tr("Entering Austin, zip code 7 8 7 0 1")),
        s.areaVerbosity) { s.areaVerbosity = it }

    if (pageShowing) SwitchRow(tr("Announce when the GPS signal turns weak or good again"), s.announceGps) { s.announceGps = it }
    if (pageShowing) SwitchRow(tr("Alert when you're within about 30 feet of a favorite"), s.nearFavoriteAlert) { s.nearFavoriteAlert = it }
    if (pageShowing) SwitchRow(tr("Count down the distance to the favorite your screen reader is on"), s.favoriteCountdown) { s.favoriteCountdown = it }
}

@Composable
private fun RouteSettings() {
    val app = LocalContext.current.applicationContext as TrekerApp
    val s = app.settings
    Choices(tr("Route type"), listOf(RouteType.FASTEST to tr("Fastest"), RouteType.SHORTEST to tr("Shortest distance")), s.routeType) { s.routeType = it }
    Choices(tr("Routes from one map into another"), listOf(
        com.willwalsh.treker.CrossMapRoutes.ASK to tr("Ask each time"),
        com.willwalsh.treker.CrossMapRoutes.ONLINE to tr("Online, most accurate"),
        com.willwalsh.treker.CrossMapRoutes.OFFLINE to tr("Offline, no internet needed"),
    ), s.crossMapRoutes) { s.crossMapRoutes = it }
    Choices(tr("Public transit: walk to and from stops, up to"), listOf(5, 10, 15, 20, 30, 45).map { it to tr("%1\$s minutes", it) }, s.transitWalkMinutes) { s.transitWalkMinutes = it }

    if (!pageShowing) return
    Text(tr("Walking"), fontSize = 19.sp, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
    SwitchRow(tr("Avoid stairs"), s.avoidStairs) { s.avoidStairs = it }
    SwitchRow(tr("Prefer sidewalks and footpaths"), s.preferSidewalks) { s.preferSidewalks = it }
    SwitchRow(tr("Avoid alleys"), s.avoidAlleys) { s.avoidAlleys = it }
    SwitchRow(tr("Prefer lit streets"), s.preferLitStreets) { s.preferLitStreets = it }

    Text(tr("Driving"), fontSize = 19.sp, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
    SwitchRow(tr("Avoid highways"), s.avoidHighways) { s.avoidHighways = it }
    SwitchRow(tr("Avoid toll roads"), s.avoidTolls) { s.avoidTolls = it }
    SwitchRow(tr("Avoid ferries"), s.avoidFerries) { s.avoidFerries = it }

    Text(tr("Testing"), fontSize = 19.sp, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
    SwitchRow(tr("Practice mode: guidance moves along the route by itself"), s.simulate) { s.simulate = it }
    Text(tr("Route settings apply to the next route you start."), fontSize = 16.sp)
}

@Composable
private fun UnitSettings() {
    val app = LocalContext.current.applicationContext as TrekerApp
    val s = app.settings
    Choices(tr("Distances"), Units.entries.map { it to it.label }, s.units) { s.units = it }
    Choices(tr("Directions"), DirectionStyle.entries.map { it to it.label }, s.directionStyle) { s.directionStyle = it }
}

@Composable
private fun AccuracySettings() {
    val app = LocalContext.current.applicationContext as TrekerApp
    val s = app.settings
    val fix = app.location.fix.value
    if (pageShowing) Text(if (fix == null) tr("No GPS position yet.") else tr("Right now, GPS is accurate to about %1\$s.", Geo.distanceWords(fix.accuracy.toDouble(), s.units)),
        fontSize = 17.sp)
    Choices(tr("Required GPS accuracy"), GpsAccuracy.entries.map { it to it.label }, s.gpsAccuracy) { s.gpsAccuracy = it }
    if (pageShowing) Text(tr("BlindExplorer only announces intersections, addresses and places you pass, and only says you've arrived, when your GPS position is at least this precise. Street names can be given with GPS up to about 100 feet off, but only when one street is clearly the nearest. When GPS isn't good enough, BlindExplorer says nothing rather than guess. Out in the open, most phones manage about 15 feet; between tall buildings, under trees or indoors, GPS can't reach 30 feet, and BlindExplorer will tell you so."),
        fontSize = 16.sp)
    Choices(tr("Say you've arrived when walking within"), ArrivalDistance.entries.map { it to it.label }, s.arrivalDistance) { s.arrivalDistance = it }
    Choices(tr("When you arrive, offer a call to"), com.willwalsh.treker.ArrivalHelp.entries.map { it to it.label }, s.arrivalHelp) { s.arrivalHelp = it }
    // Only one app can be opened by itself; with Ask each time or Off, there's nothing to open.
    if (s.arrivalHelp.pkg != null)
        SwitchRow(tr("Open %1\$s automatically when you arrive", s.arrivalHelp.label), s.arrivalHelpOpen) { s.arrivalHelpOpen = it }
    if (pageShowing) Text(tr("For the last few feet to the door, a sighted person on a video call can help. When a walking or driving route ends, BlindExplorer offers Aira or Be My Eyes, whichever you choose here, if it's installed. With Ask each time, it offers both, if both are installed, and you choose then. Say call Aira or call Be My Eyes, or tap the Call button on the Explore tab, and BlindExplorer opens the app; start the call there. With the switch to open it automatically on, the app opens as soon as you arrive."),
        fontSize = 16.sp)
    if (pageShowing) Text(tr("In the last 150 feet of a walk, BlindExplorer counts down the distance and says which way the destination is, right up to the door, not just the end of the street."), fontSize = 16.sp)
}

@Composable
private fun GestureSettings() {
    val app = LocalContext.current.applicationContext as TrekerApp
    val s = app.settings
    if (pageShowing) SwitchRow(tr("Shake the phone for Where am I"), s.shakeWhereAmI) { s.shakeWhereAmI = it }
    Choices(tr("How hard to shake"), ShakeStrength.entries.map { it to it.label }, s.shakeStrength) { s.shakeStrength = it }
    if (pageShowing) Text(tr("Works with the screen off and in other apps, while live exploration is running. If walking sets it off, choose Firm; if it's hard to trigger, choose Light."), fontSize = 16.sp)
    if (pageShowing) SwitchRow(tr("Vibrate for shakes and in What's Around wand"), s.vibrate) { s.vibrate = it }
    Choices(tr("What's Around wand distance"), listOf(50, 100, 150, 300, 500).map { it to tr("Up to %1\$s", Geo.distanceWords(it.toDouble(), s.units)) },
        s.placesRadius) { s.placesRadius = it }
}

/** Shows the bundled user guide: # lines become headings, the rest paragraphs. */
@Composable
private fun GuideText(md: String) {
    for (block in md.split(Regex("\n\\s*\n"))) {
        val t = block.trim()
        if (t.isEmpty()) continue
        if (t.startsWith("#")) Heading(t.trimStart('#').trim())
        else Text(t.replace(Regex("^- ", RegexOption.MULTILINE), "• "), fontSize = 17.sp, modifier = Modifier.padding(vertical = 4.dp))
    }
}
