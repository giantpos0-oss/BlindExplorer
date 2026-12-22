package com.willwalsh.treker.ui

import com.willwalsh.treker.tr

import androidx.compose.runtime.mutableStateOf
import com.willwalsh.treker.data.Place

/** The five tabs across the bottom, left to right. */
enum class Tab(val label: String) {
    EXPLORE(tr("Explore")),
    BROWSE(tr("Map browsing")),
    ROUTES(tr("Where to")),
    FAVORITES(tr("Favorites")),
    HELP(tr("Settings and help")),
}

/** The pages of the Settings and help tab. */
enum class SettingsPage(val title: String) {
    MAIN(tr("Settings and help")),
    SPEECH(tr("Speech")),
    ANNOUNCEMENTS(tr("Announcements and verbosity")),
    ROUTES(tr("Routes")),
    UNITS(tr("Units and directions")),
    ACCURACY(tr("GPS accuracy and arrival")),
    GESTURES(tr("Shake and What's Around wand")),
    GLASSES(tr("Meta glasses")),
    MAPS(tr("Offline maps")),
    REPORTS(tr("Map reports and fixes")),
    UPDATES(tr("Updates")),
    VOICE(tr("Voice control")),
    BACKUP(tr("Back up and restore")),
    GUIDE(tr("User guide")),
    LICENSES(tr("Open source licenses")),
}

/** Which tab is showing, and a place to start map browsing from. */
object AppNav {
    /** The page showing on the Settings and help tab. */
    val settingsPage = mutableStateOf(SettingsPage.MAIN)
    /** The single option open inside a settings page, by title, or null. */
    val settingsOption = mutableStateOf<String?>(null)
    /** A sub-screen of the Active route tab, by title, or null. */
    val routePage = mutableStateOf<String?>(null)
    /** True while route guidance runs: the first tab is then Active route instead of Explore. */
    var guiding: () -> Boolean = { false }

    /** True when the current screen is a sub-screen with somewhere to go up to. */
    val canGoUp: Boolean get() = camera.value != null || (tab.value == Tab.HELP && (settingsPage.value != SettingsPage.MAIN || settingsOption.value != null)) ||
        (tab.value == Tab.EXPLORE && guiding() && routePage.value != null)

    /** Navigate up from a sub-screen. */
    fun up() {
        if (camera.value != null) { camera.value = null; return }
        if (tab.value == Tab.EXPLORE) { routePage.value = null; return }
        if (tab.value != Tab.HELP) return
        val notes = com.willwalsh.treker.update.Updater.notesOpen
        if (settingsPage.value == SettingsPage.UPDATES && notes.value) { notes.value = false; return }
        if (settingsOption.value != null) settingsOption.value = null else settingsPage.value = SettingsPage.MAIN
    }

    fun openPage(p: SettingsPage) { settingsOption.value = null; settingsPage.value = p }

    /** The title for the top bar. */
    val title: String get() = when {
        camera.value != null -> tr("Camera")
        tab.value == Tab.HELP && settingsPage.value == SettingsPage.UPDATES && com.willwalsh.treker.update.Updater.notesOpen.value -> tr("Release notes")
        tab.value == Tab.HELP -> settingsOption.value ?: settingsPage.value.title
        tab.value == Tab.EXPLORE && guiding() -> routePage.value ?: tr("Active route")
        else -> tab.value.label
    }

    /** The label for a tab at the bottom: the first is Active route while guiding. */
    fun label(t: Tab): String = if (t == Tab.EXPLORE && guiding()) tr("Active route") else t.label

    val tab = mutableStateOf(Tab.EXPLORE)

    /** Back to how BlindExplorer looks when it first opens: the Explore tab, no settings screen open. */
    fun reset() {
        tab.value = Tab.EXPLORE
        settingsPage.value = SettingsPage.MAIN
        settingsOption.value = null
        routePage.value = null
        camera.value = null
        com.willwalsh.treker.update.Updater.notesOpen.value = false
    }
    val browseFrom = mutableStateOf<Place?>(null)
    /** When set, the report-a-map-problem dialog is showing. */
    val report = mutableStateOf<ReportRequest?>(null)
    /** When set, the rename-a-favorite dialog is showing. */
    val rename = mutableStateOf<com.willwalsh.treker.data.Place?>(null)
    /** When set, the opening hours of this place are showing. */
    val hours = mutableStateOf<com.willwalsh.treker.data.Place?>(null)
    /** When set, the Camera screen is open in this mode, over whichever tab you were on. */
    val camera = mutableStateOf<com.willwalsh.treker.camera.CameraMode?>(null)
    /** The place whose door, sign or house number the camera is looking for. */
    @Volatile var doorTarget: com.willwalsh.treker.data.Place? = null
}
