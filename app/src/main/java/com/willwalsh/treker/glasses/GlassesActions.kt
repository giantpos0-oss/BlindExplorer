package com.willwalsh.treker.glasses

import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.diag.AppLog
import kotlinx.coroutines.launch

/**
 * What a press on Meta glasses does. The same in both versions: only the Play Store version can
 * connect to the glasses (Meta's toolkit is closed source, so the GitHub version leaves it out).
 */
object GlassesActions {
    /** A short press of the capture button: Where am I, or on a route, the next direction and where you are. */
    fun press(app: TrekerApp) {
        AppLog.i("Glasses", "Capture button: Where am I")
        app.scope.launch {
            val text = if (app.guidance.active.value) app.guidance.whereAmIOnRoute() else app.explorer.whereAmI()
            app.speaker.say(text, true)
        }
    }

    /** Press and hold the capture button: listen for a voice command now. */
    fun hold(app: TrekerApp) {
        AppLog.i("Glasses", "Capture button held: listen")
        app.voice.listenNow()
    }

    /** A double press: repeat the last direction on a route, otherwise pause or resume. */
    fun doublePress(app: TrekerApp) {
        AppLog.i("Glasses", "Capture button double press")
        if (app.guidance.active.value) app.guidance.repeat() else app.togglePause()
    }

    /** "Hey Meta, start BlindExplorer": BlindExplorer comes forward and says where you are. */
    fun voiceLaunch(app: TrekerApp) {
        AppLog.i("Glasses", "Started by Hey Meta")
        press(app)
    }
}
