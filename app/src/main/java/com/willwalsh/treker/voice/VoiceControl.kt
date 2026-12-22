package com.willwalsh.treker.voice

import com.willwalsh.treker.tr

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.os.Build
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.willwalsh.treker.TrekerApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

/**
 * Voice control: say "wake up", then anything, as many times as you like, then "go to sleep".
 *
 * Built the way Voice Companion does it. The microphone stays open the whole time, in one
 * continuous stream, so nothing you say is cut off between commands. Two recognizers listen,
 * both on the phone, with nothing sent anywhere:
 *
 * - Vosk, small and quick, hears every word as it's spoken. It listens for "wake up" and "go to
 *   sleep", acting the moment it hears them, and tells when you've finished speaking.
 * - Parakeet (NVIDIA's Parakeet TDT 0.6B), a much stronger model, then writes down exactly what you
 *   said, from the recording of just your words: names, addresses and all.
 *
 * Simple commands Vosk heard exactly, like "where am I", skip Parakeet, so they're instant.
 * BlindExplorer doesn't listen while it's talking, so it never hears itself.
 */
class VoiceControl(private val app: TrekerApp, private val scope: CoroutineScope) {
    enum class State { OFF, PREPARING, SLEEPING, AWAKE }

    val state = mutableStateOf(State.OFF)
    val status = mutableStateOf("")
    val heard = mutableStateOf("")
    /** About Parakeet: downloading, ready, or waiting for Wi-Fi. */
    val modelStatus = mutableStateOf("")

