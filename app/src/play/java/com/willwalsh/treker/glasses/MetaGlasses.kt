package com.willwalsh.treker.glasses

import com.willwalsh.treker.tr

import android.app.Activity
import android.content.Intent
import android.os.Build
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.core.types.RegistrationState
import com.meta.wearable.dat.speech.addSpeech
import com.meta.wearable.dat.speech.removeSpeech
import com.meta.wearable.dat.core.voiceinvocations.isVoiceInvocationsIntent
import com.meta.wearable.dat.core.voiceinvocations.startVoiceInvocationsStream
import com.meta.wearable.dat.core.voiceinvocations.types.actions.LaunchApp
import com.meta.wearable.dat.inputs.addInputs
import com.meta.wearable.dat.inputs.types.CapturePressType
import com.meta.wearable.dat.inputs.types.InputEvent
import com.meta.wearable.dat.inputs.types.InputsConfiguration
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.diag.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

/**
 * Meta AI glasses (Ray-Ban Meta, Oakley Meta, Meta Ray-Ban Display), through Meta's Wearables Device
 * Access Toolkit. Play Store version only.
 *
 * Once BlindExplorer is connected in the Meta AI app, it opens a session with the glasses whenever
 * they're connected to the phone, and listens to the capture button:
 * - a short press: Where am I (on a route, where you are on it)
 * - press and hold: listen for a voice command
 * - a double press: repeat the last direction, or pause and resume
 * "Hey Meta, start BlindExplorer" brings BlindExplorer forward and says where you are.
 * With the glasses' microphone allowed, voice control listens through the glasses, using their own
 * speech recognition: say wake up, then commands, all hands-free.
 *
 * BlindExplorer's speech already plays through the glasses like any Bluetooth headset; none of
 * this is needed for that. Every event is logged, so Send logs shows what a pair of glasses sends.
 */
object MetaGlasses {
    const val SUPPORTED = true
    private val _status = MutableStateFlow(tr("Not connected."))
    val status: StateFlow<String> = _status
    private val _linked = MutableStateFlow(false)
    /** BlindExplorer is connected in the Meta AI app. */
    val linked: StateFlow<Boolean> = _linked

    private val _mic = MutableStateFlow(false)
    /** The glasses' microphone is allowed for BlindExplorer, in Meta AI. */
    val micAllowed: StateFlow<Boolean> = _mic

    private lateinit var app: TrekerApp
    private var started = false

    /** Meta's toolkit needs Android 12 or newer. */
    private val canRun get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    private fun log(msg: String) = AppLog.i("Glasses", msg)

    fun init(app: TrekerApp) {
        this.app = app
        if (!canRun) { _status.value = tr("Meta glasses need Android 12 or newer."); return }
        val ok = runCatching {
            Wearables.initialize(app).onFailure { error, _ -> log("Couldn't start Meta's toolkit: ${error.description}") }
        }.onFailure { AppLog.e("Glasses", "Toolkit failed to start", it) }.isSuccess
        if (!ok) { _status.value = tr("Meta glasses support couldn't start."); return }
        started = true
        watchRegistration()
        runSessions()
        listenForHeyMeta()
    }

    private fun watchRegistration() = app.scope.launch {
        var asked = false
        Wearables.registrationState.collect { state ->
            log("Registration: $state")
            if (state == RegistrationState.REGISTERING) asked = true
            if (asked && state == RegistrationState.AVAILABLE) app.speaker.say(NOT_CONNECTED, true)
            if (state != RegistrationState.REGISTERING) asked = false
            _linked.value = state == RegistrationState.REGISTERED
            _status.value = when (state) {
                RegistrationState.REGISTERED -> tr("Connected in Meta AI. Waiting for your glasses.")
                RegistrationState.REGISTERING -> tr("Finishing in the Meta AI app.")
                RegistrationState.AVAILABLE -> tr("Not connected.")
                else -> tr("The Meta AI app isn't available. Install it and pair your glasses first.")
            }
        }
    }

