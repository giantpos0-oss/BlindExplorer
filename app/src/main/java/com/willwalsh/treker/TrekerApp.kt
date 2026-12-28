package com.willwalsh.treker

import com.willwalsh.treker.tr

import android.app.Application
import com.willwalsh.treker.browse.VirtualWalker
import com.willwalsh.treker.data.Favorites
import com.willwalsh.treker.data.Corrections
import com.willwalsh.treker.data.Offline
import com.willwalsh.treker.data.Reports
import com.willwalsh.treker.explore.LiveExplorer
import com.willwalsh.treker.explore.WhatsAround
import com.willwalsh.treker.location.Compass
import com.willwalsh.treker.location.LocationHub
import com.willwalsh.treker.nav.Guidance
import com.willwalsh.treker.speech.Speaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Everything that lives as long as the app: speech, GPS, compass, and the explorers. */
class TrekerApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    lateinit var settings: Settings
    lateinit var speaker: Speaker
    lateinit var location: LocationHub
    lateinit var compass: Compass
    lateinit var favorites: Favorites
    lateinit var explorer: LiveExplorer
    lateinit var whatsAround: WhatsAround
    lateinit var walker: VirtualWalker
    lateinit var guidance: Guidance
    lateinit var voice: com.willwalsh.treker.voice.VoiceControl
    lateinit var beacon: com.willwalsh.treker.explore.Beacon
    lateinit var favoriteAlerts: com.willwalsh.treker.explore.FavoriteAlerts

    /** Pause or resume live exploration and route guidance together. */
    private var lastToggle = 0L
    fun togglePause() {
        // Two presses within a second are one press registered twice (a sticky screen, or the button and the
        // notification together): the second would undo the first, so you'd hear Resumed when you pressed Pause.
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastToggle < 1_000) { com.willwalsh.treker.diag.AppLog.i("Pause", "Ignored a second press within a second"); return }
        lastToggle = now
        com.willwalsh.treker.diag.AppLog.i("Pause", if (settings.liveExploration) "Pausing" else "Resuming")
        settings.liveExploration = !settings.liveExploration
        if (!settings.liveExploration) {
            speaker.stop()
            speaker.say(tr("Paused."), true)
        } else {
            speaker.say(tr("Resumed."), true)
            // Back on a route: say where things stand straight away.
            if (guidance.active.value) guidance.repeat()
        }
    }

    override fun attachBaseContext(base: android.content.Context) {
        I18n.init(base)
        super.attachBaseContext(I18n.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        com.willwalsh.treker.diag.AppLog.init(this)
        // The Play Store version is updated by the Play Store only.
        if (!BuildConfig.PLAY) com.willwalsh.treker.update.Updater.configure(this, "giantpos0-oss/BlindExplorer", "BlindExplorer.apk", "BlindExplorer",
            BuildConfig.VERSION_NAME, android.R.drawable.stat_sys_download_done, MainActivity::class.java)
        // Check now, then every 15 minutes in the background: a notification as soon as a new version is out.
        if (!BuildConfig.PLAY) com.willwalsh.treker.update.Updater.schedule()
        com.willwalsh.treker.data.MapUpdates.schedule(this)
        if (!BuildConfig.PLAY) scope.launch { runCatching { com.willwalsh.treker.update.Updater.checkQuietly() } }
        settings = Settings(this)
        // Pause lasts until you resume or BlindExplorer restarts; it's never left on by accident.
        settings.liveExploration = true
        Offline.init(this)
        Corrections.init(this)
        Reports.init(this)
        speaker = Speaker(this, settings)
        location = LocationHub(this)
        compass = Compass(this)
        favorites = Favorites(this)
        explorer = LiveExplorer(this, scope)
        whatsAround = WhatsAround(this, scope)
        walker = VirtualWalker(this)
        guidance = Guidance(this, scope)
        com.willwalsh.treker.ui.AppNav.guiding = { guidance.active.value }
        beacon = com.willwalsh.treker.explore.Beacon(this, scope)
        favoriteAlerts = com.willwalsh.treker.explore.FavoriteAlerts(this)
        voice = com.willwalsh.treker.voice.VoiceControl(this, scope)
        // Meta AI glasses (Play Store version only).
        com.willwalsh.treker.glasses.MetaGlasses.init(this)
        // Reports made without internet go out the next time BlindExplorer starts.
        if (Reports.waiting > 0) scope.launch { Reports.sendWaiting() }
        // Keep the maps current: rebuilt maps fix mistakes and add exact house numbers.
        scope.launch {
            val cm = getSystemService(android.net.ConnectivityManager::class.java)
            val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
            if (caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) != true) return@launch
            val unmetered = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            com.willwalsh.treker.data.MapUpdates.check(this@TrekerApp)
        }
    }
}
