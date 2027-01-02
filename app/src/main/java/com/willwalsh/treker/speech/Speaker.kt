package com.willwalsh.treker.speech

import com.willwalsh.treker.tr

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import android.view.View
import android.view.accessibility.AccessibilityManager

/**
 * BlindExplorer's own voice. Live exploration, What's Around wand and guidance speak through this so they
 * work with the screen off and in other apps. It uses the navigation audio channel, so music and
 * podcasts dip while it talks instead of stopping.
 */
class Speaker(context: Context, private val settings: com.willwalsh.treker.Settings) {
    private val app = context.applicationContext
    private var ready = false
    private val pending = ArrayList<Pair<String, Boolean>>()
    /** Engines installed on the phone: package name to the name people see. */
    val engines = androidx.compose.runtime.mutableStateListOf<Pair<String, String>>()
    /** Voices in the current engine, by name, with a readable description. */
    val voices = androidx.compose.runtime.mutableStateListOf<Pair<String, String>>()

    var rate: Float = settings.speechRate
        set(v) { field = v; if (ready) tts.setSpeechRate(v) }
    var pitch: Float = settings.speechPitch
        set(v) { field = v; if (ready) tts.setPitch(v) }

    /** Turns other audio down while BlindExplorer speaks, if Audio ducking is on. */
    val ducker = Ducker(app, settings)

    /**
     * BlindExplorer's voice plays in its own audio session with a loudness enhancer on it, so Voice boost
     * and the stronger ducking levels make it louder without touching the phone's volume settings.
     */
    private val am = app.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
    private val session: Int = runCatching { am.generateAudioSessionId() }.getOrDefault(0)
    private val enhancer: android.media.audiofx.LoudnessEnhancer? =
        if (session > 0) runCatching { android.media.audiofx.LoudnessEnhancer(session).also { it.enabled = true } }.getOrNull() else null

    private fun applyBoost() {
        val db = (settings.voiceBoost.db + settings.audioDucking.boostDb).coerceIn(0, 15)
        enhancer?.let { e -> runCatching { e.setTargetGain(db * 100); e.enabled = db > 0 } }
    }

    private var tts: TextToSpeech = create()

