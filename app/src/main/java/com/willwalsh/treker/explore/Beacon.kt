package com.willwalsh.treker.explore

import com.willwalsh.treker.tr

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.compose.runtime.mutableStateOf
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.data.Geo
import com.willwalsh.treker.data.Place
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/**
 * The beacon: a beep that tells you, without words, how close a place is and which way.
 *
 * Like the proximity beeps in Nearby Explorer, the pitch rises as you get closer, and the beeps
 * come faster too. Like Soundscape's audio beacon, the beep comes from the place's direction in
 * headphones, left or right. Facing the place, within about 20 degrees, each beep is doubled,
 * like a sonar ping; with the place behind you, the beep is low and soft. The direction comes from
 * the way you're moving, or when you've stopped, the way the top of the phone points.
 * Every so often, and whenever you ask, it says the distance and direction in words too.
 */
class Beacon(private val app: TrekerApp, private val scope: CoroutineScope) {
    val target = mutableStateOf<Place?>(null)
    /** Distance and direction, for the screen; updated every few seconds. */
    val status = mutableStateOf("")

    private var job: Job? = null
    private var lastSpokenBand = -1
    private var lastSpokenAt = 0L

    val active get() = target.value != null

    fun start(place: Place) {
        stop(silent = true)
        target.value = place
        lastSpokenBand = -1; lastSpokenAt = 0L
        app.compass.start()
        val f = app.location.fix.value
        val d = f?.let { Geo.distance(it.pos, place.pos) }
        app.speaker.say(tr("Beacon on %1\$s", place.name) + (d?.let { ", ${Geo.distanceWords(it, app.settings.units)}" } ?: "") +
            (f?.let { app.explorer.direction(it, place.pos).takeIf { w -> w.isNotBlank() }?.let { w -> ", $w" } } ?: "") +
            tr(". Higher and faster beeps mean closer; a double beep means you're facing it."), true)
        job = scope.launch(Dispatchers.Default) { loop() }
    }

    fun stop(silent: Boolean = false) {
        val was = target.value
        job?.cancel(); job = null
        if (was != null) {
            app.compass.stop()
            target.value = null
            status.value = ""
            if (!silent) app.speaker.say(tr("Beacon off."), true)
        }
    }

    /** "Where is it": distance and direction, in words. */
    fun tell() {
        val p = target.value ?: return app.speaker.say(tr("No beacon on."), true)
        val f = app.location.fix.value ?: return app.speaker.say(tr("No GPS position yet."), true)
        app.speaker.say(words(p, f), true)
    }

    private fun words(p: Place, f: com.willwalsh.treker.location.Fix): String {
        val d = Geo.distance(f.pos, p.pos)
        val dir = app.explorer.direction(f, p.pos, facing())
        return listOf(p.name, Geo.distanceWords(d, app.settings.units), dir).filter { it.isNotBlank() }.joinToString(", ") + "."
    }

    /** Which way you face: moving, the way you're going; stopped, the way the top of the phone points. */
    private fun facing(): Double? {
        val f = app.location.fix.value
        return f?.course ?: app.compass.heading.value
    }

    private suspend fun loop() {
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            val p = target.value ?: return
            val f = app.location.fix.value
            if (f == null) { delay(1000); continue }
            val d = Geo.distance(f.pos, p.pos)

            // Arrived: three quick rising beeps, said in words, and the beacon turns off.
            if (d <= app.settings.arrivalDistance.meters.coerceAtLeast(f.accuracy.toDouble().coerceAtMost(15.0))) {
                tone(880.0, 0.0, 90); delay(130); tone(1175.0, 0.0, 90); delay(130); tone(1568.0, 0.0, 140)
                delay(300)
                app.speaker.say(tr("You've reached %1\$s. Beacon off.", p.name), true)
                job = null
                kotlinx.coroutines.withContext(Dispatchers.Main) { stop(silent = true) }
                return
            }

            val face = facing()
            val rel = face?.let { Geo.angleDiff(it, Geo.bearing(f.pos, p.pos)) } // -180..180, positive = right
            status.value = words(p, f).removeSuffix(".")

            // Words: when the distance band changes, at most every 15 seconds, or every 60 seconds anyway.
            val band = band(d)
            val now = System.currentTimeMillis()
            if ((band != lastSpokenBand && now - lastSpokenAt > 15_000) || now - lastSpokenAt > 60_000) {
                val first = lastSpokenAt == 0L
                lastSpokenBand = band; lastSpokenAt = now
                if (!first && app.settings.liveExploration) app.speaker.say(status.value + ".")
            }

            // Pitch: about 330 Hz at a quarter mile or more, rising to about 1,600 Hz at the door.
            val closeness = ((ln(400.0) - ln(d.coerceIn(5.0, 400.0))) / (ln(400.0) - ln(5.0)))
            val freq = 330.0 * 2.0.pow(closeness * 2.3)
            // Beeps every 2 seconds far away, every half second close up.
            val gap = (2000 - closeness * 1550).toLong()

            // Paused (muted), the beacon is quiet too.
            if (!app.speaker.speaking && app.settings.liveExploration) {
                val pan = rel?.let { sin(Math.toRadians(it)).coerceIn(-1.0, 1.0) } ?: 0.0
                when {
                    rel == null -> tone(freq, 0.0, 110)
                    abs(rel) <= 20 -> { tone(freq, pan, 70); delay(110); tone(freq, pan, 70) }
                    abs(rel) >= 135 -> tone(freq * 0.5, pan, 140, volume = 0.5)
                    else -> tone(freq, pan, 110)
                }
            }
            delay(gap)
        }
    }

    /** Distance bands for speaking: closer bands are smaller. */
    private fun band(d: Double): Int = when {
        d < 15 -> 0; d < 30 -> 1; d < 60 -> 2; d < 100 -> 3; d < 200 -> 4; d < 400 -> 5; d < 800 -> 6
        else -> 7 + (d / 1600).toInt()
    }

    /** A short tone, panned left (-1) to right (+1), on the same audio as BlindExplorer's voice. */
    /** Three quick rising beeps, the beacon's arrival sound. */
    suspend fun arrivalTune() {
        tone(880.0, 0.0, 90); delay(130); tone(1175.0, 0.0, 90); delay(130); tone(1568.0, 0.0, 140); delay(200)
    }

    private fun tone(freq: Double, pan: Double, ms: Int, volume: Double = 0.55) {
        val rate = 44100
        val n = rate * ms / 1000
        val fade = rate * 6 / 1000
        val left = volume * cos((pan + 1) * PI / 4)
        val right = volume * sin((pan + 1) * PI / 4)
        val pcm = ShortArray(n * 2)
        for (i in 0 until n) {
            val env = minOf(1.0, i / fade.toDouble(), (n - i) / fade.toDouble())
            val s = sin(2 * PI * freq * i / rate) * env * Short.MAX_VALUE
            pcm[2 * i] = (s * left).toInt().toShort()
            pcm[2 * i + 1] = (s * right).toInt().toShort()
        }
        runCatching {
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
            track.write(pcm, 0, pcm.size)
            track.play()
            scope.launch { delay(ms + 300L); runCatching { track.release() } }
        }
    }
}
