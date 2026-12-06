package com.willwalsh.treker.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import com.willwalsh.treker.TrekerApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener as VoskListener
import org.vosk.android.SpeechService
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Voice control: say "wake up", then any command, as many as you like, then "go to sleep".
 *
 * Listening for "wake up" uses Vosk, an open-source speech recognizer that runs on the phone with
 * nothing sent anywhere, listening only for those two words. Once awake, commands are heard by the
 * phone's own on-device speech recognizer when it has one, which is much better with street names
 * and addresses, or by Vosk otherwise. BlindExplorer stops listening while it's talking, so it doesn't
 * hear itself.
 */
class VoiceControl(private val app: TrekerApp, private val scope: CoroutineScope) {
    enum class State { OFF, PREPARING, SLEEPING, AWAKE }

    val state = mutableStateOf(State.OFF)
    val status = mutableStateOf("")
    val heard = mutableStateOf("")

    private val main = Handler(Looper.getMainLooper())
    private val runner = CommandRunner(app)
    private var model: Model? = null
    private var vosk: SpeechService? = null
    private var phone: SpeechRecognizer? = null
    private var lastHeardAt = 0L

    private val modelDir get() = File(app.filesDir, "vosk-model")
    val modelReady: Boolean get() = File(findModelRoot(), "am").exists()
    val hasMicPermission: Boolean get() =
        ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Turns voice control on: gets the voice model the first time, then listens for "wake up". */
    fun start() {
        if (state.value != State.OFF) return
        if (!hasMicPermission) { status.value = "Voice control needs permission to use the microphone."; app.speaker.say(status.value, true); return }
        state.value = State.PREPARING
        app.settings.voiceControl = true
        com.willwalsh.treker.explore.ExploreService.refreshForeground(app)
        scope.launch {
            try {
                if (!modelReady) downloadModel()
                if (model == null) model = withContext(Dispatchers.IO) { Model(findModelRoot().path) }
                status.value = "Listening for wake up."
                app.speaker.say("Voice control on. Say wake up, then a command.", true)
                sleep(silent = true)
            } catch (e: Exception) {
                status.value = "Voice control couldn't start: ${e.message ?: "unknown problem"}."
                app.speaker.say(status.value, true)
                state.value = State.OFF
            }
        }
    }

    fun stop(say: Boolean = true) {
        stopListening()
        state.value = State.OFF
        app.settings.voiceControl = false
        status.value = "Voice control is off."
        com.willwalsh.treker.explore.ExploreService.refreshForeground(app)
        if (say) app.speaker.say("Voice control off.", true)
    }

    // ---------------------------------------------------------------- asleep: listening for "wake up"

    private fun sleep(silent: Boolean = false) {
        stopListening()
        state.value = State.SLEEPING
        status.value = "Asleep. Say wake up."
        if (silent) afterSpeaking { listenForWake() }
        else { app.speaker.stop(); app.speaker.chime(rising = false); main.postDelayed({ listenForWake() }, 400) }
    }

    private fun listenForWake() {
        if (state.value != State.SLEEPING) return
        val m = model ?: return
        runCatching {
            // Besides "wake up", the recognizer is given everyday words and sound-alikes to choose from,
            // so other speech is heard as what it is instead of being forced into "wake up".
            val grammar = (listOf("wake up") + DECOYS + "[unk]").joinToString(",", "[", "]") { "\"$it\"" }
            val rec = Recognizer(m, 16000f, grammar).apply { setWords(true) }
            vosk = SpeechService(rec, 16000f).also { it.startListening(wakeListener) }
        }.onFailure { status.value = "The microphone isn't available." }
    }

    private val wakeListener = object : VoskListener {
        // Quick: "wake up" alone in the partial result, still alone a moment later, wakes without waiting
        // for the end of the pause. Anything said after it cancels that.
        override fun onPartialResult(hypothesis: String?) {
            val p = textOf(hypothesis, "partial").trim()
            main.removeCallbacks(quickWake)
            if (p == "wake up" && !app.speaker.speaking) main.postDelayed(quickWake, 200)
        }
        override fun onResult(hypothesis: String?) {
            main.removeCallbacks(quickWake)
            if (isWakeUp(hypothesis)) main.post { wake() }
        }
        override fun onFinalResult(hypothesis: String?) {}
        override fun onError(exception: Exception?) { main.postDelayed({ if (state.value == State.SLEEPING) { stopListening(); listenForWake() } }, 1000) }
        override fun onTimeout() {}
    }

