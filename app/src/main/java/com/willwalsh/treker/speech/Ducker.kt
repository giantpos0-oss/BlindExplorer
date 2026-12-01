package com.willwalsh.treker.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.willwalsh.treker.AudioDucking
import com.willwalsh.treker.Settings

/**
 * Lowers other audio, like music and podcasts, while BlindExplorer's own voice speaks, then lets it
 * come back. It asks Android for audio focus "may duck", the standard way: Android, or the music app
 * itself, turns the other audio down. BlindExplorer never touches the phone's volume settings, so
 * screen readers have no volume changes to announce. The levels make BlindExplorer's own voice
 * louder over the ducked audio, see [Speaker].
 */
class Ducker(context: Context, private val settings: Settings) {
    private val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private var focus: AudioFocusRequest? = null

    init {
        // Version 0.3.3 turned the media volume down itself; if it was left down, the old app's note
        // of where it was lets BlindExplorer put it back once.
        val prefs = context.getSharedPreferences("ducking", Context.MODE_PRIVATE)
        val s = prefs.getInt("saved", -1); val t = prefs.getInt("target", -1)
        if (s >= 0 && am.getStreamVolume(AudioManager.STREAM_MUSIC) == t) runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, s, 0) }
        prefs.edit().clear().apply()
    }

    /** Before speaking. */
    fun begin() = main.post {
        main.removeCallbacks(release)
        if (settings.audioDucking == AudioDucking.OFF || focus != null) return@post
        val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setWillPauseWhenDucked(false)
            .build()
        if (runCatching { am.requestAudioFocus(r) }.getOrNull() == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focus = r
    }

    /** After the last announcement in a row: half a second later, other audio comes back up. */
    fun end() = main.post { main.removeCallbacks(release); main.postDelayed(release, 500) }

    private val release = Runnable {
        focus?.let { runCatching { am.abandonAudioFocusRequest(it) } }
        focus = null
    }
}