    private val main = Handler(Looper.getMainLooper())
    private val runner = CommandRunner(app)
    private val libs = VoiceLibs(app.filesDir)
    private var vosk: Model? = null
    @Volatile private var parakeet: OfflineRecognizer? = null
    @Volatile private var running = false
    private var mic: Thread? = null
    /** Parakeet and commands run one at a time, in order, off the microphone's thread. */
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "voice-understand")
    }
    private var lastHeardAt = 0L

    private val voskDir get() = File(app.filesDir, "vosk-model")
    private val parakeetDir get() = File(app.filesDir, "parakeet-v3")
    val voskReady: Boolean get() = File(voskRoot(), "am").exists()
    val parakeetReady: Boolean get() = PARAKEET_FILES.all { (name, size) -> File(parakeetDir, name).let { it.exists() && it.length() >= size } }
    val hasMicPermission: Boolean get() =
        ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    // ---------------------------------------------------------------- on and off

    /** [announce] false at app start, where only the welcome is spoken. */
    fun start(announce: Boolean = true) {
        // On for Meta glasses alone so far: now the phone's microphone and speech engines too.
        if (glassesOnly) { glassesOnly = false; state.value = State.OFF }
        if (state.value != State.OFF) return
        if (!hasMicPermission) { status.value = tr("Voice control needs permission to use the microphone."); app.speaker.say(status.value, true); return }
        state.value = State.PREPARING
        app.settings.voiceControl = true
        com.willwalsh.treker.explore.ExploreService.refreshForeground(app)
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (!libs.voskReady) status.value = tr("Downloading voice control's speech engine.")
                    libs.ensureVosk()
                }
                if (!voskReady) downloadVosk()
                if (vosk == null) vosk = withContext(Dispatchers.IO) { Model(voskRoot().path) }
                state.value = State.SLEEPING
                status.value = tr("Asleep. Say wake up.")
                if (announce) app.speaker.say(tr("Voice control on. Say wake up, then what you want."), true)
                startMic()
                if (app.settings.recognizer == com.willwalsh.treker.SpeechEngine.PARAKEET) launch { prepareParakeet() }
            } catch (e: Exception) {
                status.value = tr("Voice control couldn't start: %1\$s.", e.message ?: "unknown problem")
                app.speaker.say(status.value, true)
                state.value = State.OFF
            }
        }
    }

    fun stop(say: Boolean = true) {
        running = false
        mic?.interrupt(); mic = null
        state.value = State.OFF
        app.settings.voiceControl = false
        status.value = tr("Voice control is off.")
        com.willwalsh.treker.explore.ExploreService.refreshForeground(app)
        if (say) app.speaker.say(tr("Voice control off."), true)
    }

    // ---------------------------------------------------------------- Meta glasses

    /** Meta glasses' own speech recognition is listening (Play Store version): the phone's microphone stands aside. */
    @Volatile var glassesListening = false
        private set
    /** Voice control was off and is on only for the glasses: no phone microphone, no speech engines needed. */
    private var glassesOnly = false

    /** Meta glasses started listening. With voice control off, it comes on for them alone, asleep: say wake up. */
    fun glassesStarted() = main.post {
        glassesListening = true
        if (state.value == State.OFF) {
            glassesOnly = true
            state.value = State.SLEEPING
            status.value = tr("Listening through your Meta glasses. Asleep. Say wake up.")
        }
        com.willwalsh.treker.diag.AppLog.i("Voice", "Listening through Meta glasses")
        restartMic()
    }

    fun glassesStopped() = main.post {
        glassesListening = false
        if (glassesOnly) { glassesOnly = false; state.value = State.OFF; status.value = tr("Voice control is off.") }
        com.willwalsh.treker.diag.AppLog.i("Voice", "Meta glasses stopped listening")
        restartMic()
    }

    /**
     * A sentence heard by Meta glasses' speech recognition: the same as the phone's microphone hearing
     * it. Wake up first, then commands, then go to sleep. The glasses' open speakers can be heard by
     * their own microphones, so while BlindExplorer talks only words it didn't just say count.
     */
    fun heardOnGlasses(text: String) = main.post {
        val said = text.trim().lowercase().replace(Regex("[.!?,]+$"), "")
        if (said.isEmpty() || state.value == State.OFF || state.value == State.PREPARING) return@post
        com.willwalsh.treker.diag.AppLog.i("Voice", "Heard on glasses (${state.value}): $said")
        if (app.speaker.speaking) {
            if (yours(said).none { it.length >= 3 }) { com.willwalsh.treker.diag.AppLog.i("Voice", "Ignored, heard while speaking: $said"); return@post }
            if (CommandParser.clean(said) in HUSH) { app.speaker.stop(); return@post }
            app.speaker.stop()
        }
        when (state.value) {
            State.SLEEPING -> {
                val at = said.indexOf("wake up")
                val before = if (at >= 0) said.substring(0, at).trim() else "x"
                if (at >= 0 && before in setOf("", "hey", "ok", "okay", "hey blind explorer", "blind explorer", "hi")) {
                    wake()
                    val rest = said.substring(at + 7).trim().trimStart(',', ' ')
                    if (rest.isNotEmpty()) handle(rest)
                }
            }
            State.AWAKE -> if (CommandParser.parse(said) == Command.Sleep) sleep() else handle(said)
            else -> {}
        }
    }

    /**
     * Listen for a command now, without saying wake up: from a button, like a press on Meta glasses.
     * Starts voice control first if it's off.
     */
    fun listenNow() {
        when (state.value) {
            State.SLEEPING -> wake()
            State.OFF -> if (glassesListening) { glassesOnly = true; state.value = State.SLEEPING; wake() }
                else { start(); app.speaker.say(tr("Starting voice control. Press again once it's ready."), true) }
            else -> Unit
        }
    }

    private fun wake() {
        if (state.value != State.SLEEPING) return
        state.value = State.AWAKE
        com.willwalsh.treker.diag.AppLog.i("Voice", "Awake")
        status.value = tr("Awake. Say what you want, or go to sleep.")
        lastHeardAt = System.currentTimeMillis()
        app.speaker.stop()
        app.speaker.chime(rising = true)
        quietUntil = System.currentTimeMillis() + 350   // the beeps aren't a command
    }

    private fun sleep() {
        if (state.value != State.AWAKE) return
        state.value = State.SLEEPING
        com.willwalsh.treker.diag.AppLog.i("Voice", "Asleep")
        status.value = tr("Asleep. Say wake up.")
        carry = ""
        app.speaker.stop()
        app.speaker.chime(rising = false)
        quietUntil = System.currentTimeMillis() + 350
    }

    // ---------------------------------------------------------------- the microphone

    /** The microphone voice control is listening through, said in Settings: for example Phone, or Ray-Ban Meta. */
    val micInUse = mutableStateOf("")
    @Volatile private var usingMic: android.media.AudioDeviceInfo? = null

    private fun isBluetooth(d: android.media.AudioDeviceInfo) =
        d.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO || d.type == 26 /* TYPE_BLE_HEADSET */

    private fun micName(d: android.media.AudioDeviceInfo?) = when {
        d == null || d.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC -> tr("the phone's microphone")
        else -> d.productName?.toString()?.takeIf { it.isNotBlank() && it != android.os.Build.MODEL }?.let { tr("%1\$s's microphone", it) } ?: tr("the headset's microphone")
    }

    private fun deviceName(d: android.media.AudioDeviceInfo) = d.productName?.toString()?.trim().orEmpty()

    /** Bluetooth microphones connected now, by name. */
    fun bluetoothMics(): List<String> {
        val am = app.getSystemService(android.media.AudioManager::class.java) ?: return emptyList()
        val names = am.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS).filter { isBluetooth(it) }.map { deviceName(it) }
            .filter { it.isNotBlank() && it != android.os.Build.MODEL }.distinct()
        // Remembered, so one can be chosen while it isn't connected.
        val seen = (app.settings.voiceMicSeen.split("\n").filter { it.isNotBlank() } + names).distinct().takeLast(12)
        if (seen.joinToString("\n") != app.settings.voiceMicSeen) app.settings.voiceMicSeen = seen.joinToString("\n")
        return seen
    }

    /**
     * A headset's microphone, when the setting allows it and one is connected: wired or USB first, then
     * Bluetooth. With a Bluetooth microphone chosen, only that one, so a car's microphone, which hears
     * everyone in the car, isn't used instead of your glasses or earbuds.
     */
    private fun headsetMic(am: android.media.AudioManager?): android.media.AudioDeviceInfo? {
        // Meta glasses listening with their own speech recognition: their microphone is theirs.
        if (am == null || app.settings.voiceMic != com.willwalsh.treker.VoiceMic.HEADSET || glassesListening) return null
        val inputs = am.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)
        inputs.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET }?.let { return it }
        val bt = inputs.filter { isBluetooth(it) }
        val want = app.settings.voiceMicDevice
        if (want.isNotBlank()) return bt.firstOrNull { it.type == 26 && deviceName(it).equals(want, true) }
            ?: bt.firstOrNull { deviceName(it).equals(want, true) }
        return bt.firstOrNull { it.type == 26 } ?: bt.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
    }

    /** A Bluetooth headset's microphone only works with the headset in call mode. */
    @Suppress("DEPRECATION")
    private fun routeBluetooth(am: android.media.AudioManager?, on: Boolean, target: android.media.AudioDeviceInfo? = null) {
        am ?: return
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                // The chosen device's call mode, not whichever Bluetooth device Android would pick.
                val name = target?.let { deviceName(it) }.orEmpty()
                val choices = am.availableCommunicationDevices.filter { it.type == 26 || it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                if (on) (choices.firstOrNull { name.isNotBlank() && deviceName(it).equals(name, true) } ?: choices.firstOrNull())
                    ?.let { am.setCommunicationDevice(it) }
                else am.clearCommunicationDevice()
            } else if (on) { am.startBluetoothSco(); am.isBluetoothScoOn = true }
            else { am.isBluetoothScoOn = false; am.stopBluetoothSco() }
        }.onFailure { com.willwalsh.treker.diag.AppLog.e("Voice", "Bluetooth microphone routing", it) }
    }

    /** A headset was connected or disconnected while listening: switch microphones. */
    private val deviceWatcher = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>) = recheck()
        override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>) = recheck()
        private fun recheck() {
            if (!running || mic == null) return
            val am = app.getSystemService(android.media.AudioManager::class.java)
            val want = headsetMic(am)
            val have = usingMic?.takeIf { it.type != android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC }
            if (want?.id == have?.id) return
            com.willwalsh.treker.diag.AppLog.i("Voice", "Microphones changed: switching to ${micName(want)}")
            restartMic()
        }
    }
    init { app.getSystemService(android.media.AudioManager::class.java)?.registerAudioDeviceCallback(deviceWatcher, Handler(Looper.getMainLooper())) }

    /** Open the microphone again, for example after the setting or the headset changed. */
    fun restartMic() {
        if (!running) return
        val old = mic
        running = false
        old?.interrupt()
        scope.launch(Dispatchers.IO) {
            runCatching { old?.join(2000) }
            main.post { if (state.value == State.SLEEPING || state.value == State.AWAKE) startMic() }
        }
    }

    /** Until then, sound is ignored: BlindExplorer's own voice and beeps. */
    @Volatile private var quietUntil = 0L

    @SuppressLint("MissingPermission")
    private fun startMic() {
        val model = vosk ?: return
        running = true
        mic = Thread({
            val rate = 16000
            val chunk = 640                                   // 40 milliseconds
            val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            // The speech-recognition microphone, with the phone's echo canceller added when it has one, so
            // you can talk over BlindExplorer. Not the voice-call microphone: that switches the phone's
            // audio into call processing, which slows TalkBack and SandFly down.
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            fun open(source: Int) = runCatching {
                AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, rate * 2))
                    .takeIf { it.state == AudioRecord.STATE_INITIALIZED }
            }.getOrNull()
            // The raw microphone when the phone has it, else the plain one: neither turns on the phone's speech
            // processing, which can change how all of the phone's sound is handled, screen readers included.
            val am = app.getSystemService(android.media.AudioManager::class.java)
            val raw = am?.getProperty(android.media.AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
            val rec = (if (raw) open(MediaRecorder.AudioSource.UNPROCESSED) else null)
                ?: open(MediaRecorder.AudioSource.MIC) ?: open(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            // A headset's microphone when one is connected (wired, USB or Bluetooth, Meta glasses
            // included), unless the setting says the phone's own. A Bluetooth headset's microphone needs
            // its call mode, which lowers its sound quality while voice control listens.
            val headset = headsetMic(am)
            // Every microphone the phone offers, for the logs: which one was used, and why.
            runCatching {
                com.willwalsh.treker.diag.AppLog.i("Voice", "Microphones: " + am?.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)
                    ?.joinToString { "${deviceName(it).ifBlank { "?" }} (type ${it.type})" } + "; chosen Bluetooth: " + app.settings.voiceMicDevice.ifBlank { "any" })
            }
            rec?.let { r ->
                val dev = headset ?: am?.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)
                    ?.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC }
                if (headset != null && isBluetooth(headset)) routeBluetooth(am, true, headset)
                dev?.let { r.preferredDevice = it }
                usingMic = dev
                com.willwalsh.treker.diag.AppLog.i("Voice", "Microphone: ${micName(dev)}")
                main.post { micInUse.value = micName(dev) }
            }
            // No echo canceller: attached to the microphone, it puts the phone's sound output through extra
            // processing, which delays TalkBack and SandFly. BlindExplorer's own words are filtered out instead.
            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                com.willwalsh.treker.diag.AppLog.e("Voice", "Microphone not available")
                main.post { status.value = tr("The microphone isn't available."); app.speaker.say(status.value, true); stop(say = false) }
                return@Thread
            }
            val vr = Recognizer(model, rate.toFloat())
            val buf = ShortArray(chunk)
            // The last second, so the first word is never clipped when an utterance starts.
            val preRoll = ArrayDeque<ShortArray>()
            var noise = 200.0            // the room's background level, learned as it goes
            var quietChunks = 0          // chunks of silence in a row, between utterances
            var talkingAtStart = false   // BlindExplorer was talking when this utterance started
            var interrupted = false      // and you talked over it
            val utterance = ArrayList<ShortArray>()
            var inSpeech = false
            var partial = ""
            var partialSince = 0L
            rec.startRecording()
            // Android lets only one app hear the microphone at a time. When another takes it (a call,
            // a screen recording with sound, another voice assistant), say so once, instead of going deaf.
            val silencedCallback = if (Build.VERSION.SDK_INT >= 29) object : android.media.AudioManager.AudioRecordingCallback() {
                var told = false
                override fun onRecordingConfigChanged(configs: MutableList<android.media.AudioRecordingConfiguration>) {
                    val mine = configs.firstOrNull { it.clientAudioSessionId == rec.audioSessionId } ?: return
                    if (mine.isClientSilenced && !told) {
                        told = true
                        com.willwalsh.treker.diag.AppLog.i("Voice", "Microphone taken by another app")
                        main.post {
                            status.value = tr("Another app is using the microphone, so voice control can't hear you.")
                            app.speaker.say(tr("Another app is using the microphone, so voice control can't hear you until it stops."))
                        }
                    } else if (!mine.isClientSilenced && told) {
                        told = false
                        main.post { status.value = if (state.value == State.AWAKE) tr("Awake. Say what you want, or go to sleep.") else tr("Asleep. Say wake up.") }
                    }
                }
            } else null
            val audioManager = app.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
            if (silencedCallback != null) runCatching { audioManager.registerAudioRecordingCallback(silencedCallback, android.os.Handler(android.os.Looper.getMainLooper())) }
            try {
                while (running && !Thread.currentThread().isInterrupted) {
                    val n = rec.read(buf, 0, chunk)
                    if (n <= 0) continue
                    val piece = buf.copyOf(n)
                    val now = System.currentTimeMillis()

                    // BlindExplorer's own beeps aren't a command.
                    if (now < quietUntil) {
                        if (inSpeech || partial.isNotEmpty()) { vr.reset(); utterance.clear(); inSpeech = false; partial = "" }
                        preRoll.clear()
                        continue
                    }
                    // Through the loudspeaker, the microphone hears BlindExplorer's voice and its echo for a
                    // moment after; recognizers mishear it as other words. So it counts as talking a bit longer.
                    val loud = app.speaker.onLoudspeaker
                    val talking = if (loud) app.speaker.talkingWithin(800) else app.speaker.speaking

                    preRoll.addLast(piece); while (preRoll.size > 25) preRoll.removeFirst()
                    if (inSpeech) utterance.add(piece)

                    // In silence between utterances, the recognizer rests, so voice control uses almost no
                    // processor time and never holds up TalkBack or SandFly. When sound comes back, it's given
                    // the last second, so the first word isn't lost.
                    var level = 0.0
                    for (x in piece) level += x.toDouble() * x
                    level = Math.sqrt(level / piece.size)
                    val idle = !inSpeech && partial.isEmpty() && !talking
                    if (idle && level < maxOf(90.0, noise * 2.2)) {
                        noise = noise * 0.97 + level * 0.03
                        if (++quietChunks > 12) continue           // half a second of quiet: rest
                    } else {
                        if (quietChunks > 12) for (c in preRoll.toList().dropLast(1)) vr.acceptWaveForm(c, c.size)
                        quietChunks = 0
                    }

                    // Meta glasses are listening instead: the phone's microphone would hear you twice.
                    if (glassesListening) { if (inSpeech) { vr.reset(); utterance.clear(); inSpeech = false; partial = "" }; continue }
                    if (!vr.acceptWaveForm(piece, piece.size)) {
                        val p = textOf(vr.partialResult, "partial")
                        if (p.isNotEmpty() && !inSpeech) {
                            inSpeech = true; utterance.clear(); utterance.addAll(preRoll)
                            talkingAtStart = talking
                            if (state.value == State.AWAKE) main.post { speechStarted() }
                        }
                        if (p != partial) { partial = p; partialSince = now }

                        // Talking over BlindExplorer, like in Voice Companion: a command stops its speech at
                        // once. Its own voice heard back through the microphone is often misheard as other
                        // words, so only something that is a command (or stop, quiet, wait) counts.
                        if (state.value == State.AWAKE && talking && p.isNotEmpty() && !interrupted && overSpeech(p, loud)) {
                            interrupted = true
                            com.willwalsh.treker.diag.AppLog.i("Voice", "Talked over speech: $p")
                            app.speaker.stop()
                            // Start this utterance over from a second back, without BlindExplorer's words before yours.
                            vr.reset(); for (c in preRoll) vr.acceptWaveForm(c, c.size)
                            utterance.clear(); utterance.addAll(preRoll)
                            partial = ""
                            continue
                        }
                        // Quick: "wake up" or "go to sleep" alone, unchanged for a moment, acts at once,
                        // without waiting for the pause at the end.
                        val held = now - partialSince
                        if (state.value == State.SLEEPING && p == "wake up" && held >= 160 && !(talking && "wake" in app.speaker.recentWords())) {
                            vr.reset(); utterance.clear(); inSpeech = false; partial = ""
                            main.post { wake() }
                        } else if (state.value == State.AWAKE && p.isNotEmpty() && held >= 160 && CommandParser.parse(p) == Command.Sleep) {
                            vr.reset(); utterance.clear(); inSpeech = false; partial = ""
                            main.post { sleep() }
                        }
                        continue
                    }

                    // The end of an utterance.
                    val text = textOf(vr.result, "text")
                    if (text.isNotBlank()) com.willwalsh.treker.diag.AppLog.i("Voice", "Heard (${state.value}): $text")
                    val audio = join(utterance)
                    val wasInterrupted = interrupted
                    val echoRisk = talkingAtStart || talking
                    val endLoud = loud
                    utterance.clear(); inSpeech = false; partial = ""; interrupted = false; talkingAtStart = false
                    if (text.isBlank()) { if (state.value == State.AWAKE) main.post { nothingHeard() }; continue }
                    // BlindExplorer's own words heard back, with nothing of yours: ignored. Through the loudspeaker,
                    // anything heard while it talks is ignored, unless you stopped it first with stop or quiet:
                    // its own voice, misheard, would otherwise be taken as a command and cut it off.
                    if (echoRisk && !wasInterrupted && (endLoud || yours(text).none { it.length >= 3 })) {
                        com.willwalsh.treker.diag.AppLog.i("Voice", "Ignored, heard while speaking: $text")
                        continue
                    }
                    // "Stop", "quiet" and the like, said over BlindExplorer: the speech stopped, and that's all.
                    if (wasInterrupted && CommandParser.clean(text) in HUSH) continue
                    when (state.value) {
                        State.SLEEPING -> {
                            // "Wake up" at the start, maybe after "hey" or "okay"; not in the middle of a sentence.
                            val at = text.indexOf("wake up")
                            val before = if (at >= 0) text.substring(0, at).trim() else "x"
                            if (at >= 0 && before in setOf("", "hey", "ok", "okay", "hey blind explorer", "blind explorer", "hi")) {
                                main.post { wake() }
                                // "Wake up, where am I" in one breath: the rest is a command.
                                val rest = text.substring(at + 7).trim()
                                if (rest.isNotEmpty()) worker.execute { understand(rest, audio, afterWake = true, overSpeech = false) }
                            }
                        }
                        State.AWAKE -> worker.execute { understand(text, audio, afterWake = false, overSpeech = echoRisk) }
                        else -> {}
                    }
                }
            } finally {
                if (usingMic?.let { isBluetooth(it) } == true) routeBluetooth(am, false)
                usingMic = null
                if (silencedCallback != null) runCatching { audioManager.unregisterAudioRecordingCallback(silencedCallback) }
                runCatching { rec.stop() }; rec.release()
                runCatching { vr.close() }
            }
        }, "voice-control")
        mic!!.start()
    }

    /** The words heard that BlindExplorer hasn't just said itself. */
    private fun overSpeech(heard: String, loud: Boolean): Boolean {
        val mine = yours(heard)
        if (mine.isEmpty()) return false
        // Through the loudspeaker, only stop, quiet and the like cut BlindExplorer off, and only said on their own.
        if (loud) return mine.size <= 2 && mine.any { it in LOUD_STOP_WORDS }
        if (mine.any { it in STOP_WORDS }) return true
        return mine.size >= 2 && CommandParser.parse(mine.joinToString(" ")) !is Command.Other
    }

    private fun yours(heard: String): List<String> {
        val own = app.speaker.recentWords()
        return heard.split(" ").filter { it.isNotBlank() && it != "[unk]" && it !in own }
    }

    private fun join(parts: List<ShortArray>): ShortArray {
        val out = ShortArray(parts.sumOf { it.size })
        var i = 0
        for (p in parts) { p.copyInto(out, i); i += p.size }
        return out
    }

    // ---------------------------------------------------------------- what was said

    /** Commands Vosk can hear exactly: no names or numbers, so Parakeet isn't needed. */
    private fun simple(c: Command) = when (c) {
        is Command.Navigate, is Command.Find, is Command.Beacon, is Command.Place, is Command.Other,
        is Command.SaveSpot, is Command.Rate -> false
        else -> true
    }

    /** On the worker thread: Parakeet's words when needed, then the command. */
    private fun understand(voskText: String, audio: ShortArray, afterWake: Boolean, overSpeech: Boolean) {
        var text = voskText
        val quick = CommandParser.parse(voskText)
        if (!simple(quick)) {
            // The chosen engine's words: Parakeet, or the phone's own recognizer given this recording.
            val pk = parakeet.takeIf { app.settings.recognizer == com.willwalsh.treker.SpeechEngine.PARAKEET }
            val heard = if (pk != null) runCatching { transcribe(pk, speechSpan(audio)) }.getOrNull()
                else if (app.settings.recognizer == com.willwalsh.treker.SpeechEngine.PHONE) runCatching { transcribeWithPhone(speechSpan(audio)) }.getOrNull()
                else null
            heard?.takeIf { it.isNotBlank() }?.let { t ->
                run {
                    // After "wake up" in the same breath, just the part after it.
                    text = if (afterWake) Regex("^.*?\\bwake up\\b[\\s,.!]*", RegexOption.IGNORE_CASE).replace(t, "") else t
                    // Over BlindExplorer's speech, Parakeet may also have caught some of its words first:
                    // start from the first word that's yours, when Vosk heard where that was.
                    if (overSpeech) {
                        val first = yours(voskText).firstOrNull()
                        val at = first?.let { Regex("\\b" + Regex.escape(it) + "\\b", RegexOption.IGNORE_CASE).find(text)?.range?.first }
                        if (at != null && at > 0) text = text.substring(at)
                    }
                }
            }
        }
        main.post { handle(text) }
    }

    private fun transcribe(pk: OfflineRecognizer, audio: ShortArray): String {
        if (audio.size < 1600) return ""
        val samples = FloatArray(audio.size) { audio[it] / 32768f }
        val stream = pk.createStream()
        try {
            stream.acceptWaveform(samples, 16000)
            pk.decode(stream)
            return pk.getResult(stream).text.trim()
        } finally { stream.release() }
    }

    /** Just the part with speech in it, with 0.3 seconds each side: Parakeet is quicker with less. */
    private fun speechSpan(a: ShortArray): ShortArray {
        val frame = 320
        val frames = a.size / frame
        if (frames == 0) return a
        val levels = DoubleArray(frames) { f ->
            var s = 0.0
            for (i in f * frame until (f + 1) * frame) s += a[i].toDouble() * a[i]
            Math.sqrt(s / frame)
        }
        val sorted = levels.sorted()
        val floor = sorted[(frames * 0.2).toInt().coerceAtMost(frames - 1)]
        val bar = maxOf(300.0, minOf(floor * 3, sorted.last() * 0.3))
        val loud = levels.indices.filter { levels[it] >= bar }
        if (loud.isEmpty()) return a
        val pad = 15
        val first = maxOf(0, loud.first() - pad)
        val last = minOf(frames, loud.last() + 1 + pad)
        return a.copyOfRange(first * frame, if (last == frames) a.size else last * frame)
    }

    /**
     * What was said so far, when more may be coming: stopped mid-thought ("directions to the"), or,
     * with a longer Pause before I stop listening, any command with a place in it.
     */
    private var carry = ""
    private val flush = Runnable { val t = carry; carry = ""; if (t.isNotBlank()) act(t) }

    /** Speech started again: hold on for the rest. */
    private fun speechStarted() { if (carry.isNotBlank()) main.removeCallbacks(flush) }
    /** Nothing came of it: act on what was waiting. */
    private fun nothingHeard() { if (carry.isNotBlank()) { main.removeCallbacks(flush); main.postDelayed(flush, 300) } }

    private fun handle(said: String) {
        if (state.value != State.AWAKE) return
        lastHeardAt = System.currentTimeMillis()
        main.removeCallbacks(flush)
        // Said in pieces, with a pause in the middle: "directions to the ... McDonald's".
        val joined = if (carry.isNotBlank()) "$carry $said" else said
        carry = ""
        val extra = app.settings.listenPause.ms - 1500          // Normal: just the pause Vosk already waits for
        when {
            CommandParser.unfinished(joined) -> { carry = joined; heard.value = "$joined ..."; main.postDelayed(flush, 8000) }
            extra > 0 && !simple(CommandParser.parse(joined)) -> { carry = joined; heard.value = "$joined ..."; main.postDelayed(flush, extra) }
            else -> act(joined)
        }
    }

    private fun act(joined: String) {
        if (state.value != State.AWAKE) return
        heard.value = joined
        val cmd = CommandParser.parse(joined)
        when (cmd) {
            Command.Sleep -> { sleep(); return }
            Command.VoiceOff -> { stop(); return }
            else -> {}
        }
        scope.launch {
            com.willwalsh.treker.diag.AppLog.i("Voice", "Command: $cmd from \"$joined\"")
            runCatching { runner.run(cmd, joined) }.onFailure { com.willwalsh.treker.diag.AppLog.e("Voice", "Command failed: $cmd", it) }.onFailure { app.speaker.say("Sorry, that didn't work: ${it.message ?: "unknown problem"}.", true) }
        }
    }

    init {
        // Parakeet already downloaded before there was a choice: keep using it.
        if (!app.settings.recognizerChosen && parakeetDir.exists() && parakeetDir.listFiles()?.isNotEmpty() == true) {
            app.settings.recognizer = com.willwalsh.treker.SpeechEngine.PARAKEET
            app.settings.recognizerChosen = true
        }
        // Two quiet minutes awake and it goes back to sleep by itself.
        scope.launch {
            while (true) {
                delay(5000)
                if (state.value == State.AWAKE && !app.speaker.speaking && System.currentTimeMillis() - lastHeardAt > 120_000) sleep()
            }
        }
    }

    // ---------------------------------------------------------------- the models

    private fun voskRoot(): File {
        val inner = voskDir.listFiles()?.firstOrNull { it.isDirectory && (File(it, "am").exists() || File(it, "conf").exists()) }
        return inner ?: voskDir
    }

    private suspend fun downloadVosk() = withContext(Dispatchers.IO) {
        status.value = tr("Downloading the quick voice model, 40 megabytes. This happens once.")
        app.speaker.say(status.value, true)
        val tmp = File(app.cacheDir, "vosk.zip")
        val c = URL(BASE + "vosk-model-small-en-us-0.15.zip").openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 60000
        c.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
        c.disconnect()
        val dest = voskDir.apply { deleteRecursively(); mkdirs() }
        ZipInputStream(tmp.inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val f = File(dest, e.name)
                if (!f.canonicalPath.startsWith(dest.canonicalPath)) continue
                if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { zip.copyTo(it) } }
            }
        }
        tmp.delete()
        if (!voskReady) throw IllegalStateException(tr("the voice model download was incomplete"))
    }

    private fun onWifi(): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** Gets Parakeet the first time, on Wi-Fi, picking up where it left off if interrupted; then loads it. */
    /** Switches speech recognition, getting Parakeet first if needed, or freeing its memory. */
    fun setEngine(e: com.willwalsh.treker.SpeechEngine) {
        app.settings.recognizer = e
        app.settings.recognizerChosen = true
        if (e == com.willwalsh.treker.SpeechEngine.PARAKEET) {
            if (state.value != State.OFF) scope.launch { prepareParakeet() }
        } else {
            parakeet?.let { pk -> parakeet = null; worker.execute { runCatching { pk.release() } } }
            modelStatus.value = ""
        }
    }

    val parakeetDownloaded get() = parakeetDir.exists() && (parakeetDir.listFiles()?.isNotEmpty() == true)

    /** Deletes Parakeet's 670 megabytes; it downloads again if chosen again. */
    fun deleteParakeet() {
        if (app.settings.recognizer == com.willwalsh.treker.SpeechEngine.PARAKEET) setEngine(com.willwalsh.treker.SpeechEngine.PHONE)
        parakeetDir.deleteRecursively()
        libs.deleteSherpa()
        modelStatus.value = tr("Parakeet deleted.")
    }

    // ---------------------------------------------------------------- the phone's own recognizer

    /**
     * The phone's on-device speech recognizer, given the recording of what was said (Android 13 and later),
     * so the microphone stays BlindExplorer's and nothing is cut off. Nothing leaves the phone.
     */
    private fun transcribeWithPhone(audio: ShortArray): String? {
        if (android.os.Build.VERSION.SDK_INT < 33 || audio.size < 1600) return null
        if (!android.speech.SpeechRecognizer.isOnDeviceRecognitionAvailable(app)) return null
        val done = java.util.concurrent.CountDownLatch(1)
        var out: String? = null
        val pipe = android.os.ParcelFileDescriptor.createPipe()
        var sr: android.speech.SpeechRecognizer? = null
        main.post {
            runCatching {
                val r = android.speech.SpeechRecognizer.createOnDeviceSpeechRecognizer(app)
                sr = r
                r.setRecognitionListener(object : android.speech.RecognitionListener {
                    override fun onResults(b: android.os.Bundle?) {
                        out = CommandParser.pickBest(b?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION).orEmpty())
                        done.countDown()
                    }
                    override fun onError(error: Int) { done.countDown() }
                    override fun onReadyForSpeech(p: android.os.Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(v: Float) {}
                    override fun onBufferReceived(b: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(b: android.os.Bundle?) {}
                    override fun onEvent(t: Int, b: android.os.Bundle?) {}
                })
                val intent = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                    .putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
                    .putStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_BIASING_STRINGS,
                        ArrayList(BIAS + app.favorites.items.map { it.name }.take(50)))
                r.startListening(intent)
            }.onFailure { done.countDown() }
        }
        // The recording, then a second of silence so it knows you've finished, then the end.
        Thread {
            runCatching {
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { o ->
                    val bytes = java.nio.ByteBuffer.allocate((audio.size + 16000) * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    for (s in audio) bytes.putShort(s)
                    o.write(bytes.array())
                }
            }
        }.start()
        done.await(8, java.util.concurrent.TimeUnit.SECONDS)
        main.post { runCatching { sr?.destroy() } }
        runCatching { pipe[0].close() }
        return out
    }

    private suspend fun prepareParakeet() {
        if (parakeet != null) return
        withContext(Dispatchers.IO) { runCatching { libs.ensureSherpa() } }.onFailure {
            modelStatus.value = tr("Parakeet's engine couldn't download: %1\$s. Using the quick model meanwhile.", it.message)
            return
        }
        var told = false
        while (!parakeetReady && state.value != State.OFF) {
            if (app.settings.recognizer != com.willwalsh.treker.SpeechEngine.PARAKEET) return
            if (!onWifi()) {
                modelStatus.value = tr("The accurate speech model, about 670 megabytes, downloads when you're on Wi-Fi. Until then, voice control uses the quick model only.")
                if (!told) { told = true; app.speaker.say(tr("The accurate speech model will download when you're on Wi-Fi.")) }
                delay(30_000); continue
            }
            try {
                if (!told) { told = true; app.speaker.say(tr("Downloading the accurate speech model, about 670 megabytes. Voice control works meanwhile, less accurately.")) }
                downloadParakeet()
            } catch (e: Exception) {
                modelStatus.value = tr("The speech model download stopped: %1\$s. Trying again in a minute.", e.message ?: "network problem")
                delay(60_000)
            }
        }
        if (state.value == State.OFF || !parakeetReady) return
        modelStatus.value = tr("Loading the accurate speech model.")
        val pk = withContext(Dispatchers.IO) {
            runCatching {
                val d = parakeetDir.path
                val model = OfflineModelConfig().apply {
                    transducer = OfflineTransducerModelConfig().apply {
                        encoder = "$d/encoder.int8.onnx"; decoder = "$d/decoder.int8.onnx"; joiner = "$d/joiner.int8.onnx"
                    }
                    tokens = "$d/tokens.txt"
                    modelType = "nemo_transducer"
                    // Two threads, not four, so a command never takes the whole processor from the screen reader.
                    numThreads = 2
                }
                val config = OfflineRecognizerConfig().apply {
                    featConfig = FeatureConfig().apply { sampleRate = 16000; featureDim = 80 }
                    modelConfig = model
                    decodingMethod = "greedy_search"
                }
                OfflineRecognizer(config = config).also { r ->
                    // Warm up, so the first real command isn't slow.
                    transcribe(r, ShortArray(16000))
                }
            }.onFailure { modelStatus.value = tr("The accurate speech model couldn't load: %1\$s. Using the quick model.", it.message) }.getOrNull()
        } ?: return
        parakeet = pk
        modelStatus.value = tr("Accurate speech recognition is ready.")
        if (told) app.speaker.say(tr("Accurate speech recognition is ready."))
    }

    private suspend fun downloadParakeet() = withContext(Dispatchers.IO) {
        parakeetDir.mkdirs()
        val total = PARAKEET_FILES.sumOf { it.second }
        var lastPercent = -1
        for ((name, size) in PARAKEET_FILES) {
            val f = File(parakeetDir, name)
            if (f.exists() && f.length() >= size) continue
            val part = File(parakeetDir, "$name.part")
            val have = if (part.exists()) part.length() else 0L
            val c = URL(BASE + "parakeet-v3-$name").openConnection() as HttpURLConnection
            c.connectTimeout = 20000; c.readTimeout = 60000; c.instanceFollowRedirects = true
            if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
            val resumed = c.responseCode == 206
            if (c.responseCode !in listOf(200, 206)) throw IllegalStateException(tr("server said %1\$s", c.responseCode))
            RandomAccessFile(part, "rw").use { out ->
                if (resumed) out.seek(have) else out.setLength(0)
                c.inputStream.use { input ->
                    val b = ByteArray(1 shl 16)
                    while (true) {
                        val r = input.read(b); if (r < 0) break
                        out.write(b, 0, r)
                        val done = PARAKEET_FILES.takeWhile { it.first != name }.sumOf { it.second } + out.filePointer
                        val pct = (done * 100 / total).toInt()
                        if (pct != lastPercent) { lastPercent = pct; modelStatus.value = tr("Downloading the accurate speech model: %1\$s percent.", pct) }
                        if (state.value == State.OFF) throw IllegalStateException(tr("voice control was turned off"))
                    }
                }
            }
            c.disconnect()
            if (part.length() < size) throw IllegalStateException(tr("incomplete download"))
            part.renameTo(f)
        }
    }

    private fun textOf(json: String?, key: String): String =
        runCatching { JSONObject(json ?: "").optString(key) }.getOrDefault("").lowercase().trim()

    companion object {
        /** Said over BlindExplorer, these just stop its speech. */
        val HUSH = setOf("stop", "quiet", "be quiet", "shh", "shush", "hush", "silence", "stop talking", "shut up", "enough",
            "okay", "ok", "thanks", "thank you", "stop it", "never mind", "nevermind", "pause", "wait")
        /** Words and phrases the phone's recognizer should expect. */
        val BIAS = listOf(
            "wake up", "go to sleep", "where am I", "repeat", "how far", "recalculate", "stop navigation", "directions to",
            "driving directions to", "walking directions to", "getting warmer to", "take me home", "take me to", "the nearest",
            "pedestrian", "motorized", "mute", "unmute", "what's around me", "beacon on", "call Aira", "call Be My Eyes",
            "turn off", "turn on", "street names", "intersections", "traffic lights", "verbosity", "audio ducking",
        )
        const val BASE = "https://github.com/giantpos0-oss/BlindExplorer/releases/download/models/"
        /** Parakeet's files and their smallest acceptable sizes. */
        val PARAKEET_FILES = listOf(
            "tokens.txt" to 90_000L,
            "decoder.int8.onnx" to 11_000_000L,
            "joiner.int8.onnx" to 6_000_000L,
            "encoder.int8.onnx" to 650_000_000L,
        )
    }
}

private val LOUD_STOP_WORDS = setOf("stop", "quiet", "hush", "shush", "cancel")
private val STOP_WORDS = setOf("stop", "quiet", "okay", "wait", "hush", "shush", "enough", "cancel")