    /** One session while BlindExplorer is connected and glasses are with the phone; a new one each time they come back. */
    private fun runSessions() = app.scope.launch {
        combine(Wearables.registrationState, Wearables.devices) { reg, devices -> reg == RegistrationState.REGISTERED && devices.isNotEmpty() }
            .collectLatest { ready ->
                if (!ready) return@collectLatest
                while (true) {
                    runOneSession()
                    delay(5_000)   // the session ended; try again while the glasses are still around
                }
            }
    }

    private suspend fun runOneSession() {
        val created = Wearables.createSession(AutoDeviceSelector())
        val session = created.getOrNull() ?: run {
            log("Couldn't open a session: ${created.errorOrNull()?.description}")
            return
        }
        var said = false
        try {
            kotlinx.coroutines.coroutineScope {
                launch { session.errors.collect { log("Session error: ${it.description}") } }
                launch {
                    session.state.collect { state ->
                        log("Session: $state")
                        if (state == DeviceSessionState.STARTED && !said) {
                            said = true
                            attachButtons(session)
                            attachListening(session)
                        }
                        if (state == DeviceSessionState.STOPPED) throw CancellationException("stopped")
                    }
                }
                session.start()
                awaitCancellation()
            }
        } catch (_: CancellationException) {
        } finally {
            if (listening) { listening = false; app.voice.glassesStopped() }
            runCatching { session.stop() }
            if (said) {
                _status.value = if (_linked.value) tr("Connected in Meta AI. Waiting for your glasses.") else tr("Not connected.")
                app.speaker.say(tr("Meta glasses disconnected."), false)
            }
        }
    }

    private fun kotlinx.coroutines.CoroutineScope.attachButtons(session: com.meta.wearable.dat.core.session.DeviceSession) {
        session.addInputs(InputsConfiguration(consumeBack = false))
            .onSuccess { inputs ->
                _status.value = tr("Glasses ready. Press the capture button for Where am I.")
                app.speaker.say(tr("Meta glasses connected."), false)
                launch { inputs.state.collect { log("Buttons: $it") } }
                launch { inputs.errors.collect { e -> if (e != null) log("Buttons error: ${e.description}") } }
                launch { inputs.events.collect(::onEvent) }
            }
            .onFailure { error, _ ->
                log("Couldn't listen to the buttons: ${error.description}")
                _status.value = tr("Glasses connected, but their buttons aren't available to BlindExplorer yet.")
            }
    }

    private var listening = false

    /**
     * Voice control through the glasses: their own speech recognition, when the microphone is allowed.
     * Recognition stops after each sentence, so it's started again until the session ends.
     */
    private fun kotlinx.coroutines.CoroutineScope.attachListening(session: com.meta.wearable.dat.core.session.DeviceSession) = launch {
        val allowed = runCatching { Wearables.checkPermissionStatus(Permission.MICROPHONE).getOrNull() == PermissionStatus.Granted }.getOrDefault(false)
        _mic.value = allowed
        if (!allowed) { log("Glasses microphone not allowed yet"); return@launch }
        session.addSpeech()
            .onSuccess { speech ->
                launch { speech.errors.collect { e -> if (e != null) log("Speech error: $e") } }
                launch {
                    speech.transcriptions.collect { r ->
                        if (r == null || !r.isFinal || r.text.isBlank()) return@collect
                        app.voice.heardOnGlasses(r.text)
                    }
                }
                launch {
                    speech.state.collect { st ->
                        log("Speech: $st")
                        val name = st.toString().uppercase()
                        // Finished a sentence, or stopped: listen again.
                        if (listening && ("STOP" in name || "IDLE" in name || "COMPLETE" in name || "READY" in name)) {
                            delay(300)
                            speech.start().onFailure { e, _ -> log("Speech restart failed: ${e.description}") }
                        }
                    }
                }
                speech.start()
                    .onSuccess {
                        listening = true
                        app.voice.glassesStarted()
                        _status.value = tr("Glasses ready, listening. Say wake up, or press the capture button for Where am I.")
                    }
                    .onFailure { e, _ -> log("Speech didn't start: ${e.description}") }
            }
            .onFailure { error, _ -> log("Couldn't listen through the glasses: ${error.description}") }
    }

