package com.willwalsh.treker.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.willwalsh.treker.AudioDucking
import com.willwalsh.treker.Settings
import kotlin.math.roundToInt

/**
 * Lowers other audio, like music and podcasts, while BlindExplorer's own voice speaks, then brings it
 * back. Only BlindExplorer's announcements do this, never the screen reader's.
 *
 * Android's own ducking only has one strength, so for Light, Medium and Strong BlindExplorer turns
 * the media volume down itself, to 60, 35 or 15 percent of where it was, and speaks on the
 * accessibility channel meanwhile so its voice isn't turned down too. If the phone ties the
 * accessibility volume to the media volume (some do when no screen reader asks for its own volume),
 * BlindExplorer notices and uses Android's ducking instead.
 */
class Ducker(context: Context, private val settings: Settings) {
    private val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val prefs = context.getSharedPreferences("ducking", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    private var active = false
    private var saved = -1
    private var target = -1
    private var focus: AudioFocusRequest? = null
    /** Set once the phone is seen to tie accessibility volume to media volume. */
    private var tied = prefs.getBoolean("tied", false)

    /** Whether BlindExplorer should speak on the accessibility channel right now. */
    val useAccessibilityChannel: Boolean get() = settings.audioDucking != AudioDucking.OFF && !tied

    init {
        // If BlindExplorer was stopped while music was turned down, put it back.
        val s = prefs.getInt("saved", -1); val t = prefs.getInt("target", -1)
        if (s >= 0 && am.getStreamVolume(AudioManager.STREAM_MUSIC) == t) runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, s, 0) }
        prefs.edit().remove("saved").remove("target").apply()
    }

    /** Before speaking. */
    fun begin() = main.post {
        main.removeCallbacks(release)
        val level = settings.audioDucking
        if (level == AudioDucking.OFF || active) return@post
        active = true
        if (tied) { requestFocus(); return@post }
        val music = AudioManager.STREAM_MUSIC
        val before = am.getStreamVolume(music)
        if (before <= 0) return@post
        val a11yBefore = am.getStreamVolume(AudioManager.STREAM_ACCESSIBILITY)
        saved = before
        target = (before * level.keep).roundToInt().coerceIn(1, before)
        runCatching { am.setStreamVolume(music, target, 0) }
        prefs.edit().putInt("saved", saved).putInt("target", target).apply()
        // Did the accessibility channel drop with it? Then this phone ties them: undo, and use Android's ducking.
        if (target < before && am.getStreamVolume(AudioManager.STREAM_ACCESSIBILITY) < a11yBefore) {
            restore()
            tied = true; prefs.edit().putBoolean("tied", true).apply()
            onChannelChanged()
            requestFocus()
        }
    }

    /** After the last announcement in a row has finished: a moment later, other audio comes back up. */
    fun end() = main.post { main.removeCallbacks(release); main.postDelayed(release, 500) }

    private val release = Runnable {
        if (!active) return@Runnable
        active = false
        restore()
        focus?.let { runCatching { am.abandonAudioFocusRequest(it) } }; focus = null
    }

    private fun restore() {
        if (saved >= 0) {
            // Leave it alone if you changed the volume yourself meanwhile.
            if (am.getStreamVolume(AudioManager.STREAM_MUSIC) == target) runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, saved, 0) }
            saved = -1; target = -1
            prefs.edit().remove("saved").remove("target").apply()
        }
    }

    private fun requestFocus() {
        val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .build()
        focus = r
        runCatching { am.requestAudioFocus(r) }
    }

    /** Called when the channel BlindExplorer should speak on changes. */
    var onChannelChanged: () -> Unit = {}
}