    private fun create(): TextToSpeech {
        ready = false
        val listener = TextToSpeech.OnInitListener { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                setUp()
                val queued = pending.toList(); pending.clear()
                queued.forEach { (t, i) -> say(t, i) }
            }
        }
        val engine = settings.speechEngine
        return if (engine.isBlank()) TextToSpeech(app, listener) else TextToSpeech(app, listener, engine)
    }

    /** BlindExplorer speaks on the navigation audio channel, at the media volume, plus Voice boost. */
    fun applyAudio() {
        applyBoost()
        if (!ready) return
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
    }

    private fun idle() { if (inFlight.decrementAndGet() <= 0) { inFlight.set(0); ducker.end() } }

    /** The last utterance queued; speaking until it's done. Kept here, so asking costs nothing. */
    @Volatile private var lastId: String? = null
    /** Something you asked for (Where am I, a command's answer), still being said: never cut off by automatic announcements. */
    @Volatile private var askedId: String? = null
    /** When BlindExplorer last stopped talking: its voice can still be echoing in the room for a moment. */
    @Volatile var stoppedTalkingAt = 0L
        private set
    private fun finished(id: String?) {
        if (id != null) guideIds.remove(id)
        if (id != null && id == lastId) { lastId = null; stoppedTalkingAt = System.currentTimeMillis() }
        if (id != null && id == askedId) askedId = null
    }

    private fun setUp() {
        applyAudio()
        tts.setSpeechRate(rate)
        tts.setPitch(pitch)
        tts.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { log("start: $utteranceId") }
            override fun onDone(utteranceId: String?) { log("done: $utteranceId"); finished(utteranceId); idle() }
            @Deprecated("Deprecated in Android")
            override fun onError(utteranceId: String?) { cutOff(utteranceId, "error"); finished(utteranceId); idle() }
            override fun onError(utteranceId: String?, errorCode: Int) { cutOff(utteranceId, "error $errorCode"); finished(utteranceId); idle() }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { cutOff(utteranceId, if (interrupted) "stopped mid-sentence" else "dropped"); finished(utteranceId); idle() }
        })
        engines.clear()
        engines.addAll(tts.engines.map { it.name to it.label })
        val all = runCatching { tts.voices?.toList() }.getOrNull().orEmpty()
            .filter { !it.isNetworkConnectionRequired }
            .sortedWith(compareBy({ it.locale.displayName }, { it.name }))
        voices.clear()
        voices.addAll(all.map { v ->
            val quality = when {
                v.quality >= android.speech.tts.Voice.QUALITY_VERY_HIGH -> tr("very high quality")
                v.quality >= android.speech.tts.Voice.QUALITY_HIGH -> tr("high quality")
                else -> tr("normal quality")
            }
            v.name to "${v.locale.displayName}, ${v.name}, $quality"
        })
        val wanted = settings.speechVoice
        val chosen = if (wanted.isNotBlank()) all.firstOrNull { it.name == wanted } else null
        // The voice speaks the app's language: the chosen voice when it's in that language, otherwise the
        // engine's own voice for it (Spanish text read by an English voice is no use to anyone).
        if (chosen != null && chosen.locale.language == com.willwalsh.treker.I18n.lang) tts.voice = chosen
        else if (com.willwalsh.treker.I18n.lang != "en" || chosen == null) runCatching { tts.language = com.willwalsh.treker.I18n.locale }
        else tts.voice = chosen
        mainVoice = runCatching { tts.voice }.getOrNull()
        allVoices = all
    }

    /** The voice everything is said in, and every voice on the phone, for route guidance's own voice. */
    @Volatile private var mainVoice: android.speech.tts.Voice? = null
    @Volatile private var allVoices: List<android.speech.tts.Voice> = emptyList()

    /** Route guidance's own voice when one is chosen (in the app's language), otherwise the usual voice. */
    private fun voiceFor(guide: Boolean): android.speech.tts.Voice? {
        val name = settings.guidanceVoice
        if (guide && name.isNotBlank()) {
            allVoices.firstOrNull { it.name == name && it.locale.language == com.willwalsh.treker.I18n.lang }?.let { return it }
        }
        return mainVoice
    }

    /** Switch to the engine and voice chosen in settings. */
    fun reload() {
        runCatching { tts.stop(); tts.shutdown() }
        tts = create()
    }

    fun setVoice(name: String) {
        settings.speechVoice = name
        if (ready) runCatching { tts.voices?.firstOrNull { it.name == name }?.let { tts.voice = it; mainVoice = it } }
    }

    /** Speaks [text]. [interrupt] cuts off whatever is being said; otherwise it waits its turn. */
    private var lastText = ""
    private var lastTextTime = 0L
    /** Utterances queued but not finished. */
    private val inFlight = java.util.concurrent.atomic.AtomicInteger(0)

    /** Route guidance's utterances still to finish: never dropped or cut off for live exploration's. */
    private val guideIds = java.util.Collections.synchronizedSet(HashSet<String>())

    /** [guide] is for route guidance: it has its own voice and volume if chosen, and live exploration never cuts it off. */
    fun say(text: String, interrupt: Boolean = false, guide: Boolean = false) {
        if (text.isBlank()) return
        val now = System.currentTimeMillis()
        // The same words twice within 10 seconds are never worth hearing.
        if (!interrupt && text == lastText && now - lastTextTime < 10_000) return
        lastText = text; lastTextTime = now
        synchronized(recent) { recent.addLast(now to text); while (recent.size > 8) recent.removeFirst() }
        addHistory(text)
        // Braille: everything BlindExplorer says also goes to the screen reader, for a braille display.
        // Screen readers (TalkBack, SandFly) drop announcements and clear the braille display while the
        // screen is off, so BlindExplorer always speaks for itself then.
        val screenOn = (app.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager).isInteractive
        if (settings.brailleOutput != com.willwalsh.treker.BrailleOutput.OFF && screenOn && ScreenReaders.running(app)) {
            ScreenReaders.announce(app, text)
            log("to screen reader: ${text.take(60)}")
            if (settings.brailleOutput == com.willwalsh.treker.BrailleOutput.SCREEN_READER_ONLY) return
        }
        if (!ready) { if (pending.size < 3) pending.add(text to interrupt); return }
        if (interrupt) { sayAsked(text, guide); return }
        // Never let announcements pile up: if two are already waiting, the newest replaces them. But an
        // automatic announcement never cuts off something you asked for: it waits until that's finished.
        // And route guidance comes first: live exploration never cuts off a direction. When directions are
        // still waiting to be said, a live exploration announcement that would pile up is left out instead.
        val asked = askedId != null
        val guiding = guideIds.isNotEmpty()
        if (!guide && guiding && inFlight.get() >= 2) { log("left out for guidance: ${text.take(40)}"); return }
        val mode = if (inFlight.get() >= 2 && !asked && !guiding) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        if (mode == TextToSpeech.QUEUE_FLUSH) { inFlight.set(0); log("flush for: ${text.take(40)}") }
        val id = (if (guide) "g-" else "t-") + System.nanoTime()
        if (guide) guideIds.add(id)
        speakOne(text, mode, id)
    }

    private fun params(guide: Boolean = false) = Bundle().apply {
        putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, if (guide) settings.guidanceVolume else settings.speechVolume)
        if (enhancer != null) putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, session)
    }

    private fun speakOne(text: String, mode: Int, id: String) {
        inFlight.incrementAndGet()
        applyBoost()
        ducker.begin()
        lastId = id
        val guide = id.startsWith("g-") || id.startsWith("ag-")
        // Each utterance is spoken in its own voice: the engine takes the voice when it's queued.
        voiceFor(guide)?.let { v -> if (runCatching { tts.voice?.name }.getOrNull() != v.name) runCatching { tts.voice = v } }
        if (tts.speak(text, mode, params(guide), id) != TextToSpeech.SUCCESS) { log("speak refused: $id"); finished(id); idle() }
    }

    /*
     * Something you asked for (Where am I, a command's answer). It's said one sentence at a time, and if the
     * speech engine stops it part way for any reason other than BlindExplorer itself (some engines, Vocalizer
     * among them, can be stopped by other apps' speech or audio), it picks up again from the sentence that
     * was cut off, so you always hear all of it.
     */
    private val askedLock = Any()
    private var askedGen = 0
    private var askedParts: List<String> = emptyList()
    private var askedRetries = 0

    @Volatile private var askedGuide = false
    private fun sayAsked(text: String, guide: Boolean = false) {
        askedGuide = guide
        val parts = text.split(Regex("(?<=[.!?])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        val gen: Int
        synchronized(askedLock) { gen = ++askedGen; askedParts = parts; askedRetries = 0 }
        inFlight.set(0)
        log("asked: ${text.take(60)}")
        speakParts(gen, 0, TextToSpeech.QUEUE_FLUSH)
    }

    private fun speakParts(gen: Int, from: Int, firstMode: Int) {
        val parts = synchronized(askedLock) { if (gen != askedGen) return; askedParts }
        for (i in from until parts.size) {
            val id = (if (askedGuide) "ag-" else "a-") + "$gen-$i"
            if (i == parts.size - 1) askedId = id
            speakOne(parts[i], if (i == from) firstMode else TextToSpeech.QUEUE_ADD, id)
        }
    }

    /** An utterance ended without finishing. If it was part of something you asked for, and BlindExplorer didn't stop it, say the rest. */
    private fun cutOff(id: String?, why: String) {
        log("$why: $id")
        if (id == null || !(id.startsWith("a-") || id.startsWith("ag-"))) return
        val (g, i) = id.removePrefix("ag-").removePrefix("a-").split("-").let { (it[0].toIntOrNull() ?: return) to (it[1].toIntOrNull() ?: return) }
        synchronized(askedLock) {
            if (g != askedGen || askedRetries >= 3) return
            askedRetries++
            askedGen++   // later stop notices for this same speech are ignored
            val newGen = askedGen
            askedParts = askedParts.drop(i)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                log("resuming at part $i")
                speakParts(newGen, 0, TextToSpeech.QUEUE_ADD)
            }, 150)
        }
    }

    fun log(e: String) = com.willwalsh.treker.diag.AppLog.i("Speech", e)

    fun stop() {
        synchronized(askedLock) { askedGen++ }
        log("stop")
        if (ready) tts.stop(); inFlight.set(0); lastId = null; askedId = null; guideIds.clear(); ducker.end()
    }

    /** What was said in the last 20 seconds, so voice control can tell BlindExplorer's own voice from yours. */
    private val recent = ArrayDeque<Pair<Long, String>>()
    fun recentWords(): Set<String> {
        val since = System.currentTimeMillis() - 20_000
        val texts = synchronized(recent) { recent.filter { it.first >= since }.map { it.second } }
        return texts.flatMap { it.lowercase().replace(Regex("[^a-z0-9' ]"), " ").split(" ") }.filter { it.isNotBlank() }.toSet()
    }

    private val tone by lazy {
        runCatching { android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION, 70) }.getOrNull()
    }

    /** A short beep, like HumanWare's when an intersection is detected. */
    fun beep() { runCatching { tone?.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 120) } }

    /** Two short beeps, rising (awake) or falling (asleep), on the same audio as the voice. */
    fun chime(rising: Boolean) {
        val rate = 44100
        val (a, b) = if (rising) 660.0 to 990.0 else 990.0 to 660.0
        val toneLen = rate * 110 / 1000; val gap = rate * 60 / 1000; val fade = rate * 8 / 1000
        val pcm = ShortArray(toneLen * 2 + gap)
        fun tone(freq: Double, at: Int) {
            for (i in 0 until toneLen) {
                val env = minOf(1.0, i / fade.toDouble(), (toneLen - i) / fade.toDouble())
                pcm[at + i] = (Math.sin(2 * Math.PI * freq * i / rate) * env * 0.5 * Short.MAX_VALUE).toInt().toShort()
            }
        }
        tone(a, 0); tone(b, toneLen + gap)
        runCatching {
            val track = android.media.AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(android.media.AudioFormat.Builder().setSampleRate(rate)
                    .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(android.media.AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
            track.write(pcm, 0, pcm.size)
            track.play()
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching { track.release() } }, 600)
        }
    }

    /**
     * Whether BlindExplorer is talking. Not asked of the speech engine: that's a call into the engine
     * TalkBack and SandFly also use, and voice control asks many times a second, which slowed them down.
     */
    val speaking: Boolean get() = lastId != null

    /** Talking, or stopped less than [ms] ago. */
    fun talkingWithin(ms: Long): Boolean = lastId != null || System.currentTimeMillis() - stoppedTalkingAt < ms

    /**
     * Whether BlindExplorer's voice comes out of the phone's own loudspeaker, where the microphone hears it,
     * rather than headphones, earbuds, a Bluetooth speaker or hearing aids.
     */
    @Volatile private var loudCheckedAt = 0L
    @Volatile private var loudCached = true
    /** Checked at most every 2 seconds: voice control asks many times a second. */
    val onLoudspeaker: Boolean get() {
        val now = System.currentTimeMillis()
        if (now - loudCheckedAt > 2000) { loudCheckedAt = now; loudCached = checkLoudspeaker() }
        return loudCached
    }
    private fun checkLoudspeaker(): Boolean = runCatching {
        val outs = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
        val private = setOf(
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES, android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_HEARING_AID,
            android.media.AudioDeviceInfo.TYPE_BLE_HEADSET, android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER,
        )
        outs.none { it.type in private }
    }.getOrDefault(true)

    @Suppress("DEPRECATION")
    fun tick(ms: Long = 30) {
        val v = app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        runCatching { v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)) }
    }

    fun shutdown() { tts.stop(); tts.shutdown() }

    /**
     * Everything BlindExplorer has said, newest first: live exploration, guidance, Where am I, answers to
     * commands. Shown as Recent announcements on the Explore tab, so it can be read again, on a braille
     * display too, at your own pace.
     */
    val history = androidx.compose.runtime.mutableStateListOf<String>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private fun addHistory(text: String) {
        main.post {
            if (history.firstOrNull() == text) return@post
            history.add(0, text)
            while (history.size > 50) history.removeAt(history.size - 1)
        }
    }
}