    /** Ask Meta AI to allow BlindExplorer to use the glasses' microphone. From a button press only. */
    @androidx.compose.runtime.Composable
    fun MicrophoneButton() {
        val linkedNow by linked.collectAsState()
        val micNow by micAllowed.collectAsState()
        val launcher = androidx.activity.compose.rememberLauncherForActivityResult(Wearables.RequestPermissionContract()) { result ->
            result.onSuccess { st ->
                _mic.value = st == PermissionStatus.Granted
                log("Microphone permission: $st")
                app.speaker.say(if (_mic.value) tr("Glasses microphone allowed. Voice control will listen through your glasses next time they connect.") else tr("Glasses microphone not allowed."), true)
            }.onFailure { e, _ -> log("Microphone permission failed: ${e.description}"); app.speaker.say("Couldn't ask Meta AI for the microphone. Are your glasses connected?", true) }
        }
        if (linkedNow && !micNow && started) {
            com.willwalsh.treker.ui.BigButton(tr("Allow voice control through your glasses")) { launcher.launch(Permission.MICROPHONE) }
        }
    }

    private fun onEvent(event: InputEvent) {
        log("Input: $event")
        if (event !is InputEvent.Capture) return
        when (event.pressType) {
            CapturePressType.SHORT_PRESS -> GlassesActions.press(app)
            CapturePressType.HOLD -> GlassesActions.hold(app)
            CapturePressType.DOUBLE_PRESS -> GlassesActions.doublePress(app)
            else -> Unit
        }
    }

    /** "Hey Meta, start BlindExplorer". Meta AI opens BlindExplorer; this answers it and says where you are. */
    private fun listenForHeyMeta() = app.scope.launch {
        Wearables.registrationState.collectLatest { state ->
            if (state != RegistrationState.REGISTERED) return@collectLatest
            while (true) {
                val stream = runCatching { Wearables.startVoiceInvocationsStream(AutoDeviceSelector()) }
                    .onFailure { AppLog.e("Glasses", "Hey Meta couldn't start", it) }.getOrNull() ?: return@collectLatest
                try {
                    kotlinx.coroutines.coroutineScope {
                        launch { stream.state.collect { log("Hey Meta: $it") } }
                        launch {
                            stream.invocations.collect { invocation ->
                                when (invocation) {
                                    is LaunchApp -> {
                                        if (!invocation.responseHandle.sendSuccess(null)) log("Hey Meta: the answer didn't reach Meta AI")
                                        GlassesActions.voiceLaunch(app)
                                    }
                                    else -> log("Hey Meta: $invocation")
                                }
                            }
                        }
                        // A dropped channel is reported here; open it again.
                        stream.errors.collect { e -> log("Hey Meta error: $e"); throw CancellationException("dropped") }
                    }
                } catch (_: CancellationException) {
                } finally {
                    runCatching { stream.close() }
                }
                delay(10_000)
            }
        }
    }

    private const val NOT_CONNECTED = "Meta AI didn't connect BlindExplorer. While glasses support is being tested, " +
        tr("Meta only lets testers on BlindExplorer's Meta list connect. To join, send Will the email address ") +
        tr("you use for your Meta account. If you're already on the list, accept the invite email from Meta first, then try again.")

    /** Connect BlindExplorer in the Meta AI app. Opens Meta AI, which comes back here. */
    fun connect(activity: Activity) {
        if (!started) { app.speaker.say(_status.value, true); return }
        log("Connecting in Meta AI")
        runCatching { Wearables.startRegistration(activity) }
            .onFailure { AppLog.e("Glasses", "Couldn't open Meta AI", it); app.speaker.say("Couldn't open the Meta AI app. Is it installed?", true) }
    }

    fun disconnect(activity: Activity) {
        if (!started) return
        log("Disconnecting in Meta AI")
        runCatching { Wearables.startUnregistration(activity) }.onFailure { AppLog.e("Glasses", "Couldn't disconnect", it) }
    }

    /** Opened by Meta AI: either back from connecting, or "Hey Meta, start BlindExplorer" (answered by [listenForHeyMeta]). */
    fun onIntent(intent: Intent?) {
        if (!started || intent == null) return
        if (runCatching { isVoiceInvocationsIntent(intent) }.getOrDefault(false)) log("Opened by Hey Meta")
    }
}