    /**
     * Only "wake up" said on its own, clearly, with a pause after it: not "I'll wake up early", not a
     * sound-alike, and not while BlindExplorer itself is talking.
     */
    private val quickWake = Runnable { wake() }

    private fun isWakeUp(json: String?): Boolean {
        if (json == null || app.speaker.speaking) return false
        return runCatching {
            val o = org.json.JSONObject(json)
            if (o.optString("text").trim() != "wake up") return false
            val words = o.optJSONArray("result") ?: return false
            if (words.length() != 2) return false
            (0 until words.length()).all { words.getJSONObject(it).optDouble("conf", 0.0) >= WAKE_CONFIDENCE }
        }.getOrDefault(false)
    }

    // ---------------------------------------------------------------- awake: listening for commands

    private fun wake() {
        if (state.value != State.SLEEPING) return
        stopListening()
        state.value = State.AWAKE
        status.value = "Awake. Say a command, or go to sleep."
        lastHeardAt = System.currentTimeMillis()
        app.speaker.stop()
        app.speaker.chime(rising = true)
        // Start listening once the beeps have finished, so they aren't heard as a command.
        main.postDelayed({ listenForCommand() }, 400)
    }

    private fun listenForCommand() {
        if (state.value != State.AWAKE) return
        // Two quiet minutes and it goes back to sleep by itself.
        if (System.currentTimeMillis() - lastHeardAt > 120_000) { sleep(); return }
        if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(app)) listenWithPhone() else listenWithVosk()
    }

    private fun listenWithPhone() {
        val r = phone ?: SpeechRecognizer.createOnDeviceSpeechRecognizer(app).also { phone = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                main.removeCallbacks(quickSleep)
                // The recognizer gives several guesses; the first one that's a real command wins.
                val text = CommandParser.pickBest(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty())
                if (text.isBlank()) listenAgain() else handle(text)
            }
            override fun onError(error: Int) { listenAgain() }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            // "Go to sleep" acts as soon as it's heard, without waiting for the end of the pause.
            override fun onPartialResults(partialResults: Bundle?) {
                val p = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                main.removeCallbacks(quickSleep)
                if (p.isNotBlank() && CommandParser.parse(p) == Command.Sleep) { sleepHeard = p; main.postDelayed(quickSleep, 120) }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            // How long a pause ends what you're saying: longer for slow speech or stuttering.
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, app.settings.listenPause.ms)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, app.settings.listenPause.ms)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 0L)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        // Tell the recognizer which words to expect: commands, settings and your favorites' names.
        if (Build.VERSION.SDK_INT >= 33) intent.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS,
            ArrayList(BIAS + app.favorites.items.map { it.name }.take(50)))
        runCatching { r.startListening(intent) }.onFailure { listenWithVosk() }
    }

    private var sleepHeard = ""
    private val quickSleep = Runnable { handle(sleepHeard) }

    private fun listenWithVosk() {
        val m = model ?: return
        runCatching {
            vosk = SpeechService(Recognizer(m, 16000f), 16000f).also {
                it.startListening(object : VoskListener {
                    override fun onResult(hypothesis: String?) {
                        val text = textOf(hypothesis, "text")
                        if (text.isNotBlank()) main.post { handle(text) }
                    }
                    override fun onPartialResult(hypothesis: String?) {}
                    override fun onFinalResult(hypothesis: String?) {}
                    override fun onError(exception: Exception?) { main.post { listenAgain() } }
                    override fun onTimeout() { main.post { listenAgain() } }
                })
            }
        }
    }

    private fun listenAgain() {
        if (state.value != State.AWAKE) return
        stopListening()
        main.postDelayed({ listenForCommand() }, 250)
    }

    /** The start of something said slowly, waiting for the rest. */
    private var carry = ""
    private var carryAt = 0L

    private fun handle(said: String) {
        if (state.value != State.AWAKE) return
        stopListening()
        lastHeardAt = System.currentTimeMillis()
        // Said in pieces, with a pause in the middle: "directions to the ... McDonald's".
        val joined = if (carry.isNotBlank() && System.currentTimeMillis() - carryAt < 10_000) "$carry $said" else said
        val wasCarrying = carry.isNotBlank()
        carry = ""
        if (!wasCarrying && CommandParser.unfinished(joined)) {
            carry = joined; carryAt = System.currentTimeMillis()
            heard.value = "$joined ..."
            main.postDelayed({ listenForCommand() }, 100)
            return
        }
        val text = joined
        heard.value = text
        val cmd = CommandParser.parse(text)
        when (cmd) {
            Command.Sleep -> { sleep(); return }
            Command.VoiceOff -> { stop(); return }
            else -> {}
        }
        scope.launch {
            runCatching { runner.run(cmd) }.onFailure { app.speaker.say("Sorry, that didn't work: ${it.message ?: "unknown problem"}.", true) }
            afterSpeaking { listenForCommand() }
        }
    }

    // ---------------------------------------------------------------- plumbing

    /** Waits for BlindExplorer to finish talking, then a moment more, so it never hears its own voice. */
    private fun afterSpeaking(then: () -> Unit) {
        scope.launch {
            delay(300)
            var waited = 0
            while (app.speaker.speaking && waited < 60_000) { delay(150); waited += 150 }
            delay(250)
            main.post(then)
        }
    }

    private fun stopListening() {
        main.removeCallbacks(quickWake); main.removeCallbacks(quickSleep)
        vosk?.let { runCatching { it.stop(); it.shutdown() } }; vosk = null
        phone?.let { runCatching { it.cancel() } }
    }

    private fun textOf(json: String?, key: String): String =
        runCatching { JSONObject(json ?: "").optString(key) }.getOrDefault("").lowercase()

    private fun findModelRoot(): File {
        // The zip holds one folder, vosk-model-small-en-us-0.15; the model is inside it.
        val inner = modelDir.listFiles()?.firstOrNull { it.isDirectory && (File(it, "am").exists() || File(it, "conf").exists()) }
        return inner ?: modelDir
    }

    private suspend fun downloadModel() = withContext(Dispatchers.IO) {
        status.value = "Downloading the voice model, 40 megabytes. This happens once."
        app.speaker.say(status.value, true)
        val tmp = File(app.cacheDir, "vosk.zip")
        val c = URL(MODEL_URL).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 60000
        c.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
        c.disconnect()
        val dest = modelDir.apply { deleteRecursively(); mkdirs() }
        ZipInputStream(tmp.inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val f = File(dest, e.name)
                if (!f.canonicalPath.startsWith(dest.canonicalPath)) continue
                if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { zip.copyTo(it) } }
            }
        }
        tmp.delete()
        if (!modelReady) throw IllegalStateException("the voice model download was incomplete")
    }

    companion object {
        /** Words and phrases the phone's recognizer should expect. */
        val BIAS = listOf(
            "go to sleep", "stop listening", "where am I", "repeat", "how far", "recalculate", "stop navigation", "list the directions",
            "driving directions to", "walking directions to", "getting warmer to", "transit directions to", "take me home", "take me to",
            "the nearest", "switch to motorized", "switch to pedestrian", "switch to automatic", "mute", "unmute", "pause", "resume",
            "what's around me", "nearest intersection", "wand on", "wand off", "save this spot", "call Aira", "call Be My Eyes",
            "turn off", "turn on", "street names", "intersections", "traffic lights", "places", "addresses", "while guiding",
            "speak faster", "speak slower", "speech rate", "louder", "quieter", "audio ducking", "voice boost", "verbosity",
            "brief", "normal", "detailed", "clock face directions", "avoid highways", "avoid tolls", "check for updates", "update maps",
            "what can I say", "open the camera", "find the door", "crosswalk", "settings", "favorites", "map browsing",
        )

        /** How sure the recognizer must be of each of the two words, from 0 to 1. */
        const val WAKE_CONFIDENCE = 0.9

        /** Sound-alikes and everyday words that anything other than "wake up" can be heard as. */
        val DECOYS = listOf(
            "wake", "up", "awake", "woke up", "wakes up", "waking up", "make up", "take up", "break up", "shake up", "wait up",
            "pick up", "set up", "look up", "come up", "hang up", "speak up", "back up", "way up", "makeup", "lake", "late", "wait",
            "make", "take", "break", "shake", "weight", "cup", "hey", "okay", "yeah", "yes", "no", "what", "hello", "hi",
            "the", "a", "and", "to", "of", "in", "it", "is", "that", "you", "i", "we", "they", "he", "she", "this", "on", "for",
            "with", "go", "get", "turn", "left", "right", "street", "now", "here", "there", "one", "two", "time", "baby", "music",
        )

        const val MODEL_URL = "https://github.com/giantpos0-oss/BlindExplorer/releases/download/models/vosk-model-small-en-us-0.15.zip"
    }
}