/**
 * The screen readers BlindExplorer knows, and sending text to whichever is running. TalkBack shows it on a
 * connected braille display. SandFly, Jieshuo, Prudence and Samsung's Voice Assistant get it too, and
 * speak or braille it as they're set up to.
 */
object ScreenReaders {
    private val KNOWN = setOf(
        "com.google.android.marvin.talkback",   // TalkBack, with its braille display support
        "io.github.aaron_gh.sandfly",           // SandFly
        "com.samsung.android.accessibility.talkback", "com.samsung.accessibility", // Samsung Voice Assistant
        "com.nirenr.talkman",                   // Jieshuo
        "com.dianming.phoneapp",                // Dianming
        "com.prudence.reader",                  // Prudence
        "com.android.brltty", "org.a11y.brltty.android", // BRLTTY, braille only
    )

    fun running(context: Context): Boolean {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        if (!am.isEnabled) return false
        if (am.isTouchExplorationEnabled) return true
        // SandFly and some others don't always turn on Android's explore-by-touch flag: look for them by name.
        return runCatching {
            am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { it.resolveInfo.serviceInfo.packageName in KNOWN ||
                    (it.feedbackType and (android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_SPOKEN or
                        android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_BRAILLE)) != 0 }
        }.getOrDefault(false)
    }

    /** Sends [text] as an announcement, the way apps tell screen readers something happened. Works with the screen off. */
    fun announce(context: Context, text: String) {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        if (!am.isEnabled) return
        runCatching {
            @Suppress("DEPRECATION")
            val e = if (android.os.Build.VERSION.SDK_INT >= 30) android.view.accessibility.AccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT)
                else android.view.accessibility.AccessibilityEvent.obtain(android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT)
            e.packageName = context.packageName
            e.className = ScreenReaders::class.java.name
            e.text.add(text)
            am.sendAccessibilityEvent(e)
        }
    }
}

/** Short on-screen feedback: through the screen reader when one is on, otherwise BlindExplorer's voice. */
class Announcer(context: Context, private val speaker: Speaker) {
    private val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    private val ctx = context.applicationContext
    val screenReaderOn: Boolean get() = ScreenReaders.running(ctx)

    fun say(text: String, view: View?) {
        if (screenReaderOn && view != null) {
            @Suppress("DEPRECATION")
            view.announceForAccessibility(text)
        } else speaker.say(text, interrupt = true)
    }
}
